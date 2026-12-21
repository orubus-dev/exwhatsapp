//! Bind mutations to the original row. Do not accept a sender or ownership
//! flag supplied by the UI. Only apply the local change after the server ACK.
use super::*;
use crate::{
    pipeline::strip_device,
    store::{MessageRow, Store},
};

#[derive(Clone, Copy)]
pub(super) enum Action<'a> {
    Edit(&'a str),
    React(&'a str),
    Revoke,
}

impl Action<'_> {
    pub fn message(
        self,
        row: &MessageRow,
        chat: &str,
        author: &str,
        ts: i64,
    ) -> Result<proto::Message, String> {
        if row.chat_id != chat || row.id.is_empty() || row.deleted || row.view_once {
            return Err("Message unavailable".into());
        }
        if !matches!(self, Self::React(_)) && !row.from_me {
            return Err("Not your message".into());
        }
        let participant = if chat.ends_with("@g.us") || chat=="status@broadcast" {
            let id = strip_device(if row.from_me { author } else { &row.sender });
            if !group::valid_member(&id) {
                return Err("Missing group author".into());
            }
            Some(id)
        } else {
            None
        };
        let key = Some(proto::MessageKey {
            remote_jid: Some(chat.into()),
            id: Some(row.id.clone()),
            from_me: Some(row.from_me),
            participant,
        });
        let mut m = proto::Message::default();
        match self {
            Self::React(emoji) => {
                if emoji.len() > 128 || emoji.chars().any(char::is_control) {
                    return Err("Invalid reaction".into());
                }
                m.reaction_message = Some(proto::ReactionMessage {
                    key,
                    text: Some(emoji.into()),
                    timestamp_ms: Some(ts),
                    ..Default::default()
                });
            }
            Self::Edit(text) => {
                if row.kind != "text" || text.trim().is_empty() || text.len() > 65536 {
                    return Err("Invalid edit".into());
                }
                m.protocol_message = Some(proto::ProtocolMessage {
                    key,
                    ptype: Some(14),
                    timestamp_ms: Some(ts),
                    edited_message: Some(Box::new(proto::Message {
                        conversation: Some(text.into()),
                        ..Default::default()
                    })),
                    ..Default::default()
                });
            }
            Self::Revoke => {
                m.protocol_message = Some(proto::ProtocolMessage {
                    key,
                    ptype: Some(0),
                    ..Default::default()
                })
            }
        }
        Ok(m)
    }
    pub fn apply(
        self,
        db: &Store,
        chat: &str,
        id: &str,
        author: &str,
    ) -> Result<serde_json::Value, String> {
        let row = db
            .message_by_id(id)
            .ok()
            .flatten()
            .filter(|r| r.chat_id == chat && !r.deleted && !r.view_once)
            .ok_or("Message no longer available")?;
        let mut event = json!({"id":id,"chatId":chat});
        match self {
            Self::Edit(text) if row.from_me && row.kind == "text" => {
                if !db.set_message_body(id, text, true).map_err(|_| "Store")? {
                    return Err("Store".into());
                }
                event["edited"] = json!(true);
                event["body"] = json!(text);
            }
            Self::React(emoji) => {
                db.add_reaction(id, author, emoji).map_err(|_| "Store")?;
                event["reactions"] = json!(
                    db.message_by_id(id)
                        .ok()
                        .flatten()
                        .ok_or("Store")?
                        .reactions
                );
            }
            Self::Revoke if row.from_me => {
                if !db.revoke_message(chat, id, false).map_err(|_| "Store")? {
                    return Err("Store".into());
                }
                event["deleted"] = json!(true);
            }
            _ => return Err("Not your message".into()),
        }
        Ok(event)
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    fn row() -> MessageRow {
        MessageRow {
            id: "sample".into(),
            chat_id: "12@g.us".into(),
            from_me: false,
            ts: 1000,
            body: "old".into(),
            kind: "text".into(),
            deleted: false,
            view_once: false,
            status: "sent".into(),
            meta: "".into(),
            sender: "101:2@lid".into(),
            edited: false,
            reactions: "".into(),
        }
    }
    #[test]
    fn rejects_other_people_other_chats_and_private_content() {
        let mut r = row();
        for op in [Action::Revoke, Action::Edit("new")] {
            assert!(op.message(&r, &r.chat_id, "100@lid", 2).is_err());
        }
        let reaction = Action::React("👍");
        assert!(reaction.message(&r, "13@g.us", "100@lid", 2).is_err());
        let m = reaction.message(&r, &r.chat_id, "100@lid", 2).unwrap();
        let key = m.reaction_message.unwrap().key.unwrap();
        assert_eq!(key.participant.as_deref(), Some("101@lid"));
        assert_eq!(key.from_me, Some(false));
        r.view_once = true;
        assert!(reaction.message(&r, &r.chat_id, "100@lid", 2).is_err());
    }
    #[test]
    fn status_like_targets_the_post_and_can_be_removed(){
        let db=Store::open(":memory:").unwrap();
        let mut story=row();
        story.chat_id="status@broadcast".into();
        story.kind="status".into();
        db.insert_message(&story).unwrap();
        for emoji in ["❤️",""]{
            let like=Action::React(emoji);
            let payload=like.message(&story,"status@broadcast","100@lid",2).unwrap();
            let target=payload.reaction_message.unwrap().key.unwrap();
            assert_eq!(target.remote_jid.as_deref(),Some("status@broadcast"));
            assert_eq!(target.participant.as_deref(),Some("101@lid"));
            let actor=if emoji.is_empty() { "123@s.whatsapp.net" } else { "100@lid" };
            like.apply(&db,"status@broadcast",&story.id,actor).unwrap();
            assert_eq!(db.message_by_id(&story.id).unwrap().unwrap().reactions.is_empty(),emoji.is_empty());
        }
    }
    #[test]
    fn acknowledged_mutations_reuse_the_target_without_extra_bubbles() {
        let db = Store::open(":memory:").unwrap();
        let mut r = row();
        r.from_me = true;
        db.insert_message(&r).unwrap();
        for op in [
            Action::Edit("new"),
            Action::React("👍"),
            Action::React(""),
            Action::Revoke,
        ] {
            let m = op.message(&r, &r.chat_id, "100@lid", 2).unwrap();
            let k = m
                .protocol_message
                .and_then(|p| p.key)
                .or_else(|| m.reaction_message.and_then(|p| p.key))
                .unwrap();
            assert_eq!(k.from_me, Some(true));
            assert_eq!(k.id.as_deref(), Some("sample"));
            if matches!(op, Action::Edit(_)) {
                assert_eq!(db.message_by_id(&r.id).unwrap().unwrap().body, "old");
            }
            let e = op.apply(&db, &r.chat_id, &r.id, "100@lid").unwrap();
            match op {
                Action::Edit(_) => assert_eq!(e["body"], "new"),
                Action::React("") => assert_eq!(e["reactions"], ""),
                Action::React(_) => assert_eq!(e["reactions"], "100@lid:👍"),
                Action::Revoke => assert_eq!(e["deleted"], true),
            }
        }
        let rows = db.recent_messages(&r.chat_id, 10).unwrap();
        assert_eq!(rows.len(), 1);
        assert!(rows[0].deleted && rows[0].body.is_empty());
    }
}
