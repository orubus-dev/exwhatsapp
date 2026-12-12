//! SQLite session store. Lives inside app-private storage; nothing leaves
//! the device.

use crate::proto;
use rusqlite::{params, Connection};
use std::sync::atomic::{AtomicU64, Ordering};

pub struct Store {
    conn: Connection,
    msg_counter: AtomicU64,
}

#[derive(Debug, Clone)]
pub struct ChatRow {
    pub jid: String,
    pub name: String,
    pub last_message: String,
    pub ts: i64,
    pub unread: i64,
    pub muted: bool,
    pub pinned: bool,
    pub archived: bool,
}

#[derive(Debug, Clone)]
pub struct MessageRow {
    pub id: String,
    pub chat_id: String,
    pub from_me: bool,
    pub ts: i64,
    pub body: String,
    pub kind: String,
    pub deleted: bool,
    pub view_once: bool,
    pub status: String,
}

impl Store {
    pub fn open(path: &str) -> Result<Self, rusqlite::Error> {
        let conn = Connection::open(path)?;
        conn.pragma_update(None, "journal_mode", "WAL")?;
        conn.pragma_update(None, "synchronous", "NORMAL")?;
        conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS chats (
                jid TEXT PRIMARY KEY,
                name TEXT NOT NULL DEFAULT '',
                last_message TEXT NOT NULL DEFAULT '',
                ts INTEGER NOT NULL DEFAULT 0,
                unread INTEGER NOT NULL DEFAULT 0,
                muted INTEGER NOT NULL DEFAULT 0,
                pinned INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS messages (
                id TEXT PRIMARY KEY,
                chat_id TEXT NOT NULL,
                from_me INTEGER NOT NULL DEFAULT 0,
                ts INTEGER NOT NULL,
                body TEXT NOT NULL DEFAULT '',
                kind TEXT NOT NULL DEFAULT 'text',
                deleted INTEGER NOT NULL DEFAULT 0,
                view_once INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'sent'
            );
            CREATE INDEX IF NOT EXISTS idx_messages_chat ON messages(chat_id, ts);
            CREATE TABLE IF NOT EXISTS prefs (k TEXT PRIMARY KEY, v TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS identity (k INTEGER PRIMARY KEY CHECK (k = 1), data BLOB NOT NULL);
            CREATE TABLE IF NOT EXISTS sessions (jid TEXT PRIMARY KEY, data BLOB NOT NULL);",
        )?;
        Ok(Store {
            conn,
            msg_counter: AtomicU64::new(1),
        })
    }

    pub fn load_identity(&self) -> Result<Vec<u8>, rusqlite::Error> {
        let mut stmt = self.conn.prepare("SELECT data FROM identity WHERE k = 1")?;
        stmt.query_row([], |row| row.get::<_, Vec<u8>>(0))
    }

    pub fn save_identity(&self, data: &[u8]) -> Result<(), rusqlite::Error> {
        self.conn.execute(
            "INSERT INTO identity (k, data) VALUES (1, ?1)
             ON CONFLICT(k) DO UPDATE SET data = ?1",
            params![data],
        )?;
        Ok(())
    }

    pub fn load_privacy(&self) -> Result<crate::PrivacyFlags, rusqlite::Error> {
        let mut flags = crate::PrivacyFlags::default();
        let mut stmt = self.conn.prepare("SELECT k, v FROM prefs")?;
        let mut rows = stmt.query([])?;
        while let Some(row) = rows.next()? {
            let k: String = row.get(0)?;
            let v: String = row.get(1)?;
            let b = v == "1";
            match k.as_str() {
                "anti_delete" => flags.anti_delete = b,
                "view_once" => flags.view_once = b,
                "hide_read_receipts" => flags.hide_read_receipts = b,
                "ghost_last_seen" => flags.ghost_last_seen = b,
                "status_bypass" => flags.status_bypass = b,
                "sticker_sound" => flags.sticker_sound = b,
                _ => {}
            }
        }
        Ok(flags)
    }

    pub fn save_privacy(&self, flags: &crate::PrivacyFlags) -> Result<(), rusqlite::Error> {
        for (k, v) in [
            ("anti_delete", flags.anti_delete),
            ("view_once", flags.view_once),
            ("hide_read_receipts", flags.hide_read_receipts),
            ("ghost_last_seen", flags.ghost_last_seen),
            ("status_bypass", flags.status_bypass),
            ("sticker_sound", flags.sticker_sound),
        ] {
            self.conn.execute(
                "INSERT INTO prefs (k, v) VALUES (?1, ?2)
                 ON CONFLICT(k) DO UPDATE SET v = ?2",
                params![k, if v { "1" } else { "0" }],
            )?;
        }
        Ok(())
    }

    pub fn upsert_chat(&self, chat: &ChatRow) -> Result<(), rusqlite::Error> {
        self.conn.execute(
            "INSERT INTO chats (jid, name, last_message, ts, unread, muted, pinned, archived)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
             ON CONFLICT(jid) DO UPDATE SET
               name = ?2, last_message = ?3, ts = ?4, unread = ?5, muted = ?6, pinned = ?7, archived = ?8",
            params![
                chat.jid,
                chat.name,
                chat.last_message,
                chat.ts,
                chat.unread,
                chat.muted as i64,
                chat.pinned as i64,
                chat.archived as i64
            ],
        )?;
        Ok(())
    }

    pub fn list_chats(&self, limit: i64) -> Result<Vec<ChatRow>, rusqlite::Error> {
        let mut stmt = self.conn.prepare(
            "SELECT jid, name, last_message, ts, unread, muted, pinned, archived
             FROM chats ORDER BY pinned DESC, ts DESC LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit], |row| {
            Ok(ChatRow {
                jid: row.get(0)?,
                name: row.get(1)?,
                last_message: row.get(2)?,
                ts: row.get(3)?,
                unread: row.get(4)?,
                muted: row.get::<_, i64>(5)? != 0,
                pinned: row.get::<_, i64>(6)? != 0,
                archived: row.get::<_, i64>(7)? != 0,
            })
        })?;
        rows.collect()
    }

