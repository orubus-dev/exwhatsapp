use super::{ChatRow, MessageRow, Store};
use rusqlite::params;
use serde_json::Value;
use sha2::{Digest, Sha256};

impl Store {
    // A receipt is only safe after the message AND its inbox entry are durable.
    // Preserve user flags and don't move a chat backwards on delayed delivery.
    pub(crate) fn commit_inbox(&self, row: &MessageRow, chat: &ChatRow) -> rusqlite::Result<()> {
        let tx = self.conn.unchecked_transaction()?;
        if self.message_by_id(&row.id)?.is_none() {
            self.insert_message(row)?;
            tx.execute("INSERT INTO chats(jid,name,last_message,ts,unread,muted)
                VALUES (?1,?2,?3,?4,?5,?6) ON CONFLICT(jid) DO UPDATE SET
                name=CASE WHEN chats.name='' THEN excluded.name ELSE chats.name END,
                last_message=CASE WHEN excluded.ts>=chats.ts THEN excluded.last_message ELSE chats.last_message END,
                ts=max(chats.ts,excluded.ts), unread=chats.unread+excluded.unread,
                muted=max(chats.muted,excluded.muted)",
                params![row.chat_id,chat.name,chat.last_message,row.ts,chat.unread,row.chat_id=="status@broadcast"])?;
        }
        tx.commit()
    }

