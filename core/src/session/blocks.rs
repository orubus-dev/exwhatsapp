use super::*;
use std::collections::BTreeSet;

fn request(pair:Option<(&str,&str,bool)>)->Result<proto::Node,String>{
    let tag=crate::pipeline::generate_message_id();
    let mut node=proto::Node::new("iq",vec![("to","@s.whatsapp.net"),("xmlns","blocklist"),("id",&tag),
        ("type",if pair.is_none(){"get"}else{"set"})]);
    if let Some((lid,phone,block))=pair{
        let peer=if lid.is_empty(){phone}else{lid};
        if !presence_address(peer) || (!lid.is_empty() && !lid.ends_with("@lid")) {return Err("Unknown contact".into())}
        let mut attrs=vec![("jid",peer),("action",if block{"block"}else{"unblock"})];
        if block && !lid.is_empty(){
            if !phone.ends_with("@s.whatsapp.net") || !presence_address(phone){return Err("Contact number unavailable".into())}
            attrs.push(("pn_jid",phone));
        }
        node.content=proto::NodeContent::Children(vec![proto::Node::new("item",attrs)]);
    }
    Ok(node)
}

fn parse(node:&proto::Node)->Result<BTreeSet<String>,String>{
    let list=node.child("list").ok_or("Block list unavailable")?;
    let mut ids=BTreeSet::new();
    for item in list.children().iter().filter(|c|c.tag=="item"){
        let jid=crate::pipeline::strip_device(item.attr("jid").ok_or("Invalid contact")?);
        if presence_address(&jid){ids.insert(jid);}
    }
    Ok(ids)
}

pub(crate) async fn blocklist(shared:&Arc<Shared>,peer:&str,change:Option<bool>)->Result<serde_json::Value,String>{
    if !peer.is_empty() && !presence_address(peer){return Err("Invalid contact".into())}
    if !shared.connected.load(Ordering::SeqCst){return Err("Offline".into())}
    let creds=load_creds(shared);
    let me=creds.me.as_ref().ok_or("Offline")?;
    let (lid,phone)=db_of(shared).peer_links(peer);
    if !peer.is_empty() && [me.id.as_str(),me.lid.as_str()].iter().any(|s|{
        let own=crate::pipeline::strip_device(s);
        !own.is_empty() && (own==phone || own==lid || own==peer)
    }){return Err("Your account".into())}
    if let Some(block)=change{
        if peer.is_empty() || (block && db_of(shared).list_chat_row(peer).is_none()){return Err("Unknown chat".into())}
        let action=request(Some((&lid,&phone,block)))?;
        send_iq(shared,action).await?;
    }
    // Read back the server list, including when SET returned a bare ACK.
    let response=send_iq(shared,request(None)?).await?;
    let entries=parse(&response)?;
    let blocked=entries.contains(&lid) || entries.contains(&phone);
    if change.is_some_and(|v|v!=blocked){return Err("Block change unconfirmed".into())}
    if change.is_some(){shared.emit("blocklist.changed",json!({}));}
    Ok(json!({"blocked":blocked,"entries":entries}))
}

#[test]
fn block_and_unblock_use_verified_links(){
    let db=crate::store::Store::open(":memory:").unwrap();
    assert!(db.remember_number("21@lid","123456789@s.whatsapp.net"));
    let (lid,pn)=db.peer_links("123456789@s.whatsapp.net");
    assert_eq!(lid,"21@lid");
    let block=request(Some((&lid,&pn,true))).unwrap();
    assert_eq!(block.child("item").unwrap().attr("pn_jid"),Some(pn.as_str()));
    let unblock=request(Some((&lid,"",false))).unwrap();
    assert_eq!(unblock.child("item").unwrap().attr("action"),Some("unblock"));
    assert!(unblock.child("item").unwrap().attr("pn_jid").is_none());
    assert!(request(Some(("21@lid","",true))).is_err());
    assert!(request(Some(("","12@g.us",true))).is_err());
    assert!(parse(&block).is_err());
    let mut reply=request(None).unwrap();
    let mut list=proto::Node::new("list",vec![]);
    list.content=block.content;
    reply.content=proto::NodeContent::Children(vec![list]);
    assert!(parse(&reply).unwrap().contains("21@lid"));
}
