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
            match tokio_tungstenite::accept_async(stream).await {
                Ok(ws) => serve_client(shared, ws).await,
                Err(_) => {}
            }
        });
    }
}

async fn serve_client(shared: Arc<Shared>, mut ws: WebSocketStream<TcpStream>) {
    let mut rx = shared.events.subscribe();
    loop {
        tokio::select! {
            incoming = ws.next() => {
                match incoming {
                    Some(Ok(msg)) => {
                        if msg.is_close() { break; }
                        let text = msg.to_text().unwrap_or_default().to_string();
                        let response = route(Arc::clone(&shared), &text).await;
                        if ws.send(tokio_tungstenite::tungstenite::Message::text(response.to_string())).await.is_err() {
                            break;
                        }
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

        "messages.send" => {
            // outbound E2E (Signal) lands with the message-decryption release
            let _to = params.get("to").and_then(|t| t.as_str()).unwrap_or("");
            let _text = params.get("text").and_then(|t| t.as_str()).unwrap_or("");
            Err("Not ready".into())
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
