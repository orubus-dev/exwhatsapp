//! Local socket API server.
//!
//! A WebSocket server on 127.0.0.1:<port>. The Kotlin UI connects as a
//! client; the ex engine and any future bridge (exwabot) attach here too.
//! Every request gets a response, every event gets broadcast to all
//! connected clients. Requests can also be routed directly through the
//! JNI bridge (`nativeRequest`) without a socket hop.
//!
//! Errors are one-word / two-word honest copy — premium lowkey.

use crate::Shared;
use futures_util::{SinkExt, StreamExt};
use log::info;
use serde_json::{json, Value};
use std::sync::atomic::Ordering;
use std::sync::Arc;
use tokio::net::{TcpListener, TcpStream};
use tokio_tungstenite::WebSocketStream;
use tokio_tungstenite::tungstenite::handshake::server::{Request, Response, ErrorResponse};

fn authorize(request: &Request, response: Response, key: &str) -> Result<Response, ErrorResponse> {
    let supplied = request.headers().get("Authorization").and_then(|h| h.to_str().ok())
        .and_then(|h| h.strip_prefix("Bearer "));
    if key.len() >= 32 && supplied == Some(key) && request.uri().path() == "/api" {
        return Ok(response);
    }
    Err(Response::builder().status(403).body(None).unwrap())
}

pub async fn run(shared: Arc<Shared>, listener: TcpListener) {
    info!(
        "exwa API server listening on {}",
        listener
            .local_addr()
            .map(|a| a.to_string())
            .unwrap_or_default()
    );
    while let Ok((stream, _addr)) = listener.accept().await {
        let shared = Arc::clone(&shared);
        tokio::spawn(async move {
            let auth = |request: &Request, response| authorize(request, response, &shared.config.ipc_key);
            let handshake = tokio_tungstenite::accept_hdr_async(stream, auth);
            if let Ok(Ok(ws)) = tokio::time::timeout(std::time::Duration::from_secs(5), handshake).await {
                serve_client(shared, ws).await;
            }
        });
    }
}

async fn serve_client(shared: Arc<Shared>, mut ws: WebSocketStream<TcpStream>) {
    let mut rx = shared.events.subscribe();
    // Keep delivering live events while network-backed RPCs wait for the edge.
    let mut requests = futures_util::stream::FuturesUnordered::new();
    loop {
        tokio::select! {
            response = requests.next(), if !requests.is_empty() => {
                if let Some(text) = response {
                    if ws.send(text).await.is_err() { break; }
                }
            }
            incoming = ws.next(), if requests.len() < 12 => {
                match incoming {
                    Some(Ok(msg)) => {
                        if msg.is_close() { break; }
                        if !msg.is_text() { continue; }
                        let service = Arc::clone(&shared);
                        requests.push(async move {
                            let response = route(service, msg.to_text().unwrap_or_default()).await;
                            tokio_tungstenite::tungstenite::Message::text(response.to_string())
                        });
                    }
                    _ => break,
                }
            }
            event = rx.recv() => {
                if let Ok(text) = event {
                    if ws.send(tokio_tungstenite::tungstenite::Message::text(text)).await.is_err() {
                        break;
                    }
                }
            }
        }
    }
}

/// JSON-RPC-ish router: {"id","method","params"} -> {"id","ok","result"/"error"}.
pub async fn route(shared: Arc<Shared>, raw: &str) -> Value {
    let req: Value = serde_json::from_str(raw).unwrap_or(Value::Null);
    let id = req.get("id").cloned().unwrap_or(Value::Null);
    let method = req
        .get("method")
        .and_then(|m| m.as_str())
        .unwrap_or("")
        .to_string();
    let params = req.get("params").cloned().unwrap_or_else(|| json!({}));

    match handle(&shared, &method, &params).await {
        Ok(v) => json!({ "id": id, "ok": true, "result": v }),
        Err(e) => json!({ "id": id, "ok": false, "error": e }),
    }
}

