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
    pub(crate) fn has_exported_history(&self) -> bool {
        self.conn
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM messages WHERE id GLOB 'local-export-*')",
                [],
                |r| r.get(0),
            )
            .unwrap_or(false)
    }
    #[cfg(test)]
    fn import_text(&self, p: &Value, now: i64) -> rusqlite::Result<usize> {
        self.import_rows(p, now, None)
    }

    pub(crate) fn import_rows(
        &self,
        p: &Value,
        now: i64,
        root: Option<&str>,
    ) -> rusqlite::Result<usize> {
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
        tx.execute_batch("CREATE TRIGGER IF NOT EXISTS reconcile_attachment_export AFTER INSERT ON messages
            WHEN NEW.kind IN ('image','video','audio','ptt','sticker','document') AND NEW.view_once=0
                AND NEW.deleted=0 AND NEW.id NOT GLOB 'local-export-*' AND json_valid(NEW.meta)
            BEGIN
                UPDATE messages SET meta=json_set(NEW.meta,'$.localPath',json_extract(old.meta,'$.localPath'))
                FROM messages AS old WHERE messages.id=NEW.id AND old.chat_id=NEW.chat_id
                AND old.id GLOB 'local-export-*' AND old.ts=NEW.ts/60000*60000
                AND old.from_me=NEW.from_me AND old.kind=NEW.kind AND old.deleted=0
                AND json_extract(old.meta,'$.digest')=json_extract(NEW.meta,'$.digest')
                AND json_extract(NEW.meta,'$.localPath') IS NULL;
                DELETE FROM messages WHERE rowid=(SELECT rowid FROM messages WHERE chat_id=NEW.chat_id
                    AND ts=NEW.ts/60000*60000 AND from_me=NEW.from_me AND kind=NEW.kind
                    AND id GLOB 'local-export-*' AND deleted=0
                    AND json_extract(meta,'$.digest')=json_extract(NEW.meta,'$.digest') ORDER BY rowid LIMIT 1);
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
            if let Some(attachment) = r.get("attachment") {
                let kind = attachment["kind"].as_str().ok_or(Invalid)?;
                let digest = attachment["digest"].as_str().ok_or(Invalid)?;
                let ext = attachment["ext"].as_str().ok_or(Invalid)?;
                let file = attachment["name"].as_str().ok_or(Invalid)?;
                let mime = attachment["mime"].as_str().ok_or(Invalid)?;
                if !matches!(
                    kind,
                    "image" | "ptt" | "audio" | "video" | "sticker" | "document"
                ) || digest.len() != 64
                    || !digest.bytes().all(|b| b.is_ascii_hexdigit())
                    || ext.is_empty()
                    || ext.len() > 10
                    || !ext.bytes().all(|b| b.is_ascii_alphanumeric())
                    || file.len() > 512
                    || file.contains('/')
                    || file.contains(char::from(92))
                    || mime.len() > 90
                {
                    return Err(Invalid);
                }
                let path = std::path::Path::new(root.ok_or(Invalid)?)
                    .join("recovered")
                    .join(format!("{digest}.{ext}"));
                let attr = std::fs::symlink_metadata(&path).map_err(|_| Invalid)?;
                if !attr.is_file() || attr.len() == 0 || attr.len() > 128 * 1024 * 1024 {
                    return Err(Invalid);
                }
                let id = format!(
                    "local-export-{:x}",
                    Sha256::digest(format!("{chat}:{ts}:{mine}:{nth}:{kind}:{digest}"))
                );
                let old: i64 = tx.query_row(
                    "SELECT count(*) FROM messages WHERE chat_id=?1 AND ts>=?2 AND ts<?2+60000
                    AND from_me=?3 AND kind=?4 AND id NOT GLOB 'local-export-*'",
                    params![chat, ts, mine, kind],
                    |r| r.get(0),
                )?;
                if old >= nth {
                    // Upgrade a matching protocol row only when its file digest agrees.
                    added+=tx.execute("UPDATE messages SET meta=json_set(meta,'$.localPath',?6)
                        WHERE chat_id=?1 AND ts>=?2 AND ts<?2+60000 AND from_me=?3 AND kind=?4
                        AND id NOT GLOB 'local-export-*' AND deleted=0 AND view_once=0
                        AND json_valid(meta) AND json_extract(meta,'$.digest')=?5 AND json_extract(meta,'$.localPath') IS NULL",
                        params![chat,ts,mine,kind,digest,path.to_str().ok_or(Invalid)?])?;
                    continue;
                }
                let meta = serde_json::json!({"localExport":true,"digest":digest,"localPath":path,"fileName":file,"mimetype":mime,"fileLength":attr.len(),
                    "seconds":attachment["seconds"].as_u64().unwrap_or(0),"caption":attachment["caption"].as_str().unwrap_or("")});
                let n=tx.execute("INSERT INTO messages(id,chat_id,ts,from_me,body,status,kind,meta) VALUES(?1,?2,?3,?4,?5,?6,?7,?8)
                    ON CONFLICT(id) DO NOTHING",params![id,chat,ts,mine,body,if mine{"local"}else{"read"},kind,meta.to_string()])?;
                if n > 0 {
                    tx.execute("INSERT INTO chats(jid,last_message,ts) VALUES (?1,?2,?3) ON CONFLICT(jid) DO UPDATE SET last_message=excluded.last_message,ts=excluded.ts WHERE excluded.ts>=chats.ts",params![chat,body,ts])?;
                    added += n;
                }
                continue;
            }
            let existing: i64 = tx.query_row(
                "SELECT count(*) FROM messages WHERE chat_id=?1
                AND ts>=?2 AND ts<?2+60000 AND from_me=?3 AND body=?4 AND kind='text'",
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
    fn voice_export_reconciles_real_id_without_dropping_file() {
        let db = Store::open(":memory:").unwrap();
        let mut creds = crate::creds::Creds::generate();
        creds.bind_me("987654321:2@s.whatsapp.net", "", "");
        creds.registered = true;
        db.save_pref("creds", &serde_json::to_string(&creds).unwrap())
            .unwrap();
        let root = std::env::temp_dir().join(format!(
            "exwa-import-{}",
            crate::pipeline::generate_message_id()
        ));
        let dir = root.join("recovered");
        std::fs::create_dir_all(&dir).unwrap();
        let digest = format!("{:x}", Sha256::digest(b"test"));
        std::fs::write(dir.join(format!("{digest}.opus")), b"test").unwrap();
        let mut p = json!({"owner":"987654321","chat":J,"rows":[{"ts":60000,"mine":false,"body":"Voice message","occurrence":1,
            "attachment":{"kind":"ptt","ext":"opus","name":"PTT-1.opus","mime":"audio/ogg","digest":digest}}]});
        assert_eq!(db.import_rows(&p, 70000, root.to_str()).unwrap(), 1);
        assert_eq!(db.import_rows(&p, 70000, root.to_str()).unwrap(), 0);
        let (mut m, c) = example();
        m.kind = "ptt".into();
        m.meta = json!({"digest":digest}).to_string();
        db.commit_inbox(&m, &c).unwrap();
        assert!(db
            .message_by_id("real")
            .unwrap()
            .unwrap()
            .meta
            .contains("localPath"));
        assert_eq!(
            db.conn
                .query_row("SELECT count(*) FROM messages", [], |r| r.get::<_, i64>(0))
                .unwrap(),
            1
        );
        p["rows"][0]["attachment"]["ext"] = json!("../path");
        assert!(db.import_rows(&p, 70000, root.to_str()).is_err());
        std::fs::remove_dir_all(root).unwrap();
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

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Anchor {
    pub chat: String,
    pub id: String,
    pub mine: bool,
    pub ts: i64,
}

impl Store {
    // A timestamp alone is not a cursor. Anchor just after the newest missing
    // record so WhatsApp can page backwards across the gap. No synthetic keys.
    pub(crate) fn recovery_windows(&self, now: i64) -> rusqlite::Result<Vec<Anchor>> {
        let mut stmt=self.conn.prepare("WITH gaps AS (
            SELECT chat_id,max(ts) last FROM messages WHERE id GLOB 'local-export-*'
            AND ts>=?1 AND deleted=0 AND view_once=0 GROUP BY chat_id)
            SELECT m.chat_id,m.id,m.from_me,m.ts FROM gaps g JOIN messages m ON m.rowid=(
                SELECT x.rowid FROM messages x WHERE x.chat_id=g.chat_id AND x.ts>=g.last+60000
                AND x.id NOT GLOB 'local-*' AND x.id NOT GLOB 'outbox-*'
                AND x.deleted=0 AND x.view_once=0 AND x.kind IN ('text','image','video','ptt','audio','document','sticker')
                AND length(x.id) BETWEEN 8 AND 128 ORDER BY x.ts,x.rowid LIMIT 1)
            ORDER BY g.last DESC LIMIT 100")?;
        let rows = stmt.query_map([now - 31 * 86400000], |r| {
            Ok(Anchor {
                chat: r.get(0)?,
                id: r.get(1)?,
                mine: r.get(2)?,
                ts: r.get(3)?,
            })
        })?;
        rows.collect()
    }
}
#[test]
fn recovery_needs_a_genuine_later_cursor() {
    let db = Store::open(":memory:").unwrap();
    let insert = |id: &str, ts: i64| {
        db.conn.execute("INSERT INTO messages(id,chat_id,ts,body) VALUES(?1,'123456789@s.whatsapp.net',?2,'demo')",params![id,ts]).unwrap()
    };
    insert("local-export-1", 120000);
    insert("old-original", 110000);
    insert("local-export-2", 180000);
    assert!(db.recovery_windows(190000).unwrap().is_empty());
    insert("real-original", 245000);
    insert("next-original", 250000);
    let cursors = db.recovery_windows(260000).unwrap();
    assert_eq!(cursors.len(), 1);
    assert_eq!(cursors[0].id, "real-original");
}
