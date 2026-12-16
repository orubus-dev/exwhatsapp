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
    pub favorite: bool,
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
    pub meta: String,     // JSON: media info, quoted, call meta, statuses...
    pub sender: String,   // author jid (group participant / peer)
    pub edited: bool,
    pub reactions: String,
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
        // 0.2.0 upgrades: chat/message metadata the real client needs
        let _ = conn.execute_batch(
            "ALTER TABLE chats ADD COLUMN favorite INTEGER NOT NULL DEFAULT 0;
             ALTER TABLE chats ADD COLUMN draft TEXT NOT NULL DEFAULT '';
             ALTER TABLE chats ADD COLUMN ephemeral INTEGER NOT NULL DEFAULT 0;
             ALTER TABLE messages ADD COLUMN meta TEXT NOT NULL DEFAULT '';
             ALTER TABLE messages ADD COLUMN sender TEXT NOT NULL DEFAULT '';
             ALTER TABLE messages ADD COLUMN edited INTEGER NOT NULL DEFAULT 0;
             ALTER TABLE messages ADD COLUMN reactions TEXT NOT NULL DEFAULT '';",
        );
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

    /// Set chat flags without touching content (pin/archive/mute/favorite).
    pub fn set_chat_flags(
        &self,
        jid: &str,
        muted: Option<bool>,
        pinned: Option<bool>,
        archived: Option<bool>,
        favorite: Option<bool>,
    ) -> Result<(), rusqlite::Error> {
        // ensure the row exists first (flags on a fresh chat)
        self.conn.execute(
            "INSERT OR IGNORE INTO chats (jid) VALUES (?1)",
            params![jid],
        )?;
        if let Some(v) = muted {
            self.conn.execute(
                "UPDATE chats SET muted = ?2 WHERE jid = ?1",
                params![jid, v as i64],
            )?;
        }
        if let Some(v) = pinned {
            self.conn.execute(
                "UPDATE chats SET pinned = ?2 WHERE jid = ?1",
                params![jid, v as i64],
            )?;
        }
        if let Some(v) = archived {
            self.conn.execute(
                "UPDATE chats SET archived = ?2 WHERE jid = ?1",
                params![jid, v as i64],
            )?;
        }
        if let Some(v) = favorite {
            self.conn.execute(
                "UPDATE chats SET favorite = ?2 WHERE jid = ?1",
                params![jid, v as i64],
            )?;
        }
        Ok(())
    }

    pub fn clear_chat(&self, jid: &str) -> Result<(), rusqlite::Error> {
        self.conn
            .execute("DELETE FROM messages WHERE chat_id = ?1", params![jid])?;
        self.conn.execute(
            "UPDATE chats SET last_message = '', unread = 0 WHERE jid = ?1",
            params![jid],
        )?;
        Ok(())
    }

    pub fn set_chat_draft(&self, jid: &str, draft: &str) -> Result<(), rusqlite::Error> {
        self.conn.execute(
            "INSERT OR IGNORE INTO chats (jid) VALUES (?1)",
            params![jid],
        )?;
        self.conn.execute(
            "UPDATE chats SET draft = ?2 WHERE jid = ?1",
            params![jid, draft],
        )?;
        Ok(())
    }

    pub fn list_chats(&self, limit: i64) -> Result<Vec<ChatRow>, rusqlite::Error> {
        let mut stmt = self.conn.prepare(
            "SELECT jid, name, last_message, ts, unread, muted, pinned, archived, favorite
             FROM chats ORDER BY pinned DESC, ts DESC LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit], Self::map_chat)?;
        rows.collect()
    }

    fn map_chat(row: &rusqlite::Row) -> rusqlite::Result<ChatRow> {
        Ok(ChatRow {
            jid: row.get(0)?,
            name: row.get(1)?,
            last_message: row.get(2)?,
            ts: row.get(3)?,
            unread: row.get(4)?,
            muted: row.get::<_, i64>(5)? != 0,
            pinned: row.get::<_, i64>(6)? != 0,
            archived: row.get::<_, i64>(7)? != 0,
            favorite: row.get::<_, i64>(8).unwrap_or(0) != 0,
        })
    }

    /// Single chat row (None when absent).
    pub fn list_chat_row(&self, jid: &str) -> Option<ChatRow> {
        let mut stmt = self
            .conn
            .prepare(
                "SELECT jid, name, last_message, ts, unread, muted, pinned, archived, favorite
                 FROM chats WHERE jid = ?1",
            )
            .ok()?;
        stmt.query_row(params![jid], Self::map_chat).ok()
    }

    pub fn bump_unread(&self, jid: &str) -> Result<(), rusqlite::Error> {
        self.conn.execute(
            "UPDATE chats SET unread = unread + 1 WHERE jid = ?1",
            params![jid],
        )?;
        Ok(())
    }

    pub fn mark_chat_read(&self, jid: &str) -> Result<(), rusqlite::Error> {
        self.conn.execute(
            "UPDATE chats SET unread = 0 WHERE jid = ?1",
            params![jid],
        )?;
        Ok(())
    }

    pub fn update_message_meta(&self, id: &str, meta: &str) -> Result<(), rusqlite::Error> {
        self.conn.execute(
            "UPDATE messages SET meta = ?2 WHERE id = ?1",
            params![id, meta],
        )?;
        Ok(())
    }

    /// Append a reaction (author:emoji), deduped per author.
    pub fn add_reaction(&self, id: &str, author: &str, emoji: &str) -> Result<(), rusqlite::Error> {
        let current: String = self
            .conn
            .query_row("SELECT reactions FROM messages WHERE id = ?1", params![id], |r| {
                r.get::<_, String>(0)
            })
            .unwrap_or_default();
        let mut list: Vec<(String, String)> = current
            .split('\n')
            .filter(|s| !s.is_empty())
            .map(|s| {
                let mut it = s.splitn(2, ':');
                (
                    it.next().unwrap_or("").to_string(),
                    it.next().unwrap_or("").to_string(),
                )
            })
            .collect();
        if emoji.is_empty() {
            list.retain(|(a, _)| a != author);
        } else {
            match list.iter_mut().find(|(a, _)| a == author) {
                Some(entry) => entry.1 = emoji.to_string(),
                None => list.push((author.to_string(), emoji.to_string())),
            }
        }
        let joined = list
            .iter()
            .map(|(a, e)| format!("{a}:{e}"))
            .collect::<Vec<_>>()
            .join("\n");
        self.conn
            .execute("UPDATE messages SET reactions = ?2 WHERE id = ?1", params![id, joined])?;
        Ok(())
    }

    pub fn delete_pref(&self, key: &str) -> Result<(), rusqlite::Error> {
        self.conn.execute("DELETE FROM prefs WHERE k = ?1", params![key])?;
        Ok(())
    }

    pub fn insert_message(&self, m: &MessageRow) -> Result<(), rusqlite::Error> {
        self.conn.execute(
            "INSERT OR REPLACE INTO messages
             (id, chat_id, from_me, ts, body, kind, deleted, view_once, status, meta, sender, edited, reactions)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
             ON CONFLICT(id) DO UPDATE SET
               body = ?5, kind = ?6, deleted = ?7, view_once = ?8, status = ?9,
               meta = ?10, sender = ?11, edited = ?12, reactions = ?13",
            params![
                m.id,
                m.chat_id,
                m.from_me as i64,
                m.ts,
                m.body,
                m.kind,
                m.deleted as i64,
                m.view_once as i64,
                m.status,
                m.meta,
                m.sender,
                m.edited as i64,
                m.reactions,
            ],
        )?;
        Ok(())
    }

    /// Search messages by substring across chats.
    pub fn search_messages(&self, query: &str, limit: i64) -> Result<Vec<MessageRow>, rusqlite::Error> {
        let mut stmt = self.conn.prepare(
            "SELECT id, chat_id, from_me, ts, body, kind, deleted, view_once, status, meta, sender, edited, reactions
             FROM messages WHERE body LIKE ?1 ORDER BY ts DESC LIMIT ?2",
        )?;
        let like = format!("%{}%", query);
        let rows = stmt.query_map(params![like, limit], Self::map_message)?;
        rows.collect()
    }

    fn map_message(row: &rusqlite::Row) -> rusqlite::Result<MessageRow> {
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
            meta: row.get(9)?,
            sender: row.get(10)?,
            edited: row.get::<_, i64>(11)? != 0,
            reactions: row.get(12)?,
        })
    }

    fn map_message_9(row: &rusqlite::Row) -> rusqlite::Result<MessageRow> {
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
            meta: String::new(),
            sender: String::new(),
            edited: false,
            reactions: String::new(),
        })
    }

    /// Message rows of a kind across chats (call log, statuses...).
    pub fn messages_of_kind(&self, kind: &str, limit: i64) -> Result<Vec<MessageRow>, rusqlite::Error> {
        let mut stmt = self.conn.prepare(
            "SELECT id, chat_id, from_me, ts, body, kind, deleted, view_once, status, meta, sender, edited, reactions
             FROM messages WHERE kind = ?1 ORDER BY ts DESC LIMIT ?2",
        )?;
        let rows = stmt.query_map(params![kind, limit], Self::map_message)?;
        rows.collect()
    }

    pub fn message_by_id(&self, id: &str) -> Result<Option<MessageRow>, rusqlite::Error> {
        let mut stmt = self.conn.prepare(
            "SELECT id, chat_id, from_me, ts, body, kind, deleted, view_once, status, meta, sender, edited, reactions
             FROM messages WHERE id = ?1",
        )?;
        let mut rows = stmt.query_map(params![id], Self::map_message)?;
        rows.next().transpose()
    }

    pub fn set_message_body(&self, id: &str, body: &str, edited: bool) -> Result<bool, rusqlite::Error> {
        let changed = self.conn.execute(
            "UPDATE messages SET body = ?2, edited = ?3 WHERE id = ?1",
            params![id, body, edited as i64],
        )?;
        Ok(changed > 0)
    }

    pub fn set_message_status(&self, id: &str, status: &str) -> Result<bool, rusqlite::Error> {
        let changed = self.conn.execute(
            "UPDATE messages SET status = ?2 WHERE id = ?1",
            params![id, status],
        )?;
        Ok(changed > 0)
    }

    pub fn delete_message(&self, id: &str) -> Result<bool, rusqlite::Error> {
        let changed = self
            .conn
            .execute("DELETE FROM messages WHERE id = ?1", params![id])?;
        Ok(changed > 0)
    }

    pub fn recent_messages(&self, chat_id: &str, limit: i64) -> Result<Vec<MessageRow>, rusqlite::Error> {
        let mut stmt = self.conn.prepare(
            "SELECT id, chat_id, from_me, ts, body, kind, deleted, view_once, status, meta, sender, edited, reactions
             FROM messages WHERE chat_id = ?1 ORDER BY ts DESC LIMIT ?2",
        )?;
        let rows = stmt.query_map(params![chat_id, limit], Self::map_message)?;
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
            "favorite": c.favorite,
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
            "meta": m.meta,
            "sender": m.sender,
            "edited": m.edited,
            "reactions": m.reactions,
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
                participant: None,
            }),
            message: Some(proto::Message {
                conversation: Some(m.body.clone()),
                ..Default::default()
            }),
            message_timestamp: Some(m.ts.max(0) as u64),
            ..Default::default()
        }
    }
}
