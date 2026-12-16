//! WhatsApp session manager — the real thing.
//!
//! Connects to the WA edge over WSS with the web-origin headers, performs the
//! exact Noise_XX_25519_AESGCM_SHA256 handshake, sends the correct ClientPayload
//! (registration before pairing, login after), drives the pairing-code flow
//! (companion_hello -> link_code_companion_reg companion_finish -> pair-success
//! -> pair-device-sign), answers keepalive pings and pushes protocol events to
//! the local socket API.

use crate::codec::{decode_frame_plaintext, encode_node, wa_conn_header, NOISE_PATTERN};
use crate::creds::Creds;
use crate::crypto;
use crate::noise::{NoiseHandshake, Transport};
use crate::proto::{
    self, ClientFinish, ClientHello, ClientPayload, ConnectReason, ConnectType, HandshakeMessage,
    ServerHello, UaPlatform,
};
use crate::Shared;
use futures_util::{SinkExt, StreamExt};
use log::{debug, info, warn};
use prost::Message as _;
use serde_json::json;
use std::collections::HashMap;
use std::sync::atomic::Ordering;
use std::sync::Arc;
use tokio::net::TcpStream;
use tokio::sync::{mpsc, oneshot};
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::http::HeaderValue;
use tokio_tungstenite::tungstenite::Message as WsMessage;
use tokio_tungstenite::{MaybeTlsStream, WebSocketStream};

pub const EDGE_URL: &str = "wss://web.whatsapp.com/ws/chat";
pub const ORIGIN: &str = "https://web.whatsapp.com";
pub const USER_AGENT: &str =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
/// Fallback web client version — used only when the app layer could not
/// probe the live one (baileys-style sw.js fetch). Kept in lockstep with
/// what the edge currently accepts; the live probe wins whenever present.
pub const WA_VERSION: [u32; 3] = [2, 3000, 1058503195];
const KEEPALIVE_SECS: u64 = 30;
const PBKDF2_ITERS: u32 = 2 << 16; // 131072 — the exact WhatsApp pairing KDF
static TAG_SEQ: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

type Ws = WebSocketStream<MaybeTlsStream<TcpStream>>;

/// Commands the rest of the app (API router) can send into the live session.
pub enum Cmd {
    SendNode {
        node: proto::Node,
        reply: Option<oneshot::Sender<Result<proto::Node, String>>>,
    },
    PairRequest {
        phone: String,
        /// None = fire-and-forget (the auto re-issue after a mid-pairing
        /// reconnect; the result is announced on the event bus instead).
        reply: Option<oneshot::Sender<Result<String, String>>>,
    },
    IsLinked {
        reply: oneshot::Sender<bool>,
    },
    /// A pairing attempt failed — clear the stale pairing creds so the next
    /// handshake goes out as registration, not login.
    PairReset,
}

pub async fn run(shared: Arc<Shared>) {
    let mut attempt: u64 = 0;
    loop {
        attempt += 1;
        let backoff = std::time::Duration::from_secs((3 + attempt * 2).min(30));
        match connect_cycle(&shared).await {
            Ok(()) => attempt = 0,
            Err(e) => warn!("session cycle failed (attempt {attempt}): {e}"),
        }
        // network came back / app nudges us -> reconnect immediately instead
        // of waiting out the backoff (this is what makes the session resume
        // the moment data returns)
        tokio::select! {
            _ = tokio::time::sleep(backoff) => {}
            _ = shared.reconnect.notified() => {}
        }
        attempt = attempt.saturating_sub(1);
    }
}

struct SessionIo {
    sink: futures_util::stream::SplitSink<Ws, WsMessage>,
    stream: futures_util::stream::SplitStream<Ws>,
    recv_buf: Vec<u8>,
    header_sent: bool,
}

