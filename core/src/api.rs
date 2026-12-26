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
        // Small IPC replies and message events must not wait for a pending TCP ACK.
        let _ = stream.set_nodelay(true);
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

        "history.importText" => {
            let added=shared.db.lock().map_err(|_|"Store unavailable")?
                .import_rows(&params,crate::pipeline::now_millis(),Some(&shared.config.media_path)).map_err(|_|"Check account and export")?;
            if added>0 { shared.emit("chats.updated",json!({"source":"local-history"})); }
            Ok(json!({"added":added}))
        }
        "history.request" => crate::session::request_history(shared,params["recent"].as_bool().unwrap_or(true)).await,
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
        "profile.about.get" => crate::session::about::get(shared, params).await,
        "profile.about.set" => crate::session::about::set(shared, params).await,
        "profile.preview" | "profile.image" => {
            let jid = params.get("jid").and_then(|x| x.as_str()).unwrap_or("");
            if !["g.us", "s.whatsapp.net", "lid"].contains(&jid.split('@').nth(1).unwrap_or(""))
                || shared.db.lock().unwrap().list_chat_row(jid).is_none() {
                return Err("Unknown chat".into());
            }
            let jid = jid.to_string();
            let shared = Arc::clone(shared);
            let full = method == "profile.image";
            // Keep live events, sends and read requests moving while the
            // picture service responds. The UI limits concurrent previews.
            tokio::spawn(async move {
                let size = if full { "image" } else { "preview" };
                let url = crate::session::fetch_picture(&shared, &jid, size).await;
                shared.emit(if full { "profile.image" } else { "profile.preview" }, json!({ "jid": jid, "url": url.unwrap_or_default() }));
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

        "messages.expire" => {
            let ids=shared.db.lock().unwrap().expire(crate::pipeline::now_millis()).map_err(|_|"Store")?;
            for (id,chat) in &ids {shared.emit("message.expired",json!({"id":id,"chatId":chat}));}
            if !ids.is_empty(){shared.emit("chats.updated",json!({}));}
            Ok(json!({"expired":ids.len()}))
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
            let mentions:Vec<String>=params["mentions"].as_array().into_iter().flatten()
                .filter_map(|v|v.as_str().map(str::to_owned)).collect();
            crate::session::send_text(shared, to, text,params["expiration"].as_u64().unwrap_or(0) as u32,&mentions).await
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
            let mentions:Vec<String>=params["mentions"].as_array().into_iter().flatten()
                .filter_map(|v|v.as_str().map(str::to_owned)).collect();
            crate::session::send_reply(shared, to, text, qid, qauthor, qbody,params["expiration"].as_u64().unwrap_or(0) as u32,&mentions).await
        }

        "messages.revoke" => {
            let chat = params.get("chatId").and_then(|t| t.as_str()).unwrap_or("");
            let id = params.get("id").and_then(|t| t.as_str()).unwrap_or("");
            crate::session::send_revoke(shared, chat, id).await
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
            crate::session::send_reaction(shared, chat, id, emoji,params["toggle"].as_bool()==Some(true)).await
        }

        "photo.open" => {
            let id=params["id"].as_str().ok_or("Missing photo")?;
            let chat=params["chatId"].as_str().ok_or("Missing chat")?;
            let (path,key,digest)=shared.db.lock().unwrap().photo_ticket(chat,id,crate::pipeline::now_millis())
                .map_err(|_|"Photo unavailable")?;
            let row=shared.db.lock().unwrap().message_by_id(id).ok().flatten().ok_or("Photo unavailable")?;
            let meta=serde_json::from_str::<Value>(&row.meta).unwrap_or_default();
            let kind=meta["protectedKind"].as_str().unwrap_or("image");
            if !matches!(kind,"image"|"video"|"ptt"){return Err("Unsupported media".into());}
            let bytes=crate::pipeline::download_media(&path,&key,kind).await.map_err(|_|"Download failed")?;
            let valid=protected_format(kind,&bytes);
            if !valid || crate::crypto::sha256(&bytes).as_slice()!=digest.as_slice(){
                return Err("Invalid photo".into());
            }
            if !shared.db.lock().unwrap().consume_photo(chat,id,crate::pipeline::now_millis()).unwrap_or(false){
                return Err("Photo unavailable".into());
            }
            // Never fail an already consumed open because the socket dropped.
            let privacy=shared.privacy.read().unwrap().clone();
            if params["shareOpened"].as_bool()==Some(true) && !privacy.hide_played && privacy.reads_for(chat) {
                let played=crate::pipeline::build_receipt(chat,id,&row.sender,"played");
                let _=crate::session::queue_signal(shared,played);
            }
            shared.emit("message.update",json!({"chatId":chat,"id":id,"opened":true}));
            Ok(json!({"kind":kind,"photo":crate::pipeline::b64(&bytes)}))
        }
        "spaces.create" => crate::session::create::space(shared,params).await,
        "contacts.registration" => {
            crate::session::registration(shared, params["number"].as_str().ok_or("Missing number")?).await
        }
        "blocklist.get" | "blocklist.change" => {
            let change=if method=="blocklist.change"{Some(params["blocked"].as_bool().ok_or("Missing block action")?)}else{None};
            crate::session::blocklist(shared,params["chatId"].as_str().unwrap_or(""),change).await
        }
        "presence.watch" => {
            let chat = params["chatId"].as_str().ok_or("Missing chat")?;
            if !crate::session::presence_address(chat) ||
                shared.db.lock().unwrap().list_chat_row(chat).is_none() {
                return Err("Unknown chat".into());
            }
            let (node, has_alias) = {
                let db = shared.db.lock().unwrap();
                let alias = crate::session::presence_alias(&db, chat);
                // The caller cannot supply an arbitrary secondary recipient.
                let target = if params["alternate"].as_bool()==Some(true) {
                    alias.as_deref().ok_or("No linked address")?
                } else { chat };
                (crate::session::presence_subscription(&db, target), alias.is_some())
            };
            crate::session::queue_signal(shared,node)?;
            Ok(json!({"subscribed":true, "hasAlias":has_alias}))
        }
        "chat.activity" => {
            let chat = params["chatId"].as_str().unwrap_or("");
            let flags = shared.privacy.read().unwrap().clone();
            let state = match params["state"].as_str() {
                Some("typing") if !flags.hide_typing => crate::proto::Node::new("composing",vec![]),
                Some("recording") if !flags.hide_recording => crate::proto::Node::new("composing",vec![("media","audio")]),
                Some("paused") => crate::proto::Node::new("paused",vec![]),
                _ => return Ok(json!({"shared":false})),
            };
            if !["@lid","@s.whatsapp.net","@g.us"].iter().any(|suffix|chat.ends_with(suffix)) ||
                chat.len()>96 || !chat.split('@').next().is_some_and(|v| !v.is_empty() && v.bytes().all(|b|b.is_ascii_digit() || b==b'-')) {
                return Err("Invalid chat".into());
            }
            let mut node = crate::proto::Node::new("chatstate",vec![("to",chat)]);
            node.content = crate::proto::NodeContent::Children(vec![state]);
            crate::session::queue_signal(shared,node)?;
            Ok(json!({"shared":true}))
        }
        "messages.played" | "status.viewed" => {
            let flags = shared.privacy.read().unwrap().clone();
            let story = method == "status.viewed";
            if if story { flags.anonymous_status } else { flags.hide_played } {
                return Ok(json!({"shared":false}));
            }
            let row = shared.db.lock().unwrap().message_by_id(params["id"].as_str().unwrap_or(""))
                .ok().flatten().filter(|r| !r.from_me && !r.view_once && !r.deleted && r.chat_id==params["chatId"].as_str().unwrap_or("") &&
                    if story { r.kind=="status" && r.chat_id=="status@broadcast" && !r.sender.is_empty() }
                    else { matches!(r.kind.as_str(),"audio"|"ptt") }).ok_or("Invalid message")?;
            let receipt = crate::pipeline::build_receipt(&row.chat_id,&row.id,&row.sender,if story {"read"} else {"played"});
            crate::session::queue_signal(shared,receipt)?;
            Ok(json!({"shared":true}))
        }
        "messages.read" => {
            let chat = params["chatId"].as_str().unwrap_or("");
            let ids = params["ids"].as_array().filter(|v| !v.is_empty() && v.len()<=512).ok_or("Bad request")?;
            let mut by_author = std::collections::BTreeMap::<String,Vec<String>>::new();
            if chat.is_empty() || chat.ends_with("@broadcast") { return Err("Bad request".into()); }
            {
                let db = shared.db.lock().unwrap();
                let requested: Vec<_> = ids.iter().filter_map(Value::as_str).map(str::to_owned).collect();
                for m in db.read_visible(chat, &requested).map_err(|_| "Store")? {
                    if !m.view_once && !m.deleted && (!chat.ends_with("@g.us") || !m.sender.is_empty()) {
                        by_author.entry(m.sender).or_default().push(m.id);
                    }
                }
            }
            if shared.privacy.read().unwrap().reads_for(chat) && params["private"].as_bool()==Some(false) {
                for (author, list) in by_author {
                    crate::session::send_read_receipts(shared, chat, &author, list).await?;
                }
            }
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

        "status.delete" => {
            let id=params["id"].as_str().filter(|v| !v.is_empty()).ok_or("Missing status")?;
            crate::session::delete_status(shared,id).await
        }
        "status.discardRetained" => {
            let id=params["id"].as_str().filter(|s|!s.is_empty()).ok_or("Bad request")?;
            let ts=params["ts"].as_i64().ok_or("Bad request")?;
            let db=shared.db.lock().unwrap();
            let deleted=db.discard_retained_status(id,ts).map_err(|_|"Store")?;
            Ok(json!({"deleted":deleted}))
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
            let arr: Vec<Value> = msgs.iter().filter(|m| !m.view_once && !m.deleted)
                .map(|m| json!({"id":m.id,"ts":m.ts,"kind":m.kind,"body":m.body,"fromMe":m.from_me,"sender":m.sender})).collect();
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
            shared.emit("chats.updated", json!({ "source": "flags", "chatId": jid, "archived": archived }));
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

        "calls.capabilities" => Ok(json!({"native":cfg!(feature="native-calls"),"video":cfg!(feature="native-calls")})),
        #[cfg(feature="native-calls")]
        name if name.starts_with("calls.") && name!="calls.list" =>
            crate::session::calls::request(shared, name, params).await,
        "calls.list" => {
            let db = shared.db.lock().unwrap();
            let msgs = db.messages_of_kind("call", 200).map_err(|_| "Store".to_string())?;
            let arr: Vec<Value> = msgs.iter().map(Value::from).collect();
            Ok(json!({ "calls": arr }))
        }

        "status.list" => {
            let db = shared.db.lock().unwrap();
            let offset=params["offset"].as_i64().unwrap_or(0).max(0);
            let msgs=db.status_page(crate::pipeline::now_millis(),offset).map_err(|_|"Store".to_string())?;
            let more=msgs.len()==64;
            let arr: Vec<Value> = msgs.iter().map(Value::from).collect();
            Ok(json!({ "statuses": arr,"more":more }))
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
            let mut flags = shared.privacy.read().unwrap().clone();
            if let Some(v) = params.get("hide_recording").and_then(|x| x.as_bool()) {
                flags.hide_recording = v;
            }
            if let Some(v) = params.get("hide_typing").and_then(|x| x.as_bool()) {
                flags.hide_typing = v;
            }
            if let Some(v) = params.get("hide_played").and_then(|x| x.as_bool()) {
                flags.hide_played = v;
            }
            if let Some(v) = params.get("anonymous_status").and_then(|x| x.as_bool()) {
                flags.anonymous_status = v;
            }
            if let Some(v) = params.get("keep_status").and_then(|x| x.as_bool()) {
                flags.keep_status = v;
            }
            if let Some(v) = params.get("antiDelete").and_then(|x| x.as_bool()) {
                flags.anti_delete = v;
            }
            if let Some(v) = params.get("viewOnce").and_then(|x| x.as_bool()) {
                flags.view_once = v;
            }
            if let Some(v) = params.get("hideReadReceipts").and_then(|x| x.as_bool()) {
                flags.hide_read_receipts = v;
            }
            if let Some(enabled) = params.get("selectiveReceipts").and_then(Value::as_bool) {
                flags.receipt_chats = if enabled {
                    let mut chats = std::collections::BTreeMap::new();
                    for (jid, mode) in params["receiptChats"].as_object().ok_or("Missing contacts")? {
                        if !(jid=="*" || crate::session::presence_address(jid)) ||
                            !matches!(mode.as_str(), Some("read" | "delivery" | "quiet" | "inactive")) {
                            return Err("Bad chat receipt".into());
                        }
                        chats.insert(jid.clone(), mode.as_str().unwrap().to_owned());
                    }
                    Some(chats)
                } else { None };
            }
            if let Some(v)=params.get("inactiveReceipts").and_then(|x|x.as_bool()) {
                flags.inactive_receipts=v;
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
            let changed = shared.privacy.read().unwrap().ghost_last_seen != flags.ghost_last_seen;
            *shared.privacy.write().unwrap() = flags.clone();
            shared
                .db
                .lock()
                .unwrap()
                .save_privacy(&flags)
                .map_err(|_| "Store".to_string())?;
            if changed {
                let _ = crate::session::queue_signal(shared, crate::session::presence_node(flags.ghost_last_seen));
            }
            shared.emit(
                "privacy.updated",
                serde_json::to_value(&flags).unwrap_or_default(),
            );
            serde_json::to_value(flags).map_err(|_| "Store".to_string())
        }

        "privacy.get" => {
            serde_json::to_value(shared.privacy.read().unwrap().clone()).map_err(|_| "Store".to_string())
        }

        "status.check" => crate::session::status_check(shared,&params).await,
        "status.post" | "messages.media" => crate::session::compose(shared,&params,method=="status.post").await,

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


// Additional containers supported by Android's ImageDecoder and Media3.
// This only classifies the attachment. Integrity checks, ticket scope and
// single-use consumption stay mandatory before bytes leave the engine.
fn protected_format(kind: &str, bytes: &[u8]) -> bool {
    let iso = bytes.get(4..8) == Some(b"ftyp") && bytes.len() >= 12;
    let image_brand = iso && matches!(&bytes[8..12],
        b"heic" | b"heix" | b"mif1" | b"msf1" | b"avif" | b"avis");
    match kind {
        "image" => image_brand || bytes.starts_with(&[255,216,255]) ||
            bytes.starts_with(b"\x89PNG\r\n\x1a\n") ||
            (bytes.starts_with(b"RIFF") && bytes.get(8..12) == Some(b"WEBP")),
        "video" => (iso && !image_brand) ||
            (bytes.starts_with(b"\x1a\x45\xdf\xa3") && bytes.windows(4).take(128).any(|w|w==b"webm")),
        "ptt" => bytes.starts_with(b"OggS") && bytes.windows(8).take(128).any(|w|w==b"OpusHead"),
        _ => false,
    }
}

#[test]
fn single_use_container_matches_expected_kind() {
    let heif = b"\x00\x00\x00\x18ftypheic";
    let mp4 = b"\x00\x00\x00\x18ftypisom";
    let webm = b"\x1a\x45\xdf\xa3webm";
    assert!(protected_format("image",heif) && !protected_format("video",heif));
    assert!(protected_format("video",mp4) && !protected_format("image",mp4));
    assert!(protected_format("video",webm) && !protected_format("ptt",webm));
    assert!(protected_format("ptt",b"OggS........OpusHead"));
    assert!(!protected_format("image",b"garbage!WEBP"));
    for kind in ["video", "image", "ptt", "document"] {
        assert!(!protected_format(kind,b""));
        assert!(!protected_format(kind,b"....ftyp"));
    }
}
