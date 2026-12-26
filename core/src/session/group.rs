//! Outbound direct and group messages. Resolve a fresh membership snapshot, then attach
//! a separately encrypted sender-key distribution for each eligible device.
use super::*;
use crate::pipeline::{device_of, strip_device};
use crate::proto::{Node, NodeContent};
use std::collections::BTreeSet;

pub struct Plan {
    window:Option<crate::store::inbox::Anchor>,
    group: String,
    mode: String,
    peers: BTreeSet<String>,
    identities: HashMap<String,String>,
    bundles: HashMap<String, signal::RemoteBundleWithSig>,
    message: proto::Message,
    id: String,
}

fn children(tag: &str, attrs: Vec<(&str, &str)>, list: Vec<Node>) -> Node {
    let mut node = Node::new(tag, attrs);
    node.content = NodeContent::Children(list);
    node
}

fn query(to: &str, ns: &str, payload: Node) -> Node {
    let tag = hex::encode_upper(crypto::random_bytes(12));
    children(
        "iq",
        vec![("id", &tag), ("type", "get"), ("to", to), ("xmlns", ns)],
        vec![payload],
    )
}

pub(super) fn valid_member(id: &str) -> bool {
    id.split_once('@').is_some_and(|(u, d)| {
        matches!(d, "lid" | "s.whatsapp.net")
            && (1..=20).contains(&u.len())
            && u.bytes().all(|b| b.is_ascii_digit())
    })
}

fn roster(group: &str, response: &Node, creds: &Creds) -> Result<(String, Vec<String>), String> {
    let g = response.child("group").ok_or("Missing group metadata")?;
    if g.attr("id").unwrap_or("").trim_end_matches("@g.us") != group.trim_end_matches("@g.us") {
        return Err("Wrong group".into());
    }
    let me = creds.me.as_ref().ok_or("Missing linked account")?;
    let mut eligible = false;
    let mut members = BTreeSet::new();
    for p in g.children().iter().filter(|n| n.tag == "participant") {
        let id = p.attr("jid").ok_or("Invalid group member")?;
        if !valid_member(id) {
            return Err("Invalid group member".into());
        }
        let own = [Some(id), p.attr("phone_number"), p.attr("lid")]
            .into_iter()
            .flatten()
            .any(|v| !v.is_empty() && (v == strip_device(&me.id) || v == strip_device(&me.lid)));
        if own {
            eligible = g.child("announcement").is_none()
                || matches!(p.attr("type"), Some("admin" | "superadmin"));
        }
        members.insert(id.to_owned());
    }
    if !eligible {
        return Err("Not allowed to send to this group".into());
    }
    let mode = if g.attr("addressing_mode") == Some("lid") {
        "lid"
    } else {
        "pn"
    };
    Ok((mode.into(), members.into_iter().collect()))
}

pub(super) fn devices_request(batch: &[String]) -> Node {
    let sid = hex::encode(crypto::random_bytes(12));
    let query_node = children(
        "query",
        vec![],
        vec![
            Node::new("devices", vec![("version", "2")]),
            Node::new("lid", vec![]),
        ],
    );
    let users = batch
        .iter()
        .map(|id| Node::new("user", vec![("jid", id)]))
        .collect();
    query(
        "@s.whatsapp.net",
        "usync",
        children(
            "usync",
            vec![
                ("context", "message"),
                ("mode", "query"),
                ("sid", &sid),
                ("last", "true"),
                ("index", "0"),
            ],
            vec![query_node, children("list", vec![], users)],
        ),
    )
}

// Explicit single-contact check in the contact editor. Do not upload the
// address book, infer a negative result from a network error or send a message.
fn registration_from(response: &Node, expected: &str) -> Result<serde_json::Value, String> {
    let list = response.child("usync").and_then(|n| n.child("list")).ok_or("Lookup unavailable")?;
    let user = list.children().iter().find(|n| n.tag == "user" && n.attr("jid") == Some(expected))
        .ok_or("Registration unconfirmed")?;
    let devices = user.child("devices").and_then(|n| n.child("device-list"))
        .ok_or("Registration unconfirmed")?;
    if !devices.children().iter().any(|n| n.tag == "device" && n.attr("id") == Some("0")) {
        return Err("Registration unconfirmed".into());
    }
    let alias = user.child("lid").and_then(|n| n.attr("val"))
        .filter(|id| valid_member(id) && id.ends_with("@lid")).unwrap_or("");
    Ok(json!({"registered":true,"jid":expected,"lid":alias}))
}

pub(crate) async fn registration(shared: &Arc<Shared>, number: &str) -> Result<serde_json::Value, String> {
    if !(7..=15).contains(&number.len()) || number.starts_with('0') || !number.bytes().all(|b| b.is_ascii_digit()) {
        return Err("Invalid international number".into());
    }
    if !shared.connected.load(Ordering::SeqCst) { return Err("Offline".into()); }
    let jid = format!("{number}@s.whatsapp.net");
    let request = devices_request(std::slice::from_ref(&jid));
    let response = send_iq(shared, request).await?;
    registration_from(&response, &jid)
}

#[test]
fn registration_requires_primary_device_and_exact_requested_number() {
    let jid = "19876543210@s.whatsapp.net";
    let make = |d: &str| children("iq",vec![],vec![children("usync",vec![],vec![
        children("list",vec![],vec![children("user",vec![("jid",jid)],vec![
            Node::new("lid",vec![("val","86420@lid")]),
            children("devices",vec![],vec![children("device-list",vec![],vec![
                Node::new("device",vec![("id",d)])])])])])])]);
    assert_eq!(registration_from(&make("0"),jid).unwrap()["lid"],"86420@lid");
    assert!(registration_from(&make("1"),jid).is_err());
    assert!(registration_from(&make("0"),"19876543211@s.whatsapp.net").is_err());
    assert!(registration_from(&Node::new("iq",vec![]),jid).is_err());
}

pub(super) fn device_id(jid: &str, device: u32) -> String {
    let base = strip_device(jid);
    if device == 0 {
        return base;
    }
    base.replacen('@', &format!(":{device}@"), 1)
}

pub(super) fn devices(batch:&[String],response:&Node,creds:&Creds)->Result<BTreeSet<String>,String>{
    let (peers,missing)=device_batch(batch,response,creds)?;
    if !missing.is_empty(){return Err("Incomplete device list".into())}
    Ok(peers)
}

fn device_batch(batch: &[String], response: &Node, creds: &Creds) -> Result<(BTreeSet<String>,Vec<String>), String> {
    let me = creds.me.as_ref().ok_or("No linked account")?;
    let list = response
        .child("usync")
        .and_then(|n| n.child("list"))
        .ok_or("Missing devices")?;
    let mut peers = BTreeSet::new();
    let mut missing: BTreeSet<&str> = batch.iter().map(String::as_str).collect();
    for user in list.children().iter().filter(|n| n.tag == "user") {
        let Some(jid) = [
            user.attr("jid"),
            user.child("lid").and_then(|n| n.attr("val")),
        ]
        .into_iter()
        .flatten()
        .find(|id| missing.contains(id)) else {
            continue;
        };
        let Some(list) = user.child("devices").and_then(|n| n.child("device-list")) else {
            continue;
        };
        for d in list.children().iter().filter(|n| n.tag == "device") {
            let Some(index) = d.attr("id").and_then(|s| s.parse::<u8>().ok()) else {
                continue;
            };
            if index == 99
                || d.attr("is_hosted") == Some("true")
                || (index != 0 && d.attr("key-index").is_none())
            {
                continue;
            }
            missing.remove(jid);
            let own = jid == strip_device(&me.id) || jid == strip_device(&me.lid);
            if own && index as u32 == device_of(&me.id) {
                continue;
            }
            peers.insert(device_id(jid, index as u32));
        }
    }
    Ok((peers,missing.into_iter().map(str::to_owned).collect()))
}