async fn connect_cycle(shared: &Arc<Shared>) -> Result<(), String> {
    // ---------- connect with the web origin (required by the edge) ----------
    let mut request = EDGE_URL.into_client_request().map_err(|e| format!("request: {e}"))?;
    let headers = request.headers_mut();
    headers.insert("Origin", HeaderValue::from_static(ORIGIN));
    headers.insert("User-Agent", HeaderValue::from_static(USER_AGENT));
    headers.insert("Cache-Control", HeaderValue::from_static("no-cache"));
    headers.insert("Pragma", HeaderValue::from_static("no-cache"));
    let (ws, _resp) = tokio_tungstenite::connect_async(request)
        .await
        .map_err(|e| format!("connect: {e}"))?;
    info!("edge socket open");

    // ---------- credentials ----------
    let mut creds = load_creds(shared);

    // ---------- noise handshake ----------
    let mut hs = NoiseHandshake::start();
    let eph_pub = hs.ephemeral.public;
    hs.authenticate(&eph_pub);
    let hello = HandshakeMessage {
        client_hello: Some(ClientHello {
            ephemeral: Some(hs.ephemeral.public.to_vec()),
        }),
        ..Default::default()
    };
    let mut buf = Vec::with_capacity(hello.encoded_len());
    hello
        .encode(&mut buf)
        .map_err(|e| format!("encode hello: {e}"))?;

    let (sink, stream) = ws.split();
    let mut io = SessionIo {
        sink,
        stream,
        recv_buf: Vec::new(),
        header_sent: false,
    };
    send_frame(&mut io, &buf).await?;

    // server hello
    let frame = recv_frame(&mut io, 20).await?;
    let handshake = HandshakeMessage::decode(frame.as_slice())
        .map_err(|e| format!("decode serverHello: {e}"))?;
    let server_hello: ServerHello = handshake
        .server_hello
        .ok_or("no serverHello")?;
    let server_ephemeral: [u8; 32] = server_hello
        .ephemeral
        .as_ref()
        .and_then(|b| b.clone().try_into().ok())
        .ok_or("bad serverHello ephemeral")?;
    let server_static_enc = server_hello.r#static.clone().ok_or("no serverHello static")?;
    let cert_enc = server_hello.payload.clone().ok_or("no serverHello payload")?;

    hs.authenticate(&server_ephemeral);
    let eph_priv = hs.ephemeral.private;
    hs.mix_shared(&eph_priv, &server_ephemeral);
    let server_static = hs
        .decrypt(&server_static_enc)
        .map_err(|e| format!("static: {e}"))?;
    let server_static: [u8; 32] = server_static
        .as_slice()
        .try_into()
        .map_err(|_| "short static")?;
    let eph_priv = hs.ephemeral.private;
    hs.mix_shared(&eph_priv, &server_static);
    let cert = hs.decrypt(&cert_enc).map_err(|e| format!("cert: {e}"))?;
    if let Ok(chain) = crate::proto::CertChain::decode(cert.as_slice()) {
        if let Some(inter) = &chain.intermediate {
            log::info!("cert probe: details={}B sig={}B", inter.details.as_ref().map(|d| d.len()).unwrap_or(0), inter.signature.as_ref().map(|d| d.len()).unwrap_or(0));
            if let (Some(d), Some(sg)) = (&inter.details, &inter.signature) {
                log::info!("cert probe: details_hex={} sig_hex={}", hex::encode(&d[..d.len().min(48)]), hex::encode(&sg[..sg.len().min(16)]));
                if let Ok(det) = crate::proto::CertDetails::decode(d.as_slice()) {
                    log::info!("cert probe: serial={:?} issuer={:?} key_len={:?}", det.serial, det.issuer_serial, det.key.as_ref().map(|k| k.len()));
                }
                let ok = crypto::djb_verify(crate::noise::WA_ROOT_PUB, d, sg);
                log::info!("cert probe: ed25519 verify = {}", ok);
            }
        }
    }
    crate::noise::verify_server_cert(&cert, &server_static)?;
    info!("server certificate verified");

    // clientFinish
    let noise_pair = creds.noise_key_pair();
    let enc_noise_pub = hs.encrypt(&noise_pair.public);
    hs.mix_shared(&noise_pair.private, &server_ephemeral);
    let wa_version = *shared
        .wa_version
        .read()
        .unwrap_or_else(|p| p.into_inner());
    let payload = build_client_payload(&creds, wa_version);
    let mut payload_buf = Vec::with_capacity(payload.encoded_len());
    payload
        .encode(&mut payload_buf)
        .map_err(|e| format!("encode payload: {e}"))?;
    let enc_payload = hs.encrypt(&payload_buf);
    let finish = HandshakeMessage {
        client_finish: Some(ClientFinish {
            r#static: Some(enc_noise_pub),
            payload: Some(enc_payload),
        }),
        ..Default::default()
    };
    let mut fbuf = Vec::with_capacity(finish.encoded_len());
    finish.encode(&mut fbuf).map_err(|e| format!("encode finish: {e}"))?;
    send_frame(&mut io, &fbuf).await?;

    let (write_key, read_key) = hs.finish();
    let mut transport = Transport::new(write_key, read_key);
    shared.connected.store(true, Ordering::SeqCst);
    shared.emit(
        "connection.state",
        json!({ "state": if creds.registered { "connecting" } else { "handshake" } }),
    );
    info!("noise transport established");

    // ---------- live session plumbing ----------
    let (cmd_tx, mut cmd_rx) = mpsc::unbounded_channel::<Cmd>();
    {
        let mut guard = shared.session_api.lock().unwrap();
        *guard = Some(cmd_tx.clone());
    }

    // ---- pairing interrupted by a background kill? finish what we started --
    // the user walked away mid-linking (app froze, edge dropped us, data
    // blipped). If they are still inside the 2-minute window, re-send the
    // companion_hello for the SAME phone so a fresh code lands on screen and
    // in a notification — the user simply enters the newest one. Without
    // this, leaving the app for 20s silently killed the pairing.
    if !creds.registered && creds.pairing_code.is_some() {
        let fresh = {
            let db = shared.db.lock().unwrap();
            let started = db
                .load_pref("pairing_started_at")
                .ok()
                .and_then(|s| s.parse::<i64>().ok())
                .unwrap_or(0);
            let now = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap_or_default()
                .as_millis() as i64;
            now - started < 120_000
        };
        if fresh {
            let phone = {
                let db = shared.db.lock().unwrap();
                db.load_pref("pairing_phone").ok()
            };
            if let Some(phone) = phone {
                info!("pairing in flight — auto re-requesting code for +{phone}");
                let _ = cmd_tx.send(Cmd::PairRequest { phone, reply: None });
            }
        }
    }

    let mut pending: HashMap<String, oneshot::Sender<Result<proto::Node, String>>> = HashMap::new();
    // the tag of the in-flight companion_finish IQ — its iq result is the
    // edge's verdict on the whole pairing; before that lands the device is
    // NOT linked and the UI must never treat it as such
    let mut pair_finish_tag: Option<String> = None;
    let mut tag_epoch: u32 = 0;
    let tag_prefix = {
        let b = crypto::random_bytes(4);
        format!(
            "{}.{}-",
            u16::from_be_bytes([b[0], b[1]]),
            u16::from_be_bytes([b[2], b[3]])
        )
    };
    let next_tag = |epoch: &mut u32, prefix: &str| -> String {
        *epoch += 1;
        format!("{prefix}{epoch}")
    };

    let mut keepalive = tokio::time::interval(std::time::Duration::from_secs(KEEPALIVE_SECS));
    keepalive.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);

    let mut result: Result<(), String> = Ok(());
    loop {
        tokio::select! {
            cmd = cmd_rx.recv() => {
                match cmd {
                    Some(Cmd::SendNode { node, reply }) => {
                        let id = node.attr("id").unwrap_or("").to_string();
                        match send_node(&mut io, &mut transport, &node).await {
                            Ok(()) => {
                                if let Some(tx) = reply {
                                    pending.insert(id, tx);
                                }
                            }
                            Err(e) => {
                                if let Some(tx) = reply {
                                    let _ = tx.send(Err(e));
                                }
                            }
                        }
                    }
                    Some(Cmd::IsLinked { reply }) => {
                        let _ = reply.send(creds.registered);
                    }
                    Some(Cmd::PairRequest { phone, reply }) => {
                        // IMPORTANT: never await the hello reply inside this
                        // select arm — that suspends the whole session loop
                        // (no keepalive answers, no frame reads) and the edge
                        // kills the stream mid-pairing. Send the hello, park
                        // the pending waiter, and let a spawned task await it.
                        match pairing_hello_prepare(shared, &mut creds, &phone) {
                            Ok((code, tag, node)) => {
                                match send_node(&mut io, &mut transport, &node).await {
                                    Ok(()) => {
                                        debug!("pairing hello sent (tag={tag})");
                                        let (tx, rx) = oneshot::channel();
                                        pending.insert(tag, tx);
                                        let shared2 = Arc::clone(shared);
                                        let cmd_tx2 = cmd_tx.clone();
                                        tokio::spawn(async move {
                                            let res = match tokio::time::timeout(std::time::Duration::from_secs(50), rx).await {
                                                Ok(Ok(Ok(_))) => Ok(code),
                                                Ok(Ok(Err(e))) => Err(e),
                                                Ok(Err(_)) => Err("Closed".into()),
                                                Err(_) => Err("Timed out".into()),
                                            };
                                            if let Ok(c) = &res {
                                                shared2.emit("pair.code", json!({ "phone": phone, "code": c }));
                                            } else {
                                                // a refused pairing leaves stale creds.me behind — reset like Baileys
                                                shared2.emit("pair.failed", json!({ "reason": res.as_ref().err().cloned().unwrap_or_default() }));
                                                let _ = cmd_tx2.send(Cmd::PairReset);
                                            }
                                            if let Some(reply) = reply {
                                                let _ = reply.send(res);
                                            }
                                        });
                                    }
                                    Err(e) => {
                                        if let Some(r) = reply {
                                            let _ = r.send(Err(e));
                                        }
                                    }
                                }
                            }
                            Err(e) => {
                                if let Some(r) = reply {
                                    let _ = r.send(Err(e));
                                }
                            }
                        }
                    }
                    Some(Cmd::PairReset) => {
                        creds.pairing_code = None;
                        creds.me = None;
                        save_creds(shared, &creds);
                    }
                    None => {
                        result = Err("api channel closed".into());
                        break;
                    }
                }
            }
            _ = keepalive.tick() => {
                let tag = next_tag(&mut tag_epoch, &tag_prefix);
                let mut ping = proto::Node::new("iq", vec![
                    ("id", tag.as_str()),
                    ("to", "@s.whatsapp.net"),
                    ("type", "get"),
                    ("xmlns", "w:p"),
                ]);
                ping.content = proto::NodeContent::Children(vec![proto::Node::new("ping", vec![])]);
                if let Err(e) = send_node(&mut io, &mut transport, &ping).await {
                    result = Err(format!("keepalive: {e}"));
                    break;
                }
            }
            msg = io.stream.next() => {
                match msg {
                    Some(Ok(WsMessage::Binary(b))) => {
                        io.recv_buf.extend_from_slice(&b);
                        loop {
                            let frame = match crypto::unframe(&io.recv_buf) {
                                Some((f, used)) => {
                                    io.recv_buf.drain(..used);
                                    f
                                }
                                None => break,
                            };
                            if frame.is_empty() { continue; }
                            let plaintext = match transport.decrypt(&frame) {
                                Some(pt) => pt,
                                None => {
                                    warn!("frame decrypt failed ({} bytes)", frame.len());
                                    continue;
                                }
                            };
                            let node = match decode_frame_plaintext(&plaintext) {
                                Ok(n) => n,
                                Err(e) => {
                                    warn!("node decode: {e}");
                                    continue;
                                }
                            };
                            if let Err(e) = handle_node(shared, &mut creds, &mut io, &mut transport, &mut pending, &mut pair_finish_tag, &mut tag_epoch, &tag_prefix, &node).await {
                                result = Err(e);
                                break;
                            }
                        }
                        if result.is_err() { break; }
                    }
                    Some(Ok(WsMessage::Text(t))) => {
                        let text = t.as_str();
                        if text.contains("xmlstreamend") {
                            result = Err("stream end".into());
                            break;
                        }
                    }
                    Some(Ok(_)) => {}
                    Some(Err(e)) => {
                        result = Err(format!("edge: {e}"));
                        break;
                    }
                    None => {
                        result = Err("edge closed".into());
                        break;
                    }
                }
            }
        }
    }

    shared.connected.store(false, Ordering::SeqCst);
    {
        let mut guard = shared.session_api.lock().unwrap();
        *guard = None;
    }
    for (_, tx) in pending.drain() {
        let _ = tx.send(Err("closed".into()));
    }
    shared.emit("connection.state", json!({ "state": "disconnected" }));
    result
}

