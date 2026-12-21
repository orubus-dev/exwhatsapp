//! Delivery acknowledgments stay on the original wire addresses. A UI alias
//! or the destination of a device-sent copy must never replace its sender.
use super::*;
use crate::pipeline::{strip_device, MsgRef};
use crate::store::Store;
use proto::Node;

pub(super) fn ack(n: &Node) -> Option<Node> {
    let mut ack = Node::new(
        "ack",
        vec![
            ("class", &n.tag),
            ("to", n.attr("from")?),
            ("id", n.attr("id")?),
        ],
    );
    for attr in ["participant", "recipient", "type"] {
        if let Some(v) = n.attr(attr) {
            ack.attrs.push((attr.into(), v.into()));
        }
    }
    Some(ack)
}

pub(super) fn receipt(n: &Node, m: &MsgRef, inactive:bool) -> Option<Node> {
    if n.attr("category")==Some("peer") {return None;}
    let id = n.attr("id")?;
    if m.is_status {
        // Delivery does not mark a post viewed. Preserve the wire destination.
        if m.from_me || id.is_empty() || !valid_status_sender(&m.author) {return None;}
        let to=n.attr("from")?;
        if to=="status@broadcast" && n.attr("participant")==Some(m.author.as_str()){
            return Some(crate::pipeline::build_receipt(to,id,&m.author,""));
        }
        if n.tag=="status" && to==m.author {
            return Some(crate::pipeline::build_receipt(to,id,to,""));
        }
        return None;
    }
    if m.from_me && !m.is_group {
        return Some(Node::new(
            "receipt",
            vec![
                ("id", id),
                ("to", &m.author),
                ("type", "sender"),
                ("recipient", &m.chat_id),
            ],
        ));
    }
    Some(crate::pipeline::build_receipt(
        &m.chat_id,
        id,
        &m.author,
        if m.from_me { "sender" } else if inactive { "inactive" } else { "" },
    ))
}

#[test]
fn separate_status_envelopes_are_routed_without_creating_chat_rows(){
    for (from,author) in [("status@broadcast","12:2@lid"),("55:3@s.whatsapp.net","55:3@s.whatsapp.net")]{
        let n=Node::new("status",vec![("from",from),("participant","12:2@lid"),("id","abc")]);
        let m=crate::pipeline::decode_message_node(&n,"9@lid").unwrap();
        assert!(m.is_status && !m.from_me && !m.is_group);
        assert_eq!(m.chat_id,"status@broadcast");
        assert_eq!(m.author,author);
        let r=receipt(&n,&m,false).unwrap();
        assert_eq!(r.attr("to"),Some(from));
        assert_eq!(r.attr("type"),None);
    }
    for from in ["99@g.us","23@newsletter","garbage","9:3@lid","status@broadcast"]{
        let n=Node::new("status",vec![("from",from),("id","abc")]);
        assert!(crate::pipeline::decode_message_node(&n,"9@lid").is_none());
    }
}

// A linked client may get only a notice. Never treat that notice as a
// downloaded attachment or ask for a second copy of protected media.
pub(super) fn once_notice(n: &Node, m: &MsgRef) -> bool {
    if m.is_status || m.from_me || n.tag != "message" || n.attr("category") == Some("peer")
        || n.child("enc").is_some() || n.attr("id").is_none_or(|id| id.is_empty() || id.len()>256)
        || !super::valid_status_sender(&m.author) { return false; }
    n.child("unavailable").and_then(|c| c.attr("type")) == Some("view_once")
        || n.child("meta").and_then(|c| c.attr("view_once")) == Some("true")
}

#[test]
fn once_notice_requires_explicit_marker_and_no_payload() {
    let mut n=Node::new("message",vec![("id","n"),("from","42@lid")]);
    let mut m=crate::pipeline::decode_message_node(&n,"9@lid").unwrap();
    n.content=proto::NodeContent::Children(vec![Node::new("unavailable",vec![])]);
    assert!(!once_notice(&n,&m));
    let notice=Node::new("unavailable",vec![("type","view_once")]);
    n.content=proto::NodeContent::Children(vec![notice.clone()]);
    assert!(once_notice(&n,&m));
    m.from_me=true;
    assert!(!once_notice(&n,&m));
    m.from_me=false;
    n.content=proto::NodeContent::Children(vec![notice,Node::new("enc",vec![])]);
    assert!(!once_notice(&n,&m));
}

