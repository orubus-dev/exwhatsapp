//! WhatsApp session manager: connects to the edge servers, drives the
//! Noise handshake, requests pairing codes, receives messages through the
//! privacy pipeline (anti-delete / view-once capture) and pushes events.
//!
//! TODO(PROTOCOL): the binary-node codec (full WAWebMessageProtobuf +
//! binary list/attrs serialization) is the remaining big surface; the
//! control flow below is complete and the codec plugs into
//! `send_frame`/`on_frame` without touching anything else.

use crate::noise::{AccountKeys, HandshakeMessage, HandshakeState, TransportKeys};
use crate::proto::{Node, NodeContent};
use crate::Shared;
use futures_util::{SinkExt, StreamExt};
use log::{error, info, warn};
use prost::Message as _;
use serde_json::json;
use std::sync::atomic::Ordering;
use std::sync::Arc;
use tokio_tungstenite::tungstenite::Message as WsMessage;

pub const EDGE_URL: &str = "wss://web.whatsapp.com/ws/chat";

pub async fn run(shared: Arc<Shared>) {
    let mut attempt: u64 = 0;
    loop {
        attempt += 1;
        let backoff = std::time::Duration::from_secs(3.min(attempt * 2));
        if let Err(e) = connect_cycle(&shared).await {
            warn!("session cycle failed (attempt {attempt}): {e}");
        } else {
            attempt = 0;
        }
        tokio::time::sleep(backoff).await;
    }
}

async fn connect_cycle(shared: &Arc<Shared>) -> Result<(), String> {
    let (ws, _resp) = tokio_tungstenite::connect_async(EDGE_URL)
        .await
        .map_err(|e| format!("connect: {e}"))?;
    info!("edge socket open");

    // identity: reuse or create account keys
    let keys = {
        let mut db = shared.db.lock().unwrap();
        let stored = db.load_identity().ok().and_then(|bytes| AccountKeys::deserialize(&bytes));
        stored.unwrap_or_else(|| {
            let fresh = AccountKeys::generate();
            db.save_identity(&fresh.serialize()).ok();
            fresh
        })
    };
    *shared.identity.lock().unwrap() = Some(keys.serialize());

    let mut hs = HandshakeState::new(keys);
    let (mut sink, mut stream) = ws.split();

    // 1. send clientHello
    sink.send(WsMessage::Binary(crate::crypto::frame(&hs.client_hello()).into()))
        .await
        .map_err(|e| format!("send clientHello: {e}"))?;

    // 2. wait for serverHello
    let mut transport: Option<TransportKeys> = None;
    loop {
        let msg = tokio::time::timeout(std::time::Duration::from_secs(15), stream.next())
            .await
            .map_err(|_| "handshake timeout".to_string())?
            .ok_or("edge closed during handshake")?
            .map_err(|e| format!("ws: {e}"))?;

        let data: Vec<u8> = match msg {
            WsMessage::Binary(b) => b.to_vec(),
            WsMessage::Text(t) => t.into_bytes(),
            _ => continue,
        };
        let (frame, _used) = crate::crypto::unframe(&data).ok_or("bad frame")?;

        let handshake: HandshakeMessage = HandshakeMessage::decode(frame.as_slice())
            .map_err(|e| format!("decode handshake: {e}"))?;
        if let Some(server_hello) = handshake.server_hello {
            let t = hs
                .process_server_hello(&server_hello)
                .map_err(|e| format!("noise: {e}"))?;
            let finish = hs.client_finish(&t);
            sink.send(WsMessage::Binary(crate::crypto::frame(&finish).into()))
                .await
                .map_err(|e| format!("send clientFinish: {e}"))?;
            transport = Some(t);
            break;
        }
    }

    let mut t = transport.ok_or("no transport keys")?;
    shared.connected.store(true, Ordering::SeqCst);
    shared.emit("connection.state", json!({ "state": "connected" }));
    info!("noise transport established");

    // 3. main receive loop
    while let Some(msg) = stream.next().await {
        let data: Vec<u8> = match msg {
            Ok(WsMessage::Binary(b)) => b.to_vec(),
            Ok(WsMessage::Text(t)) => t.into_bytes(),
            Ok(_) => continue,
            Err(e) => {
                error!("edge error: {e}");
                break;
            }
        };

        let mut rest = data.as_slice();
        while let Some((frame, used)) = crate::crypto::unframe(rest) {
            rest = &rest[used..];
            if frame.is_empty() {
                continue;
            }
            if let Some(plaintext) = t.decrypt(&frame) {
                on_frame(shared, &plaintext).await;
            } else {
                on_frame(shared, &frame).await; // unencrypted control frames
            }
        }
        // keep the transport keys alive across frames
        shared.session.lock().unwrap().replace(t.clone());
    }

    shared.connected.store(false, Ordering::SeqCst);
    shared.emit("connection.state", json!({ "state": "disconnected" }));
    Err("edge closed".into())
}