    pub fn insert_message(&self, m: &MessageRow) -> Result<(), rusqlite::Error> {
        self.conn.execute(
            "INSERT OR REPLACE INTO messages
             (id, chat_id, from_me, ts, body, kind, deleted, view_once, status)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
            params![
                m.id,
                m.chat_id,
                m.from_me as i64,
                m.ts,
                m.body,
                m.kind,
                m.deleted as i64,
                m.view_once as i64,
                m.status
            ],
        )?;
        Ok(())
    }

    pub fn recent_messages(&self, chat_id: &str, limit: i64) -> Result<Vec<MessageRow>, rusqlite::Error> {
        let mut stmt = self.conn.prepare(
            "SELECT id, chat_id, from_me, ts, body, kind, deleted, view_once, status
             FROM messages WHERE chat_id = ?1 ORDER BY ts DESC LIMIT ?2",
        )?;
        let rows = stmt.query_map(params![chat_id, limit], |row| {
            Ok(MessageRow {
                id: row.get(0)?,
                chat_id: row.get(1)?,
                from_me: row.get::<_, i64>(2)? != 0,
                ts: row.get(3)?,
                body: row.get(4)?,
                kind: row.get(5)?,
                deleted: row.get::<_, i64>(6)? != 0,
                view_once: row.get::<_, i64>(7)? != 0,
                status: row.get(8)?,
            })
        })?;
        let mut out: Vec<MessageRow> = rows.collect::<Result<_, _>>()?;
        out.reverse();
        Ok(out)
    }

    pub fn set_message_deleted(&self, id: &str, original: &str) -> Result<bool, rusqlite::Error> {
        let changed = self.conn.execute(
            "UPDATE messages SET deleted = 1, body = ?2 WHERE id = ?1",
            params![id, original],
        )?;
        Ok(changed > 0)
    }

    pub fn new_message_id(&self) -> String {
        let n = self.msg_counter.fetch_add(1, Ordering::SeqCst);
        let ts = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis())
            .unwrap_or(0);
        format!("EXWA-{ts}-{n}")
    }

    pub fn save_pref(&self, key: &str, value: &str) -> Result<(), rusqlite::Error> {
        self.conn.execute(
            "INSERT INTO prefs (k, v) VALUES (?1, ?2)
             ON CONFLICT(k) DO UPDATE SET v = ?2",
            params![key, value],
        )?;
        Ok(())
    }

    pub fn load_pref(&self, key: &str) -> Result<String, rusqlite::Error> {
        let mut stmt = self.conn.prepare("SELECT v FROM prefs WHERE k = ?1")?;
        stmt.query_row(params![key], |row| row.get::<_, String>(0))
    }
}

impl From<&ChatRow> for serde_json::Value {
    fn from(c: &ChatRow) -> Self {
        serde_json::json!({
            "id": c.jid,
            "name": c.name,
            "lastMessage": c.last_message,
            "ts": c.ts,
            "unread": c.unread,
            "muted": c.muted,
            "pinned": c.pinned,
            "archived": c.archived,
        })
    }
}

impl From<&MessageRow> for serde_json::Value {
    fn from(m: &MessageRow) -> Self {
        serde_json::json!({
            "id": m.id,
            "chatId": m.chat_id,
            "fromMe": m.from_me,
            "ts": m.ts,
            "body": m.body,
            "kind": m.kind,
            "deleted": m.deleted,
            "viewOnce": m.view_once,
            "status": m.status,
        })
    }
}

impl From<&MessageRow> for proto::WebMessageInfo {
    fn from(m: &MessageRow) -> Self {
        proto::WebMessageInfo {
            key: Some(proto::MessageKey {
                remote_jid: Some(m.chat_id.clone()),
                from_me: Some(m.from_me),
                id: Some(m.id.clone()),
            }),
            message: Some(proto::Message {
                conversation: Some(proto::Conversation { text: Some(m.body.clone()) }),
                ..Default::default()
            }),
            timestamp: Some(m.ts.max(0) as u64),
            status: Some(m.status.clone()),
        }
    }
}