// Audience checks resolve registered devices only. Do not request prekeys,
// issue a media upload, encrypt a message or write anything to the timeline.
pub(super) fn keys_request(batch:&[String])->Node {
    let users=batch.iter().map(|id|Node::new("user",vec![("jid",id)])).collect();
    query("@s.whatsapp.net","encrypt",children("key",vec![],users))
}

pub(super) fn valid_bundle(bundle:&signal::RemoteBundleWithSig)->bool{
    let signed = [&[5u8][..], &bundle.signed_prekey].concat();
    crypto::djb_verify(&bundle.identity, &signed, &bundle.signed_prekey_sig)
}

async fn status_query(shared:Arc<Shared>,batch:Vec<String>,key:bool)
    -> (Vec<String>,Result<Node,String>) {
    let request=if key {
        keys_request(&batch)
    } else {devices_request(&batch)};
    let result=send_iq(&shared,request).await;
    (batch,result)
}

// Bound in-flight IQs and pair every result with its own requested IDs.
fn lookup_batches(shared:&Arc<Shared>,ids:&[String],size:usize,key:bool,parallel:usize)
    -> impl futures_util::Stream<Item=(Vec<String>,Result<Node,String>)> {
    let pending=ids.chunks(size).map(|batch|status_query(shared.clone(),batch.to_vec(),key)).collect::<Vec<_>>();
    futures_util::stream::iter(pending).buffer_unordered(parallel)
}

async fn status_devices(shared:&Arc<Shared>,members:&[String],creds:&Creds)
    ->Result<(BTreeSet<String>,Vec<String>,HashMap<String,String>),String>{
    let own=strip_device(&creds.me.as_ref().ok_or("Not linked")?.id);
    let mut peers=BTreeSet::new();
    let mut pending=members.to_vec();
    let mut identities=HashMap::new();
    let own_lid=strip_device(&creds.me.as_ref().ok_or("Not linked")?.lid);
    if valid_member(&own_lid) && own_lid.ends_with("@lid"){identities.insert(own.clone(),own_lid);}

    for batch_size in [64,16] {
        let mut retry=Vec::new();
        let mut requests=lookup_batches(shared,&pending,batch_size,false,3);
        while let Some((ref batch,response))=requests.next().await{
            let response=response.map_err(|why|{
                info!("status lookup: request unsuccessful");
                if why=="Timed out" {"Status lookup timeout"}else{"Status lookup failed"}
            })?;
            let (found,_) = device_batch(batch,&response,creds)?;
            // Only use phone/LID pairs supplied in this authenticated lookup
            // for an explicitly selected recipient. Never add a new target.
            if let Some(users)=response.child("usync").and_then(|n|n.child("list")){
                for user in users.children().iter().filter(|n|n.tag=="user"){
                    if let (Some(pn),Some(lid))=(user.attr("jid"),user.child("lid").and_then(|n|n.attr("val"))){
                        if pn!=own && batch.iter().any(|u|u==pn) && valid_member(lid) && lid.ends_with("@lid"){
                            identities.insert(pn.to_string(),lid.to_string());
                        }
                    }
                }
            }
            for user in batch {
                if !found.contains(user){retry.push(user.clone())}
            }
            peers.extend(found);
        }
        pending=retry;
        if pending.is_empty(){break}
    }
    // Availability of the sender's own mirror does not decide delivery to others.
    pending.retain(|jid|jid!=&own);
    let mut unique=BTreeSet::new();
    if identities.values().any(|lid|!unique.insert(lid)){return Err("Check audience".into())}
    let rejected:BTreeSet<_>=pending.iter().cloned().collect();
    peers.retain(|jid|!rejected.contains(&strip_device(jid)));
    info!("status lookup: requested={} unavailable={} devices={}",members.len()-1,pending.len(),peers.len());
    Ok((peers,pending,identities))
}

// Count only primary devices listed in the original audience, never companions
// or our own devices. A missing primary must never leave its linked devices in.
fn status_count(members:&[String],peers:&BTreeSet<String>,own:&str)->Result<usize,String>{
    let eligible:BTreeSet<_>=members.iter().map(String::as_str).collect();
    if peers.iter().any(|p|!eligible.contains(strip_device(p).as_str())){
        return Err("Check audience".into())
    }
    let count=members.iter().filter(|id|id.as_str()!=own && peers.contains(*id)).count();
    if count==0{return Err("No reachable contacts".into())}
    Ok(count)
}

fn remove_unverified(peers:&mut BTreeSet<String>,missing:&[String],bundles:&HashMap<String,signal::RemoteBundleWithSig>){
    // A key for an unavailable companion must never be substituted with another device's key.
    for device in missing {
        if !bundles.contains_key(device){peers.remove(device);}
    }
    let primaries=peers.iter().filter(|jid|device_of(jid)==0).cloned().collect::<BTreeSet<_>>();
    peers.retain(|jid|primaries.contains(&strip_device(jid)));
}

#[test]
fn status_audience_intersection_skips_unreachable_contacts_only(){
    let own="100@s.whatsapp.net";
    let mut members=(200..524).map(|n|format!("{n}@s.whatsapp.net")).collect::<Vec<_>>();
    members.push(own.into());
    let mut peers=members.iter().cloned().collect::<BTreeSet<_>>();
    peers.insert("200:3@s.whatsapp.net".into());
    peers.insert("201:2@s.whatsapp.net".into());
    peers.remove("202@s.whatsapp.net");
    remove_unverified(&mut peers,&["200@s.whatsapp.net".into(),"201:2@s.whatsapp.net".into()],&HashMap::new());
    assert_eq!(status_count(&members,&peers,own),Ok(322));
    assert!(!peers.contains("200:3@s.whatsapp.net"));
    assert!(peers.contains("201@s.whatsapp.net"));
    peers.insert("799@s.whatsapp.net".into());
    assert!(status_count(&members,&peers,own).is_err());
    assert!(status_count(&members,&BTreeSet::from([own.to_string()]),own).is_err());
    peers.remove("799@s.whatsapp.net");
    peers.remove(own);
    assert_eq!(status_count(&members,&peers,own),Ok(322));
    assert!(status_count(&members,&BTreeSet::new(),own).is_err());
}

pub(super) async fn status_check(shared:&Arc<Shared>,mut list:Vec<String>)->Result<serde_json::Value,String>{
    if !shared.connected.load(Ordering::SeqCst){return Err("Offline".into())}
    let creds=load_creds(shared);
    if !identity_ready(&creds){return Err("Repair link".into())}
    let own=strip_device(&creds.me.as_ref().ok_or("Not linked")?.id);
    list.retain(|id|id!=&own);
    if !valid_audience(&list) || !valid_member(&own){return Err("Check audience".into())}
    list.push(own);
    let (peers,missing,_)=status_devices(shared,&list,&creds).await?;
    Ok(json!({"total":list.len()-1,"unavailable":missing.len(),"devices":peers.len()}))
}

