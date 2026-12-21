//! Isolated synthetic account fixtures. These tests never connect a socket,
//! read an installed database, contact a recipient or call a real relay.
use super::*;
use crate::proto::Node as Packet;
use crate::session::{child_bytes, sign_fixture};
use wacore::message_processing::EncType;
use wacore::messages::MessageUtils;

fn children(tag: &str, content: Vec<Packet>) -> Packet {
    let mut node = Packet::new(tag, vec![]);
    node.content = proto::NodeContent::Children(content);
    node
}

fn fixture(phone: &str, lid: &str) -> (Arc<Shared>, Creds, mpsc::UnboundedReceiver<Cmd>) {
    let mut c = Creds::generate();
    c.bind_me(phone, lid, "");
    c.device_identity = sign_fixture(&c);
    let db = crate::store::Store::open(":memory:").unwrap();
    db.save_pref("creds", &serde_json::to_string(&c).unwrap())
        .unwrap();
    db.save_pref("prekey:signed", &c.signed_prekey.private)
        .unwrap();
    let (tx, rx) = mpsc::unbounded_channel();
    let shared = Arc::new(Shared {
        calls: Mutex::new(None),
        config: crate::EngineConfig::from_json("{}"),
        db: Mutex::new(db),
        events: tokio::sync::broadcast::channel(128).0,
        connected: true.into(),
        api_port: 0.into(),
        privacy: Default::default(),
        cycle: Default::default(),
        session_api: Mutex::new(Some(tx)),
        wa_version: Default::default(),
        reconnect: Notify::new(),
    });
    start(&shared, &c);
    (shared, c, rx)
}

#[tokio::test]
async fn call_cards_use_the_existing_thread_and_record_only_known_duration() {
    let (s, _, mut wire) = fixture("12025550121:7@s.whatsapp.net", "101:7@lid");
    let h = host(&s).unwrap();
    let number = "12025550122@s.whatsapp.net";
    {
        let db = db_of(&s);
        assert!(db.remember_number("102@lid", number));
        db.upsert_chat(&crate::store::ChatRow {
            jid: "102@lid".into(), name: String::new(), last_message: String::new(),
            ts: 1, unread: 0, muted: false, pinned: false, archived: false, favorite: false,
        }).unwrap();
    }
    h.log("first", number, false, false, "answered_elsewhere");
    h.log_duration("video", number, true, true, "answered", Some(2820));
    h.log_duration("video", number, true, true, "answered", Some(2820));
    let cards = db_of(&s).messages_of_kind("call", 10).unwrap();
    assert_eq!(cards.len(), 2);
    for card in cards {
        assert_eq!(card.chat_id, "102@lid");
        let meta: Value = serde_json::from_str(&card.meta).unwrap();
        if card.from_me {
            assert_eq!(meta["durationSeconds"], 2820);
            assert_eq!(meta["video"], true);
        } else {
            assert_eq!(meta["callResult"], "answered_elsewhere");
            assert!(meta["durationSeconds"].is_null());
        }
    }
    assert!(wire.try_recv().is_err());
    stop(&s);
}

#[tokio::test]
async fn ack_ownership_and_account_lifetime() {
    let (s, _, _rx) = fixture("12025550121:7@s.whatsapp.net", "101@lid");
    let h = host(&s).unwrap();
    assert_eq!(h.own_lid().unwrap().device, 7);
    let first = h.watch_ack("a").unwrap();
    assert!(h.watch_ack("a").is_err());
    drop(first);
    let second = h.watch_ack("a").unwrap();
    response(
        &s,
        &Packet::new("ack", vec![("id", "a"), ("class", "call")]),
    );
    assert_eq!(second.await.unwrap().tag, "ack");
    let old = h.watch_ack("b").unwrap();
    stop(&s);
    assert!(old.await.is_err());
    assert!(!DirectCallHost::is_connected(&*h));
    assert!(host(&s).is_none());
    assert!(db_of(&s).load_pref("creds").is_ok());
}

async fn next(rx: &mut mpsc::UnboundedReceiver<Cmd>) -> Cmd {
    tokio::time::timeout(Duration::from_secs(4), rx.recv())
        .await
        .unwrap()
        .unwrap()
}