pub(super) fn stored(db: &Store, n: &Node, m: &MsgRef) -> bool {
    let Some(id) = n.attr("id") else { return false };
    let Ok(Some(row)) = db.message_by_id(id) else {
        return false;
    };
    row.kind != "view_once_notice" && row.chat_id == db.existing_thread(&m.chat_id)
        && row.from_me == m.from_me
        && (!(m.is_group || m.is_status) || strip_device(&row.sender) == strip_device(&m.author))
}

#[test]
fn status_delivery_is_not_a_view_and_does_not_match_another_sender() {
    let n=Node::new("message",vec![("from","status@broadcast"),("participant","12:2@lid"),("id","abc"),("type","media")]);
    let mut reference=crate::pipeline::decode_message_node(&n,"9@lid").unwrap();
    let a=receipt(&n,&reference,true).unwrap();
    assert_eq!(a.tag,"receipt");
    assert_eq!(a.attr("class"),Some("status"));
    assert_eq!(a.attr("to"),Some("status@broadcast"));
    assert_eq!(a.attr("participant"),Some("12:2@lid"));
    assert!(a.attr("type").is_none() && a.attr("t").is_none());
    let viewed=crate::pipeline::build_receipt("status@broadcast","abc","12@lid","read");
    assert_eq!(viewed.attr("class"),Some("status"));
    assert_eq!(viewed.attr("type"),Some("read"));
    let db=Store::open(":memory:").unwrap();
    db.insert_message(&crate::store::MessageRow {
        id:"abc".into(),chat_id:"status@broadcast".into(),from_me:false,ts:1,body:"".into(),
        kind:"status".into(),deleted:false,view_once:false,status:"sent".into(),
        meta:"".into(),sender:"12@lid".into(),edited:false,reactions:"".into(),
    }).unwrap();
    assert!(stored(&db,&n,&reference));
    reference.author="13@lid".into();
    assert!(!stored(&db,&n,&reference));
}

#[test]
fn sender_and_group_receipts_do_not_cross_chats() {
    let msg = Node::new(
        "message",
        vec![
            ("from", "111:4@lid"),
            ("recipient", "222@lid"),
            ("id", "abc"),
        ],
    );
    let reference = crate::pipeline::decode_message_node(&msg, "111@lid").unwrap();
    let r = receipt(&msg, &reference,true).unwrap();
    assert_eq!(r.attr("to"), Some("111:4@lid"));
    assert_eq!(r.attr("recipient"), Some("222@lid"));
    assert_eq!(r.attr("type"), Some("sender"));
    let group = Node::new(
        "message",
        vec![
            ("from", "333@g.us"),
            ("participant", "444:2@lid"),
            ("id", "abc"),
        ],
    );
    let sender = crate::pipeline::decode_message_node(&group, "111@lid").unwrap();
    assert_eq!(receipt(&group,&sender,true).unwrap().attr("type"),Some("inactive"));
    let r = receipt(&group, &sender,false).unwrap();
    assert_eq!(r.attr("to"), Some("333@g.us"));
    assert_eq!(r.attr("participant"), Some("444:2@lid"));
    assert!(r.attr("type").is_none());
    assert_eq!(ack(&r).is_none(), true);
    let db = Store::open(":memory:").unwrap();
    assert!(!stored(&db, &msg, &reference));
    db.insert_message(&crate::store::MessageRow {
        id: "abc".into(),
        chat_id: "222@lid".into(),
        from_me: true,
        ts: 123,
        body: "sample".into(),
        kind: "text".into(),
        deleted: false,
        view_once: false,
        status: "sent".into(),
        meta: String::new(),
        sender: String::new(),
        edited: false,
        reactions: String::new(),
    })
    .unwrap();
    assert!(stored(&db, &msg, &reference));
    assert!(!stored(&db, &group, &sender));
}