async fn send_frame(io: &mut SessionIo, data: &[u8]) -> Result<(), String> {
    // the WA connection header ('W','A',6,dictVersion) rides the FIRST frame
    let mut out = Vec::with_capacity(data.len() + 7);
    if !io.header_sent {
        out.extend_from_slice(&wa_conn_header());
        io.header_sent = true;
    }
    out.extend_from_slice(&crate::crypto::frame(data));
    io.sink
        .send(WsMessage::Binary(out.into()))
        .await
        .map_err(|e| format!("send: {e}"))
}

async fn send_node(
    io: &mut SessionIo,
    transport: &mut Transport,
    node: &proto::Node,
) -> Result<(), String> {
    let encoded = encode_node(node);
    let ct = transport.encrypt(&encoded);
    send_frame(io, &ct).await
}

/// Read one complete frame with a timeout (handshake phase).
async fn recv_frame(io: &mut SessionIo, timeout_secs: u64) -> Result<Vec<u8>, String> {
    let deadline = tokio::time::Duration::from_secs(timeout_secs);
    loop {
        if let Some((frame, used)) = crate::crypto::unframe(&io.recv_buf) {
            io.recv_buf.drain(..used);
            return Ok(frame);
        }
        let msg = tokio::time::timeout(deadline, io.stream.next())
            .await
            .map_err(|_| "handshake timeout".to_string())?
            .ok_or("edge closed during handshake")?
            .map_err(|e| format!("ws: {e}"))?;
        match msg {
            WsMessage::Binary(b) => io.recv_buf.extend_from_slice(&b),
            WsMessage::Text(t) => return Err(format!("text during handshake: {}", t)),
            _ => {}
        }
    }
}

// ---------------- node handling ----------------

