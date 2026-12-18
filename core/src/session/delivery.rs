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

pub(super) fn receipt(n: &Node, m: &MsgRef) -> Option<Node> {
    if m.is_status || n.attr("category") == Some("peer") {
        return None;
    }
    let id = n.attr("id")?;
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
        if m.from_me { "sender" } else { "" },
    ))
}

pub(super) fn stored(db: &Store, n: &Node, m: &MsgRef) -> bool {
    let Some(id) = n.attr("id") else { return false };
    let Ok(Some(row)) = db.message_by_id(id) else {
        return false;
    };
    row.chat_id == db.existing_thread(&m.chat_id)
        && row.from_me == m.from_me
        && (!m.is_group || strip_device(&row.sender) == strip_device(&m.author))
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
    let r = receipt(&msg, &reference).unwrap();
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
    let r = receipt(&group, &sender).unwrap();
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