async fn offer(video: bool) {
    let (s, caller, mut rx) = fixture("12025550121:7@s.whatsapp.net", "101:7@lid");
    let (dest, callee, mut incoming) = fixture("12025550122@s.whatsapp.net", "102@lid");
    let token = "a".repeat(32);
    let args = json!({"token":token,"video":video,"to":"102@lid"});
    let invalid = json!({"token":token,"video":video,"to":"102@g.us"});
    assert!(request(&s, "calls.start", &invalid).await.is_err());
    assert_eq!(
        request(&s, "calls.start", &args).await.unwrap()["token"],
        token
    );
    assert_eq!(
        request(&s, "calls.start", &args).await.unwrap()["token"],
        token
    );
    assert_eq!(
        request(&s, "calls.frame", &json!({"token":token}))
            .await
            .unwrap()["state"],
        "connecting"
    );
    assert!(request(&s, "calls.end", &json!({"token":"f".repeat(32)}))
        .await
        .is_err());
    let Cmd::SendNode {
        node,
        reply: Some(tx),
    } = next(&mut rx).await
    else {
        panic!("expected usync")
    };
    assert_eq!(node.attr("xmlns"), Some("usync"));
    let list = children(
        "device-list",
        vec![Packet::new("device", vec![("id", "0")])],
    );
    let mut user = children("user", vec![children("devices", vec![list])]);
    user.attrs.push(("jid".into(), "102@lid".into()));
    tx.send(Ok(children(
        "iq",
        vec![children("usync", vec![children("list", vec![user])])],
    )))
    .unwrap();
    let Cmd::CallTask(f) = next(&mut rx).await else {
        panic!("expected device check")
    };
    f(&db_of(&s), &caller);
    let Cmd::SendNode {
        node,
        reply: Some(tx),
    } = next(&mut rx).await
    else {
        panic!("expected directory request")
    };
    assert_eq!(node.attr("xmlns"), Some("encrypt"));
    let public = callee.signed_prekey_pair().public;
    let (sig, _) =
        crate::crypto::djb_sign(&callee.identity_seed(), &[&[5u8][..], &public].concat());
    let signed = children(
        "skey",
        vec![
            child_bytes("id", &[1]),
            child_bytes("value", &public),
            child_bytes("signature", &sig),
        ],
    );
    let mut user = children(
        "user",
        vec![child_bytes("identity", &callee.identity_public()), signed],
    );
    user.attrs.push(("jid".into(), "102@lid".into()));
    tx.send(Ok(children("iq", vec![children("list", vec![user])])))
        .unwrap();
    let Cmd::CallTask(f) = next(&mut rx).await else {
        panic!("expected secret envelope")
    };
    f(&db_of(&s), &caller);
    let Cmd::CallNode { node, sent } = next(&mut rx).await else {
        panic!("expected call offer")
    };
    let serialized = crate::codec::encode_node(&node);
    let wire = crate::codec::decode_frame_plaintext(&serialized).unwrap();
    assert_eq!(wire.tag, "call");
    assert_eq!(wire.attr("to"), Some("102@lid"));
    let payload = wire.child("offer").unwrap();
    assert_eq!(payload.child("video").is_some(), video);
    assert!(payload.child("audio").is_some());
    let enc = payload.child("enc").unwrap();
    let h = host(&dest).unwrap();
    let data = enc.bytes().unwrap().to_vec();
    let typ = EncType::from_wire(enc.attr("type").unwrap()).unwrap();
    let receive =
        tokio::spawn(async move { h.decrypt(&"101:7@lid".parse().unwrap(), typ, &data).await });
    let Cmd::CallTask(f) = next(&mut incoming).await else {
        panic!("expected receive")
    };
    f(&db_of(&dest), &callee);
    let padded = receive.await.unwrap().unwrap();
    let plain = MessageUtils::unpad_message_ref(&padded, 2).unwrap();
    assert!(!plain.is_empty());
    assert!(crate::signal::has_session(&db_of(&dest), "101@lid", 7));
    assert!(db_of(&s).recent_messages("102@lid", 10).unwrap().is_empty());
    sent.send(true).unwrap();
    stop(&s);
    stop(&dest);
    assert!(request(&s, "calls.frame", &json!({"token":token}))
        .await
        .is_err());
}

#[tokio::test]
async fn native_voice_and_video_offer_use_the_account_transport() {
    offer(false).await;
    offer(true).await;
}

#[tokio::test]
async fn local_busy_or_expiry_never_declines_on_other_devices() {
    let (s, _, mut wire) = fixture("12025550121:7@s.whatsapp.net", "101:7@lid");
    let h = host(&s).unwrap();
    let registry = h.state.registry();
    let earlier = registry.admit_incoming_offer("incoming").unwrap();
    let current = registry.admit_incoming_offer("incoming").unwrap();
    let another = registry.admit_incoming_offer("second").unwrap();
    assert!(!h.dismiss_local_offer("incoming", earlier));
    assert!(registry.is_current_ringing_offer("incoming", current));
    assert!(h.dismiss_local_offer("incoming", current));
    assert!(registry.is_current_ringing_offer("second", another));
    assert!(!registry.is_ringing("incoming"));
    assert!(wire.try_recv().is_err());
    stop(&s);
}

#[test]
fn sibling_rejections_do_not_clear_an_incoming_offer_or_log_raw_reasons() {
    for reason in [None, Some("busy"), Some("enc"), Some("private-value")] {
        let action = CallAction::Reject {
            call_id: "test".into(),
            call_creator: "101@lid".parse().unwrap(),
            reason: reason.map(str::to_owned),
        };
        assert!(!clears_incoming(&action));
        assert!(!control_label(&action).unwrap().contains("private-value"));
    }
}