// A live socket can still be waiting for the client to drain its offline queue.
// Each quiet period following a burst requests another batch, until the end marker.
#[derive(Default)]
pub(super) struct CatchUp {
    pub active: bool,
    pub deadline: Option<tokio::time::Instant>,
}

impl CatchUp {
    pub fn observe(&mut self, node: &Node) {
        if node.tag == "ib" && node.child("offline").is_some() {
            self.active = false;
            self.deadline = None;
            info!("sync: caught up");
        } else if node.tag == "ib" && node.child("offline_preview").is_some() {
            self.active = true;
            self.deadline = Some(tokio::time::Instant::now());
            info!("sync: backlog");
        } else if self.active && node.attr("offline").is_some() {
            self.deadline =
                Some(tokio::time::Instant::now() + std::time::Duration::from_millis(100));
        }
    }
    pub fn request(&mut self) -> Node {
        self.deadline = None;
        let mut ib = Node::new("ib", vec![]);
        ib.content =
            proto::NodeContent::Children(vec![Node::new("offline_batch", vec![("count", "100")])]);
        ib
    }
}
#[test]
fn offline_queue_requests_follow_on_batches_until_end() {
    let mut sync = CatchUp::default();
    let mut ib = Node::new("ib", vec![]);
    let pending = Node::new("message", vec![("offline", "1")]);
    sync.observe(&pending);
    assert!(sync.deadline.is_none());
    ib.content = proto::NodeContent::Children(vec![Node::new("offline_preview", vec![])]);
    sync.observe(&ib);
    assert!(sync.deadline.is_some());
    let packet = encode_node(&sync.request());
    let n = decode_frame_plaintext(&packet).unwrap();
    assert_eq!(n.child("offline_batch").unwrap().attr("count"), Some("100"));
    assert!(sync.deadline.is_none());
    sync.observe(&pending);
    assert!(sync.deadline.is_some());
    ib.content = proto::NodeContent::Children(vec![Node::new("offline", vec![])]);
    sync.observe(&ib);
    sync.observe(&pending);
    assert!(!sync.active && sync.deadline.is_none());
}

/// Always acknowledge successful transport. Only withhold a user-facing
/// delivery receipt on explicit opt-in for incoming direct messages.
pub(super) fn confirmation(n:&Node,m:&MsgRef,thread:&str,flags:&crate::PrivacyFlags)->Option<Node>{
    if !m.from_me && !m.is_group && !m.is_status && n.attr("category")!=Some("peer") &&
       flags.transport_only(thread) {
        return ack(n);
    }
    receipt(n,m,flags.inactive_for(thread))
}

#[test]
fn receipt_default_and_per_chat_overrides_keep_transport_ack(){
    let n=Node::new("message",vec![("from","45:1@lid"),("id","a")]);
    let m=crate::pipeline::decode_message_node(&n,"9@lid").unwrap();
    let mut flags=crate::PrivacyFlags::default();
    flags.receipt_chats=Some([("*".into(),"read".into()),("45@lid".into(),"quiet".into()),
        ("12@lid".into(),"delivery".into())].into());
    let a=confirmation(&n,&m,"45@lid",&flags).unwrap();
    assert_eq!(a.tag,"ack");
    assert_eq!(a.attr("class"),Some("message"));
    assert_eq!(a.attr("to"),Some("45:1@lid"));
    assert!(!flags.reads_for("45@lid") && !flags.reads_for("12@lid"));
    assert!(flags.reads_for("99@lid") && !flags.reads_for("status@broadcast"));
    let d=confirmation(&n,&m,"12@lid",&flags).unwrap();
    assert_eq!(d.tag,"receipt");
    assert_eq!(d.attr("type"),None);
    flags.receipt_chats=Some([("*".into(),"quiet".into())].into());
    assert!(!flags.transport_only("45@g.us") && !flags.reads_for("45@g.us"));
    assert!(flags.transport_only("99@lid"));
}