async fn handle(shared: &Arc<Shared>, method: &str, params: &Value) -> Result<Value, String> {
    match method {
        "ping" => {
            let creds = crate::session::pair_status(shared).await;
            Ok(json!({
                "version": crate::version(),
                "connected": shared.connected.load(Ordering::SeqCst),
                "port": shared.api_port.load(Ordering::SeqCst),
                "registered": creds.get("registered").cloned().unwrap_or(json!(false)),
            }))
        }

        "pair.request" => {
            let phone = params
                .get("phone")
                .and_then(|p| p.as_str())
                .unwrap_or("");
            if phone.len() < 8 {
                return Err("Bad number".into());
            }
            crate::session::request_pairing_code(shared, phone).await
        }

        "pair.status" => Ok(crate::session::pair_status(shared).await),

        // adopt a session created on the relay (exwa.pages.dev/link): the
        // server held the WhatsApp channel while the user pasted the code,
        // WhatsApp accepted, and the finished key set comes back here once
        "pair.import_creds" => {
            let creds = params.get("creds").cloned().unwrap_or(Value::Null);
            crate::session::import_linked_creds(shared, creds).await
        }

        // the linked account's own profile — real name + real avatar
        "profile.get" => crate::session::get_own_profile(shared).await,
        "profile.preview" => {
            let jid = params.get("jid").and_then(|x| x.as_str()).unwrap_or("");
            if !["g.us", "s.whatsapp.net", "lid"].contains(&jid.split('@').nth(1).unwrap_or(""))
                || shared.db.lock().unwrap().list_chat_row(jid).is_none() {
                return Err("Unknown chat".into());
            }
            let jid = jid.to_string();
            let shared = Arc::clone(shared);
            // Keep live events, sends and read requests moving while the
            // picture service responds. The UI limits concurrent previews.
            tokio::spawn(async move {
                let url = crate::session::fetch_picture(&shared, &jid, "preview").await;
                shared.emit("profile.preview", json!({ "jid": jid, "url": url.unwrap_or_default() }));
            });
            Ok(json!({ "pending": true }))
        }

        // log out on this device — wipes the local session, fresh identity
        "session.logout" => crate::session::logout(shared).await,

        // network is back / app resumed: kick the session loop into
        // reconnecting right now instead of waiting out the backoff
        "session.reconnect" => {
            shared.reconnect.notify_one();
            Ok(json!({ "nudged": true }))
        }

        "chats.list" => {
            let limit = params.get("limit").and_then(|l| l.as_i64()).unwrap_or(100);
            let db = shared.db.lock().unwrap();
            let chats = db.list_chats(limit).map_err(|_| "Store".to_string())?;
            let arr: Vec<Value> = chats.iter().map(Value::from).collect();
            Ok(json!({ "chats": arr }))
        }

        "messages.recent" => {
            let chat_id = params.get("chatId").and_then(|c| c.as_str()).unwrap_or("");
            let limit = params.get("limit").and_then(|l| l.as_i64()).unwrap_or(50);
            let db = shared.db.lock().unwrap();
            let msgs = db
                .recent_messages(chat_id, limit)
                .map_err(|_| "Store".to_string())?;
            let arr: Vec<Value> = msgs.iter().map(Value::from).collect();
            Ok(json!({ "messages": arr }))
        }

        "messages.voice" => {
            let chat = params.get("to").and_then(|v| v.as_str()).unwrap_or("");
            let seconds = params.get("seconds").and_then(|v| v.as_u64()).unwrap_or(0);
            let bytes = params.get("recording").and_then(|v| v.as_str()).unwrap_or("");
            if !(1..=300).contains(&seconds) || bytes.len() > 4 * 1024 * 1024 ||
                !(chat.ends_with("@s.whatsapp.net") || chat.ends_with("@lid") || chat.ends_with("@g.us")) {
                return Err("Invalid voice note".into());
            }
            crate::session::send_voice(shared, chat, seconds as u32, crate::session::decode_base64(bytes)?).await
        }
        "messages.send" => {
            let to = params.get("to").and_then(|t| t.as_str()).unwrap_or("");
            let text = params.get("text").and_then(|t| t.as_str()).unwrap_or("");
            if to.is_empty() || text.is_empty() {
                return Err("Bad request".into());
            }
            crate::session::send_text(shared, to, text).await
        }

        "messages.reply" => {
            let to = params.get("to").and_then(|t| t.as_str()).unwrap_or("");
            let text = params.get("text").and_then(|t| t.as_str()).unwrap_or("");
            let qid = params.get("quoteId").and_then(|t| t.as_str()).unwrap_or("");
            let qauthor = params.get("quoteAuthor").and_then(|t| t.as_str()).unwrap_or("");
            let qbody = params.get("quoteBody").and_then(|t| t.as_str()).unwrap_or("");
            if to.is_empty() || text.is_empty() || qid.is_empty() {
                return Err("Bad request".into());
            }
            crate::session::send_reply(shared, to, text, qid, qauthor, qbody).await
        }

        "messages.revoke" => {
            let chat = params.get("chatId").and_then(|t| t.as_str()).unwrap_or("");
            let id = params.get("id").and_then(|t| t.as_str()).unwrap_or("");
            let author = params.get("author").and_then(|t| t.as_str()).unwrap_or("");
            let is_group = params.get("isGroup").and_then(|v| v.as_bool()).unwrap_or(false);
            crate::session::send_revoke(shared, chat, id, is_group, author).await
        }

        "messages.edit" => {
            let chat = params.get("chatId").and_then(|t| t.as_str()).unwrap_or("");
            let id = params.get("id").and_then(|t| t.as_str()).unwrap_or("");
            let text = params.get("text").and_then(|t| t.as_str()).unwrap_or("");
            crate::session::send_edit(shared, chat, id, text).await
        }

        "messages.react" => {
            let chat = params.get("chatId").and_then(|t| t.as_str()).unwrap_or("");
            let id = params.get("id").and_then(|t| t.as_str()).unwrap_or("");
            let emoji = params.get("emoji").and_then(|t| t.as_str()).unwrap_or("");
            crate::session::send_reaction(shared, chat, id, emoji).await
        }

        "messages.read" => {
            let chat = params.get("chatId").and_then(|t| t.as_str()).unwrap_or("");
            let author = params.get("author").and_then(|t| t.as_str()).unwrap_or("");
            let ids: Vec<String> = params
                .get("ids")
                .and_then(|v| v.as_array())
                .map(|a| a.iter().filter_map(|x| x.as_str().map(String::from)).collect())
                .unwrap_or_default();
            if chat.is_empty() || ids.is_empty() {
                return Err("Bad request".into());
            }
            {
                let db = shared.db.lock().unwrap();
                db.mark_chat_read(chat).map_err(|_| "Store".to_string())?;
                for id in &ids {
                    if let Ok(Some(m)) = db.message_by_id(id) {
                        if !m.from_me && m.chat_id == chat { db.set_message_status(id, "read").ok(); }
                    }
                }
            }
            crate::session::send_read_receipts(shared, chat, author, ids.clone()).await?;
            shared.emit("chats.updated", json!({ "source": "read" }));
            Ok(json!({ "read": ids.len() }))
        }

        "messages.search" => {
            let q = params.get("q").and_then(|t| t.as_str()).unwrap_or("");
            if q.is_empty() {
                return Err("Bad request".into());
            }
            let db = shared.db.lock().unwrap();
            let msgs = db.search_messages(q, 80).map_err(|_| "Store".to_string())?;
            let arr: Vec<Value> = msgs.iter().map(Value::from).collect();
            Ok(json!({ "messages": arr }))
        }

        "messages.delete" => {
            let id = params.get("id").and_then(|t| t.as_str()).unwrap_or("");
            if id.is_empty() {
                return Err("Bad request".into());
            }
            let db = shared.db.lock().unwrap();
            let ok = db.delete_message(id).map_err(|_| "Store".to_string())?;
            Ok(json!({ "deleted": ok }))
        }

        "messages.export" => {
            let chat = params.get("chatId").and_then(|t| t.as_str()).unwrap_or("");
            if chat.is_empty() {
                return Err("Bad request".into());
            }
            let db = shared.db.lock().unwrap();
            let msgs = db.recent_messages(chat, 5000).map_err(|_| "Store".to_string())?;
            let arr: Vec<Value> = msgs.iter().map(Value::from).collect();
            Ok(json!({ "chatId": chat, "count": arr.len(), "messages": arr }))
        }

        "chats.flags" => {
            let jid = params.get("chatId").and_then(|t| t.as_str()).unwrap_or("");
            if jid.is_empty() {
                return Err("Bad request".into());
            }
            let pinned = params.get("pinned").and_then(|v| v.as_bool());
            let archived = params.get("archived").and_then(|v| v.as_bool());
            let muted = params.get("muted").and_then(|v| v.as_bool());
            let favorite = params.get("favorite").and_then(|v| v.as_bool());
            let db = shared.db.lock().unwrap();
            db.set_chat_flags(jid, muted, pinned, archived, favorite)
                .map_err(|_| "Store".to_string())?;
            shared.emit("chats.updated", json!({ "source": "flags", "chatId": jid }));
            Ok(json!({ "ok": true }))
        }

        "chats.clear" => {
            let jid = params.get("chatId").and_then(|t| t.as_str()).unwrap_or("");
            let db = shared.db.lock().unwrap();
            db.clear_chat(jid).map_err(|_| "Store".to_string())?;
            shared.emit("chats.updated", json!({ "source": "clear", "chatId": jid }));
            Ok(json!({ "ok": true }))
        }

        "chats.draft" => {
            let jid = params.get("chatId").and_then(|t| t.as_str()).unwrap_or("");
            let draft = params.get("draft").and_then(|t| t.as_str()).unwrap_or("");
            let db = shared.db.lock().unwrap();
            db.set_chat_draft(jid, draft).map_err(|_| "Store".to_string())?;
            Ok(json!({ "ok": true }))
        }

        "chats.row" => {
            let jid = params.get("chatId").and_then(|t| t.as_str()).unwrap_or("");
            let db = shared.db.lock().unwrap();
            let row = db.list_chat_row(jid);
            Ok(match row {
                Some(c) => Value::from(&c),
                None => json!({}),
            })
        }

        "chats.search" => {
            let q = params.get("q").and_then(|t| t.as_str()).unwrap_or("").to_lowercase();
            let db = shared.db.lock().unwrap();
            let chats = db.list_chats(500).map_err(|_| "Store".to_string())?;
            let arr: Vec<Value> = chats
                .iter()
                .filter(|c| {
                    q.is_empty()
                        || c.name.to_lowercase().contains(&q)
                        || c.last_message.to_lowercase().contains(&q)
                        || c.jid.to_lowercase().contains(&q)
                })
                .map(Value::from)
                .collect();
            Ok(json!({ "chats": arr }))
        }

        "calls.list" => {
            let db = shared.db.lock().unwrap();
            let msgs = db.messages_of_kind("call", 200).map_err(|_| "Store".to_string())?;
            let arr: Vec<Value> = msgs.iter().map(Value::from).collect();
            Ok(json!({ "calls": arr }))
        }

        "status.list" => {
            let db = shared.db.lock().unwrap();
            let msgs = db.messages_of_kind("status", 200).map_err(|_| "Store".to_string())?;
            let arr: Vec<Value> = msgs.iter().map(Value::from).collect();
            Ok(json!({ "statuses": arr }))
        }

        "session.info" => {
            let creds = crate::session::pair_status(shared).await;
            Ok(json!({
                "connected": shared.connected.load(Ordering::SeqCst),
                "pair": creds,
                "version": crate::version(),
            }))
        }

        "contacts.name" => {
            let jid = params.get("chatId").and_then(|t| t.as_str()).unwrap_or("");
            let db = shared.db.lock().unwrap();
            Ok(json!({ "name": db.load_pref(&format!("contact:{jid}")).unwrap_or_default() }))
        }

        "privacy.set" => {
            let mut flags = *shared.privacy.read().unwrap();
            if let Some(v) = params.get("antiDelete").and_then(|x| x.as_bool()) {
                flags.anti_delete = v;
            }
            if let Some(v) = params.get("viewOnce").and_then(|x| x.as_bool()) {
                flags.view_once = v;
            }
            if let Some(v) = params.get("hideReadReceipts").and_then(|x| x.as_bool()) {
                flags.hide_read_receipts = v;
            }
            if let Some(v) = params.get("ghostLastSeen").and_then(|x| x.as_bool()) {
                flags.ghost_last_seen = v;
            }
            if let Some(v) = params.get("statusBypass").and_then(|x| x.as_bool()) {
                flags.status_bypass = v;
            }
            if let Some(v) = params.get("stickerSound").and_then(|x| x.as_bool()) {
                flags.sticker_sound = v;
            }
            *shared.privacy.write().unwrap() = flags;
            shared
                .db
                .lock()
                .unwrap()
                .save_privacy(&flags)
                .map_err(|_| "Store".to_string())?;
            shared.emit(
                "privacy.updated",
                serde_json::to_value(flags).unwrap_or_default(),
            );
            serde_json::to_value(flags).map_err(|_| "Store".to_string())
        }

        "privacy.get" => {
            serde_json::to_value(*shared.privacy.read().unwrap()).map_err(|_| "Store".to_string())
        }

        "status.post" => {
            let text = params.get("text").and_then(|t| t.as_str()).unwrap_or("");
            let bypass = params
                .get("bypass")
                .and_then(|b| b.as_bool())
                .unwrap_or_else(|| shared.privacy.read().unwrap().status_bypass);
            let plan = crate::status::plan_status(text, false, None, bypass);
            shared.emit(
                "status.posted",
                json!({
                    "strategy": plan.strategy,
                    "chunks": plan.chunks.len(),
                    "note": plan.note,
                }),
            );
            Ok(json!({ "strategy": plan.strategy, "queued": true }))
        }

        "status.plan" => {
            let text = params.get("text").and_then(|t| t.as_str()).unwrap_or("");
            let bypass = params
                .get("bypass")
                .and_then(|b| b.as_bool())
                .unwrap_or(true);
            let plan = crate::status::plan_status(text, false, None, bypass);
            serde_json::to_value(plan).map_err(|_| "Store".to_string())
        }

        "stickers.create" => {
            let image = params
                .get("imageBase64")
                .and_then(|i| i.as_str())
                .unwrap_or("");
            let audio = params
                .get("audioBase64")
                .and_then(|a| a.as_str())
                .unwrap_or("");
            let img = crate::session::decode_base64(image)?;
            let aud = if audio.is_empty() {
                Vec::new()
            } else {
                crate::session::decode_base64(audio)?
            };
            if img.is_empty() {
                return Err("No image".into());
            }
            let sound_enabled = shared.privacy.read().unwrap().sticker_sound;
            let pack = if sound_enabled && !aud.is_empty() {
                crate::status::sticker_with_sound(&img, &aud)
            } else {
                img
            };
            Ok(json!({
                "created": true,
                "withSound": sound_enabled && !aud.is_empty(),
                "bytes": pack.len(),
            }))
        }

        "bot.cfg.get" | "bot.cfg.set" => {
            // reserved for the exwabot bridge; stored in prefs
            let db = shared.db.lock().unwrap();
            if method.ends_with("set") {
                db.save_pref("bot_cfg", &params.to_string())
                    .map_err(|_| "Store".to_string())?;
            }
            Ok(json!({
                "cfg": db
                    .load_pref("bot_cfg")
                    .unwrap_or_else(|_| "{}".into())
            }))
        }

        _other => Err("Unknown".into()),
    }
}
