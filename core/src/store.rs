//! SQLite session store. Lives inside app-private storage; nothing leaves
//! the device.

pub(crate) mod inbox;
use crate::proto;
use rusqlite::{params, Connection};
use std::sync::atomic::{AtomicU64, Ordering};

pub struct Store {
    conn: Connection,
    // Only locally submitted IDs may accumulate early receipts. Never
    // persist this transient cache or infer delivery from server ACKs.
    submitting: std::collections::VecDeque<(String, &'static str)>,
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

pub fn advances(current:&str,next:&str)->bool {
    let rank=|s:&str| match s { "played"=>4,"read"=>3,"delivered"=>2,"sent"=>1,_=>0 };
    rank(next)>rank(current)
}

impl Store {
    pub fn open(path: &str) -> Result<Self, rusqlite::Error> {
        let conn = Connection::open(path)?;
        conn.pragma_update(None, "journal_mode", "WAL")?;
        // A successful commit must be durable before its associated network send.
        conn.pragma_update(None, "synchronous", "FULL")?;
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
            CREATE TABLE IF NOT EXISTS status_views (
                post TEXT NOT NULL, viewer TEXT NOT NULL, seen INTEGER NOT NULL,
                PRIMARY KEY(post,viewer)) WITHOUT ROWID;
            CREATE TRIGGER IF NOT EXISTS clear_status_views AFTER DELETE ON messages
                WHEN OLD.chat_id='status@broadcast' BEGIN DELETE FROM status_views WHERE post=OLD.id; END;
            CREATE TRIGGER IF NOT EXISTS revoke_status_views AFTER UPDATE OF deleted ON messages
                WHEN NEW.deleted<>0 AND NEW.chat_id='status@broadcast' BEGIN DELETE FROM status_views WHERE post=NEW.id; END;
            DELETE FROM status_views WHERE post NOT IN (SELECT id FROM messages WHERE chat_id='status@broadcast' AND ts>(strftime('%s','now')-86400)*1000);
            CREATE TABLE IF NOT EXISTS message_timers(id TEXT PRIMARY KEY, chat TEXT NOT NULL, due INTEGER NOT NULL);
            CREATE INDEX IF NOT EXISTS timers_due ON message_timers(due);
            CREATE TRIGGER IF NOT EXISTS drop_timer AFTER DELETE ON messages BEGIN DELETE FROM message_timers WHERE id=OLD.id; END;
            CREATE TABLE IF NOT EXISTS sync_queue(owner TEXT NOT NULL, chunk TEXT NOT NULL, payload BLOB NOT NULL, PRIMARY KEY(owner,chunk));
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
        conn.execute_batch("CREATE TABLE IF NOT EXISTS pending_photos (
             id TEXT PRIMARY KEY, path TEXT NOT NULL, media_key BLOB NOT NULL, digest BLOB NOT NULL, expires INTEGER NOT NULL);
             DELETE FROM pending_photos WHERE expires<=strftime('%s','now')*1000;
             CREATE TRIGGER IF NOT EXISTS drop_pending_photo AFTER DELETE ON messages WHEN OLD.view_once<>0
                BEGIN DELETE FROM pending_photos WHERE id=OLD.id; END;
             CREATE TRIGGER IF NOT EXISTS revoke_pending_photo AFTER UPDATE OF deleted ON messages WHEN NEW.deleted<>0
                BEGIN DELETE FROM pending_photos WHERE id=NEW.id; END;
             CREATE TABLE IF NOT EXISTS edit_history (
             seq INTEGER PRIMARY KEY, mid TEXT NOT NULL, chat TEXT NOT NULL, body TEXT NOT NULL,
             since_ms INTEGER NOT NULL, until_ms INTEGER NOT NULL);
             CREATE INDEX IF NOT EXISTS edits_by_message ON edit_history(mid,chat,seq);
             CREATE TRIGGER IF NOT EXISTS capture_edit BEFORE UPDATE OF body ON messages
             WHEN NEW.edited=1 AND OLD.body<>NEW.body AND OLD.deleted=0 AND NEW.deleted=0
               AND OLD.view_once=0 AND NEW.view_once=0 AND OLD.kind='text' AND OLD.chat_id<>'status@broadcast'
             BEGIN INSERT INTO edit_history(mid,chat,body,since_ms,until_ms)
               VALUES(OLD.id,OLD.chat_id,OLD.body,COALESCE((SELECT until_ms FROM edit_history
               WHERE mid=OLD.id AND chat=OLD.chat_id ORDER BY seq DESC LIMIT 1),OLD.ts),
               CAST((julianday('now')-2440587.5)*86400000 AS INTEGER)); END;
             CREATE TRIGGER IF NOT EXISTS forget_edits AFTER DELETE ON messages
             BEGIN DELETE FROM edit_history WHERE mid=OLD.id; END;
             CREATE TRIGGER IF NOT EXISTS forget_revoked_edits AFTER UPDATE OF deleted,view_once ON messages
             WHEN NEW.deleted<>0 OR NEW.view_once<>0 BEGIN DELETE FROM edit_history WHERE mid=OLD.id; END;")?;
        // A revoke can only target the actual audience of an acknowledged post.
        conn.execute_batch("CREATE TABLE IF NOT EXISTS status_targets (
            post TEXT PRIMARY KEY, owner TEXT NOT NULL, expiry INTEGER NOT NULL, recipients TEXT NOT NULL);
            CREATE TRIGGER IF NOT EXISTS forget_status_targets AFTER DELETE ON messages
            WHEN OLD.chat_id='status@broadcast' BEGIN DELETE FROM status_targets WHERE post=OLD.id; END;
            CREATE TRIGGER IF NOT EXISTS revoke_status_targets AFTER UPDATE OF deleted ON messages
            WHEN NEW.chat_id='status@broadcast' AND NEW.deleted<>0
            BEGIN DELETE FROM status_targets WHERE post=NEW.id; END;")?;
        conn.execute("DELETE FROM status_targets WHERE expiry<=?1", [crate::pipeline::now_millis()])?;
        Ok(Store {
            conn,
            submitting: Default::default(),
            msg_counter: AtomicU64::new(1),
        })
    }

    pub(crate) fn save_status_targets(&self,id:&str,owner:&str,ts:i64,targets:&[String])->rusqlite::Result<()> {
        self.conn.execute("DELETE FROM status_targets WHERE expiry<=?1",[ts])?;
        self.conn.execute("INSERT OR REPLACE INTO status_targets(post,owner,expiry,recipients)
            SELECT id,?2,?3,?4 FROM messages WHERE id=?1 AND chat_id='status@broadcast'
            AND kind='status' AND from_me=1 AND deleted=0 AND view_once=0 AND ts=?5",
            params![id,owner,ts.saturating_add(86400000),serde_json::json!(targets).to_string(),ts])?;
        Ok(())
    }

    pub(crate) fn status_targets(&self,id:&str,owner:&str,now:i64)->Option<Vec<String>> {
        let raw:String=self.conn.query_row("SELECT t.recipients FROM status_targets t
            JOIN messages m ON m.id=t.post WHERE t.post=?1 AND t.owner=?2 AND t.expiry>?3
            AND m.ts<=?3 AND m.ts+86400000=t.expiry AND m.chat_id='status@broadcast'
            AND m.kind='status' AND m.from_me=1 AND m.deleted=0 AND m.view_once=0",
            params![id,owner,now],|r|r.get(0)).ok()?;
        serde_json::from_str(&raw).ok()
    }

    pub(crate) fn record_view(&self,id:&str,who:&str,seconds:u64,now:i64)->rusqlite::Result<bool>{
        let Some(seen)=seconds.checked_mul(1000).and_then(|v|i64::try_from(v).ok()) else{return Ok(false)};
        let viewer=crate::pipeline::strip_device(who);
        if !crate::session::presence_address(&viewer) || seen<=0 || seen>now+60_000 {return Ok(false)}
        Ok(self.conn.execute("INSERT INTO status_views(post,viewer,seen)
            SELECT id,?2,?3 FROM messages WHERE id=?1 AND kind='status' AND chat_id='status@broadcast'
            AND from_me=1 AND deleted=0 AND view_once=0 AND ts>?4-86400000 AND ts<=?3+60000
            AND ?3<ts+86400000 AND sender<>?2
            ON CONFLICT(post,viewer) DO UPDATE SET seen=excluded.seen WHERE excluded.seen<status_views.seen",
            params![id,viewer,seen,now])?!=0)
    }

    // A real authenticated delivery can supersede an empty, unplayed notice
    // exactly once, without replacing a tombstone or reviving consumed media.
    pub(crate) fn resolve_once_notice(&self, row: &MessageRow) -> rusqlite::Result<bool> {
        if row.kind!="view_once" || !row.view_once || row.deleted || row.from_me { return Ok(false); }
        Ok(self.conn.execute("UPDATE messages SET kind='view_once',meta=?4
            WHERE id=?1 AND chat_id=?2 AND sender=?3 AND kind='view_once_notice' AND from_me=0
            AND view_once=1 AND deleted=0 AND status<>'played' AND json_extract(meta,'$.opened') IS NOT 1",
            params![row.id,row.chat_id,row.sender,row.meta])?==1)
    }

    // Kept separate from chat history, search, quotes, previews, backups and exports.
    // Only live inbound photos can create a ticket. Never recreate it on history replay.
    pub(crate) fn pending_photo(&self,id:&str,path:&str,key:&[u8],hash:&[u8],expires:i64)->rusqlite::Result<()>{
        if key.len()==32 && hash.len()==32 && path.starts_with('/') && path.len()<=4096{
            self.conn.execute("INSERT OR IGNORE INTO pending_photos SELECT id,?2,?3,?4,?5 FROM messages
                WHERE id=?1 AND from_me=0 AND view_once=1 AND deleted=0 AND chat_id<>'status@broadcast'
                  AND kind='view_once' AND status<>'played' AND json_extract(meta,'$.opened') IS NOT 1",
                params![id,path,key,hash,expires])?;
        }
        Ok(())
    }
    pub(crate) fn photo_ticket(&self,chat:&str,id:&str,now:i64)->rusqlite::Result<(String,Vec<u8>,Vec<u8>)>{
        self.conn.query_row("SELECT p.path,p.media_key,p.digest FROM pending_photos p JOIN messages m ON p.id=m.id
            WHERE p.id=?1 AND m.chat_id=?2 AND p.expires>?3 AND m.view_once=1 AND m.deleted=0 AND m.from_me=0
              AND m.kind='view_once' AND m.status<>'played' AND json_extract(m.meta,'$.opened') IS NOT 1",
            params![id,chat,now],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?)))
    }
    pub(crate) fn consume_photo(&self,chat:&str,id:&str,now:i64)->rusqlite::Result<bool>{
        let tx=self.conn.unchecked_transaction()?;
        if tx.execute("DELETE FROM pending_photos WHERE id=?1 AND expires>?2",params![id,now])?!=1{return Ok(false)}
        if tx.execute("UPDATE messages SET meta='{\"opened\":true}' WHERE id=?1 AND chat_id=?2 AND view_once=1 AND deleted=0 AND from_me=0
            AND kind='view_once' AND status<>'played' AND json_extract(meta,'$.opened') IS NOT 1",params![id,chat])?!=1{return Ok(false)}
        tx.commit()?;
        Ok(true)
    }

    pub fn submitting(&mut self,id:&str) {
        if self.submitting.len()>=256 {self.submitting.pop_front();}
        self.submitting.push_back((id.to_owned(),"sent"));
    }

    pub fn early_receipt(&mut self,id:&str,status:&'static str) {
        if let Some((_,current))=self.submitting.iter_mut().find(|(key,_)|key==id) {
            if advances(current,status) { *current=status; }
        }
    }

    pub fn take_receipt(&mut self,id:&str)->&'static str {
        let Some(pos)=self.submitting.iter().position(|(key,_)|key==id) else {return "sent"};
        self.submitting.remove(pos).map(|(_,v)|v).unwrap_or("sent")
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
                "hide_recording" => flags.hide_recording = b,
                "hide_typing" => flags.hide_typing = b,
                "hide_played" => flags.hide_played = b,
                "anonymous_status" => flags.anonymous_status = b,
                "keep_status" => flags.keep_status = b,
                "view_once" => flags.view_once = b,
                "hide_read_receipts" => flags.hide_read_receipts = b,
                "receipt_chats" => flags.receipt_chats = serde_json::from_str(&v).unwrap_or(Some(Default::default())),
                "inactive_receipts" => flags.inactive_receipts = b,
                "ghost_last_seen" => flags.ghost_last_seen = b,
                "status_bypass" => flags.status_bypass = b,
                "sticker_sound" => flags.sticker_sound = b,
                _ => {}
            }
        }
        Ok(flags)
    }

    pub fn save_privacy(&self, flags: &crate::PrivacyFlags) -> Result<(), rusqlite::Error> {
        let tx = self.conn.unchecked_transaction()?;
        self.save_pref("receipt_chats", &serde_json::to_string(&flags.receipt_chats).unwrap())?;
        for (k, v) in [
            ("anti_delete", flags.anti_delete),
            ("hide_recording", flags.hide_recording),
            ("hide_typing", flags.hide_typing),
            ("hide_played", flags.hide_played),
            ("anonymous_status", flags.anonymous_status),
            ("keep_status", flags.keep_status),
            ("view_once", flags.view_once),
            ("hide_read_receipts", flags.hide_read_receipts),
            ("inactive_receipts", flags.inactive_receipts),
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
        tx.commit()
    }

    pub(crate) fn add_created_chat(&self, jid:&str, name:&str, ts:i64) -> rusqlite::Result<()> {
        self.conn.execute(
            "INSERT INTO chats (jid,name,ts) VALUES (?1,?2,?3) ON CONFLICT(jid) DO NOTHING",
            params![jid,name,ts],
        )?;
        Ok(())
    }

    pub(crate) fn enqueue_history(&self,owner:&str,key:&str,bytes:&[u8])->rusqlite::Result<()> {
        self.conn.execute("INSERT OR IGNORE INTO sync_queue VALUES(?,?,?)",params![owner,key,bytes])?;
        Ok(())
    }

    pub(crate) fn history_keys(&self,owner:&str)->rusqlite::Result<Vec<String>>{
        let mut q=self.conn.prepare("SELECT chunk FROM sync_queue WHERE owner=? ORDER BY rowid")?;
        let rows=q.query_map([owner],|r|r.get(0))?;
        rows.collect()
    }

    pub(crate) fn history_payload(&self,owner:&str,key:&str)->rusqlite::Result<Vec<u8>>{
        self.conn.query_row("SELECT payload FROM sync_queue WHERE owner=? AND chunk=?",params![owner,key],|r|r.get(0))
    }

    pub(crate) fn finish_history(&self,owner:&str,key:&str)->rusqlite::Result<()>{
        self.conn.execute("DELETE FROM sync_queue WHERE owner=? AND chunk=?",params![owner,key])?;
        Ok(())
    }

    pub(crate) fn merge_history_chat(&self,c:&ChatRow)->rusqlite::Result<()>{
        self.conn.execute("INSERT INTO chats(jid,name,last_message,ts,unread,muted,pinned,archived)
            VALUES (?,?,?,?,?,?,?,?) ON CONFLICT(jid) DO UPDATE SET
            name=CASE WHEN chats.name='' THEN excluded.name ELSE chats.name END,
            last_message=CASE WHEN excluded.ts>chats.ts THEN excluded.last_message ELSE chats.last_message END,
            ts=max(chats.ts,excluded.ts)",
            params![c.jid,c.name,c.last_message,c.ts,c.unread,c.muted,c.pinned,c.archived])?;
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

    /// Only rows in the current unread suffix can reduce the badge. Old synced
    /// history may also have status=sent. Deduplicate before changing any rows.
    pub fn read_visible(&self, jid: &str, ids: &[String]) -> rusqlite::Result<Vec<MessageRow>> {
        let tx = self.conn.unchecked_transaction()?;
        let mut pending = std::collections::HashSet::new();
        {
            let mut query = tx.prepare(
                "SELECT id FROM messages WHERE chat_id=?1 AND from_me=0
                 AND status NOT IN ('read','played')
                 AND (kind<>'text' OR trim(body,char(9,10,13,32,160))<>'' OR deleted<>0 OR view_once<>0)
                 ORDER BY ts DESC,rowid DESC LIMIT
                 (SELECT max(0,coalesce((SELECT unread FROM chats WHERE jid=?1),0)))"
            )?;
            for id in query.query_map([jid], |row| row.get::<_, String>(0))? {
                pending.insert(id?);
            }
        }
        let mut changed = Vec::new();
        let mut count = 0_i64;
        for id in ids {
            if let Some(m) = self.message_by_id(id)? {
                if m.from_me || m.chat_id != jid || matches!(m.status.as_str(), "read" | "played") {
                    continue;
                }
                self.set_message_status(id, "read")?;
                if pending.remove(id) { count += 1; }
                changed.push(m);
            }
        }
        if count > 0 {
            tx.execute("UPDATE chats SET unread=max(0,unread-?2) WHERE jid=?1",params![jid,count])?;
        }
        tx.commit()?;
        Ok(changed)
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
        // Only our own heart is visible on someone else's status. Replacing
        // that single slot also handles linked devices using PN vs LID.
        let current: String = self.conn.query_row(
            "SELECT CASE WHEN chat_id='status@broadcast' AND from_me=0 THEN '' ELSE reactions END
             FROM messages WHERE id=?1", params![id], |r| r.get(0)
        )?;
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
               body = ?5, kind = ?6, deleted = ?7, view_once = ?8,
               status = CASE WHEN messages.status='played' OR
                 (messages.status='read' AND ?9 IN ('sent','delivered')) OR
                 (messages.status='delivered' AND ?9='sent') THEN messages.status ELSE ?9 END,
               meta = ?10, sender = ?11, edited = ?12,
               reactions = CASE WHEN excluded.deleted=1 OR excluded.view_once=1 THEN ''
                 WHEN excluded.reactions='' THEN messages.reactions ELSE excluded.reactions END
             WHERE messages.deleted = 0 AND messages.chat_id = excluded.chat_id
               AND (messages.edited=0 OR excluded.edited=1 OR excluded.deleted=1)
               AND (messages.view_once=0 OR excluded.deleted=1)
               AND (excluded.body <> '' OR excluded.kind <> 'text' OR messages.body = '')",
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
        if m.meta.contains("expiration") && !m.view_once && !m.deleted && m.ts>0 {
            if let Some(sec)=serde_json::from_str::<serde_json::Value>(&m.meta).ok().and_then(|v|v["expiration"].as_i64()).filter(|v|matches!(v,86400|604800|7776000)){
                self.conn.execute("INSERT OR IGNORE INTO message_timers(id,chat,due)
                    SELECT id,chat_id,?3 FROM messages WHERE id=?1 AND chat_id=?2 AND ts=?4 AND deleted=0",
                    params![m.id,m.chat_id,m.ts.saturating_add(sec*1000),m.ts])?;
            }
        }
        Ok(())
    }

    pub fn expire(&mut self,now:i64)->Result<Vec<(String,String)>,rusqlite::Error>{
        let tx=self.conn.transaction()?;
        let ids={
            let mut stmt=tx.prepare("SELECT id,chat FROM message_timers WHERE due<=?1 LIMIT 512")?;
            let ids=stmt.query_map([now],|r|Ok((r.get::<_,String>(0)?,r.get::<_,String>(1)?)))?.collect::<Result<Vec<_>,_>>()?;
            ids
        };
        for (id,chat) in &ids {
            tx.execute("UPDATE chats SET last_message='' WHERE jid=?1 AND ts=(SELECT ts FROM messages WHERE id=?2 AND chat_id=?1)",params![chat,id])?;
            tx.execute("DELETE FROM messages WHERE id=?1 AND chat_id=?2",params![id,chat])?;
            tx.execute("DELETE FROM message_timers WHERE id=?1",[id])?;
        }
        tx.commit()?;
        Ok(ids)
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
    pub fn status_page(&self,now:i64,offset:i64) -> rusqlite::Result<Vec<MessageRow>> {
        let mut stmt=self.conn.prepare(
            "SELECT id,chat_id,from_me,ts,body,kind,deleted,view_once,status,meta,sender,edited,reactions
             FROM messages WHERE kind='status' AND chat_id='status@broadcast' AND view_once=0
             AND ts>?1 AND ts<=?2 ORDER BY ts DESC,rowid DESC LIMIT 64 OFFSET ?3")?;
        let rows=stmt.query_map(params![now-86400000,now,offset],Self::map_message)?;
        rows.collect()
    }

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
            "UPDATE messages SET body = ?2, edited = ?3 WHERE id = ?1 AND deleted = 0",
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

    pub fn discard_retained_status(&self, id:&str, timestamp:i64) -> rusqlite::Result<bool> {
        Ok(self.conn.execute("DELETE FROM messages WHERE id=?1 AND ts=?2 AND chat_id='status@broadcast'
            AND kind='status' AND deleted=1 AND view_once=0", params![id,timestamp])? == 1)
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

    /// Apply a remote revoke in a single statement. The local delete action
    /// still removes the row. Never retain view-once data or outgoing revokes.
    pub fn revoke_message(&self, chat: &str, id: &str, keep: bool) -> Result<bool, rusqlite::Error> {
        let changed = self.conn.execute(
            "UPDATE messages SET deleted = 1,
                body = CASE WHEN ?3 AND from_me=0 AND view_once=0 AND kind IN ('text','status','image','video','sticker','audio','ptt','document') THEN body ELSE '' END,
                meta = CASE WHEN ?3 AND from_me=0 AND view_once=0
                    AND kind IN ('image','video','sticker','audio','ptt','document') THEN meta ELSE '' END, reactions = ''
             WHERE id = ?1 AND chat_id = ?2 AND deleted = 0",
            params![id, chat, keep],
        )?;
        Ok(changed > 0)
    }

    pub fn contact_candidates(&self) -> rusqlite::Result<(Vec<String>,std::collections::BTreeSet<String>)> {
        let mut query=self.conn.prepare("SELECT substr(k,9) AS pn FROM prefs WHERE k LIKE 'contact:%@s.whatsapp.net'
            UNION SELECT jid FROM chats WHERE jid LIKE '%@s.whatsapp.net'")?;
        let numbers=query.query_map([],|r|r.get::<_,String>(0))?.filter_map(Result::ok).filter(|pn| {
            let raw=pn.split('@').next().unwrap_or("");
            (7..=15).contains(&raw.len()) && !raw.starts_with('0') && raw.bytes().all(|c|c.is_ascii_digit())
        }).collect();
        let mut ids=self.conn.prepare("SELECT jid FROM chats WHERE jid LIKE '%@lid' UNION
            SELECT DISTINCT sender FROM messages WHERE sender LIKE '%@lid'")?;
        let wanted=ids.query_map([],|r|r.get::<_,String>(0))?.filter_map(Result::ok)
            .map(|v|crate::pipeline::strip_device(&v))
            .filter(|v|self.load_pref(&format!("number:{v}")).is_err()).collect();
        Ok((numbers,wanted))
    }

    pub fn next_unused_prekey(&self) -> Result<u32,String> {
        self.conn.query_row("SELECT coalesce(max(cast(substr(k,8) AS integer)),0)+1
            FROM prefs WHERE k GLOB 'prekey:[0-9]*'",[],|row| row.get(0))
            .map_err(|_| "Prekey cursor".to_string())
    }

    pub(crate) fn peer_links(&self,id:&str)->(String,String) {
        if id.ends_with("@lid"){
            (id.into(),self.load_pref(&format!("number:{id}")).unwrap_or_default())
        }else{
            let lid=self.conn.query_row("SELECT substr(k,8) FROM prefs WHERE k LIKE 'number:%@lid' AND v=?1
                GROUP BY v HAVING count(*)=1",params![id],|r|r.get::<_,String>(0)).unwrap_or_default();
            (lid,id.into())
        }
    }

    pub fn existing_thread(&self, jid: &str) -> String {
        if self.list_chat_row(jid).is_some() { return jid.to_owned(); }
        let alternate = if jid.ends_with("@lid") {
            self.load_pref(&format!("number:{jid}")).ok()
        } else if jid.ends_with("@s.whatsapp.net") {
            self.conn.query_row(
                "SELECT substr(k,8) FROM prefs JOIN chats ON jid=substr(k,8)
                 WHERE k LIKE 'number:%@lid' AND v=?1 GROUP BY v HAVING count(*)=1",
                params![jid], |row| row.get::<_,String>(0)).ok()
        } else { None };
        alternate.filter(|a| self.list_chat_row(a).is_some()).unwrap_or_else(||jid.to_owned())
    }

    /// Only keep signed-in group metadata for participants already present
    /// in this account's local history. Do not build a directory of strangers.
    pub fn apply_group_info(&self, groups: &proto::Node) -> rusqlite::Result<usize> {
        let tx = self.conn.unchecked_transaction()?;
        let mut known = std::collections::HashSet::new();
        {
            let mut query = tx.prepare("SELECT jid FROM chats WHERE jid LIKE '%@lid'
                UNION SELECT DISTINCT sender FROM messages WHERE sender LIKE '%@lid'")?;
            for row in query.query_map([], |r| r.get::<_,String>(0))? {
                known.insert(crate::pipeline::strip_device(&row?));
            }
        }
        let mut matched = std::collections::HashSet::new();
        for group in groups.children().iter().filter(|x| x.tag == "group") {
            let Some(raw) = group.attr("id") else { continue };
            let jid = format!("{}@g.us",raw.trim_end_matches("@g.us"));
            if self.list_chat_row(&jid).is_none() { continue; }
            if let Some(subject) = group.attr("subject").filter(|s| !s.is_empty()) {
                tx.execute("UPDATE chats SET name=?2 WHERE jid=?1", params![jid,subject])?;
            }
            for entry in group.children().iter().filter(|x| x.tag == "participant") {
                let Some(id) = entry.attr("jid") else { continue };
                let (lid, number) = if id.ends_with("@lid") {
                    (id, entry.attr("phone_number").unwrap_or(""))
                } else { (entry.attr("lid").unwrap_or(""), id) };
                let key = crate::pipeline::strip_device(lid);
                if known.contains(&key) && self.remember_number(lid, number) {
                    matched.insert(key);
                }
            }
        }
        tx.commit()?;
        Ok(matched.len())
    }

    /// Only accept explicit pairings from the server or the linked phone.
    pub fn remember_number(&self, first: &str, second: &str) -> bool {
        let (lid, phone) = if first.ends_with("@lid") { (first, second) } else { (second, first) };
        let Some(user) = lid.strip_suffix("@lid") else { return false };
        let Some(digits) = phone.strip_suffix("@s.whatsapp.net") else { return false };
        let user = user.split(':').next().unwrap_or("");
        let digits = digits.split(':').next().unwrap_or("");
        if !(1..=20).contains(&user.len()) || !(7..=15).contains(&digits.len()) ||
            digits.starts_with('0') || !user.bytes().chain(digits.bytes()).all(|x| x.is_ascii_digit()) {
            return false;
        }
        self.save_pref(&format!("number:{user}@lid"), &format!("{digits}@s.whatsapp.net")).is_ok()
    }

    #[cfg(feature="native-calls")]
    pub(crate) fn call_lid(&self,phone:&str)->Option<String>{
        // Ambiguous aliases require a new server lookup.
        let mut st=self.conn.prepare("SELECT substr(k,8) FROM prefs WHERE k LIKE 'number:%@lid' AND v=? LIMIT 2").ok()?;
        let mut rows=st.query([phone]).ok()?;
        let first=rows.next().ok()??.get(0).ok()?;
        rows.next().ok()?.is_none().then_some(first)
    }

    #[cfg(feature="native-calls")]
    pub(crate) fn commit_incoming_call(&self,key:&str,session:&str,prekey:Option<u32>)->rusqlite::Result<()>{
        let tx=self.conn.unchecked_transaction()?;
        self.save_pref(key,session)?;
        if let Some(id)=prekey {self.delete_pref(&format!("prekey:{id}"))?;}
        tx.commit()
    }

    pub fn new_message_id(&self) -> String {
        let n = self.msg_counter.fetch_add(1, Ordering::SeqCst);
        let ts = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis())
            .unwrap_or(0);
        format!("EXWA-{ts}-{n}")
    }

    pub(crate) fn save_sessions(&self, updates: &[(String,String)]) -> rusqlite::Result<()> {
        self.save_pref_batch(updates)
    }

    pub(crate) fn save_pref_batch(&self, updates: &[(String,String)]) -> rusqlite::Result<()> {
        let tx = self.conn.unchecked_transaction()?;
        for (key,value) in updates { self.save_pref(key,value)?; }
        tx.commit()
    }

    // Install a validated replacement as one SQLite transaction. In-flight
    // ratchets belong to the previous companion. Chats and preferences stay.
    pub fn adopt_companion(&mut self,creds:&str,spk:&str,keys:&[(u32,String)]) -> rusqlite::Result<()> {
        let tx=self.conn.transaction()?;
        tx.execute("DELETE FROM prefs WHERE k GLOB 'session:*' OR k GLOB 'prekey:*'
              OR k GLOB 'senderkey:*' OR k GLOB 'retry:*' OR k IN ('pairing_phone','pairing_started_at')",[])?;
        for (id,key) in keys {
            tx.execute("INSERT INTO prefs(k,v) VALUES(?1,?2)",params![format!("prekey:{id}"),key])?;
        }
        tx.execute("INSERT INTO prefs(k,v) VALUES('prekey:signed',?1)",params![spk])?;
        tx.execute("INSERT OR REPLACE INTO prefs(k,v) VALUES('creds',?1)",params![creds])?;
        tx.commit()?;
        self.submitting.clear();
        Ok(())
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

#[cfg(test)]
mod history_regressions {
    use super::*;

    #[test]
    fn failed_batch_preserves_previous_sessions_and_cursor() {
        let db = Store::open(":memory:").unwrap();
        db.save_pref("session:existing", "old").unwrap();
        db.save_pref("creds", "original").unwrap();
        db.conn.execute_batch("CREATE TRIGGER fail_late BEFORE INSERT ON prefs
            WHEN NEW.k='creds' BEGIN SELECT RAISE(ABORT,'test write failure'); END;").unwrap();
        let updates = vec![("session:existing".into(), "new".into()),
                           ("prekey:40".into(), "pending".into()),
                           ("creds".into(), "changed".into())];
        assert!(db.save_sessions(&updates).is_err());
        assert_eq!(db.load_pref("session:existing").unwrap(), "old");
        assert_eq!(db.load_pref("creds").unwrap(), "original");
        assert!(db.load_pref("prekey:40").is_err());
        db.conn.execute_batch("DROP TRIGGER fail_late").unwrap();
        db.save_pref_batch(&updates).unwrap();
        assert_eq!(db.load_pref("creds").unwrap(), "changed");
    }

    #[test]
    fn replacement_is_atomic_and_retains_history_settings() {
        let mut db=Store::open(":memory:").unwrap();
        db.save_pref("session:old","old").unwrap();
        db.save_pref("creds","old").unwrap();
        db.save_pref("contact:one","keep").unwrap();
        db.set_chat_flags("one",None,Some(true),None,None).unwrap();
        let keys=[(1,"key".to_string()),(1,"duplicate".to_string())];
        assert!(db.adopt_companion("new","signed",&keys).is_err());
        assert_eq!(db.load_pref("creds").unwrap(),"old");
        assert_eq!(db.load_pref("session:old").unwrap(),"old");
        db.adopt_companion("new","signed",&keys[..1]).unwrap();
        assert!(db.load_pref("session:old").is_err());
        assert_eq!(db.load_pref("contact:one").unwrap(),"keep");
        assert!(db.list_chat_row("one").unwrap().pinned);
        assert_eq!(db.load_pref("creds").unwrap(),"new");
    }

    #[test]
    fn early_receipts_only_advance_registered_outgoing_messages() {
        let mut db = Store::open(":memory:").unwrap();
        db.early_receipt("unrelated","read");
        assert_eq!(db.take_receipt("unrelated"),"sent");
        db.submitting("one");
        db.early_receipt("one","read");
        db.early_receipt("one","delivered");
        assert_eq!(db.take_receipt("one"),"read");
        assert_eq!(db.take_receipt("one"),"sent");
        assert!(!advances("played","read"));
        assert!(advances("delivered","played"));
    }

    #[test]
    fn remote_revokes_respect_privacy_and_stay_deleted_on_replay() {
        let db = Store::open(":memory:").unwrap();
        for (id, keep, from_me, view_once, expected) in [
            ("kept", true, false, false, "sample"),
            ("status", true, false, false, "sample"),
            ("statusOff", false, false, false, ""),
            ("removed", false, false, false, ""),
            ("own", true, true, false, ""),
            ("once", true, false, true, ""),
        ] {
            let m = MessageRow {
                chat_id: "chat".into(), id: id.into(), from_me, ts: 1, body: "sample".into(),
                deleted: false, view_once, kind: if id.starts_with("status") { "status" } else {"text"}.into(), status: "sent".into(),
                meta: "{}".into(), sender: "".into(), edited: false, reactions: "".into(),
            };
            db.insert_message(&m).unwrap();
            assert!(!db.revoke_message("different", id, keep).unwrap());
            assert!(db.revoke_message("chat", id, keep).unwrap());
            db.insert_message(&m).unwrap();
            assert!(!db.set_message_body(id, "late edit", true).unwrap());
            let stored = db.message_by_id(id).unwrap().unwrap();
            assert!(stored.deleted);
            assert_eq!(stored.body, expected);
            assert!(db.delete_message(id).unwrap());
            assert!(db.message_by_id(id).unwrap().is_none());
        }
    }

    #[test]
    fn retained_media_are_tombstones_and_can_be_removed_locally() {
        let db = Store::open(":memory:").unwrap();
        for kind in ["image","video","sticker","audio","ptt","document"] {
            for (keep, from_me, view_once) in [(true,false,false),(true,true,false),(false,false,false),(true,false,true)] {
                let m = MessageRow {
                    chat_id:"chat".into(), id:kind.into(), from_me, ts:1, body:"caption".into(),
                    deleted:false, view_once, kind:kind.into(), status:"sent".into(),
                    meta:"{}".into(), sender:"".into(), edited:false, reactions:"".into(),
                };
                db.insert_message(&m).unwrap();
                assert!(db.revoke_message("chat",kind,keep).unwrap());
                db.insert_message(&m).unwrap();
                let row=db.message_by_id(kind).unwrap().unwrap();
                assert!(row.deleted);
                assert_eq!(!row.meta.is_empty(),keep && !from_me && !view_once);
                assert!(db.delete_message(kind).unwrap());
            }
        }
    }

    #[test]
    fn known_group_aliases_do_not_collect_unrelated_contacts() {
        use crate::proto::{Node,NodeContent};
        let db = Store::open(":memory:").unwrap();
        for jid in ["123@g.us","12@lid","13@lid"] {
            db.set_chat_flags(jid,None,None,None,None).unwrap();
        }
        let mut groups = Node::new("groups",vec![]);
        let mut group = Node::new("group",vec![("id","123"),("subject","Sample")]);
        group.content = NodeContent::Children(vec![
            Node::new("participant",vec![("jid","12@lid"),("phone_number","12025550122@s.whatsapp.net")]),
            Node::new("participant",vec![("jid","12025550123@s.whatsapp.net"),("lid","13@lid")]),
            Node::new("participant",vec![("jid","14@lid"),("phone_number","12025550124@s.whatsapp.net")]),
        ]);
        groups.content = NodeContent::Children(vec![group]);
        assert_eq!(db.apply_group_info(&groups).unwrap(),2);
        assert_eq!(db.list_chat_row("123@g.us").unwrap().name,"Sample");
        assert_eq!(db.load_pref("number:13@lid").unwrap(),"12025550123@s.whatsapp.net");
        assert!(db.load_pref("number:14@lid").is_err());
        assert_eq!(db.existing_thread("12025550123@s.whatsapp.net"),"13@lid");
    }

    #[test]
    fn device_qualified_aliases_are_normalized() {
        let db = Store::open(":memory:").unwrap();
        db.save_pref("prekey:812","test").unwrap();
        db.save_pref("prekey:signed","test").unwrap();
        assert_eq!(db.next_unused_prekey().unwrap(),813);
        assert!(!db.remember_number("12@lid", "13000000000@lid"));
        assert!(!db.remember_number("12@g.us", "13000000000@s.whatsapp.net"));
        assert!(db.remember_number("12:1@lid", "12025550122:2@s.whatsapp.net"));
        assert_eq!(db.load_pref("number:12@lid").unwrap(), "12025550122@s.whatsapp.net");
    }
}

#[test]
fn only_due_timed_messages_expire(){
    let mut db=Store::open(":memory:").unwrap();
    let mut row=MessageRow{id:"timed".into(),chat_id:"123@s.whatsapp.net".into(),ts:1000,body:"test".into(),kind:"text".into(),
        deleted:false,view_once:false,from_me:true,status:"sent".into(),meta:r#"{"expiration":86400}"#.into(),sender:String::new(),edited:false,reactions:String::new()};
    db.insert_message(&row).unwrap();
    row.id="ordinary".into();row.meta="{}".into();db.insert_message(&row).unwrap();
    assert!(db.expire(86400999).unwrap().is_empty());
    assert_eq!(db.expire(86401000).unwrap().len(),1);
    assert!(db.message_by_id("ordinary").unwrap().is_some());
    assert!(db.message_by_id("timed").unwrap().is_none());
}

#[test]
fn edit_history_deduplicates_and_follows_the_message(){
    let db=Store::open(":memory:").unwrap();
    let row=MessageRow{id:"i".into(),chat_id:"1@lid".into(),from_me:false,ts:1,body:"first".into(),
        kind:"text".into(),deleted:false,view_once:false,status:"read".into(),meta:"{}".into(),sender:"".into(),edited:false,reactions:"".into()};
    db.insert_message(&row).unwrap();
    for value in ["second","second","third"] {assert!(db.set_message_body("i",value,true).unwrap());}
    db.insert_message(&row).unwrap();
    let texts=||db.conn.query_row("SELECT coalesce(group_concat(body,'/'),'') FROM
        (SELECT body FROM edit_history WHERE mid='i' ORDER BY seq)",[],|r|r.get::<_,String>(0)).unwrap();
    assert_eq!(texts(),"first/second");
    assert_eq!(db.message_by_id("i").unwrap().unwrap().body,"third");
    db.revoke_message("1@lid","i",true).unwrap();
    assert_eq!(texts(),"");
    db.delete_message("i").unwrap();
    db.insert_message(&row).unwrap();
    db.set_message_body("i","last",true).unwrap();
    db.clear_chat("1@lid").unwrap();
    assert_eq!(texts(),"");
}

#[test]
fn only_matching_live_attachment_can_replace_once_notice(){
    let db=Store::open(":memory:").unwrap();
    let mut row=MessageRow{id:"stub".into(),chat_id:"42@lid".into(),from_me:false,ts:1,body:"".into(),
        kind:"view_once_notice".into(),deleted:false,view_once:true,status:"sent".into(),meta:"{}".into(),sender:"".into(),edited:false,reactions:"".into()};
    db.insert_message(&row).unwrap();
    row.kind="view_once".into();
    row.chat_id="99@lid".into();
    assert!(!db.resolve_once_notice(&row).unwrap());
    row.chat_id="42@lid".into();
    assert!(db.resolve_once_notice(&row).unwrap());
    assert!(!db.resolve_once_notice(&row).unwrap());
    db.pending_photo("stub","/media",&[1;32],&[2;32],500).unwrap();
    assert!(db.consume_photo("42@lid","stub",300).unwrap());
    assert!(!db.resolve_once_notice(&row).unwrap());
}

#[test]
fn photo_ticket_is_scoped_single_use_and_expires(){
    let db=Store::open(":memory:").unwrap();
    let row=MessageRow{id:"p".into(),chat_id:"42@lid".into(),from_me:false,ts:1,body:"".into(),
        kind:"view_once".into(),deleted:false,view_once:true,status:"sent".into(),meta:"{}".into(),sender:"".into(),edited:false,reactions:"".into()};
    db.insert_message(&row).unwrap();
    db.pending_photo("p","/photo",&[1;32],&[2;32],400).unwrap();
    assert!(db.photo_ticket("42@lid","p",100).is_ok());
    assert!(db.photo_ticket("43@lid","p",100).is_err());
    assert!(db.photo_ticket("42@lid","p",400).is_err());
    assert!(!db.consume_photo("43@lid","p",100).unwrap());
    assert!(db.consume_photo("42@lid","p",100).unwrap());
    assert!(!db.consume_photo("42@lid","p",100).unwrap());
    db.insert_message(&row).unwrap();
    db.pending_photo("p","/photo",&[1;32],&[2;32],400).unwrap();
    assert!(db.photo_ticket("42@lid","p",100).is_err());
    assert!(db.message_by_id("p").unwrap().unwrap().meta.contains("opened"));
}

#[test]
fn partial_reads_survive_reentry_and_do_not_consume_other_messages() {
    let db=Store::open(":memory:").unwrap();
    let chat="11@lid";
    db.upsert_chat(&ChatRow{jid:chat.into(),name:String::new(),last_message:String::new(),
        ts:25,unread:20,muted:false,pinned:false,archived:false,favorite:false}).unwrap();
    for i in 0..=22 {
        db.insert_message(&MessageRow{id:i.to_string(),chat_id:if i==22 {"22@lid"} else {chat}.into(),
            from_me:i==21,ts:i,body:"row".into(),kind:"text".into(),deleted:false,view_once:false,
            status:"sent".into(),meta:String::new(),sender:String::new(),edited:false,reactions:String::new()}).unwrap();
    }
    let batch: Vec<_>=(0..=13).chain([13,21,22]).map(|i|i.to_string()).collect();
    db.read_visible(chat,&batch).unwrap();
    assert_eq!(db.list_chat_row(chat).unwrap().unread,7);
    assert!(db.read_visible(chat,&batch).unwrap().is_empty());
    assert_eq!(db.message_by_id("22").unwrap().unwrap().status,"sent");
    let rest: Vec<_>=(14..=20).map(|i|i.to_string()).collect();
    db.read_visible(chat,&rest).unwrap();
    assert_eq!(db.list_chat_row(chat).unwrap().unread,0);
}

#[test]
fn status_deletion_is_limited_to_original_sender_audience_and_lifetime() {
    let db=Store::open(":memory:").unwrap();
    let mut row=MessageRow{id:"s".into(),chat_id:"status@broadcast".into(),from_me:false,ts:19,
        body:"".into(),kind:"status".into(),deleted:false,view_once:false,status:"sent".into(),
        meta:String::new(),sender:String::new(),edited:false,reactions:String::new()};
    let audience=vec!["123@s.whatsapp.net".to_string()];
    db.insert_message(&row).unwrap();
    db.save_status_targets("s","me",19,&audience).unwrap();
    assert_eq!(db.status_targets("s","me",20),None);
    // An upsert cannot change ownership of an incoming post.
    row.id="own".into();
    row.from_me=true;
    db.insert_message(&row).unwrap();
    db.save_status_targets("own","me",19,&audience).unwrap();
    assert_eq!(db.status_targets("own","other",20),None);
    assert_eq!(db.status_targets("own","me",86400019),None);
    assert_eq!(db.status_targets("own","me",20),Some(audience));
    db.revoke_message("status@broadcast","own",false).unwrap();
    assert_eq!(db.status_targets("own","me",20),None);
}

#[test]
fn retained_discard_requires_original_timestamp_and_inactive_post() {
    let db=Store::open(":memory:").unwrap();
    let mut row=MessageRow{id:"1".into(),chat_id:"status@broadcast".into(),from_me:false,ts:19,
        body:"caption".into(),kind:"status".into(),deleted:false,view_once:false,status:"sent".into(),
        meta:String::new(),sender:"34@lid".into(),edited:false,reactions:String::new()};
    db.insert_message(&row).unwrap();
    assert!(!db.discard_retained_status("1",19).unwrap());
    db.revoke_message("status@broadcast","1",true).unwrap();
    assert!(!db.discard_retained_status("1",18).unwrap());
    assert!(db.discard_retained_status("1",19).unwrap());
    row.chat_id="34@lid".into();
    row.deleted=true;
    db.insert_message(&row).unwrap();
    assert!(!db.discard_retained_status("1",19).unwrap());
}

#[test]
fn history_restart_and_ordering()->rusqlite::Result<()> {
    let db=Store::open(":memory:")?;
    db.enqueue_history("a","1",b"x")?;
    db.enqueue_history("a","1",b"y")?;
    assert_eq!(db.history_payload("a","1")?,b"x");
    assert!(db.history_keys("b")?.is_empty());
    db.finish_history("b","1")?;
    assert_eq!(db.history_keys("a")?.len(),1);
    db.finish_history("a","1")?;
    assert!(db.history_keys("a")?.is_empty());
    let mut c=ChatRow{jid:"j".into(),name:"Saved".into(),last_message:"new".into(),ts:100,unread:0,muted:true,pinned:true,archived:false,favorite:false};
    db.merge_history_chat(&c)?;
    c.ts=2;c.last_message="old".into();c.muted=false;c.unread=7;
    db.merge_history_chat(&c)?;
    let x=db.list_chat_row("j").unwrap();
    assert!(x.muted && x.unread==0 && x.ts==100 && x.last_message=="new");
    Ok(())
}