#[allow(clippy::too_many_arguments)]
async fn handle_node(
    shared: &Arc<Shared>,
    creds: &mut Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    pending: &mut HashMap<String, oneshot::Sender<Result<proto::Node, String>>>,
    pair_finish_tag: &mut Option<String>,
    tag_epoch: &mut u32,
    tag_prefix: &str,
    node: &proto::Node,
) -> Result<(), String> {
    debug!("CB node: {} attrs={} children={}", node.tag, node.attr_str_summary(), node.child_tags_summary());
    match node.tag.as_str() {
        "iq" => handle_iq(shared, creds, io, transport, pending, pair_finish_tag, tag_epoch, tag_prefix, node).await,
        "success" => {
            info!("CB:success — connection fully open");
            shared.emit("connection.state", json!({ "state": "open" }));
            // passive active + prekeys so the account is a valid receiver
            *tag_epoch += 1;
            let tag = format!("{tag_prefix}pa{}", *tag_epoch);
            let mut active = proto::Node::new("iq", vec![
                ("to", "@s.whatsapp.net"),
                ("type", "set"),
                ("id", tag.as_str()),
                ("xmlns", "passive"),
            ]);
            active.content =
                proto::NodeContent::Children(vec![proto::Node::new("active", vec![])]);
            let _ = send_node(io, transport, &active).await;
            let _ = upload_prekeys(shared, creds, io, transport, tag_epoch, tag_prefix).await;
            Ok(())
        }
        "failure" => {
            let reason = node.attr("reason").unwrap_or("500").to_string();
            // 401/403/409 on a REGISTERED login = the edge rejected this
            // device (unlinked from the primary phone / stale creds). Reset
            // so the app falls back to pairing instead of faking a login.
            if creds.registered && matches!(reason.as_str(), "401" | "403" | "409") {
                warn!("login rejected by edge (reason {reason}) — resetting session");
                creds.registered = false;
                creds.me = None;
                creds.pairing_code = None;
                save_creds(shared, creds);
                shared.emit("pair.failed", json!({ "reason": "unlinked" }));
            }
            Err(format!("stream failure ({reason})"))
        }
        "stream:error" => {
            let reason = node
                .child("conflict")
                .map(|_| "conflict")
                .or_else(|| node.child("item-not-found").map(|_| "item-not-found"))
                .unwrap_or("stream");
            Err(format!("stream error ({reason})"))
        }
        "xmlstreamend" => Err("xmlstreamend".into()),
        "message" => {
            // E2E payload decryption lands in the next release; surface the
            // envelope now so the notification pipeline sees traffic.
            let id = node.attr("id").unwrap_or("").to_string();
            let from = node.attr("from").unwrap_or("").to_string();
            if !id.is_empty() && !from.is_empty() {
                shared.emit("message.raw", json!({
                    "id": id, "from": from, "type": node.attr("type").unwrap_or(""),
                }));
            }
            Ok(())
        }
        "receipt" => Ok(()),
        "ib" => Ok(()),
        "notification" => {
            if node.child("link_code_companion_reg").is_some() {
                companion_finish(shared, creds, io, transport, pending, pair_finish_tag, node, tag_epoch, tag_prefix).await
            } else {
                Ok(())
            }
        }
        _ => Ok(()),
    }
}

#[allow(clippy::too_many_arguments)]
async fn handle_iq(
    shared: &Arc<Shared>,
    creds: &mut Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    pending: &mut HashMap<String, oneshot::Sender<Result<proto::Node, String>>>,
    pair_finish_tag: &mut Option<String>,
    tag_epoch: &mut u32,
    tag_prefix: &str,
    node: &proto::Node,
) -> Result<(), String> {
    let id = node.attr("id").unwrap_or("").to_string();
    let iq_type = node.attr("type").unwrap_or("");

    match iq_type {
        "result" | "error" => {
            if iq_type == "error" {
                let err_node = node.child("error");
                let ecode = err_node.and_then(|e| e.attr("code")).unwrap_or("");
                let etext = err_node.and_then(|e| e.attr("text")).unwrap_or("");
                if ecode != "" || etext != "" {
                    info!("iq error detail: code={ecode} text={etext}");
                }
            }
            if let Some(tx) = pending.remove(&id) {
                if iq_type == "error" {
                    // the error rides the <error code="..." text="..."/> child
                    let err_node = node.child("error");
                    let code = err_node
                        .and_then(|e| e.attr("code"))
                        .unwrap_or(node.attr("error-code").unwrap_or(""));
                    let text = err_node
                        .and_then(|e| e.attr("text"))
                        .unwrap_or(node.attr("error-text").unwrap_or(""));
                    info!(
                        "iq error reply: code={} text={} children={}",
                        code, text, node.child_tags_summary()
                    );
                    let _ = tx.send(Err(short_iq_error(code, text)));
                } else {
                    let _ = tx.send(Ok(node.clone()));
                }
            }
            // the edge's verdict on the pairing itself
            if *pair_finish_tag == Some(id.clone()) {
                *pair_finish_tag = None;
                if iq_type == "result" {
                    info!("companion_finish accepted — device truly linked");
                    creds.registered = true;
                    save_creds(shared, creds);
                    let jid = creds.phone_jid().unwrap_or_default();
                    shared.emit("pair.linked", json!({ "jid": jid }));
                } else {
                    let err_node = node.child("error");
                    let code = err_node.and_then(|e| e.attr("code")).unwrap_or("");
                    let text = err_node.and_then(|e| e.attr("text")).unwrap_or("");
                    warn!("companion_finish refused (code={code} text={text}) — resetting");
                    creds.registered = false;
                    creds.me = None;
                    creds.pairing_code = None;
                    save_creds(shared, creds);
                    shared.emit("pair.failed", json!({ "reason": short_iq_error(&code, &text) }));
                }
            }
            Ok(())
        }
        "set" => {
            if let Some(pair_success) = node.child("pair-success") {
                return configure_pairing(shared, creds, io, transport, node, pair_success).await;
            }
            if node.child("ping").is_some() {
                let mut pong = proto::Node::new("iq", vec![
                    ("to", "@s.whatsapp.net"),
                    ("type", "result"),
                    ("id", id.as_str()),
                ]);
                pong.content =
                    proto::NodeContent::Children(vec![proto::Node::new("result", vec![
                        ("type", "ping"),
                    ])]);
                let _ = send_node(io, transport, &pong).await;
            } else {
                // unhandled server-initiated iq — answer with an empty result
                // so the server never stalls waiting on us
                let mut reply = proto::Node::new("iq", vec![
                    ("to", node.attr("from").unwrap_or("s.whatsapp.net")),
                    ("type", "result"),
                    ("id", id.as_str()),
                ]);
                reply.content = proto::NodeContent::None;
                let _ = send_node(io, transport, &reply).await;
            }
            let _ = (shared, tag_epoch, tag_prefix);
            Ok(())
        }
        "get" => {
            let mut reply = proto::Node::new("iq", vec![
                ("to", node.attr("from").unwrap_or("s.whatsapp.net")),
                ("type", "result"),
                ("id", id.as_str()),
            ]);
            reply.content = proto::NodeContent::None;
            let _ = send_node(io, transport, &reply).await;
            let _ = (shared, tag_epoch, tag_prefix);
            Ok(())
        }
        _ => {
            let _ = (shared, tag_epoch, tag_prefix);
            Ok(())
        }
    }
}

fn short_iq_error(code: &str, text: &str) -> String {
    if text.contains("rate-overlimit") {
        "Wait a moment".into()
    } else if text.contains("not-authorized") || code == "401" {
        "Code refused".into()
    } else if !code.is_empty() {
        format!("Failed ({code})")
    } else {
        "Failed".into()
    }
}

