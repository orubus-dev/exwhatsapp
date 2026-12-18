//! Outbound direct and group messages. Resolve a fresh membership snapshot, then attach
//! a separately encrypted sender-key distribution for each eligible device.
use super::*;
use crate::pipeline::{device_of, strip_device};
use crate::proto::{Node, NodeContent};
use std::collections::BTreeSet;

pub struct Plan {
    group: String,
    mode: String,
    peers: BTreeSet<String>,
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

fn devices_request(batch: &[String]) -> Node {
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

fn device_id(jid: &str, device: u32) -> String {
    let base = strip_device(jid);
    if device == 0 {
        return base;
    }
    base.replacen('@', &format!(":{device}@"), 1)
}

fn devices(batch: &[String], response: &Node, creds: &Creds) -> Result<BTreeSet<String>, String> {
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
    if !missing.is_empty() {
        return Err("Incomplete device list".into());
    }
    Ok(peers)
}

pub(super) async fn send(
    shared: &Arc<Shared>,
    group: &str,
    text: &str,
    quote: Option<(&str, &str, &str)>,
    audio: Option<proto::AudioMessage>,
    change: Option<(&str, action::Action<'_>)>,
) -> Result<serde_json::Value, String> {
    let task = async {
        if db_of(shared).list_chat_row(group).is_none() {
            return Err("Unknown chat".to_string());
        }
        let target = if let Some((id, _)) = change {
            Some(
                db_of(shared)
                    .message_by_id(id)
                    .ok()
                    .flatten()
                    .filter(|m| m.chat_id == group)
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
        let (mode, members) = if group.ends_with("@g.us") {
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
            Some(op.message(row, group, &author, ts)?)
        } else {
            None
        };
        let mut peers = BTreeSet::new();
        for batch in members.chunks(100) {
            let result = send_iq(shared, devices_request(batch)).await?;
            peers.extend(devices(batch, &result, &creds)?);
            info!("outgoing: devices resolved");
        }
        if !group.ends_with("@g.us") && members.iter().any(|u| !peers.contains(u)) {
            return Err("Missing primary device".into());
        }
        if peers.is_empty() {
            return Err("No recipients".into());
        }
        let missing: Vec<_> = {
            let db = db_of(shared);
            peers
                .iter()
                .filter(|id| signal::load_session(&db, &strip_device(id), device_of(id)).is_none())
                .cloned()
                .collect()
        };
        let mut bundles = HashMap::new();
        for batch in missing.chunks(100) {
            let users = batch
                .iter()
                .map(|id| Node::new("user", vec![("jid", id)]))
                .collect();
            let keys = send_iq(
                shared,
                query("@s.whatsapp.net", "encrypt", children("key", vec![], users)),
            )
            .await?;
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
                    let bundle = parse_key_bundle(user).ok_or("Invalid group key")?;
                    let signed = [&[5u8][..], &bundle.signed_prekey].concat();
                    if !crypto::djb_verify(&bundle.identity, &signed, &bundle.signed_prekey_sig) {
                        return Err("Group key verification failed".into());
                    }
                    bundles.insert(id, bundle);
                }
            }
        }
        info!("outgoing: key lookup completed");
        let mut wmi = crate::pipeline::build_text_wmi(group, text, ts);
        if let Some((id, author, body)) = quote {
            apply_quote(&mut wmi, id, author, body);
        }
        let message = match (mutation, audio) {
            (Some(m), _) => m,
            (_, Some(a)) => proto::Message {
                audio_message: Some(a),
                ..Default::default()
            },
            _ => wmi.message.ok_or("Missing message")?,
        };
        let id = wmi.key.and_then(|k| k.id).ok_or("Missing message ID")?;
        let data = crate::pipeline::extract_message(&message);
        let plan = Plan {
            group: group.into(),
            mode,
            peers,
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
        let ack = rx.await.map_err(|_| "Disconnected")??;
        if ack.attr("error").is_some() || ack.child("error").is_some() {
            return Err("Message rejected".into());
        }
        info!("outgoing: acknowledged");
        if let Some((target_id, op)) = change {
            let event = op.apply(&db_of(shared), group, target_id, &author)?;
            shared.emit("message.update", event);
        } else {
            store_outgoing(
                shared,
                &id,
                group,
                &data.body,
                &data.kind,
                ts,
                data.meta.to_string(),
            );
        }
        Ok(json!({"id":id,"ts":ts}))
    };
    tokio::time::timeout(std::time::Duration::from_secs(48), task)
        .await
        .map_err(|_| "Send unconfirmed".to_string())?
}

impl Plan {
    // Run in the transport loop alongside incoming ratchet updates. A fresh
    // sender key per message prevents access by former members and avoids
    // relying on a stale list of devices that received earlier keys.
    pub(super) fn seal(mut self, db: &crate::store::Store, creds: &Creds) -> Result<Node, String> {
        let grouped = self.group.ends_with("@g.us");
        let voice = self.message.audio_message.is_some();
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
        let direct = self.message.encode_to_vec();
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
            let base = strip_device(peer);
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
            } else if mine {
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
            if !grouped && voice {
                enc.attrs.push(("mediatype".into(), "ptt".into()));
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
            if voice {
                enc.attrs.push(("mediatype".into(), "ptt".into()));
            }
            enc.content = NodeContent::Bytes(signal::encrypt_group_message(&mut key, &direct));
            payload.push(enc);
        }
        payload.push(children("participants", vec![], nodes));
        if fresh {
            if !identity_ready(creds) {return Err("Repair link".into());}
            let mut signed = Node::new("device-identity", vec![]);
            signed.content = NodeContent::Bytes(
                hex::decode(&creds.device_identity).map_err(|_| "Invalid companion identity")?,
            );
            payload.push(signed);
        }
        db.save_sessions(&updates)
            .map_err(|_| "Could not save group sessions")?;
        let mut attrs = vec![
            ("id", self.id.as_str()),
            ("to", self.group.as_str()),
            (
                "type",
                if voice {
                    "media"
                } else if self.message.reaction_message.is_some() {
                    "reaction"
                } else {
                    "text"
                },
            ),
        ];
        match self.message.protocol_message.as_ref().and_then(|p| p.ptype) {
            Some(0) => attrs.push(("edit", "7")),
            Some(14) => attrs.push(("edit", "1")),
            _ => {}
        }
        if grouped {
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
    }

    #[test]
    fn direct_send_includes_primary_dsm_and_separate_recipient_packet() {
        let c = owner();
        let db = Store::open(":memory:").unwrap();
        let mut plan = Plan {
            group: "101@lid".into(),
            mode: String::new(),
            peers: BTreeSet::new(),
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
        let node = plan.seal(&db, &c).unwrap();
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
            assert_eq!(msg.conversation.as_deref(), Some("test"));
        }
    }

    #[test]
    fn group_distribution_reaches_both_devices_and_preserves_quote() {
        let creds = owner();
        let db = Store::open(":memory:").unwrap();
        let mut wmi = crate::pipeline::build_text_wmi("12@g.us", "Group reply", 1000);
        apply_quote(&mut wmi, "quote", "101@lid", "Earlier");
        let mut plan = Plan {
            group: "12@g.us".into(),
            mode: "lid".into(),
            peers: BTreeSet::new(),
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
