use super::{proto, toggled_reaction};
use crate::pipeline::{build_receipt, extract_message};

#[test]
fn toggle_only_removes_own_matching_reaction() {
    let own = ["1@s.whatsapp.net".to_string(), "2@lid".to_string()];
    let list = "3@lid:❤️\n2@lid:👍";
    assert_eq!(toggled_reaction(list, &own, "❤️"), "❤️");
    assert_eq!(toggled_reaction(list, &own, "👍"), "");
    assert_eq!(toggled_reaction(list, &own, "😂"), "😂");
}

#[test]
fn protected_quotes_only_expose_marker() {
    let image = proto::Message {
        image_message: Some(proto::ImageMessage {
            media_key: Some(vec![12; 32]),
            caption: Some("private".into()),
            direct_path: Some("/private".into()),
            view_once: Some(true),
            ..Default::default()
        }),
        ..Default::default()
    };
    let message = proto::Message {
        extended_text_message: Some(proto::ExtendedTextMessage {
            text: Some("reply".into()),
            context_info: Some(Box::new(proto::ContextInfo {
                stanza_id: Some("photo".into()),
                participant: Some("3@lid".into()),
                quoted_message: Some(Box::new(image)),
                ..Default::default()
            })),
            ..Default::default()
        }),
        ..Default::default()
    };
    let row = extract_message(&message);
    assert!(!row.view_once);
    assert_eq!(row.body, "reply");
    assert_eq!(row.meta["quoted"], serde_json::json!({
        "stanzaId":"photo","participant":"3@lid","viewOnce":true
    }));
}

#[test]
fn played_receipt_is_timestamped_and_keeps_group_author() {
    let node = build_receipt("1@g.us", "photo", "2@lid", "played");
    assert_eq!(node.attr("type"), Some("played"));
    assert_eq!(node.attr("participant"), Some("2@lid"));
    assert!(node.attr("t").is_some());
}

#[test]
fn history_replay_does_not_drop_reactions_or_restore_a_removed_reaction() {
    use crate::store::{MessageRow, Store};
    let db = Store::open(":memory:").unwrap();
    let row = MessageRow {
        id: "target".into(),
        chat_id: "22@lid".into(),
        from_me: false,
        ts: 1000,
        body: "text".into(),
        kind: "text".into(),
        deleted: false,
        view_once: false,
        status: "sent".into(),
        meta: String::new(),
        sender: String::new(),
        edited: false,
        reactions: String::new(),
    };
    db.insert_message(&row).unwrap();
    for emoji in ["👍", "❤️", ""] {
        db.add_reaction(&row.id, "3@lid", emoji).unwrap();
        db.insert_message(&row).unwrap();
        let updated = db.message_by_id(&row.id).unwrap().unwrap();
        assert_eq!(updated.reactions, if emoji.is_empty() {
            String::new()
        } else {
            format!("3@lid:{emoji}")
        });
    }
}

#[test]
fn archiving_is_independent_of_explicit_mute_on_delivery() {
    let db=crate::store::Store::open(":memory:").unwrap();
    for (id,muted) in [("123@s.whatsapp.net",false),("12@g.us",true)]{
        db.set_chat_flags(id,Some(muted),None,Some(true),None).unwrap();
        let mut incoming=db.list_chat_row(id).unwrap();
        incoming.archived=false;
        incoming.muted=false;
        incoming.last_message="message".into();
        super::upsert_chat_preserving(&db,&incoming);
        let active=db.list_chat_row(id).unwrap();
        assert!(active.archived);
        assert_eq!(active.muted,muted);
        db.set_chat_flags(id,None,None,Some(false),None).unwrap();
        let restored=db.list_chat_row(id).unwrap();
        assert!(!restored.archived);
        assert_eq!(restored.muted,muted);
    }
}