// ---------------- pairing code flow ----------------

/// Wrap our pairing ephemeral public with the PBKDF2-derived code key —
/// the exact `generatePairingKey` from Baileys.
fn generate_pairing_key(creds: &Creds, code: &str) -> Vec<u8> {
    let salt = crypto::random_bytes(32);
    let iv: [u8; 16] = crypto::random_bytes(16)[..16].try_into().expect("iv");
    let key = crypto::pbkdf2_sha256(code.as_bytes(), &salt, PBKDF2_ITERS, 32);
    let mut key32 = [0u8; 32];
    key32.copy_from_slice(&key);
    let ciphered = crypto::aes256_ctr(&key32, &iv, &creds.pairing_ephemeral_pair().public);
    let mut out = Vec::with_capacity(80);
    out.extend_from_slice(&salt);
    out.extend_from_slice(&iv);
    out.extend_from_slice(&ciphered);
    out
}

/// Build the companion_hello pairing request. SYNC — must not await inside
/// the session select loop. Returns (code, tag, ready-to-send node).
fn pairing_hello_prepare(
    shared: &Arc<Shared>,
    creds: &mut Creds,
    phone: &str,
) -> Result<(String, String, proto::Node), String> {
    let phone = phone.replace(['+', ' ', '-', '(', ')'], "");
    if phone.len() < 7 || !phone.chars().all(|c| c.is_ascii_digit()) {
        return Err("Bad number".into());
    }
    let code = creds.start_pairing(&phone);
    save_creds(shared, creds);
    {
        let db = shared.db.lock().unwrap();
        db.save_pref("pairing_phone", &phone).ok();
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap_or_default()
            .as_millis() as i64;
        db.save_pref("pairing_started_at", &now.to_string()).ok();
    }

    let wrapped = generate_pairing_key(creds, &code);
    let noise_pub = creds.noise_key_pair().public;

    let mut reg = proto::Node::new("link_code_companion_reg", vec![
        ("jid", format!("{phone}@s.whatsapp.net").as_str()),
        ("stage", "companion_hello"),
        ("should_show_push_notification", "true"),
    ]);
    reg.content = proto::NodeContent::Children(vec![
        child_bytes("link_code_pairing_wrapped_companion_ephemeral_pub", &wrapped),
        child_bytes("companion_server_auth_key_pub", &noise_pub),
        // these three are JS strings on Baileys' wire (token-encoded) —
        // buffers decode to the wrong type server-side and 400 the stream
        child_str("companion_platform_id", "1"),
        child_str("companion_platform_display", "Chrome (Android)"),
        child_str("link_code_pairing_nonce", "0"),
    ]);
    // Baileys-identical message tag: prefix + monotonic seq (the epoch form
    // the edge expects on md iqs)
    let tag = format!("{}{}", tag_suffix(), TAG_SEQ.fetch_add(1, Ordering::SeqCst) + 1);
    let mut iq = proto::Node::new("iq", vec![
        ("to", "@s.whatsapp.net"),
        ("type", "set"),
        ("id", tag.as_str()),
        ("xmlns", "md"),
    ]);
    iq.content = proto::NodeContent::Children(vec![reg]);
    Ok((code, tag, iq))
}

/// The server answered the companion_hello IQ — wire its reply into the
/// awaiting request. Called from handle_iq via pending map; nothing to do
/// here because pairing_code_request uses pending insertion on send.
async fn configure_pairing(
    shared: &Arc<Shared>,
    creds: &mut Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    iq: &proto::Node,
    pair_success: &proto::Node,
) -> Result<(), String> {
    let msg_id = iq.attr("id").unwrap_or("").to_string();
    let device_identity = pair_success
        .child("device-identity")
        .and_then(|n| n.bytes().map(|b| b.to_vec()))
        .ok_or("pair: no device-identity")?;
    let device_node = pair_success.child("device").ok_or("pair: no device")?;
    let jid = device_node.attr("jid").unwrap_or("").to_string();
    let lid = device_node.attr("lid").unwrap_or("").to_string();
    let biz = pair_success
        .child("biz")
        .and_then(|b| b.attr("name"))
        .unwrap_or("")
        .to_string();
    let platform = pair_success
        .child("platform")
        .and_then(|p| p.attr("name"))
        .unwrap_or("")
        .to_string();

    let hmac_msg = proto::AdvSignedDeviceIdentityHmac::decode(device_identity.as_slice())
        .map_err(|e| format!("pair: adv hmac decode: {e}"))?;
    let details = hmac_msg.details.clone().ok_or("pair: no adv details")?;
    let hmac = hmac_msg.hmac.clone().ok_or("pair: no adv hmac")?;
    let account_type = hmac_msg.account_type.unwrap_or(0);

    // verify HMAC with the adv secret derived during companion_finish
    let prefix: &[u8] = if account_type == proto::AdvEncryptionType::Hosted as i32 {
        &[6, 5]
    } else {
        &[6, 0]
    };
    let adv_key = crate::creds::b64_decode(&creds.adv_secret_key);
    let mut mac_input = Vec::with_capacity(prefix.len() + details.len());
    mac_input.extend_from_slice(prefix);
    mac_input.extend_from_slice(&details);
    let expect = crypto::hmac_sha256(&adv_key, &mac_input);
    if expect != hmac {
        return Err("pair: invalid account signature".into());
    }

    let account = proto::AdvSignedDeviceIdentity::decode(details.as_slice())
        .map_err(|e| format!("pair: adv decode: {e}"))?;
    let account_sig_key = account.account_signature_key.clone().ok_or("pair: no sig key")?;
    let account_signature = account.account_signature.clone().unwrap_or_default();
    let device_details = account.details.clone().ok_or("pair: no device details")?;
    let device_identity_proto = proto::AdvDeviceIdentity::decode(device_details.as_slice())
        .map_err(|e| format!("pair: device identity: {e}"))?;

    // verify the account signature (ed25519 over prefix||details||identity pub)
    let ident_pub = creds.identity_public();
    let mut account_msg = Vec::new();
    account_msg.extend_from_slice(&[6, 0]);
    account_msg.extend_from_slice(&device_details);
    account_msg.extend_from_slice(&ident_pub);
    if !crypto::ed25519_verify(&account_sig_key, &account_msg, &account_signature) {
        return Err("pair: account signature verify failed".into());
    }

    // sign the device identity ourselves
    let mut device_msg = Vec::new();
    device_msg.extend_from_slice(&[6, 1]);
    device_msg.extend_from_slice(&device_details);
    device_msg.extend_from_slice(&ident_pub);
    device_msg.extend_from_slice(&account_sig_key);
    let (device_signature, _) = crypto::sign_ed25519(&creds.identity_seed(), &device_msg);

    // reply with the signed device identity (accountSignatureKey omitted)
    let reply_account = proto::AdvSignedDeviceIdentity {
        details: Some(device_details.clone()),
        account_signature_key: None,
        account_signature: account.account_signature.clone(),
        device_signature: Some(device_signature.to_vec()),
    };
    let mut reply_bytes = Vec::with_capacity(reply_account.encoded_len());
    reply_account
        .encode(&mut reply_bytes)
        .map_err(|e| format!("pair: encode: {e}"))?;

    let mut device_identity_reply = proto::Node::new("device-identity", vec![
        ("key-index", device_identity_proto.key_index.unwrap_or(0).to_string().as_str()),
    ]);
    device_identity_reply.content = proto::NodeContent::Bytes(reply_bytes);
    let mut pair_device_sign = proto::Node::new("pair-device-sign", vec![]);
    pair_device_sign.content =
        proto::NodeContent::Children(vec![device_identity_reply]);
    let mut reply = proto::Node::new("iq", vec![
        ("to", "@s.whatsapp.net"),
        ("type", "result"),
        ("id", msg_id.as_str()),
    ]);
    reply.content = proto::NodeContent::Children(vec![pair_device_sign]);
    send_node(io, transport, &reply).await?;

    creds.bind_me(&jid, &lid, &biz);
    save_creds(shared, creds);
    info!("pairing configured (platform={platform}) — device identity signed");
    shared.emit("pair.confirmed", json!({ "jid": jid, "lid": lid, "platform": platform }));
    Ok(())
}