pub(super) async fn send(
    shared: &Arc<Shared>,
    group: &str,
    text: &str,
    quote: Option<(&str, &str, &str)>,
    media: Option<proto::Message>,
    change: Option<(&str, action::Action<'_>)>,
) -> Result<serde_json::Value, String> {
    deliver(shared,group,text,quote,media,change,None,0).await
}

pub(super) async fn deliver(
    shared: &Arc<Shared>,
    group: &str,
    text: &str,
    quote: Option<(&str, &str, &str)>,
    media: Option<proto::Message>,
    change: Option<(&str, action::Action<'_>)>,
    audience: Option<Vec<String>>,
    expiration:u32,
) -> Result<serde_json::Value, String> {
    deliver_pending(shared,group,text,quote,async {Ok(media)},change,audience,expiration,&[]).await
}

pub(super) async fn deliver_pending(
    shared:&Arc<Shared>, group:&str, text:&str, quote:Option<(&str,&str,&str)>,
    upload:impl std::future::Future<Output=Result<Option<proto::Message>,String>> + Send,
    change:Option<(&str,action::Action<'_>)>, audience:Option<Vec<String>>, expiration:u32, mentions:&[String]
)->Result<serde_json::Value,String>{
    let task = async {
        let prepare_start = std::time::Instant::now();
        let status = group == "status@broadcast";
        if status != audience.is_some() {return Err("Confirm audience".into());}
        if !status && !valid_member(group) && (!group.ends_with("@g.us") || db_of(shared).list_chat_row(group).is_none()) {
            return Err("Unknown chat".to_string());
        }
        let target = if let Some((id, _)) = change {
            Some(
                db_of(shared)
                    .message_by_id(id)
                    .ok()
                    .flatten()
                    .filter(|m| m.chat_id==group || (m.chat_id=="status@broadcast" && !m.from_me &&
                        valid_member(group) && strip_device(&m.sender)==group && matches!(change,Some((_,action::Action::React("❤️"|"")))) &&
                        (0..86400000).contains(&crate::pipeline::now_millis().saturating_sub(m.ts))))
                    .ok_or("Unknown target")?,
            )
        } else {
            None
        };
        let tx = wait_session(shared, 5).await.ok_or("Offline")?;
        let creds = load_creds(shared);
        if !identity_ready(&creds) {return Err("Repair link".into());}
        if !shared.connected.load(Ordering::SeqCst) {
            return Err("Offline".into());
        }
        let (mode, members) = if let Some(mut list) = audience {
            let own = strip_device(&creds.me.as_ref().ok_or("Not linked")?.id);
            list.retain(|id|id != &own);
            if !valid_member(&own) || !valid_audience(&list) { return Err("Check audience".into()); }
            list.push(own);
            ("pn".into(),list)
        } else if group.ends_with("@g.us") {
            let metadata = send_iq(
                shared,
                query(
                    group,
                    "w:g2",
                    Node::new("query", vec![("request", "interactive")]),
                ),
            )
            .await?;
            roster(group, &metadata, &creds)?
        } else {
            let me = creds.me.as_ref().ok_or("Not linked")?;
            let own = strip_device(if group.ends_with("@lid") {
                &me.lid
            } else {
                &me.id
            });
            if !valid_member(&own) || !valid_member(group) {
                return Err("Missing direct identity".into());
            }
            let mut users = vec![own.clone()];
            if group != own {
                users.push(group.to_string());
            }
            (String::new(), users)
        };
        let me = creds.me.as_ref().ok_or("Not linked")?;
        let author = strip_device(if mode == "lid" || group.ends_with("@lid") {
            &me.lid
        } else {
            &me.id
        });
        let ts = crate::pipeline::now_millis();
        let mutation = if let (Some((_, op)), Some(row)) = (change, target.as_ref()) {
            Some(op.message(row, &row.chat_id, &author, ts)?)
        } else {
            None
        };
        let resolve=||async {
            let mut identities=HashMap::new();
            let mut peers=if status {
                let (peers,_,mapping)=status_devices(shared,&members,&creds).await?;
                identities=mapping;
                status_count(&members,&peers,&author)?;
                peers
            }else{
                let mut peers=BTreeSet::new();
                for batch in members.chunks(100) {
                    let result=send_iq(shared,devices_request(batch)).await?;
                    peers.extend(devices(batch,&result,&creds)?);
                    info!("outgoing: devices resolved");
                }
                peers
            };
            if !status && !group.ends_with("@g.us") && members.iter().any(|u| !peers.contains(u)) {
                return Err("Missing primary device".into());
            }
            if peers.is_empty() {
                return Err("No recipients".into());
            }
            let missing: Vec<_> = {
                let db = db_of(shared);
                peers
                    .iter()
                    .filter(|id| {
                        let pn=strip_device(id);
                        let identity=identities.get(&pn).unwrap_or(&pn);
                        signal::load_session(&db,identity,device_of(id)).is_none()
                    })
                    .cloned()
                    .collect()
            };
            let mut bundles = HashMap::new();
            let key_ids=missing.iter().map(|id|{
                let pn=strip_device(id);
                device_id(identities.get(&pn).unwrap_or(&pn),device_of(id))
            }).collect::<Vec<_>>();
            let key_targets=key_ids.iter().cloned().zip(missing.iter().cloned()).collect::<HashMap<_,_>>();
            let mut queries=lookup_batches(shared,&key_ids,if status{40}else{100},true,if status{3}else{1});
            while let Some((batch,reply))=queries.next().await {
                let keys=reply?;
                for user in keys
                    .child("list")
                    .ok_or("Missing group keys")?
                    .children()
                    .iter()
                    .filter(|n| n.tag == "user")
                {
                    let Some(raw) = user.attr("jid") else {
                        continue;
                    };
                    let id = device_id(raw, device_of(raw));
                    if batch.contains(&id) {
                        let Some(bundle) = parse_key_bundle(user) else {
                            if status {continue}
                            return Err("Invalid group key".into())
                        };
                        if !valid_bundle(&bundle) {
                            if status {continue}
                            return Err("Group key verification failed".into());
                        }
                        bundles.insert(key_targets[&id].clone(), bundle);
                    }
                }
            }
            let skipped=if status{
                info!("status post: needed={} verified={} mapped={}",missing.len(),bundles.len(),identities.len());
                remove_unverified(&mut peers,&missing,&bundles);
                let count=status_count(&members,&peers,&author)?;
                info!("status post: ready={} skipped={}",count,members.len()-1-count);
                members.len()-1-count
            }else{0};
            info!("outgoing: key lookup completed");
            Ok::<_,String>((peers,identities,bundles,skipped))
        };
        // Resolve only after Send. Never submit until both operations succeeded.
        // Discard stale device snapshots after a long transfer.
        let started=std::time::Instant::now();
        let (media,mut routes)=tokio::try_join!(upload,resolve())?;
        if status && started.elapsed().as_secs()>=60 {routes=resolve().await?;}
        let (peers,identities,bundles,skipped)=routes;
        if status {info!("status post: prepared_ms={}",started.elapsed().as_millis());}
        let ts=if status{crate::pipeline::now_millis()}else{ts};
        let mut wmi = crate::pipeline::build_text_wmi(group, text, ts);
        if let Some((id, author, body)) = quote {
            let original=db_of(shared).message_by_id(id).map_err(|_|"Store")?;
            if media.is_some() && !original.as_ref().is_some_and(|r| can_quote_voice(r, group, author, ts)) {
                return Err("Original message unavailable".into());
            }
            if let Some(story)=original.as_ref().filter(|m|m.kind=="status" && m.chat_id=="status@broadcast"){
                if story.deleted || story.view_once || story.from_me || !valid_member(group) ||
                    strip_device(&story.sender)!=group || author!=group || !(0..86400000).contains(&ts.saturating_sub(story.ts)){
                    return Err("Status no longer available".into())
                }
                apply_quote(&mut wmi,id,author,if story.body.is_empty(){"Status"}else{&story.body});
                let info=wmi.message.as_mut().and_then(|m|m.extended_text_message.as_mut())
                    .and_then(|m|m.context_info.as_mut()).ok_or("Missing status quote")?;
                info.remote_jid=Some("status@broadcast".into());
                if let Some(media)=quoted_attachment(story){info.quoted_message=Some(Box::new(media));}
            }else if let Some(row)=original.as_ref().filter(|r|r.view_once) {
                if row.chat_id!=group || row.deleted {return Err("Original message unavailable".into())}
                apply_quote(&mut wmi,id,author,"View once");
            }else{
                apply_quote(&mut wmi, id, author, body);
                if let Some(row)=original.as_ref().filter(|m|m.chat_id==group && !m.deleted && !m.view_once){
                    if let Some(info)=wmi.message.as_mut().and_then(|m|m.extended_text_message.as_mut())
                        .and_then(|m|m.context_info.as_mut()){
                        if let Some(media)=quoted_attachment(row){info.quoted_message=Some(Box::new(media));}
                    }
                }
            }
        }
        let mut message = match (mutation, media) {
            (Some(m), _) => m,
            (_, Some(mut m)) => {
                if quote.is_some() { attach_voice_quote(&mut m, &mut wmi)?; }
                m
            },
            _ => wmi.message.ok_or("Missing message")?,
        };
        let id = wmi.key.and_then(|k| k.id).ok_or("Missing message ID")?;
        if !status && change.is_none(){
            apply_timer(&mut message,expiration);
            if group.ends_with("@g.us") && !mentions.is_empty(){
                apply_mentions(&mut message,mentions,&members);
            }
        }
        let data = crate::pipeline::extract_message(&message);
        let posted_to = if status && change.is_none() {
            Some(members.iter().filter(|id| *id != &author && peers.contains(*id)).cloned().collect::<Vec<_>>())
        } else { None };
        if status {
            if let Some((target_id,_))=change {
                let sent=db_of(shared).status_targets(target_id,&author,crate::pipeline::now_millis())
                    .ok_or("Status audience unavailable")?;
                if !sent.iter().eq(members.iter().filter(|v| *v!=&author)) {
                    return Err("Status audience unavailable".into())
                }
            }
        }
        if status && change.is_some() && skipped!=0 {
            return Err("Incomplete status audience".into());
        }
        let plan = Plan {
            window:None,
            group: group.into(),
            mode,
            peers,
            identities,
            bundles,
            message,
            id: id.clone(),
        };
        let (reply, rx) = oneshot::channel();
        // The original transport owns this command. A reconnect cancels the
        // send instead of transmitting via a different account or socket.
        tx.send(Cmd::SendEncrypted {
            plan: Box::new(plan),
            reply,
        })
        .map_err(|_| "Disconnected")?;
        let prepared = prepare_start.elapsed().as_millis();
        let ack = rx.await.map_err(|_| "Disconnected")??;
        if ack.attr("error").is_some() || ack.child("error").is_some() {
            return Err("Message rejected".into());
        }
        info!("outgoing: acknowledged prepare_ms={prepared} total_ms={}", prepare_start.elapsed().as_millis());
        if let Some((target_id, op)) = change {
            let channel=target.as_ref().map(|m|m.chat_id.as_str()).unwrap_or(group);
            let event = op.apply(&db_of(shared), channel, target_id, &author)?;
            shared.emit("message.update", event);
        } else {
            store_outgoing(
                shared,
                &id,
                group,
                &data.body,
                if status {"status"} else {&data.kind},
                ts,
                data.meta.to_string(),
            );
            if let Some(targets) = posted_to {
                if db_of(shared).save_status_targets(&id,&author,ts,&targets).is_err() {
                    warn!("status: could not save deletion audience");
                }
            }
        }
        Ok(if status{json!({"id":id,"ts":ts,"skipped":skipped})}else{json!({"id":id,"ts":ts})})
    };
    tokio::time::timeout(std::time::Duration::from_secs(
        if group=="status@broadcast" { 240 } else { 48 }
    ), task)
        .await
        .map_err(|_| "Send unconfirmed".to_string())?
}

fn primary(creds:&Creds)->Result<String,String>{
    let me=creds.me.as_ref().ok_or("Not linked")?;
    let lid=strip_device(&me.lid);
    let peer=if lid.ends_with("@lid") && valid_member(&lid){lid}else{strip_device(&me.id)};
    if !valid_member(&peer) || device_of(&me.id)==0{return Err("Missing primary device".into());}
    Ok(peer)
}

fn history_payload(id:&str,recent:bool)->Result<Vec<u8>,String>{
    use waproto::{protobuf::{Message as Pb,MessageField},whatsapp as wa};
    let mut op=wa::message::PeerDataOperationRequestMessage::default();
    if recent {
        let mut req=wa::message::peer_data_operation_request_message::RecentConversationsOnDemandRequest::default();
        req.conversation_count=Some(50);
        req.messages_per_conversation=Some(100);
        op.peer_data_operation_request_type=Some(wa::message::PeerDataOperationRequestType::RECENT_CONVERSATIONS_ON_DEMAND_REQUEST);
        op.recent_conversations_on_demand_request=MessageField::some(req);
    } else {
        let mut meta=wa::message::FullHistorySyncOnDemandRequestMetadata::default();
        meta.request_id=Some(id.to_owned());
        let mut req=wa::message::peer_data_operation_request_message::FullHistorySyncOnDemandRequest::default();
        req.request_metadata=MessageField::some(meta);
        let mut config=wa::device_props::HistorySyncConfig::default();
        config.storage_quota_mb=Some(10240);
        config.inline_initial_payload_in_e2_ee_msg=Some(true);
        req.history_sync_config=MessageField::some(config);
        op.peer_data_operation_request_type=Some(wa::message::PeerDataOperationRequestType::FULL_HISTORY_SYNC_ON_DEMAND);
        op.full_history_sync_on_demand_request=MessageField::some(req);
    }
    let mut pm=wa::message::ProtocolMessage::default();
    pm.r#type=Some(wa::message::protocol_message::Type::PEER_DATA_OPERATION_REQUEST_MESSAGE);
    pm.peer_data_operation_request_message=MessageField::some(op);
    let mut msg=wa::Message::default();
    msg.protocol_message=MessageField::some(pm);
    msg.try_encode_to_vec().map_err(|_|"History request encoding failed".into())
}

pub(super) async fn request_history(shared:&Arc<Shared>,recent:bool)->Result<serde_json::Value,String>{
    request_peer(shared,recent,None,None).await
}

pub(super) async fn request_window(shared:&Arc<Shared>,owner:&str,a:crate::store::inbox::Anchor)->Result<serde_json::Value,String>{
    request_peer(shared,true,Some(owner),Some(a)).await
}
async fn request_peer(shared:&Arc<Shared>,recent:bool,owner:Option<&str>,window:Option<crate::store::inbox::Anchor>)->Result<serde_json::Value,String>{
    let tx=wait_session(shared,5).await.ok_or("Offline")?;
    let creds=load_creds(shared);
    if owner.is_some() && creds.phone_jid().as_deref()!=owner{return Err("Session changed".into())}
    let peer=primary(&creds)?;
    let mut bundles=HashMap::new();
    let missing=signal::load_session(&db_of(shared),&peer,0).is_none();
    if missing {
        let keys=send_iq(shared,keys_request(std::slice::from_ref(&peer))).await?;
        let user=keys.child("list").ok_or("Missing keys")?.children().iter()
            .find(|n|n.tag=="user" && n.attr("jid").is_some_and(|j|device_id(j,device_of(j))==peer))
            .ok_or("Primary unavailable")?;
        let bundle=parse_key_bundle(user).filter(valid_bundle).ok_or("Unverified primary")?;
        bundles.insert(peer.clone(),bundle);
    }
    let plan=Plan{window,group:peer.clone(),peers:BTreeSet::from([peer]),mode:if recent{"recent-peer"}else{"history-peer"}.into(),
        identities:HashMap::new(),bundles,message:proto::Message::default(),id:crate::pipeline::generate_message_id()};
    let (reply,rx)=oneshot::channel();
    tx.send(Cmd::SendEncrypted{plan:Box::new(plan),reply}).map_err(|_|"Offline")?;
    let ack=tokio::time::timeout(std::time::Duration::from_secs(15),rx).await.map_err(|_|"No confirmation")?.map_err(|_|"Disconnected")??;
    if ack.attr("error").is_some() || ack.child("error").is_some(){return Err("History request rejected".into());}
    info!("history request acknowledged");
    Ok(serde_json::json!({"requested":true}))
}

impl Plan {
    fn history_peer(&self)->bool{matches!(self.mode.as_str(),"history-peer"|"recent-peer")}

    // Match whatsapp-rust's status addon path. Resolve and encrypt as a direct
    // send to the author. Only the outer reaction stanza uses the status JID.
    fn stanza_destination(&self, creds: &Creds) -> Result<&str, String> {
        let Some(reaction) = self.message.reaction_message.as_ref() else {
            return Ok(&self.group);
        };
        let key = reaction.key.as_ref().ok_or("Missing reaction target")?;
        if key.remote_jid.as_deref() != Some("status@broadcast") {
            return Ok(&self.group);
        }
        let me = creds.me.as_ref().ok_or("Not linked")?;
        let pn = strip_device(&me.id);
        let lid = strip_device(&me.lid);
        if !valid_member(&self.group) || self.group == pn || self.group == lid
            || key.participant.as_ref() != Some(&self.group) || key.from_me != Some(false)
            || key.id.as_deref().unwrap_or("").is_empty()
            || !matches!(reaction.text.as_deref(), Some("❤️" | ""))
            || !self.identities.is_empty() || !self.peers.contains(&self.group)
            || self.peers.iter().any(|device| {
                let peer = strip_device(device);
                !valid_member(&peer) || (peer != self.group && peer != pn && peer != lid)
            })
        {
            return Err("Invalid status reaction recipients".into());
        }
        Ok("status@broadcast")
    }

    // Run in the transport loop alongside incoming ratchet updates. A fresh
    // sender key per message prevents access by former members and avoids
    // relying on a stale list of devices that received earlier keys.
    pub(super) fn seal(self, db: &crate::store::Store, creds: &Creds) -> Result<Node, String> {
        if self.history_peer() {
            if primary(creds)?!=self.group || self.peers.len()!=1 || !self.peers.contains(&self.group) || !self.identities.is_empty(){
                return Err("Invalid primary".into());
            }
            let body=if let Some(ref a)=self.window {
                let m=db.message_by_id(&a.id).ok().flatten().ok_or("History cursor unavailable")?;
                if m.chat_id!=a.chat || m.deleted || m.view_once || m.ts!=a.ts || m.from_me!=a.mine{return Err("History cursor changed".into())}
                catchup::payload(a)?
            }else{history_payload(&self.id,self.mode=="recent-peer")?};
            return self.seal_payload(db,creds,Some(body));
        }
        self.seal_payload(db,creds,None)
    }

    #[cfg(feature="native-calls")]
    pub(super) fn call_envelope(db:&crate::store::Store, creds:&Creds, peer:String,
        peers:BTreeSet<String>,bundles:HashMap<String,signal::RemoteBundleWithSig>, body:Vec<u8>) -> Result<Node,String>{
        if !valid_member(&peer) || peers.is_empty() || peers.iter().any(|p|strip_device(p)!=peer) {
            return Err("Invalid call recipients".into())
        }
        Self{window:None,group:peer,peers,bundles,mode:String::new(),identities:HashMap::new(),
            message:proto::Message::default(),id:String::new()}.seal_payload(db,creds,Some(body))
    }

    fn seal_payload(mut self,db:&crate::store::Store,creds:&Creds,payload:Option<Vec<u8>>) -> Result<Node,String>{
        let destination = self.stanza_destination(creds)?.to_owned();
        let grouped = self.group.ends_with("@g.us") || self.group == "status@broadcast";
        let media = media_type(&self.message);
        let mut key = signal::new_sender_key_state();
        let mut public = vec![5];
        public.extend_from_slice(&signal::pub_of_priv(&key.signing_key));
        let mut distribution = vec![signal::CIPHERTEXT_VERSION];
        proto::SigSenderKeyDistribution {
            id: Some(key.id),
            iteration: Some(0),
            chain_key: Some(hex::decode(&key.chain_key).map_err(|_| "Group key")?),
            signing_key: Some(public),
        }
        .encode(&mut distribution)
        .map_err(|_| "Group distribution")?;
        let packet = proto::Message {
            sender_key_distribution_message: Some(proto::SenderKeyEnvelope {
                group_id: Some(self.group.clone()),
                distribution: Some(distribution),
            }),
            ..Default::default()
        }
        .encode_to_vec();
        let direct = payload.unwrap_or_else(||self.message.encode_to_vec());
        let own = proto::Message {
            device_sent_message: Some(proto::DeviceSentMessage {
                destination_jid: Some(self.group.clone()),
                message: Some(Box::new(self.message.clone())),
            }),
            ..Default::default()
        }
        .encode_to_vec();
        let me = creds.me.as_ref().ok_or("Not linked")?;
        let mut nodes = Vec::new();
        let mut updates = Vec::new();
        let mut fresh = false;
        for peer in &self.peers {
            let pn=strip_device(peer);
            let base=self.identities.get(&pn).unwrap_or(&pn).clone();
            let dev = device_of(peer);
            let mut session = match signal::load_session(db, &base, dev) {
                Some(s) => s,
                None => {
                    let bundle = self.bundles.remove(peer).ok_or("Missing recipient key")?;
                    let mut s = signal::Session::default();
                    signal::initiate_session(&mut s, &(&bundle).into(), &creds.identity_key_pair());
                    s.one_time_id = bundle.prekey_id;
                    s
                }
            };
            let mine = base == strip_device(&me.id) || base == strip_device(&me.lid);
            let content = if grouped {
                &packet
            } else if mine && !self.history_peer() {
                &own
            } else {
                &direct
            };
            let out = signal::encrypt_message(&mut session, content);
            let bytes = if out.enc_type == "pkmsg" {
                fresh = true;
                signal::encode_prekey_payload(
                    &out.payload,
                    creds.registration_id,
                    &creds.identity_public(),
                    &hex::decode(&session.base_public).map_err(|_| "Invalid session")?,
                    session.one_time_id,
                    session.peer_signed_id,
                )
            } else {
                out.payload
            };
            let mut enc = Node::new("enc", vec![("v", "2"), ("type", &out.enc_type)]);
            if !grouped && media.is_some() {
                enc.attrs.push(("mediatype".into(), media.unwrap().into()));
            }
            if !grouped && self.message.reaction_message.is_some() {
                enc.attrs.push(("decrypt-fail".into(),"hide".into()));
            }
            enc.content = NodeContent::Bytes(bytes);
            nodes.push(children("to", vec![("jid", peer)], vec![enc]));
            updates.push((
                format!("session:{}", signal::session_key(&base, dev)),
                serde_json::to_string(&session).map_err(|_| "Session serialization")?,
            ));
        }
        let mut payload = Vec::new();
        if grouped {
            let mut enc = Node::new("enc", vec![("v", "2"), ("type", "skmsg")]);
            if media.is_some() {
                enc.attrs.push(("mediatype".into(), media.unwrap().into()));
            }
            if self.message.reaction_message.is_some() {
                enc.attrs.push(("decrypt-fail".into(),"hide".into()));
            }
            enc.content = NodeContent::Bytes(signal::encrypt_group_message(&mut key, &direct));
            payload.push(enc);
        }
        if self.history_peer() {
            payload.push(Node::new("meta",vec![("appdata","default")]));
            payload.push(nodes[0].child("enc").ok_or("No peer envelope")?.clone());
        } else {
            payload.push(children("participants", vec![], nodes));
        }
        if fresh {
            if !identity_ready(creds) {return Err("Repair link".into());}
            let mut signed = Node::new("device-identity", vec![]);
            signed.content = NodeContent::Bytes(
                hex::decode(&creds.device_identity).map_err(|_| "Invalid companion identity")?,
            );
            payload.push(signed);
        }
        db.save_sessions(&updates).map_err(|err| {
            use rusqlite::ErrorCode;
            let code = err.sqlite_error_code();
            warn!("outgoing: local session commit failed before submission: {:?}", code);
            match code {
                Some(ErrorCode::DatabaseCorrupt | ErrorCode::NotADatabase) => "Account database damaged",
                Some(ErrorCode::DiskFull) => "Check storage space",
                _ => "Could not save sessions",
            }
        })?;
        let mut attrs = vec![
            ("id", self.id.as_str()),
            ("to", destination.as_str()),
            (
                "type",
                if media.is_some() {
                    "media"
                } else if self.message.reaction_message.is_some() {
                    "reaction"
                } else {
                    "text"
                },
            ),
        ];
        if self.history_peer() {
            attrs.push(("category","peer"));
            attrs.push(("push_priority","high"));
        }
        match self.message.protocol_message.as_ref().and_then(|p| p.ptype) {
            Some(0) => attrs.push(("edit", "7")),
            Some(14) => attrs.push(("edit", "1")),
            _ => {}
        }
        if self.message.reaction_message.as_ref().is_some_and(|r|r.text.as_deref().unwrap_or("").is_empty()){
            attrs.push(("edit","7"));
        }
        if self.group.ends_with("@g.us") {
            attrs.push(("addressing_mode", &self.mode));
        }
        Ok(children("message", attrs, payload))
    }
}

// Ask WhatsApp only about phone JIDs already in this linked account's
// history. The Android address book never enters this request.
pub(super) async fn refresh_contacts(shared: &Arc<Shared>) {
    let Ok((known, mut wanted)) = db_of(shared).contact_candidates() else {
        return;
    };
    let mut matched = 0;
    for batch in known.chunks(100) {
        if wanted.is_empty() {
            break;
        }
        let sid = hex::encode(crypto::random_bytes(12));
        let users = batch
            .iter()
            .map(|id| Node::new("user", vec![("jid", id)]))
            .collect();
        let request = query(
            "@s.whatsapp.net",
            "usync",
            children(
                "usync",
                vec![
                    ("sid", &sid),
                    ("mode", "query"),
                    ("context", "background"),
                    ("last", "true"),
                    ("index", "0"),
                ],
                vec![
                    children("query", vec![], vec![Node::new("lid", vec![])]),
                    children("list", vec![], users),
                ],
            ),
        );
        let Ok(result) = send_iq(shared, request).await else {
            return;
        };
        let Some(list) = result.child("usync").and_then(|n| n.child("list")) else {
            return;
        };
        let db = db_of(shared);
        for user in list.children().iter().filter(|n| n.tag == "user") {
            let (Some(a), Some(b)) = (
                user.attr("jid"),
                user.child("lid").and_then(|n| n.attr("val")),
            ) else {
                continue;
            };
            let (lid, pn) = if a.ends_with("@lid") { (a, b) } else { (b, a) };
            if wanted.contains(lid) && batch.iter().any(|x| x == pn) && db.remember_number(lid, pn)
            {
                wanted.remove(lid);
                matched += 1;
            }
        }
    }
    let _ = db_of(shared).save_pref(
        "contacts_sync_v3_ts",
        &crate::pipeline::now_millis().to_string(),
    );
    if matched > 0 {
        shared.emit("chats.updated", json!({}));
    }
    info!("contact refresh: {matched} matched");
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::Store;

    fn owner() -> Creds {
        let mut c = Creds::generate();
        c.bind_me("12025550122:7@s.whatsapp.net", "100:7@lid", "");
        c.device_identity = sign_fixture(&c);
        c
    }

    #[test]
    fn contact_candidates_are_existing_whatsapp_peers_only() {
        let db = Store::open(":memory:").unwrap();
        db.save_pref("contact:12025550122@s.whatsapp.net", "Fixture")
            .unwrap();
        db.save_pref("contact:999@lid", "Private").unwrap();
        db.save_pref("contact:123@g.us", "Group").unwrap();
        db.set_chat_flags("100@lid", None, None, None, None)
            .unwrap();
        let (numbers, wanted) = db.contact_candidates().unwrap();
        assert_eq!(numbers, vec!["12025550122@s.whatsapp.net"]);
        assert_eq!(wanted.len(), 1);
        db.remember_number("100@lid", "12025550122@s.whatsapp.net");
        assert!(db.contact_candidates().unwrap().1.is_empty());
    }

    #[test]
    fn roster_and_devices_reject_unverified_targets() {
        let c = owner();
        let mut g = children(
            "group",
            vec![("id", "12"), ("addressing_mode", "lid")],
            vec![
                Node::new("participant", vec![("jid", "100@lid")]),
                Node::new("participant", vec![("jid", "101@lid")]),
            ],
        );
        let meta = children("iq", vec![], vec![g.clone()]);
        assert!(roster("13@g.us", &meta, &c).is_err());
        let (_, members) = roster("12@g.us", &meta, &c).unwrap();
        if let NodeContent::Children(ref mut items) = g.content {
            items.push(Node::new("announcement", vec![]));
        }
        assert!(roster("12@g.us", &children("iq", vec![], vec![g]), &c).is_err());
        let user = |id| {
            children(
                "user",
                vec![("jid", id)],
                vec![children(
                    "devices",
                    vec![],
                    vec![children(
                        "device-list",
                        vec![],
                        vec![
                            Node::new("device", vec![("id", "0")]),
                            Node::new("device", vec![("id", "7"), ("key-index", "2")]),
                        ],
                    )],
                )],
            )
        };
        let response = children(
            "iq",
            vec![],
            vec![children(
                "usync",
                vec![],
                vec![children(
                    "list",
                    vec![],
                    vec![user("100@lid"), user("101@lid"), user("222@lid")],
                )],
            )],
        );
        let targets = devices(&members, &response, &c).unwrap();
        assert_eq!(targets.len(), 3);
        assert!(!targets.contains("100:7@lid") && !targets.contains("222@lid"));
        assert!(targets.contains("101:7@lid"));
        assert!(devices(&["300@lid".into()], &response, &c).is_err());
        let mut partial=members.clone();
        partial.push("300@lid".into());
        let (found,absent)=device_batch(&partial,&response,&c).unwrap();
        assert_eq!(absent,vec!["300@lid"]);
        assert_eq!(found,targets);
        assert!(devices(&partial,&response,&c).is_err());
    }

    #[test]
    fn direct_send_includes_primary_dsm_and_separate_recipient_packet() {
        check_direct_packets(None);
    }

    #[test]
    fn private_status_like_and_removal_have_no_status_post_or_dm_body() {
        check_direct_packets(Some("❤️"));
        check_direct_packets(Some(""));
    }

    fn check_direct_packets(like: Option<&str>) {
        let c = owner();
        let db = Store::open(":memory:").unwrap();
        let mut plan = Plan {
            window:None,
            group: "101@lid".into(),
            mode: String::new(),
            peers: BTreeSet::new(),
            identities: HashMap::new(),
            bundles: HashMap::new(),
            id: "example".into(),
            message: proto::Message {
                conversation: Some("test".into()),
                ..Default::default()
            },
        };
        let mut keys = HashMap::new();
        for peer in ["100@lid", "100:3@lid", "101@lid", "101:2@lid"] {
            let ik = crypto::X25519Pair::generate();
            let spk = crypto::X25519Pair::generate();
            plan.peers.insert(peer.into());
            plan.bundles.insert(
                peer.into(),
                signal::RemoteBundleWithSig {
                    identity: ik.public.to_vec(),
                    signed_prekey_id: 1,
                    signed_prekey: spk.public.to_vec(),
                    signed_prekey_sig: vec![],
                    prekey_id: None,
                    prekey: None,
                },
            );
            keys.insert(
                peer,
                signal::PreKeyLookup {
                    identity_private: hex::encode(ik.private),
                    signed_prekey: signal::PreKey {
                        id: 1,
                        private: hex::encode(spk.private),
                    },
                    one_time: None,
                },
            );
        }
        if let Some(text) = like {
            plan.message = proto::Message {
                reaction_message: Some(proto::ReactionMessage {
                    key: Some(proto::MessageKey {
                        remote_jid: Some("status@broadcast".into()),
                        id: Some("post".into()),
                        participant: Some("101@lid".into()),
                        from_me: Some(false),
                    }),
                    text: Some(text.into()),
                    ..Default::default()
                }),
                ..Default::default()
            };
            plan.peers.insert("333:2@lid".into());
            assert!(plan.stanza_destination(&c).is_err());
            plan.peers.remove("333:2@lid");
            plan.group = "status@broadcast".into();
            assert!(plan.stanza_destination(&c).is_err());
            plan.group = "101@lid".into();
        }
        let node = plan.seal(&db, &c).unwrap();
        assert_eq!(node.attr("to"), Some(if like.is_some() { "status@broadcast" } else { "101@lid" }));
        if let Some(text) = like {
            assert_eq!(node.attr("type"), Some("reaction"));
            assert_eq!(node.attr("edit"), text.is_empty().then_some("7"));
            assert!(node.child("meta").is_none());
        }
        assert_eq!(node.child("device-identity").unwrap().bytes().unwrap(), hex::decode(&c.device_identity).unwrap().as_slice());
        assert!(node.child("enc").is_none());
        let peers = node.child("participants").unwrap().children();
        assert_eq!(peers.len(), 4);
        for peer in peers {
            let addr = peer.attr("jid").unwrap();
            let incoming = crate::pipeline::payload_prekey_message(
                peer.child("enc").unwrap().bytes().unwrap(),
            )
            .unwrap();
            let plain = signal::receive_prekey_message(
                &mut signal::Session::default(),
                &incoming,
                &keys[addr],
            )
            .unwrap();
            let mut msg = proto::Message::decode(plain.as_slice()).unwrap();
            if strip_device(addr) == "100@lid" {
                let copy = msg.device_sent_message.unwrap();
                assert_eq!(copy.destination_jid.as_deref(), Some("101@lid"));
                msg = *copy.message.unwrap();
            }
            if let Some(text) = like {
                assert!(msg.conversation.is_none() && msg.extended_text_message.is_none());
                let reaction = msg.reaction_message.unwrap();
                assert_eq!(reaction.text.as_deref(), Some(text));
                assert_eq!(reaction.key.unwrap().id.as_deref(), Some("post"));
            } else {
                assert_eq!(msg.conversation.as_deref(), Some("test"));
            }
        }
    }

    #[test]
    fn group_distribution_reaches_both_devices_and_preserves_quote() {
        let creds = owner();
        let db = Store::open(":memory:").unwrap();
        let mut wmi = crate::pipeline::build_text_wmi("12@g.us", "Group reply", 1000);
        apply_quote(&mut wmi, "quote", "101@lid", "Earlier");
        let mut plan = Plan {
            window:None,
            group: "12@g.us".into(),
            mode: "lid".into(),
            peers: BTreeSet::new(),
            identities: HashMap::new(),
            bundles: HashMap::new(),
            message: wmi.message.unwrap(),
            id: "fixture".into(),
        };
        let mut keys = HashMap::new();
        for peer in ["101@lid", "101:2@lid"] {
            let ik = crypto::X25519Pair::generate();
            let spk = crypto::X25519Pair::generate();
            plan.peers.insert(peer.to_owned());
            plan.bundles.insert(
                peer.into(),
                signal::RemoteBundleWithSig {
                    identity: ik.public.to_vec(),
                    signed_prekey_id: 1,
                    signed_prekey: spk.public.to_vec(),
                    signed_prekey_sig: vec![],
                    prekey_id: None,
                    prekey: None,
                },
            );
            keys.insert(
                peer,
                signal::PreKeyLookup {
                    identity_private: hex::encode(ik.private),
                    signed_prekey: signal::PreKey {
                        id: 1,
                        private: hex::encode(spk.private),
                    },
                    one_time: None,
                },
            );
        }
        let stanza = plan.seal(&db, &creds).unwrap();
        let packets = stanza.child("participants").unwrap().children();
        assert_eq!(packets.len(), 2);
        for peer in packets {
            let incoming = crate::pipeline::payload_prekey_message(
                peer.child("enc").unwrap().bytes().unwrap(),
            )
            .unwrap();
            let plain = signal::receive_prekey_message(
                &mut signal::Session::default(),
                &incoming,
                &keys[peer.attr("jid").unwrap()],
            )
            .unwrap();
            let msg = proto::Message::decode(plain.as_slice()).unwrap();
            let skd = crate::pipeline::extract_message(&msg).skd.unwrap();
            let mut state = signal::sender_key_from_distribution(&skd);
            let body = signal::decrypt_group_message(
                &mut state,
                stanza.child("enc").unwrap().bytes().unwrap(),
            )
            .unwrap();
            let ext =
                crate::pipeline::extract_message(&proto::Message::decode(body.as_slice()).unwrap());
            assert_eq!(ext.body, "Group reply");
            assert_eq!(ext.meta["quoted"]["stanzaId"], "quote");
        }
    }
}

pub(super) fn valid_audience(list: &[String]) -> bool {
    !list.is_empty() && list.iter().all(|id| valid_member(id) && id.ends_with("@s.whatsapp.net"))
        && list.iter().collect::<BTreeSet<_>>().len() == list.len()
}
fn media_type(message:&proto::Message)->Option<&'static str>{
    let m=message.view_once_message_v2.as_ref().or(message.view_once_message_v2_extension.as_ref()).or(message.document_with_caption_message.as_ref()).and_then(|w|w.message.as_deref()).unwrap_or(message);
    if m.image_message.is_some(){Some("image")}
    else if m.video_message.is_some(){Some("video")}
    else if m.document_message.is_some(){Some("document")}
    else if m.sticker_message.is_some(){Some("sticker")}
    else {m.audio_message.as_ref().map(|a|if a.ptt==Some(true){"ptt"}else{"audio"})}
}
#[test]
fn explicit_status_and_ephemeral_media(){
    assert!(!valid_audience(&[]));
    assert!(valid_audience(&(0..201).map(|n|format!("12025550{n:03}@s.whatsapp.net")).collect::<Vec<_>>()));
    assert!(!valid_audience(&["12025550122@s.whatsapp.net".into(),"12025550122@s.whatsapp.net".into()]));
    assert!(!valid_audience(&["abc@s.whatsapp.net".into()]));
    assert!(!valid_audience(&["23@g.us".into()]));
    assert!(valid_audience(&["2348000000000@s.whatsapp.net".into()]));
    let m = proto::Message{view_once_message_v2:Some(proto::FutureProofMessage{
        message:Some(Box::new(proto::Message{image_message:Some(proto::ImageMessage{view_once:Some(true), caption:Some("private".into()),..Default::default()}),..Default::default()}))
    }),..Default::default()};
    assert_eq!(media_type(&m),Some("image"));
    let row=crate::pipeline::extract_message(&m);
    assert!(row.view_once && row.body.is_empty() && row.meta.get("mediaKey").is_none());
}

fn apply_mentions(m:&mut proto::Message,wanted:&[String],roster:&[String]){
    let text=m.conversation.as_deref().or_else(||m.extended_text_message.as_ref()?.text.as_deref()).unwrap_or("");
    let tokens:std::collections::HashSet<_>=text.split('@').skip(1)
        .map(|s|s.split(|c:char|!c.is_ascii_digit()).next().unwrap_or("")).collect();
    let mut selected=Vec::new();
    for member in wanted.iter(){
        if valid_member(member) && roster.contains(member) && !selected.contains(member)
            && tokens.contains(member.split('@').next().unwrap_or("")){
            selected.push(member.clone());
        }
    }
    if selected.is_empty(){return;}
    if let Some(text)=m.conversation.take(){
        m.extended_text_message=Some(proto::ExtendedTextMessage{text:Some(text),..Default::default()});
    }
    if let Some(ext)=m.extended_text_message.as_mut(){
        ext.context_info.get_or_insert_with(Default::default).mentioned_jid=selected;
    }
}

#[test]
fn mention_requires_group_member_and_token_preserves_timer(){
    let mut msg=proto::Message{conversation:Some("Hi @234567 and @555444".into()),..Default::default()};
    let roster=vec!["234567@lid".to_string(),"23456@lid".to_string()];
    let wanted=vec![roster[0].clone(),roster[0].clone(),roster[1].clone(),"555444@lid".into()];
    apply_timer(&mut msg,86400);
    apply_mentions(&mut msg,&wanted,&roster);
    let data=crate::pipeline::extract_message(&msg);
    assert_eq!(data.meta["mentions"],serde_json::json!(["234567@lid"]));
    assert_eq!(data.meta["expiration"],86400);
}

fn apply_timer(m:&mut proto::Message,expiration:u32){
    if !matches!(expiration,86400|604800|7776000){return;}
    if let Some(text)=m.conversation.take(){
        m.extended_text_message=Some(proto::ExtendedTextMessage{text:Some(text),..Default::default()});
    }
    macro_rules! timed {
        ($field:ident)=>{if let Some(v)=m.$field.as_mut(){v.context_info.get_or_insert_with(Default::default).expiration=Some(expiration);}};
    }
    timed!(extended_text_message);
    timed!(image_message);
    timed!(video_message);
    timed!(document_message);
    if let Some(doc)=m.document_with_caption_message.as_mut().and_then(|w|w.message.as_deref_mut())
        .and_then(|inner|inner.document_message.as_mut()){
        doc.context_info.get_or_insert_with(Default::default).expiration=Some(expiration);
    }
    timed!(audio_message);
    timed!(sticker_message);
}
#[test]
fn expiry_preserves_text_and_media(){
    let mut m=proto::Message{conversation:Some("test".into()),..Default::default()};
    apply_timer(&mut m,86400);
    let got=crate::pipeline::extract_message(&m);
    assert_eq!(got.body,"test");
    assert_eq!(got.meta["expiration"],86400);
    let mut image=proto::Message{image_message:Some(Default::default()),..Default::default()};
    apply_timer(&mut image,604800);
    assert_eq!(crate::pipeline::extract_message(&image).meta["expiration"],604800);
}

// Only a visual reference travels in a reply. No original file paths or keys.
pub(super) fn can_quote_voice(row:&crate::store::MessageRow, chat:&str, author:&str, now:i64)->bool {
    if row.deleted || (row.view_once && (row.chat_id=="status@broadcast" || row.kind!="view_once")) || !valid_member(author) {return false;}
    if row.chat_id=="status@broadcast" {
        return row.kind=="status" && !row.from_me && author==chat && strip_device(&row.sender)==chat
            && (0..86400000).contains(&now.saturating_sub(row.ts));
    }
    row.chat_id==chat && (row.from_me || strip_device(&row.sender)==strip_device(author)
        || (row.sender.is_empty() && author==chat))
}

fn attach_voice_quote(m: &mut proto::Message, wmi: &mut proto::WebMessageInfo) -> Result<(), String> {
    let m = match m.view_once_message_v2_extension.as_mut() {
        Some(wrapper) => wrapper.message.as_deref_mut().ok_or("Missing voice note")?,
        None => m,
    };
    let audio = m.audio_message.as_mut().filter(|a| a.ptt == Some(true)).ok_or("Expected voice reply")?;
    let context = wmi.message.as_mut().and_then(|v| v.extended_text_message.as_mut())
        .and_then(|ext| ext.context_info.take()).ok_or("Missing reply reference")?;
    audio.context_info = Some(context);
    Ok(())
}

#[test]
fn quoted_voice_round_trip_keeps_reference_and_expiry() {
    let mut wmi = crate::pipeline::build_text_wmi("42@lid", "", 5000);
    apply_quote(&mut wmi, "parent", "42@lid", "Earlier");
    let mut voice = proto::Message::default();
    assert!(attach_voice_quote(&mut voice, &mut wmi).is_err());
    voice.audio_message = Some(proto::AudioMessage {
        ptt: Some(true), seconds: Some(9), ..Default::default()
    });
    attach_voice_quote(&mut voice, &mut wmi).unwrap();
    apply_timer(&mut voice, 86400);
    let row = crate::pipeline::extract_message(&voice);
    assert_eq!(row.kind, "ptt");
    assert_eq!(row.meta["seconds"], 9);
    assert_eq!(row.meta["quoted"]["stanzaId"], "parent");
    assert_eq!(row.meta["quoted"]["participant"], "42@lid");
    assert_eq!(voice.audio_message.unwrap().context_info.unwrap().expiration, Some(86400));
}

fn quoted_attachment(m:&crate::store::MessageRow)->Option<proto::Message>{
    if m.deleted || m.view_once {return None}
    let meta:serde_json::Value=serde_json::from_str(&m.meta).ok()?;
    let kind=if m.kind=="status" {meta["mimetype"].as_str()?.split('/').next()?}else{m.kind.as_str()};
    if meta["expiration"].as_u64().unwrap_or(0)!=0{return None}
    if matches!(kind,"ptt"|"audio") {
        return Some(proto::Message{audio_message:Some(proto::AudioMessage{
            ptt:Some(kind=="ptt"),seconds:meta["seconds"].as_u64().and_then(|n|n.try_into().ok()),
            ..Default::default()
        }),..Default::default()});
    }
    if !matches!(kind,"image"|"video"){return None}
    let jpeg=meta["thumbnail"].as_str().filter(|s|s.len()<=45000)
        .and_then(|s|decode_base64(s).ok()).filter(|b|b.len()<=32768 && b.starts_with(&[255,216,255]));
    let mut out=proto::Message::default();
    let caption=Some(m.body.chars().take(1024).collect());
    if kind=="video" {
        out.video_message=Some(proto::VideoMessage{caption,jpeg_thumbnail:jpeg,
            seconds:meta["seconds"].as_u64().and_then(|n|n.try_into().ok()),..Default::default()});
    }else{
        out.image_message=Some(proto::ImageMessage{caption,jpeg_thumbnail:jpeg,..Default::default()});
    }
    Some(out)
}

#[test]
fn history_request_is_a_peer_operation(){
    use waproto::{protobuf::Message as Pb, whatsapp as wa};
    let recent=wa::Message::decode_from_slice(&history_payload("recent",true).unwrap()).unwrap();
    let request=&recent.protocol_message.peer_data_operation_request_message;
    assert_eq!(request.recent_conversations_on_demand_request.conversation_count,Some(50));
    assert_eq!(request.recent_conversations_on_demand_request.messages_per_conversation,Some(100));
    assert!(request.full_history_sync_on_demand_request.as_option().is_none());
    let data=history_payload("backfill",false).unwrap();
    let m=wa::Message::decode_from_slice(&data).unwrap();
    assert!(m.conversation.is_none());
    assert_eq!(m.protocol_message.peer_data_operation_request_message.full_history_sync_on_demand_request.request_metadata.request_id.as_deref(),Some("backfill"));
}