    // Local-only, user-reviewed, one-to-one transcripts. Never enqueue network
    // jobs, create read receipts or update an existing message from a text file.
    pub(crate) fn import_text(&self, p: &Value, now: i64) -> rusqlite::Result<usize> {
        use rusqlite::Error::InvalidQuery as Invalid;
        let creds: crate::creds::Creds =
            serde_json::from_str(&self.load_pref("creds")?).map_err(|_| Invalid)?;
        let owner = p["owner"].as_str().ok_or(Invalid)?;
        let me = crate::pipeline::strip_device(&creds.phone_jid().ok_or(Invalid)?);
        let dest = p["chat"].as_str().ok_or(Invalid)?;
        let user = dest
            .strip_suffix("@s.whatsapp.net")
            .or_else(|| dest.strip_suffix("@lid"))
            .ok_or(Invalid)?;
        let rows = p["rows"].as_array().ok_or(Invalid)?;
        if !creds.registered
            || owner.is_empty()
            || me != format!("{owner}@s.whatsapp.net")
            || user.is_empty()
            || user.len() > 20
            || !user.bytes().all(|b| b.is_ascii_digit())
            || rows.is_empty()
            || rows.len() > 128
        {
            return Err(Invalid);
        }
        let chat = self.existing_thread(dest);
        if chat == me || !(chat.ends_with("@s.whatsapp.net") || chat.ends_with("@lid")) {
            return Err(Invalid);
        }
        let tx = self.conn.unchecked_transaction()?;
        // Match at the precision WhatsApp exports. A later real message replaces
        // at most one synthetic copy and always keeps its own protocol metadata.
        tx.execute_batch("CREATE TRIGGER IF NOT EXISTS reconcile_text_export AFTER INSERT ON messages
            WHEN NEW.kind='text' AND NEW.deleted=0 AND NEW.view_once=0 AND NEW.id NOT GLOB 'local-export-*'
            BEGIN
                DELETE FROM messages WHERE rowid=(SELECT rowid FROM messages
                    WHERE chat_id=NEW.chat_id AND ts=NEW.ts/60000*60000 AND from_me=NEW.from_me
                    AND id GLOB 'local-export-*' AND body=NEW.body AND meta='{\"localExport\":true}'
                    ORDER BY rowid LIMIT 1);
            END;")?;
        let mut added = 0;
        for r in rows {
            let ts = r["ts"].as_i64().ok_or(Invalid)?;
            let body = r["body"].as_str().ok_or(Invalid)?;
            let mine = r["mine"].as_bool().ok_or(Invalid)?;
            let nth = r["occurrence"].as_i64().ok_or(Invalid)?;
            if ts % 60000 != 0
                || ts < now - 31 * 86400000
                || ts > now + 60000
                || body.trim().is_empty()
                || body.len() > 65536
                || !(1..=50000).contains(&nth)
            {
                return Err(Invalid);
            }
            let existing: i64 = tx.query_row(
                "SELECT count(*) FROM messages WHERE chat_id=?1
                AND ts>=?2 AND ts<?2+60000 AND from_me=?3 AND body=?4",
                params![chat, ts, mine, body],
                |r| r.get(0),
            )?;
            if existing >= nth {
                continue;
            }
            let id = format!(
                "local-export-{:x}",
                Sha256::digest(format!("{chat}:{ts}:{mine}:{nth}:{body}"))
            );
            let n = tx.execute(
                "INSERT INTO messages(id,chat_id,ts,from_me,body,status,meta)
                VALUES (?1,?2,?3,?4,?5,?6,'{\"localExport\":true}') ON CONFLICT(id) DO NOTHING",
                params![
                    id,
                    chat,
                    ts,
                    mine,
                    body,
                    if mine { "local" } else { "read" }
                ],
            )?;
            if n > 0 {
                tx.execute(
                    "INSERT INTO chats(jid,last_message,ts) VALUES (?1,?2,?3)
                    ON CONFLICT(jid) DO UPDATE SET last_message=excluded.last_message,ts=excluded.ts
                    WHERE excluded.ts>=chats.ts",
                    params![chat, body, ts],
                )?;
                added += n;
            }
        }
        tx.commit()?;
        Ok(added)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    const J: &str = "123456789@s.whatsapp.net";
    fn example() -> (MessageRow, ChatRow) {
        (
            MessageRow {
                id: "real".into(),
                chat_id: J.into(),
                ts: 61000,
                from_me: false,
                body: "hello".into(),
                kind: "text".into(),
                deleted: false,
                view_once: false,
                status: "sent".into(),
                meta: String::new(),
                sender: String::new(),
                edited: false,
                reactions: String::new(),
            },
            ChatRow {
                jid: J.into(),
                name: "test".into(),
                last_message: "hello".into(),
                ts: 61000,
                unread: 1,
                muted: false,
                pinned: false,
                archived: false,
                favorite: false,
            },
        )
    }
    #[test]
    fn live_rolls_back_and_retries_once() {
        let db = Store::open(":memory:").unwrap();
        let (mut m, c) = example();
        db.conn.execute_batch("CREATE TRIGGER blocked BEFORE INSERT ON chats BEGIN SELECT RAISE(ABORT,'busy'); END;").unwrap();
        assert!(db.commit_inbox(&m, &c).is_err());
        assert!(db.message_by_id("real").unwrap().is_none());
        db.conn.execute_batch("DROP TRIGGER blocked").unwrap();
        for _ in 0..2 {
            db.commit_inbox(&m, &c).unwrap();
        }
        m.id = "late".into();
        m.ts = 42000;
        db.commit_inbox(&m, &c).unwrap();
        let chat = db.list_chat_row(J).unwrap();
        assert_eq!((chat.unread, chat.ts), (2, 61000));
    }
    #[test]
    fn local_export_is_scoped_repeatable_and_yields_to_live() {
        let db = Store::open(":memory:").unwrap();
        let mut creds = crate::creds::Creds::generate();
        creds.bind_me("987654321:2@s.whatsapp.net", "", "");
        creds.registered = true;
        db.save_pref("creds", &serde_json::to_string(&creds).unwrap())
            .unwrap();
        let mut p = json!({"owner":"wrong","chat":J,"rows":[{"ts":60000,"mine":false,"body":"hello","occurrence":1}]});
        assert!(db.import_text(&p, 70000).is_err());
        p["owner"] = json!("987654321");
        let mut bad = p.clone();
        bad["rows"].as_array_mut().unwrap().push(json!({}));
        assert!(db.import_text(&bad, 70000).is_err());
        assert_eq!(db.import_text(&p, 70000).unwrap(), 1);
        assert_eq!(db.import_text(&p, 70000).unwrap(), 0);
        assert_eq!(db.list_chat_row(J).unwrap().unread, 0);
        let (m, c) = example();
        db.commit_inbox(&m, &c).unwrap();
        assert_eq!(db.import_text(&p, 70000).unwrap(), 0);
        assert_eq!(
            db.conn
                .query_row("SELECT count(*) FROM messages", [], |r| r.get::<_, i64>(0))
                .unwrap(),
            1
        );
        assert!(db.message_by_id("real").unwrap().is_some());
    }
}