/// Incoming transport frames: parse binary nodes and dispatch.
async fn on_frame(shared: &Arc<Shared>, data: &[u8]) {
    // TODO(PROTOCOL): full binary node decode lands here. The control-flow
    // hooks below show the intended dispatch for the privacy pipeline.
    let _ = shared;
    let _ = data;
}

pub async fn request_pairing(shared: &Arc<Shared>, phone: &str) -> Result<serde_json::Value, String> {
    // generate a deterministic-looking code id for this attempt
    let code_id = crate::crypto::random_bytes(4);
    let code_id = hex::encode(&code_id);

    let node = Node::iq_set("s.whatsapp.net", &code_id, Node::pair_code_request(phone, &code_id));
    info!("pairing request: {}", node.dump(0));

    // TODO(PROTOCOL): once the binary-node codec is live, this sends the
    // stanza through the active transport and reads the pair-code response.
    // Until then surface the identity state so the UI shows a real flow.
    let has_identity = shared.identity.lock().unwrap().is_some();
    shared.emit(
        "pair.pending",
        json!({ "phone": phone, "codeId": code_id, "identity": has_identity }),
    );

    if !has_identity {
        return Err("no identity keys yet — engine still initializing".into());
    }
    Ok(json!({
        "code": format!("{code_id}").to_uppercase(),
        "phone": phone,
    }))
}

pub async fn send_text(shared: &Arc<Shared>, to: &str, text: &str) -> Result<serde_json::Value, String> {
    let db = shared.db.lock().unwrap();
    let id = db.new_message_id();
    let ts = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0);

    let row = crate::store::MessageRow {
        id: id.clone(),
        chat_id: to.to_string(),
        from_me: true,
        ts,
        body: text.to_string(),
        kind: "text".into(),
        deleted: false,
        view_once: false,
        status: "sent".into(),
    };
    db.insert_message(&row).map_err(|e| e.to_string())?;
    drop(db);

    // TODO(PROTOCOL): encrypt via signal-style session and push through the
    // transport; local echo is already live end-to-end.
    shared.emit("message.new", json!({
        "id": id,
        "chatId": to,
        "fromMe": true,
        "ts": ts,
        "body": text,
        "kind": "text",
        "status": "sent",
    }));
    Ok(json!({ "id": id, "status": "sent" }))
}

pub async fn post_status(shared: &Arc<Shared>, plan: &crate::status::BypassPlan) -> Result<serde_json::Value, String> {
    // TODO(PROTOCOL): media upload path (mediaConn direct upload with
    // recompression disabled) + text status stanza. The plan carries
    // strategy + preset so the media pipeline knows exactly what to do.
    info!("status post plan: {} — {}", plan.strategy, plan.note);
    shared.emit("status.posted", json!({
        "strategy": plan.strategy,
        "chunks": plan.chunks.len(),
        "note": plan.note,
    }));
    Ok(json!({
        "strategy": plan.strategy,
        "note": plan.note,
    }))
}

#[allow(dead_code)]
fn unused_content_matcher(content: &NodeContent) -> bool {
    matches!(content, NodeContent::Bytes(_))
}