/// link_code_companion_reg notification — the primary phone confirmed the code.
async fn companion_finish(
    shared: &Arc<Shared>,
    creds: &mut Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    pending: &mut HashMap<String, oneshot::Sender<Result<proto::Node, String>>>,
    pair_finish_tag: &mut Option<String>,
    node: &proto::Node,
    tag_epoch: &mut u32,
    tag_prefix: &str,
) -> Result<(), String> {
    let reg = node.child("link_code_companion_reg").ok_or("link: no child")?;
    let _ref = reg
        .child("link_code_pairing_ref")
        .and_then(|n| n.bytes().map(|b| b.to_vec()))
        .ok_or("link: no ref")?;
    let primary_identity_pub: [u8; 32] = reg
        .child("primary_identity_pub")
        .and_then(|n| n.bytes().map(|b| b.to_vec()))
        .and_then(|b| b.try_into().ok())
        .ok_or("link: no primary identity")?;
    let wrapped_primary = reg
        .child("link_code_pairing_wrapped_primary_ephemeral_pub")
        .and_then(|n| n.bytes().map(|b| b.to_vec()))
        .ok_or("link: no wrapped primary")?;

    let code = creds
        .pairing_code
        .clone()
        .ok_or("link: no pending pairing code")?;
    if wrapped_primary.len() < 80 {
        return Err("link: short wrapped key".into());
    }
    let salt = &wrapped_primary[0..32];
    let iv: [u8; 16] = wrapped_primary[32..48].try_into().expect("iv");
    let key = crypto::pbkdf2_sha256(code.as_bytes(), salt, PBKDF2_ITERS, 32);
    let mut key32 = [0u8; 32];
    key32.copy_from_slice(&key);
    let primary_eph_pub: [u8; 32] = crypto::aes256_ctr(&key32, &iv, &wrapped_primary[48..80])
        .try_into()
        .map_err(|_| "link: unwrap")?;

    let eph_pair = creds.pairing_ephemeral_pair();
    let companion_shared = eph_pair.shared_secret(&primary_eph_pub);

    let link_salt = crypto::random_bytes(32);
    let link_key = crypto::hkdf_sha256(
        &companion_shared,
        &link_salt,
        b"link_code_pairing_key_bundle_encryption_key",
        32,
    );
    let mut link_key32 = [0u8; 32];
    link_key32.copy_from_slice(&link_key);

    let ident_pair = creds.identity_key_pair();
    let random = crypto::random_bytes(32);
    let mut payload = Vec::with_capacity(96);
    payload.extend_from_slice(&ident_pair.public);
    payload.extend_from_slice(&primary_identity_pub);
    payload.extend_from_slice(&random);
    let iv2: [u8; 12] = crypto::random_bytes(12)[..12].try_into().expect("iv");
    let encrypted = crypto::gcm_seal(&link_key32, &iv2, &payload, b"")
        .map_err(|_| "link: seal")?;
    let mut enc_payload = Vec::with_capacity(32 + 12 + encrypted.len());
    enc_payload.extend_from_slice(&link_salt);
    enc_payload.extend_from_slice(&iv2);
    enc_payload.extend_from_slice(&encrypted);

    // adv secret: HKDF(companionShared || identityShared || random, info="adv_secret")
    let identity_shared = ident_pair.shared_secret(&primary_identity_pub);
    let mut identity_payload = Vec::with_capacity(96);
    identity_payload.extend_from_slice(&companion_shared);
    identity_payload.extend_from_slice(&identity_shared);
    identity_payload.extend_from_slice(&random);
    creds.adv_secret_key = b64_encode(&crypto::hkdf_sha256_noinfo(&identity_payload, &[], 32));

    let me_jid = creds.phone_jid().ok_or("link: no me jid")?;
    *tag_epoch += 1;
    let tag = format!("{tag_prefix}lf{}", *tag_epoch);
    let mut reg_reply = proto::Node::new("link_code_companion_reg", vec![
        ("jid", me_jid.as_str()),
        ("stage", "companion_finish"),
    ]);
    reg_reply.content = proto::NodeContent::Children(vec![
        child_bytes("link_code_pairing_wrapped_key_bundle", &enc_payload),
        child_bytes("companion_identity_public", &ident_pair.public),
        child_bytes("link_code_pairing_ref", &_ref),
    ]);
    let mut iq = proto::Node::new("iq", vec![
        ("to", "@s.whatsapp.net"),
        ("type", "set"),
        ("id", tag.as_str()),
        ("xmlns", "md"),
    ]);
    iq.content = proto::NodeContent::Children(vec![reg_reply]);
    send_node(io, transport, &iq).await?;
    // the edge's iq result for THIS tag is the verdict — park the waiter and
    // let handle_iq flip registered=true only when it answers `result`.
    // (Previously registered was set true here, before any confirmation —
    // that is exactly how the app ended up faking a logged-in home screen.)
    let (tx, rx) = oneshot::channel();
    pending.insert(tag.clone(), tx);
    *pair_finish_tag = Some(tag.clone());
    let shared2 = Arc::clone(shared);
    tokio::spawn(async move {
        let verdict = match tokio::time::timeout(std::time::Duration::from_secs(50), rx).await {
            Ok(Ok(Ok(_))) => None, // handled by handle_iq (registered flip + events)
            Ok(Ok(Err(e))) => Some(e),
            Ok(Err(_)) => Some("Closed".to_string()),
            Err(_) => Some("Timed out".to_string()),
        };
        // on timeout/close the session loop is going down anyway; make sure
        // the stale pairing state never survives as a fake login
        if let Some(reason) = verdict {
            warn!("companion_finish verdict lost: {reason}");
            shared2.emit("pair.failed", json!({ "reason": reason }));
        }
    });

    save_creds(shared, creds);
    shared.emit("pair.finish", json!({ "jid": me_jid }));
    info!("companion_finish sent — awaiting edge verdict");
    Ok(())
}

// ---------------- prekeys ----------------

async fn upload_prekeys(
    _shared: &Arc<Shared>,
    creds: &mut Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    tag_epoch: &mut u32,
    tag_prefix: &str,
) -> Result<(), String> {
    const BATCH: u32 = 100;
    let start_id = creds.next_prekey_id.max(1);
    let identity_pub = creds.identity_public();
    let mut list = Vec::with_capacity(BATCH as usize);
    for id in start_id..start_id + BATCH {
        let pair = crypto::X25519Pair::generate();
        let mut key = proto::Node::new("key", vec![]);
        key.content = proto::NodeContent::Children(vec![
            child_bytes("id", &be24(id)),
            child_bytes("value", &pair.public),
        ]);
        list.push(key);
    }
    creds.next_prekey_id = start_id + BATCH;

    let mut sk = proto::Node::new("skey", vec![]);
    sk.content = proto::NodeContent::Children(vec![
        child_bytes("id", &be24(creds.signed_prekey.key_id)),
        child_bytes("value", &creds.signed_prekey_pair().public),
        child_bytes("signature", &hex::decode(&creds.signed_prekey.signature).unwrap_or_default()),
    ]);

    let mut reg_node = proto::Node::new("registration", vec![]);
    reg_node.content = proto::NodeContent::Bytes(be32(creds.registration_id));
    let mut type_node = proto::Node::new("type", vec![]);
    type_node.content = proto::NodeContent::Bytes(vec![5]);
    let mut ident_node = proto::Node::new("identity", vec![]);
    ident_node.content = proto::NodeContent::Bytes(identity_pub);
    let mut list_node = proto::Node::new("list", vec![]);
    list_node.content = proto::NodeContent::Children(list);

    let tag = {
        *tag_epoch += 1;
        format!("{tag_prefix}pk{}", *tag_epoch)
    };
    let mut iq = proto::Node::new("iq", vec![
        ("to", "@s.whatsapp.net"),
        ("type", "set"),
        ("id", tag.as_str()),
        ("xmlns", "encrypt"),
    ]);
    iq.content = proto::NodeContent::Children(vec![
        reg_node,
        type_node,
        ident_node,
        list_node,
        sk,
    ]);
    send_node(io, transport, &iq).await?;
    info!("uploaded {BATCH} one-time prekeys (from {start_id})");
    Ok(())
}

// ---------------- client payload ----------------

fn build_client_payload(creds: &Creds, wa_version: [u32; 3]) -> ClientPayload {
    let user_agent = proto::UserAgent {
        platform: Some(UaPlatform::Web as i32),
        app_version: Some(proto::AppVersion {
            primary: Some(wa_version[0]),
            secondary: Some(wa_version[1]),
            tertiary: Some(wa_version[2]),
        }),
        mcc: Some("000".into()),
        mnc: Some("000".into()),
        os_version: Some("0.1".into()),
        device: Some("Desktop".into()),
        os_build_number: Some("0.1".into()),
        release_channel: Some(0),
        locale_language_iso6391: Some("en".into()),
        locale_country_iso31661_alpha2: Some("US".into()),
    };

    let base = ClientPayload {
        connect_type: Some(ConnectType::WifiUnknown as i32),
        connect_reason: Some(ConnectReason::UserActivated as i32),
        user_agent: Some(user_agent),
        web_info: Some(proto::WebInfo {
            web_sub_platform: Some(proto::WebSubPlatform::WebBrowser as i32),
        }),
        ..Default::default()
    };

    if creds.registered && creds.me.is_some() {
        // login payload: username + device from the stored JID
        let me = creds.me.clone().unwrap();
        let (user, device) = split_jid(&me.id);
        ClientPayload {
            username: user.parse::<u64>().ok(),
            device: Some(device.unwrap_or(0)),
            passive: Some(true),
            pull: Some(true),
            lid_db_migrated: Some(false),
            ..base
        }
    } else {
        // registration payload (companion linking)
        let identity_pub = creds.identity_public();
        let skey = creds.signed_prekey_pair();
        let md5_of_version = {
            use md5::Digest;
            let mut h = md5::Md5::new();
            h.update(format!("{}.{}.{}", wa_version[0], wa_version[1], wa_version[2]));
            h.finalize().to_vec()
        };
        let device_props = proto::DeviceProps {
            os: Some("Mac OS".into()),
            version: Some(proto::AppVersion {
                primary: Some(10),
                secondary: Some(15),
                tertiary: Some(7),
            }),
            platform_type: Some(1), // CHROME — proven valid companion platform
            require_full_sync: Some(true),
            history_sync_config: Some(proto::HistorySyncConfig {
                storage_quota_mb: Some(10240),
                inline_initial_payload_in_e2ee_msg: Some(true),
                support_bot_user_agent_chat_history: Some(true),
                support_cag_reactions_and_polls: Some(true),
                support_biz_hosted_msg: Some(true),
                support_recent_sync_chunk_message_count_tuning: Some(true),
                support_hosted_group_msg: Some(true),
                support_fbid_bot_chat_history: Some(true),
                support_message_association: Some(true),
                support_group_history: Some(true),
            }),
        };
        let mut props_buf = Vec::with_capacity(device_props.encoded_len());
        device_props.encode(&mut props_buf).ok();
        let mut sig_bytes = hex::decode(&creds.signed_prekey.signature).unwrap_or_default();
        sig_bytes.truncate(64);

        ClientPayload {
            passive: Some(false),
            pull: Some(false),
            device_pairing_data: Some(proto::DevicePairingRegistrationData {
                e_regid: Some(be32(creds.registration_id)),
                e_keytype: Some(vec![5]),
                e_ident: Some(identity_pub),
                e_skey_id: Some(be24(creds.signed_prekey.key_id)),
                e_skey_val: Some(skey.public.to_vec()),
                e_skey_sig: Some(sig_bytes),
                build_hash: Some(md5_of_version),
                device_props: Some(props_buf),
            }),
            ..base
        }
    }
}

// ---------------- helpers ----------------

/// Base64 decode for API handlers (standard alphabet; invalid input -> empty).
pub fn decode_base64(input: &str) -> Result<Vec<u8>, String> {
    Ok(crate::creds::b64_decode(input))
}

/// Stable random-ish message-tag prefix shared by session-generated nodes.
fn tag_suffix() -> String {
    let b = crypto::random_bytes(4);
    format!(
        "{}.{}-",
        u16::from_be_bytes([b[0], b[1]]),
        u16::from_be_bytes([b[2], b[3]])
    )
}

fn child_str(tag: &str, value: &str) -> proto::Node {
    proto::Node {
        tag: tag.to_string(),
        attrs: vec![],
        content: proto::NodeContent::Str(value.to_string()),
    }
}

fn child_bytes(tag: &str, data: &[u8]) -> proto::Node {
    let mut n = proto::Node::new(tag, vec![]);
    n.content = proto::NodeContent::Bytes(data.to_vec());
    n
}

fn be32(v: u32) -> Vec<u8> {
    v.to_be_bytes().to_vec()
}

fn be24(v: u32) -> Vec<u8> {
    vec![(v >> 16) as u8, (v >> 8) as u8, v as u8]
}

fn split_jid(jid: &str) -> (String, Option<u32>) {
    let (user_device, _) = jid.split_once('@').unwrap_or((jid, ""));
    match user_device.split_once(':') {
        Some((u, d)) => (u.to_string(), d.parse().ok()),
        None => (user_device.to_string(), None),
    }
}

fn b64_encode(data: &[u8]) -> String {
    use std::fmt::Write as _;
    const TABLE: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::new();
    for chunk in data.chunks(3) {
        let b0 = chunk[0] as u32;
        let b1 = *chunk.get(1).unwrap_or(&0) as u32;
        let b2 = *chunk.get(2).unwrap_or(&0) as u32;
        let n = (b0 << 16) | (b1 << 8) | b2;
        out.push(TABLE[((n >> 18) & 63) as usize] as char);
        out.push(TABLE[((n >> 12) & 63) as usize] as char);
        if chunk.len() > 1 {
            out.push(TABLE[((n >> 6) & 63) as usize] as char);
        } else {
            out.push('=');
        }
        if chunk.len() > 2 {
            out.push(TABLE[(n & 63) as usize] as char);
        } else {
            out.push('=');
        }
    }
    let _ = write!(out, "");
    out
}

fn load_creds(shared: &Arc<Shared>) -> Creds {
    let db = shared.db.lock().unwrap();
    let stored = db.load_pref("creds").ok();
    drop(db);
    match stored {
        Some(json) if !json.is_empty() => serde_json::from_str::<Creds>(&json).unwrap_or_else(|e| {
            warn!("creds decode failed ({e}) — generating fresh");
            let c = Creds::generate();
            save_creds(shared, &c);
            c
        }),
        _ => {
            let c = Creds::generate();
            save_creds(shared, &c);
            info!("fresh companion credentials generated");
            c
        }
    }
}

fn save_creds(shared: &Arc<Shared>, creds: &Creds) {
    if let Ok(json) = serde_json::to_string(creds) {
        shared.db.lock().unwrap().save_pref("creds", &json).ok();
    }
}

/// Exported for the API router: current pairing state summary.
pub async fn pair_status(shared: &Arc<Shared>) -> serde_json::Value {
    let creds = load_creds(shared);
    json!({
        "connected": shared.connected.load(Ordering::SeqCst),
        "registered": creds.registered,
        "phone": creds.phone_jid(),
        "pairing": creds.pairing_code.is_some(),
    })
}

/// Entry point the API uses to wait for a live session before pairing.
pub async fn wait_session(shared: &Arc<Shared>, secs: u64) -> Option<mpsc::UnboundedSender<Cmd>> {
    let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(secs);
    loop {
        {
            let guard = shared.session_api.lock().unwrap();
            if let Some(tx) = guard.as_ref() {
                return Some(tx.clone());
            }
        }
        if tokio::time::Instant::now() >= deadline {
            return None;
        }
        tokio::time::sleep(std::time::Duration::from_millis(250)).await;
    }
}

/// Send a pairing request through the live session.
pub async fn request_pairing_code(
    shared: &Arc<Shared>,
    phone: &str,
) -> Result<serde_json::Value, String> {
    let tx = wait_session(shared, 12)
        .await
        .ok_or("Offline")?;
    let (reply_tx, reply_rx) = oneshot::channel();
    tx.send(Cmd::PairRequest {
        phone: phone.to_string(),
        reply: Some(reply_tx),
    })
    .map_err(|_| "Offline")?;
    let code = tokio::time::timeout(std::time::Duration::from_secs(60), reply_rx)
        .await
        .map_err(|_| "Timed out".to_string())?
        .map_err(|_| "Closed".to_string())??;
    Ok(json!({ "code": code, "phone": phone }))
}

/// Send a raw node through the session (used by API methods).
pub async fn send_iq(shared: &Arc<Shared>, node: proto::Node) -> Result<proto::Node, String> {
    let tx = wait_session(shared, 8).await.ok_or("Offline")?;
    let id = node.attr("id").unwrap_or("").to_string();
    let (reply_tx, reply_rx) = oneshot::channel();
    tx.send(Cmd::SendNode {
        node,
        reply: Some(reply_tx),
    })
    .map_err(|_| "Offline")?;
    tokio::time::timeout(std::time::Duration::from_secs(25), reply_rx)
        .await
        .map_err(|_| "Timed out".to_string())?
        .map_err(|_| "Closed".to_string())?
}

// keep the pattern import referenced (documented constant)
#[allow(dead_code)]
fn _pattern_ref() -> &'static [u8; 32] {
    NOISE_PATTERN
}

#[allow(dead_code)]
fn _header_ref() -> Vec<u8> {
    wa_conn_header()
}
