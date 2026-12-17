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
use crate::signal;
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
    /// Send a text message to a chat (E2E, X3DH initiator when needed).
    SendMessage {
        to: String,
        text: String,
        audio: Option<proto::AudioMessage>,
        /// optional quoted reply: (id, author, body)
        quote: Option<(String, String, String)>,
        reply: oneshot::Sender<Result<serde_json::Value, String>>,
    },
    /// Delete for everyone (protocol revoke).
    SendRevoke {
        chat: String,
        target_id: String,
        is_group: bool,
        author: String,
    },
    /// Edit a sent message (protocol edit).
    SendEdit {
        chat: String,
        target_id: String,
        new_text: String,
    },
    /// React to a message (protocol reaction).
    SendReaction {
        chat: String,
        target_id: String,
        emoji: String,
    },
    /// Mark messages read in a chat (blue ticks unless privacy hides them).
    SendRead {
        chat: String,
        author: String,
        ids: Vec<String>,
    },
}

pub async fn run(shared: Arc<Shared>) {
    let mut attempt: u64 = 0;
    loop {
        attempt += 1;
        let backoff = std::time::Duration::from_secs((3 + attempt * 2).min(30));
        match connect_cycle(&shared).await {
            Ok(()) => attempt = 0,
            // A reconnect request can arrive while the WhatsApp socket is
            // already open (most importantly after the relay hands newly
            // linked credentials to this process). In that case connect_cycle
            // has already consumed the notification and must restart now,
            // not wait for the ordinary retry backoff.
            Err(e) if e == "reconnect requested" => {
                info!("session reconnect requested — reloading stored credentials");
                attempt = 0;
                continue;
            }
            Err(e) => warn!("session cycle failed (attempt {attempt}): {e}"),
        }
        // Requests made while the connection is down are held by Notify and
        // wake this backoff immediately.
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
    // outbound sends waiting for a prekey bundle (tag -> request)
    let mut pending_sends: HashMap<String, OutboundSend> = HashMap::new();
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
    // a NAT-dead edge keeps the TCP socket open but swallows everything —
    // pings go out, nothing comes back, and the session used to sit "connected"
    // forever while no data ever flowed. Any inbound frame refreshes this;
    // three silent keepalive windows force a clean reconnect.
    let mut last_rx = std::time::Instant::now();

    let mut result: Result<(), String> = Ok(());
    loop {
        tokio::select! {
            // A credential handoff or explicit session.reconnect must also
            // interrupt an already-open socket. Waiting until this cycle
            // naturally drops would leave the engine using stale credentials
            // and prevent the linked-device history sync from ever starting.
            _ = shared.reconnect.notified() => {
                info!("active session reconnect requested; closing stale WhatsApp socket");
                result = Err("reconnect requested".into());
                break;
            }
            cmd = cmd_rx.recv() => {
                match cmd {
                    Some(Cmd::SendNode { node, reply }) => {
                        let id = node.attr("id").unwrap_or("").to_string();
                        match send_node(&mut io, &mut transport, &node).await {
                            Ok(()) => {
                                if let Some(tx) = reply {
                                    pending.retain(|_, waiter| !waiter.is_closed());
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
                    Some(Cmd::SendRevoke { chat, target_id, is_group, author }) => {
                        if let Err(e) = send_protocol_message(shared, &creds, &mut io, &mut transport, &chat, |wmi_key| {
                            wmi_key.remote_jid = Some(chat.clone());
                            wmi_key.from_me = Some(false);
                            wmi_key.id = Some(target_id.clone());
                            if is_group { wmi_key.participant = Some(author.clone()); }
                        }, |msg| {
                            msg.protocol_message = Some(proto::ProtocolMessage {
                                ptype: Some(0),
                                key: Some(proto::MessageKey::default()),
                                ..Default::default()
                            });
                        }).await {
                            warn!("revoke send failed: {e}");
                        }
                    }
                    Some(Cmd::SendEdit { chat, target_id, new_text }) => {
                        if let Err(e) = send_protocol_message(shared, &creds, &mut io, &mut transport, &chat, |wmi_key| {
                            wmi_key.remote_jid = Some(chat.clone());
                            wmi_key.from_me = Some(false);
                            wmi_key.id = Some(target_id.clone());
                        }, |msg| {
                            msg.protocol_message = Some(proto::ProtocolMessage {
                                ptype: Some(14),
                                key: Some(proto::MessageKey::default()),
                                edited_message: Some(Box::new(proto::Message {
                                    conversation: Some(new_text.clone()),
                                    ..Default::default()
                                })),
                                timestamp_ms: Some(crate::pipeline::now_millis()),
                                ..Default::default()
                            });
                        }).await {
                            warn!("edit send failed: {e}");
                        }
                    }
                    Some(Cmd::SendReaction { chat, target_id, emoji }) => {
                        if let Err(e) = send_protocol_message(shared, &creds, &mut io, &mut transport, &chat, |wmi_key| {
                            wmi_key.remote_jid = Some(chat.clone());
                            wmi_key.from_me = Some(false);
                            wmi_key.id = Some(target_id.clone());
                        }, |msg| {
                            msg.reaction_message = Some(proto::ReactionMessage {
                                key: Some(proto::MessageKey::default()),
                                text: if emoji.is_empty() { None } else { Some(emoji.clone()) },
                                timestamp_ms: Some(crate::pipeline::now_millis()),
                                ..Default::default()
                            });
                        }).await {
                            warn!("reaction send failed: {e}");
                        }
                    }
                    Some(Cmd::PairReset) => {
                        creds.pairing_code = None;
                        creds.me = None;
                        save_creds(shared, &creds);
                    }
                    Some(Cmd::SendMessage { to, text, quote, audio, reply }) => {
                        match try_send_text(shared, &creds, &mut io, &mut transport, &mut pending_sends, &to, &text, quote, audio, &mut tag_epoch, &tag_prefix).await {
                            Ok(v) => {
                                let _ = reply.send(Ok(v));
                            }
                            Err(SendError::Fatal(e)) => {
                                let _ = reply.send(Err(e));
                            }
                            Err(SendError::WaitingForBundle(req)) => {
                                // the prekey fetch is in flight — the send
                                // completes when its iq result arrives
                                let mut req = req;
                                req.reply = Some(reply);
                                pending_sends.retain(|_, pending| pending.reply.as_ref().is_some_and(|r| !r.is_closed()));
                                pending_sends.insert(req.bundle_tag.clone(), req);
                            }
                        }
                    }
                    Some(Cmd::SendRead { chat, author, ids }) => {
                        let hide = shared.privacy.read().unwrap().hide_read_receipts;
                        if !hide {
                            for id in &ids {
                                let receipt = crate::pipeline::build_receipt(&chat, id, &author, "read");
                                let _ = send_node(&mut io, &mut transport, &receipt).await;
                            }
                            info!("read receipts sent ({} ids)", ids.len());
                        }
                    }
                    None => {
                        result = Err("api channel closed".into());
                        break;
                    }
                }
            }
            _ = keepalive.tick() => {
                if last_rx.elapsed() > std::time::Duration::from_secs(KEEPALIVE_SECS * 3) {
                    result = Err("keepalive: no edge traffic for 3 windows — reconnecting".into());
                    break;
                }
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
                        last_rx = std::time::Instant::now();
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
                            if let Err(e) = handle_node(shared, &mut creds, &mut io, &mut transport, &mut pending, &mut pending_sends, &mut pair_finish_tag, &mut tag_epoch, &tag_prefix, &node).await {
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

fn call_alert(node: &proto::Node) -> Option<serde_json::Value> {
    let info = node.children().first()?;
    let id = info.attr("call-id").filter(|v| !v.is_empty() && v.len() <= 160)?;
    let ringing = match info.tag.as_str() {
        "offer" if node.attr("offline").is_none() => true,
        "terminate" | "reject" | "accept" | "timeout" => false,
        _ => return None,
    };
    let from = info.attr("call-creator").or_else(|| node.attr("from")).unwrap_or("");
    Some(json!({"id":id,"ringing":ringing,"video":info.child("video").is_some(),
        "chatId":crate::pipeline::strip_device(from)}))
}

#[test]
fn incoming_call_lifecycle() {
    let mut call = proto::Node::new("call",vec![]);
    for (tag, ringing) in [("offer",true),("accept",false),("reject",false),("terminate",false)] {
        call.content = proto::NodeContent::Children(vec![proto::Node::new(tag,vec![("call-id","abc")])]);
        assert_eq!(call_alert(&call).unwrap()["ringing"],ringing);
    }
    call.attrs.push(("offline".into(),"1".into()));
    call.content = proto::NodeContent::Children(vec![proto::Node::new("offer",vec![("call-id","abc")])]);
    assert!(call_alert(&call).is_none());
}

#[allow(clippy::too_many_arguments)]
async fn handle_node(
    shared: &Arc<Shared>,
    creds: &mut Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    pending: &mut HashMap<String, oneshot::Sender<Result<proto::Node, String>>>,
    pending_sends: &mut HashMap<String, OutboundSend>,
    pair_finish_tag: &mut Option<String>,
    tag_epoch: &mut u32,
    tag_prefix: &str,
    node: &proto::Node,
) -> Result<(), String> {
    debug!("CB node: {} attrs={} children={}", node.tag, node.attr_str_summary(), node.child_tags_summary());
    match node.tag.as_str() {
        "iq" => handle_iq(shared, creds, io, transport, pending, pending_sends, pair_finish_tag, tag_epoch, tag_prefix, node).await,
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
            // Ask for server-visible group participants only. No address
            // book is uploaded. Limit refreshes across reconnects.
            let last = db_of(shared).load_pref("group_sync_ts").ok()
                .and_then(|s| s.parse::<i64>().ok()).unwrap_or(0);
            if crate::pipeline::now_millis().saturating_sub(last) >= 12 * 3600 * 1000 {
                let service = Arc::clone(shared);
                tokio::spawn(async move { refresh_group_participants(&service).await; });
            }
            // presence available — the account is live on this device
            let presence = proto::Node::new("presence", vec![("type", "available")]);
            let _ = send_node(io, transport, &presence).await;
            Ok(())
        }
        "failure" => {
            let reason = node.attr("reason").unwrap_or("500").to_string();
            // 401/403 on a REGISTERED login = the edge rejected this device
            // (the user removed the device from their primary phone). Only a
            // REAL unregistration resets the session — that verdict also
            // arrives as an explicit <logged-out/> or "device_removed".
            //
            // 409 / 440 ("conflict") is NOT an unregistration: it means
            // another connection took over the device slot — a stale relay
            // socket closing late, the app reconnecting before the relay
            // signed off, two engine instances racing after a process kill.
            // Baileys and whatsmeow both RECONNECT on conflict. Wiping here
            // was the auto-logout bug: the user links fine, then the relay's
            // goodbye handshake collides with the app's first connect and the
            // credentials were destroyed locally while WhatsApp still had
            // the device registered.
            let conflict = node.child("conflict").is_some()
                || matches!(reason.as_str(), "409" | "440" | "421" | "500" | "503");
            let logged_out = node.child("logged-out").is_some()
                || matches!(reason.as_str(), "401" | "403");
            if creds.registered && logged_out && !conflict {
                warn!("login rejected by edge (reason {reason}) — resetting session");
                creds.registered = false;
                creds.me = None;
                creds.pairing_code = None;
                save_creds(shared, creds);
                shared.emit("pair.failed", json!({ "reason": "unlinked" }));
            } else if creds.registered && conflict {
                warn!("stream failure {reason} (conflict) — device slot raced, reconnecting");
                shared.emit("connection.state", json!({ "state": "reconnecting" }));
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
            handle_message_stanza(shared, creds, io, transport, tag_epoch, tag_prefix, node).await
        }
        "call" => {
            if let Some(data) = call_alert(node) { shared.emit("call.alert", data); }
            Ok(())
        }
        "receipt" => {
            handle_receipt(shared, node);
            Ok(())
        }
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
    pending_sends: &mut HashMap<String, OutboundSend>,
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
            // an outbound send waiting for this prekey bundle?
            if let Some(mut req) = pending_sends.remove(&id) {
                if req.reply.as_ref().is_some_and(|reply| reply.is_closed()) { return Ok(()); }
                match iq_type {
                    "result" => {
                        match complete_send(shared, creds, io, transport, &mut req, node, tag_epoch, tag_prefix).await {
                            Ok(v) => {
                                if let Some(tx) = req.reply.take() { let _ = tx.send(Ok(v)); }
                            }
                            Err(e) => {
                                if let Some(tx) = req.reply.take() { let _ = tx.send(Err(e)); }
                            }
                        }
                    }
                    _ => {
                        if let Some(tx) = req.reply.take() { let _ = tx.send(Err("No key".into())); }
                    }
                }
                return Ok(());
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

    creds.device_identity = hex::encode(proto::AdvSignedDeviceIdentity {
        account_signature_key: Some(account_sig_key),
        ..reply_account
    }.encode_to_vec());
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
    // Baileys: HKDF(advanceSecret, undefined salt, info "adv_secret", 32).
    // An empty info used to be sent here — the derived key differed from what
    // the primary phone computed, the device-identity HMAC then failed and
    // the session died mid-linking: the phone sat on "Couldn't link device".
    creds.adv_secret_key = b64_encode(&crypto::hkdf_sha256(&identity_payload, &[], b"adv_secret", 32));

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
    shared: &Arc<Shared>,
    creds: &mut Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    tag_epoch: &mut u32,
    tag_prefix: &str,
) -> Result<(), String> {
    const BATCH: u32 = 100;
    // Older builds advanced this counter only in memory. Never overwrite a
    // stored one-time key that a delayed sender can still reference.
    let start_id = creds.next_prekey_id.max(db_of(shared).next_unused_prekey()?).max(1);
    if start_id > 0x00ff_ffff - BATCH { return Err("Prekey ID limit".into()); }
    let identity_pub = creds.identity_public();
    let mut list = Vec::with_capacity(BATCH as usize);
    {
        // privates must survive — inbound pkmsgs decrypt against them
        let db = shared.db.lock().unwrap();
        for id in start_id..start_id + BATCH {
            let pair = crypto::X25519Pair::generate();
            let mut key = proto::Node::new("key", vec![]);
            key.content = proto::NodeContent::Children(vec![
                child_bytes("id", &be24(id)),
                child_bytes("value", &pair.public),
            ]);
            list.push(key);
            db.save_pref(&format!("prekey:{id}"), &hex::encode(pair.private)).map_err(|_| "Prekey storage")?;
        }
    }
    creds.next_prekey_id = start_id + BATCH;
    save_creds(shared, creds);

    let mut sk = proto::Node::new("skey", vec![]);
    sk.content = proto::NodeContent::Children(vec![
        child_bytes("id", &be24(creds.signed_prekey.key_id)),
        child_bytes("value", &creds.signed_prekey_pair().public),
        child_bytes("signature", &hex::decode(&creds.signed_prekey.signature).unwrap_or_default()),
    ]);
    {
        let db = shared.db.lock().unwrap();
        db.save_pref("prekey:signed", &creds.signed_prekey.private).ok();
    }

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

/// Adopt a session that was created on the relay (exwa.pages.dev/link).
///
/// The server held the WhatsApp companion connection while the user was away
/// pasting the pairing code; the primary phone accepted; the relay exported
/// the finished key set in THIS crate's exact Creds shape. Validate it hard
/// (a malformed handoff must never replace good credentials), install it as
/// the device credentials, and kick the session loop — the next connect
/// cycle loads the adopted keys and takes the device slot.
pub async fn import_linked_creds(
    shared: &Arc<Shared>,
    value: serde_json::Value,
) -> Result<serde_json::Value, String> {
    if !value.is_object() {
        return Err("creds must be an object".into());
    }
    // SYNC-CRITICAL: pull the relay's one-time prekeys out before the value
    // is consumed by the Creds parse. Every inbound PreKeyMessage — the
    // first message from any contact, the server's re-encryption after a
    // retry receipt, sender-key distributions, history-sync delivery — is
    // encrypted to one of the device's registered one-time prekeys. Those
    // private keys were generated by the relay at registration; if they are
    // not installed here, nothing inbound ever decrypts ("messages don't
    // come").
    let relay_history = value.get("history").cloned().unwrap_or(serde_json::Value::Null);
    let relay_prekeys: Vec<(u32, String)> = value
        .get("prekeys")
        .and_then(|v| v.as_array())
        .map(|list| {
            list.iter()
                .filter_map(|pk| {
                    let id = pk.get("id").and_then(|v| v.as_u64()).unwrap_or(0) as u32;
                    let private = pk.get("private").and_then(|v| v.as_str()).unwrap_or("");
                    if id > 0
                        && hex::decode(private)
                            .map(|b| b.len() == 32)
                            .unwrap_or(false)
                    {
                        Some((id, private.to_lowercase()))
                    } else {
                        None
                    }
                })
                .collect()
        })
        .unwrap_or_default();
    let mut creds_value = value;
    if let Some(object) = creds_value.as_object_mut() {
        object.remove("history");
    }
    let creds: Creds = serde_json::from_value(creds_value).map_err(|e| format!("bad creds: {e}"))?;
    if !creds.registered {
        return Err("session is not marked registered".into());
    }
    let me = creds
        .me
        .as_ref()
        .filter(|m| m.id.contains("@s.whatsapp.net"))
        .ok_or("session has no account jid")?;

    // key material sanity — 32 bytes of hex for every scalar pair
    for (label, key) in [
        ("noise_key", &creds.noise_key),
        ("pairing_ephemeral", &creds.pairing_ephemeral),
        ("signed_identity", &creds.signed_identity),
        ("signed_prekey.private", &creds.signed_prekey.private),
    ] {
        let bytes = hex::decode(key).map_err(|_| format!("{label} is not hex"))?;
        if bytes.len() != 32 {
            return Err(format!("{label} must be 32 bytes, got {}", bytes.len()));
        }
    }
    let sig = hex::decode(&creds.signed_prekey.signature)
        .map_err(|_| "signed_prekey.signature is not hex")?;
    if sig.len() != 64 {
        return Err(format!("signature must be 64 bytes, got {}", sig.len()));
    }
    if creds.adv_secret_key.is_empty() {
        return Err("adv_secret_key missing".into());
    }

    // drop any stale local pairing attempt, then install the adopted session
    {
        let db = shared.db.lock().unwrap();
        let _ = db.save_pref("pairing_phone", "");
        let _ = db.save_pref("pairing_started_at", "");
        // install the relay's one-time prekeys so inbound pkmsg decrypts.
        // Uploads later in this install always start at creds.next_prekey_id
        // (which the relay sets past its own ids) — no collisions.
        let mut imported = 0usize;
        for (id, private) in &relay_prekeys {
            if db.save_pref(&format!("prekey:{id}"), private).is_ok() {
                imported += 1;
            }
        }
        // the signed-prekey lookup reads this pref — persist it here so a
        // pkmsg landing before the first post-import prekey upload (or after
        // a failed upload) still decrypts. This is the same keypair the
        // relay registered server-side; re-uploads later are no-ops.
        let _ = db.save_pref("prekey:signed", &creds.signed_prekey.private);
        info!("relay session imported for {} — reconnecting on the adopted keys ({} one-time prekeys installed)", me.id, imported);
    }
    save_creds(shared, &creds);
    let (history_chats, history_messages) = import_relay_history(shared, &relay_history);
    info!(
        "relay history imported: {history_chats} chats, {history_messages} messages"
    );

    // the running cycle holds the OLD creds in memory — force a fresh cycle
    // so connect_cycle reloads from the store (registered → straight to
    // passive + prekeys + presence, exactly like a plain restart)
    shared.reconnect.notify_one();

    Ok(json!({
        "ok": true,
        "jid": me.id,
        "registered": true,
        "historyChats": history_chats,
        "historyMessages": history_messages,
    }))
}

/// Import the decoded WhatsApp history batches that the relay captured while
/// the one-time companion connection was alive. Messages are protobuf WMI
/// payloads (base64) so they enter the exact same SQLite schema as live
/// messages and are immediately visible to the existing chat UI.
fn import_relay_history(
    shared: &Arc<Shared>,
    history: &serde_json::Value,
) -> (usize, usize) {
    if !history.is_object() {
        return (0, 0);
    }

    fn read_i64(value: &serde_json::Value) -> i64 {
        value
            .as_i64()
            .or_else(|| value.as_u64().and_then(|n| i64::try_from(n).ok()))
            .or_else(|| {
                let object = value.as_object()?;
                let low = object.get("low")?.as_i64()? as u32 as u64;
                let high = object.get("high").and_then(|v| v.as_i64()).unwrap_or(0) as i32 as u32;
                Some(((high as u64) << 32 | low) as i64)
            })
            .unwrap_or(0)
    }

    let chat_values = history
        .get("chats")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();
    let contact_values = history
        .get("contacts")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();
    let message_values = history
        .get("messages")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();

    let mut names = HashMap::<String, String>::new();
    let mut chat_rows = HashMap::<String, crate::store::ChatRow>::new();

    for item in &chat_values {
        let jid = item.get("id").and_then(|v| v.as_str()).unwrap_or("").trim();
        if jid.is_empty() {
            continue;
        }
        let name = item.get("name").and_then(|v| v.as_str()).unwrap_or("").to_string();
        if !name.is_empty() {
            names.insert(jid.to_string(), name.clone());
        }
        chat_rows.insert(
            jid.to_string(),
            crate::store::ChatRow {
                jid: jid.to_string(),
                name,
                last_message: String::new(),
                ts: read_i64(item.get("ts").unwrap_or(&serde_json::Value::Null)),
                unread: read_i64(item.get("unread").unwrap_or(&serde_json::Value::Null)).max(0),
                muted: item.get("muted").and_then(|v| v.as_bool()).unwrap_or(false),
                pinned: item.get("pinned").and_then(|v| v.as_bool()).unwrap_or(false),
                archived: item.get("archived").and_then(|v| v.as_bool()).unwrap_or(false),
                favorite: item.get("favorite").and_then(|v| v.as_bool()).unwrap_or(false),
            },
        );
    }

    let mut contacts = Vec::<(String, String)>::new();
    for item in &contact_values {
        let jid = item.get("id").and_then(|v| v.as_str()).unwrap_or("").trim();
        let name = item.get("name").and_then(|v| v.as_str()).unwrap_or("").trim();
        if !jid.is_empty() && !name.is_empty() {
            names.insert(jid.to_string(), name.to_string());
            contacts.push((jid.to_string(), name.to_string()));
        }
    }

    let mut message_rows = Vec::<crate::store::MessageRow>::new();
    for encoded in &message_values {
        let payload = match encoded.as_str() {
            Some(value) if !value.is_empty() => value,
            _ => continue,
        };
        let bytes = crate::creds::b64_decode(payload);
        if bytes.is_empty() {
            continue;
        }
        let wmi = match proto::WebMessageInfo::decode(bytes.as_slice()) {
            Ok(message) => message,
            Err(error) => {
                warn!("relay history WMI decode failed: {error}");
                continue;
            }
        };
        let key = match wmi.key.as_ref() {
            Some(key) => key,
            None => continue,
        };
        let id = key.id.as_deref().unwrap_or("");
        let chat_id = key.remote_jid.as_deref().unwrap_or("");
        if id.is_empty() || chat_id.is_empty() {
            continue;
        }
        let message = wmi.message.unwrap_or_default();
        let extracted = crate::pipeline::extract_message(&message);
        let ts = (wmi.message_timestamp.unwrap_or(0) as i64) * 1000;
        let push_name = wmi.push_name.clone().unwrap_or_default();
        if !chat_id.ends_with("@g.us") && !key.from_me.unwrap_or(false) && !push_name.is_empty() {
            names.entry(chat_id.to_string()).or_insert(push_name.clone());
        }
        let is_group = chat_id.ends_with("@g.us");
        let sender = if is_group {
            key.participant.clone().or_else(|| wmi.participant.clone()).unwrap_or_default()
        } else {
            String::new()
        };
        if is_group && !sender.is_empty() && !push_name.is_empty() && !key.from_me.unwrap_or(false) {
            let base = crate::pipeline::strip_device(&sender);
            if !names.contains_key(&base) {
                names.insert(base.clone(),push_name.clone());
                contacts.push((base,push_name));
            }
        }
        message_rows.push(crate::store::MessageRow {
            id: id.to_string(),
            chat_id: chat_id.to_string(),
            from_me: key.from_me.unwrap_or(false),
            ts: if ts > 0 { ts } else { crate::pipeline::now_millis() },
            body: extracted.body,
            kind: if chat_id == "status@broadcast" { "status".into() } else { extracted.kind },
            deleted: false,
            view_once: extracted.view_once,
            status: if key.from_me.unwrap_or(false) { "delivered".into() } else { "sent".into() },
            meta: extracted.meta.to_string(),
            sender,
            edited: false,
            reactions: String::new(),
        });
    }

    let mut imported_chats = 0usize;
    let mut imported_messages = 0usize;
    {
        let db = shared.db.lock().unwrap();

        for (jid, name) in contacts {
            let _ = db.save_pref(&format!("contact:{jid}"), &name);
        }

        // Insert the conversation metadata first; message rows below may
        // replace last-message previews only when their timestamp is newer.
        for (jid, mut chat) in chat_rows {
            if chat.name.is_empty() {
                chat.name = names.get(&jid).cloned().unwrap_or_default();
            }
            let _ = db.upsert_chat(&chat);
            imported_chats += 1;
        }

        for row in &message_rows {
            if db.insert_message(row).is_ok() {
                imported_messages += 1;
            }
            let existing = db.list_chat_row(&row.chat_id);
            let (name, unread, muted, pinned, archived, favorite, last_message, current_ts) =
                match existing {
                    Some(prev) => (
                        if prev.name.is_empty() {
                            names.get(&row.chat_id).cloned().unwrap_or_default()
                        } else {
                            prev.name
                        },
                        prev.unread,
                        prev.muted,
                        prev.pinned,
                        prev.archived,
                        prev.favorite,
                        prev.last_message,
                        prev.ts,
                    ),
                    None => (
                        names.get(&row.chat_id).cloned().unwrap_or_default(),
                        0,
                        false,
                        false,
                        false,
                        false,
                        String::new(),
                        0,
                    ),
                };
            if row.ts >= current_ts {
                let _ = db.upsert_chat(&crate::store::ChatRow {
                    jid: row.chat_id.clone(),
                    name,
                    last_message: if row.body.is_empty() { row.kind.clone() } else { row.body.clone() },
                    ts: row.ts,
                    unread,
                    muted,
                    pinned,
                    archived,
                    favorite,
                });
            }
        }
    }

    shared.emit("history.progress", json!({
        "progress": 100,
        "chats": imported_chats,
        "messages": imported_messages,
        "source": "relay",
    }));
    shared.emit("chats.updated", json!({ "source": "relay-history" }));
    (imported_chats, imported_messages)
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

fn seal_voice(data: &[u8], key: &[u8]) -> Vec<u8> {
    let (iv, cipher_key, mac_key) = crate::pipeline::media_keys(key, "audio");
    let mut encrypted = crypto::aes_cbc_encrypt(&cipher_key, &iv, data);
    let tag = crypto::hmac_sha256(&mac_key, &[iv.as_slice(), encrypted.as_slice()].concat());
    encrypted.extend_from_slice(&tag[..10]);
    encrypted
}

pub async fn send_voice(shared: &Arc<Shared>, to: &str, seconds: u32, bytes: Vec<u8>)
    -> Result<serde_json::Value, String> {
    if !bytes.starts_with(b"OggS") || !bytes.windows(8).take(128).any(|w| w == b"OpusHead") {
        return Err("Expected Opus audio".into());
    }
    let tag = hex::encode(crypto::random_bytes(12));
    let mut iq = proto::Node::new("iq", vec![
        ("to", "s.whatsapp.net"), ("type", "set"), ("id", &tag), ("xmlns", "w:m"),
    ]);
    iq.content = proto::NodeContent::Children(vec![proto::Node::new("media_conn", vec![])]);
    let response = tokio::time::timeout(std::time::Duration::from_secs(8), send_iq(shared, iq))
        .await.map_err(|_| "Media service timed out")??;
    let conn = response.child("media_conn").ok_or("Media service unavailable")?;
    let host = conn.children().iter().filter(|item| item.tag == "host")
        .filter_map(|item| item.attr("hostname")).find(|host| host.ends_with(".whatsapp.net")
            && host.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'.'))
        .ok_or("No WhatsApp media host")?.to_owned();
    let auth = conn.attr("auth").ok_or("Missing upload authorization")?.to_owned();
    let audio = tokio::task::spawn_blocking(move || -> Result<proto::AudioMessage,String> {
        let key = crypto::random_bytes(32);
        let encrypted = seal_voice(&bytes, &key);
        let digest = crypto::sha256(&encrypted);
        let token = crate::pipeline::b64(&digest).trim_end_matches('=').replace('+', "-").replace('/', "_");
        let url = format!("https://{host}/mms/audio/{token}");
        let response = ureq::AgentBuilder::new().redirects(0).timeout(std::time::Duration::from_secs(20))
            .build().post(&url).query("auth", &auth).query("token", &token)
            .set("Origin","https://web.whatsapp.com").set("Content-Type","application/octet-stream")
            .send_bytes(&encrypted).map_err(|_| "Media upload failed")?;
        use std::io::Read;
        let result: serde_json::Value = serde_json::from_reader(response.into_reader().take(65536))
            .map_err(|_| "Invalid media response")?;
        let path = result.get("direct_path").and_then(|v| v.as_str()).filter(|p| p.starts_with('/') && !p.starts_with("//"))
            .ok_or("Missing uploaded media")?;
        Ok(proto::AudioMessage {
            url: Some(format!("https://{host}{path}")), direct_path: Some(path.into()),
            media_key: Some(key), file_sha256: Some(crypto::sha256(&bytes)),
            file_enc_sha256: Some(digest), seconds: Some(seconds), file_length: Some(bytes.len() as u64),
            mimetype: Some("audio/ogg; codecs=opus".into()), ptt: Some(true),
            media_key_ts: Some(crate::pipeline::now_millis()/1000), ..Default::default()
        })
    }).await.map_err(|_| "Upload interrupted")??;
    let tx = wait_session(shared, 5).await.ok_or("Offline")?;
    let (reply, rx) = oneshot::channel();
    tx.send(Cmd::SendMessage {
        to: to.to_owned(), text: String::new(), quote: None, audio: Some(audio), reply
    }).map_err(|_| "Offline")?;
    tokio::time::timeout(std::time::Duration::from_secs(18), rx)
        .await.map_err(|_| "Timed out")?.map_err(|_| "Closed")?
}

/// Public entry: send a text message through the live session.
pub async fn send_text(shared: &Arc<Shared>, to: &str, text: &str) -> Result<serde_json::Value, String> {
    let tx = wait_session(shared, 10)
        .await
        .ok_or("Offline")?;
    let (reply_tx, reply_rx) = oneshot::channel();
    tx.send(Cmd::SendMessage {
        to: to.to_string(),
        text: text.to_string(),
        audio: None,
        quote: None,
        reply: reply_tx,
    })
    .map_err(|_| "Offline")?;
    tokio::time::timeout(std::time::Duration::from_secs(45), reply_rx)
        .await
        .map_err(|_| "Timed out".to_string())?
        .map_err(|_| "Closed".to_string())?
}

/// Public entry: send a quoted reply.
pub async fn send_reply(shared: &Arc<Shared>, to: &str, text: &str, qid: &str, qauthor: &str, qbody: &str) -> Result<serde_json::Value, String> {
    let tx = wait_session(shared, 10).await.ok_or("Offline")?;
    let (reply_tx, reply_rx) = oneshot::channel();
    tx.send(Cmd::SendMessage {
        to: to.to_string(),
        text: text.to_string(),
        audio: None,
        quote: Some((qid.to_string(), qauthor.to_string(), qbody.to_string())),
        reply: reply_tx,
    })
    .map_err(|_| "Offline")?;
    tokio::time::timeout(std::time::Duration::from_secs(45), reply_rx)
        .await
        .map_err(|_| "Timed out".to_string())?
        .map_err(|_| "Closed".to_string())?
}

/// Public entry: delete-for-everyone (protocol revoke).
pub async fn send_revoke(shared: &Arc<Shared>, chat: &str, id: &str, is_group: bool, author: &str) -> Result<serde_json::Value, String> {
    let tx = wait_session(shared, 8).await.ok_or("Offline")?;
    let (reply_tx, reply_rx) = oneshot::channel();
    tx.send(Cmd::SendRevoke {
        chat: chat.to_string(),
        target_id: id.to_string(),
        is_group,
        author: author.to_string(),
    })
    .map_err(|_| "Offline")?;
    tokio::time::timeout(std::time::Duration::from_secs(30), reply_rx)
        .await
        .map_err(|_| "Timed out".to_string())?
        .map_err(|_| "Closed".to_string())?
}

/// Public entry: edit a sent message (protocol edit).
pub async fn send_edit(shared: &Arc<Shared>, chat: &str, id: &str, new_text: &str) -> Result<serde_json::Value, String> {
    let tx = wait_session(shared, 8).await.ok_or("Offline")?;
    let (reply_tx, reply_rx) = oneshot::channel();
    tx.send(Cmd::SendEdit {
        chat: chat.to_string(),
        target_id: id.to_string(),
        new_text: new_text.to_string(),
    })
    .map_err(|_| "Offline")?;
    tokio::time::timeout(std::time::Duration::from_secs(30), reply_rx)
        .await
        .map_err(|_| "Timed out".to_string())?
        .map_err(|_| "Closed".to_string())?
}

/// Public entry: react to a message (protocol reaction; empty emoji clears).
pub async fn send_reaction(shared: &Arc<Shared>, chat: &str, id: &str, emoji: &str) -> Result<serde_json::Value, String> {
    let tx = wait_session(shared, 8).await.ok_or("Offline")?;
    let (reply_tx, reply_rx) = oneshot::channel();
    tx.send(Cmd::SendReaction {
        chat: chat.to_string(),
        target_id: id.to_string(),
        emoji: emoji.to_string(),
    })
    .map_err(|_| "Offline")?;
    tokio::time::timeout(std::time::Duration::from_secs(30), reply_rx)
        .await
        .map_err(|_| "Timed out".to_string())?
        .map_err(|_| "Closed".to_string())?
}

/// Public entry: mark messages read.
pub async fn send_read_receipts(shared: &Arc<Shared>, chat: &str, author: &str, ids: Vec<String>) -> Result<(), String> {
    let tx = wait_session(shared, 6).await.ok_or("Offline")?;
    tx.send(Cmd::SendRead {
        chat: chat.to_string(),
        author: author.to_string(),
        ids,
    })
    .map_err(|_| "Offline")?;
    Ok(())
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

async fn refresh_group_participants(shared: &Arc<Shared>) {
    let id = format!("groups-{}", hex::encode(crypto::random_bytes(12)));
    let mut iq = proto::Node::new("iq", vec![
        ("to","@g.us"), ("type","get"), ("xmlns","w:g2"), ("id",&id)
    ]);
    let mut query = proto::Node::new("participating", vec![]);
    query.content = proto::NodeContent::Children(vec![proto::Node::new("participants", vec![])]);
    iq.content = proto::NodeContent::Children(vec![query]);
    let Ok(result) = send_iq(shared, iq).await else {
        info!("group metadata unavailable");
        return;
    };
    let Some(groups) = result.child("groups") else { return; };
    let db = db_of(shared);
    if let Ok(count) = db.apply_group_info(groups) {
        let _ = db.save_pref("group_sync_ts", &crate::pipeline::now_millis().to_string());
        info!("group metadata synced: {count} matched");
        shared.emit("chats.updated", json!({}));
    }
}

/// Request the server-authorized preview for a known chat. The normal
/// privacy response (no picture) leaves the on-device fallback in place.
pub async fn fetch_picture(shared: &Arc<Shared>, jid: &str, size: &str) -> Option<String> {
    if !shared.connected.load(Ordering::SeqCst) { return None; }
    let target = crate::pipeline::strip_device(jid);
    let id = format!("pic-{}", hex::encode(crypto::random_bytes(12)));
    let mut iq = proto::Node::new("iq", vec![
        ("to", "s.whatsapp.net"), ("target", target.as_str()),
        ("type", "get"), ("id", &id), ("xmlns", "w:profile:picture"),
    ]);
    iq.content = proto::NodeContent::Children(vec![
        proto::Node::new("picture", vec![("type", size), ("query", "url")]),
    ]);
    let result = tokio::time::timeout(std::time::Duration::from_secs(8), send_iq(shared, iq))
        .await.ok()?.ok()?;
    let url = result.child("picture")?.attr("url")?;
    let host = url.strip_prefix("https://")?.split('/').next()?;
    if url.len() > 4096 || !host.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'-') ||
        !(host.ends_with(".whatsapp.net") || host.ends_with(".whatsapp.com") || host.ends_with(".fbcdn.net")) {
        return None;
    }
    Some(url.to_owned())
}

/// The linked account's own profile.
pub async fn get_own_profile(shared: &Arc<Shared>) -> Result<serde_json::Value, String> {
    let creds = load_creds(shared);
    let jid = creds.phone_jid().unwrap_or_default();
    if jid.is_empty() {
        return Err("Not linked".into());
    }
    let me = creds.me.clone().unwrap_or_default();
    let bare = crate::pipeline::strip_device(&jid);

    let picture = fetch_picture(shared, &bare, "image").await;

    // the display name rides the relay handoff (me.name) and message
    // push_names; the freshest wins, cached for offline
    let mut name = me.name.clone();
    if name.is_empty() {
        let db = shared.db.lock().unwrap();
        name = db.load_pref("profile_name").ok().unwrap_or_default();
    } else {
        let db = shared.db.lock().unwrap();
        let _ = db.save_pref("profile_name", &name);
    }

    Ok(json!({
        "jid": jid,
        "lid": me.lid.clone(),
        "name": name,
        "picture": picture.unwrap_or_default(),
        "connected": shared.connected.load(Ordering::SeqCst),
    }))
}

/// Log out on this device: the session is wiped locally (the WhatsApp app
/// keeps the device listed until the user removes it from their primary
/// phone — the You page says so honestly), the engine stops treating the
//  install as linked, and a fresh identity is generated for the next link.
pub async fn logout(shared: &Arc<Shared>) -> Result<serde_json::Value, String> {
    {
        let db = shared.db.lock().unwrap();
        let _ = db.save_pref("pairing_phone", "");
        let _ = db.save_pref("pairing_started_at", "");
        let _ = db.save_pref("profile_picture", "");
        let _ = db.save_pref("profile_name", "");
    }
    let fresh = Creds::generate();
    save_creds(shared, &fresh);
    shared.connected.store(false, Ordering::SeqCst);
    shared.emit("pair.logout", json!({ "ok": true }));
    // the running cycle holds the old creds — force a fresh cycle
    shared.reconnect.notify_one();
    Ok(json!({ "ok": true }))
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

// ---------------- outbound text (X3DH initiator path) ----------------

/// An outbound send parked while its prekey bundle is being fetched.
pub struct OutboundSend {
    pub to: String,
    pub text: String,
    pub quote: Option<(String, String, String)>,
    pub audio: Option<proto::AudioMessage>,
    pub bundle_tag: String,
    pub reply: Option<oneshot::Sender<Result<serde_json::Value, String>>>,
}

pub enum SendError {
    Fatal(String),
    WaitingForBundle(OutboundSend),
}

fn chat_jid(to: &str) -> String {
    let raw = to.replace(['+', ' ', '-', '(', ')'], "");
    if raw.contains('@') {
        raw
    } else {
        format!("{raw}@s.whatsapp.net")
    }
}

/// Build + transmit a protocol-message stanza (revoke/edit/reaction).
/// `key_fn` fills the TARGET key inside the protocol payload; `msg_fn`
/// assembles the Message content.
async fn send_protocol_message<F1, F2>(
    shared: &Arc<Shared>,
    creds: &Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    chat: &str,
    key_fn: F1,
    msg_fn: F2,
) -> Result<serde_json::Value, String>
where
    F1: FnOnce(&mut proto::MessageKey),
    F2: FnOnce(&mut proto::Message),
{
    let device = crate::pipeline::device_of(chat);
    let base = crate::pipeline::strip_device(chat);
    let mut session = signal::load_session(&db_of(shared), &base, device)
        .ok_or("No session")?;
    let msg_id = crate::pipeline::generate_message_id();
    let mut inner_key = proto::MessageKey::default();
    key_fn(&mut inner_key);
    let mut message = proto::Message::default();
    msg_fn(&mut message);
    if let Some(pm) = &mut message.protocol_message {
        pm.key = Some(inner_key.clone());
    }
    if let Some(r) = &mut message.reaction_message {
        r.key = Some(inner_key);
    }
    let wmi = proto::WebMessageInfo {
        key: Some(proto::MessageKey {
            remote_jid: Some(chat.to_string()),
            from_me: Some(true),
            id: Some(msg_id.clone()),
            participant: None,
        }),
        message: Some(message),
        message_timestamp: Some((crate::pipeline::now_millis() as u64) / 1000),
        ..Default::default()
    };
    send_encrypted(shared, creds, io, transport, &base, device, &mut session, &wmi, false).await
}

/// Fast path: session already exists. Returns Ok(json) when sent, or
/// WaitingForBundle when a fresh session must be built from a prekey fetch.
#[allow(clippy::too_many_arguments)]
async fn try_send_text(
    shared: &Arc<Shared>,
    creds: &Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    pending_sends: &mut HashMap<String, OutboundSend>,
    to: &str,
    text: &str,
    quote: Option<(String, String, String)>,
    audio: Option<proto::AudioMessage>,
    tag_epoch: &mut u32,
    tag_prefix: &str,
) -> Result<serde_json::Value, SendError> {
    let chat = chat_jid(to);
    let device = crate::pipeline::device_of(&chat);
    let base = crate::pipeline::strip_device(&chat);
    let mut session = signal::load_session(&db_of(shared), &base, device)
        .unwrap_or_default();
    let has_session = !session.local_identity.is_empty();
    if !has_session {
        // ask the edge for the peer's key bundle; the send completes in
        // complete_send when the iq result lands
        *tag_epoch += 1;
        let tag = format!("{tag_prefix}kb{}", *tag_epoch);
        let user = proto::Node::new("user", vec![("jid", chat.as_str())]);
        let key = proto::Node {
            tag: "key".into(),
            attrs: vec![],
            content: proto::NodeContent::Children(vec![user]),
        };
        let iq = proto::Node::new("iq", vec![
            ("to", "@s.whatsapp.net"),
            ("type", "get"),
            ("id", tag.as_str()),
            ("xmlns", "encrypt"),
        ]);
        let iq = proto::Node {
            tag: iq.tag,
            attrs: iq.attrs,
            content: proto::NodeContent::Children(vec![key]),
        };
        send_node(io, transport, &iq).await.map_err(SendError::Fatal)?;
        return Err(SendError::WaitingForBundle(OutboundSend {
            to: chat,
            text: text.to_string(),
            quote,
            audio,
            bundle_tag: tag,
            reply: None,
        }));
    }

    let ts = crate::pipeline::now_millis();
    let mut wmi = crate::pipeline::build_text_wmi(&chat, text, ts);
    if let Some(audio) = audio {
        wmi.message = Some(proto::Message { audio_message: Some(audio), ..Default::default() });
    }
    if let Some((qid, qauthor, qbody)) = &quote {
        apply_quote(&mut wmi, qid, qauthor, qbody);
    }
    let out = send_encrypted(shared, creds, io, transport, &base, device, &mut session, &wmi, true)
        .await
        .map_err(SendError::Fatal)?;
    Ok(out)
}

fn direct_content(base: &str, device: u32, enc: proto::Node, identity: &str)
    -> Result<proto::NodeContent, String>
{
    let (user, domain) = base.split_once('@').ok_or("Missing direct address")?;
    if !matches!(domain, "s.whatsapp.net" | "lid") {
        return Err("Only direct messages are supported".into());
    }
    let address = if device == 0 { base.to_owned() } else { format!("{user}:{device}@{domain}") };
    let mut to = proto::Node::new("to", vec![("jid", &address)]);
    to.content = proto::NodeContent::Children(vec![enc]);
    let mut participants = proto::Node::new("participants", vec![]);
    participants.content = proto::NodeContent::Children(vec![to]);
    let mut children = vec![participants];
    if !identity.is_empty() {
        let mut signed = proto::Node::new("device-identity", vec![]);
        signed.content = proto::NodeContent::Bytes(hex::decode(identity).map_err(|_| "Invalid companion identity")?);
        children.push(signed);
    }
    Ok(proto::NodeContent::Children(children))
}

/// Encrypt + transmit one WebMessageInfo to a peer with an existing session.
#[allow(clippy::too_many_arguments)]
async fn send_encrypted(
    shared: &Arc<Shared>,
    creds: &Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    base_jid: &str,
    device: u32,
    session: &mut signal::Session,
    wmi: &proto::WebMessageInfo,
    record: bool,
) -> Result<serde_json::Value, String> {
    let mut buf = Vec::with_capacity(256);
    wmi.message.as_ref().ok_or("Missing outgoing message")?
        .encode(&mut buf).map_err(|e| format!("encode: {e}"))?;
    let out = signal::encrypt_message(session, &buf);
    let msg_id = wmi
        .key
        .as_ref()
        .and_then(|k| k.id.clone())
        .unwrap_or_default();

    let payload = if out.enc_type == "pkmsg" {
        // wrap inside PreKeySignalMessage (fresh X3DH initiator session)
        let base_pub = hex::decode(&session.base_public).map_err(|_| "Missing base key")?;
        signal::encode_prekey_payload(
            &out.payload,
            creds.registration_id,
            &creds.identity_public(),
            &base_pub,
            session.one_time_id,
            session.peer_signed_id,
        )
    } else {
        out.payload
    };

    let mut enc = proto::Node::new("enc", vec![
        ("v", "2"),
        ("type", out.enc_type.as_str()),
    ]);
    enc.content = proto::NodeContent::Bytes(payload);
    let mut msg = proto::Node::new("message", vec![
        ("to", base_jid),
        ("id", msg_id.as_str()),
        ("type", if wmi.message.as_ref().is_some_and(|m| m.audio_message.is_some()) { "media" } else { "text" }),
    ]);
    if wmi.message.as_ref().is_some_and(|m| m.audio_message.is_some()) {
        enc.attrs.push(("mediatype".into(), "ptt".into()));
    }
    msg.content = direct_content(base_jid, device, enc, if out.enc_type == "pkmsg" {
        &creds.device_identity
    } else { "" })?;
    send_node(io, transport, &msg).await?;

    signal::save_session(&db_of(shared), base_jid, device, session);
    let ts = wmi.message_timestamp.unwrap_or(0) as i64 * 1000;
    if record {
        let extracted = crate::pipeline::extract_message(wmi.message.as_ref().ok_or("Missing body")?);
        store_outgoing(shared, &msg_id, base_jid, &extracted.body, &extracted.kind, ts, extracted.meta.to_string());
    }
    info!("sent {msg_id} ({}) to {base_jid}", out.enc_type);
    Ok(json!({ "id": msg_id, "ts": ts }))
}

/// Complete an outbound send once the peer's prekey bundle iq result arrived.
#[allow(clippy::too_many_arguments)]
async fn complete_send(
    shared: &Arc<Shared>,
    creds: &Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    req: &mut OutboundSend,
    result: &proto::Node,
    tag_epoch: &mut u32,
    tag_prefix: &str,
) -> Result<serde_json::Value, String> {
    let bundle = parse_key_bundle(result).ok_or("Bad bundle")?;
    // verify the signed prekey against their identity (libsignal DJB scheme)
    {
        let mut sig_msg = vec![5u8];
        sig_msg.extend_from_slice(&bundle.signed_prekey);
        let ident = signal::strip(&bundle.identity);
        if !crate::crypto::djb_verify(&ident, &sig_msg, &bundle.signed_prekey_sig) {
            return Err("Bad signature".into());
        }
    }
    let chat = req.to.clone();
    let device = crate::pipeline::device_of(&chat);
    let base = crate::pipeline::strip_device(&chat);
    let mut session = signal::Session::default();
    let ident_pair = creds.identity_key_pair();
    let remote: signal::RemoteBundle = (&bundle).into();
    signal::initiate_session(&mut session, &remote, &ident_pair);
    session.one_time_id = bundle.prekey_id;
    let ts = crate::pipeline::now_millis();
    let mut wmi = crate::pipeline::build_text_wmi(&chat, &req.text, ts);
    if let Some(audio) = req.audio.take() {
        wmi.message = Some(proto::Message { audio_message: Some(audio), ..Default::default() });
    }
    if let Some((qid, qauthor, qbody)) = &req.quote {
        apply_quote(&mut wmi, qid, qauthor, qbody);
    }
    let _ = (tag_epoch, tag_prefix);
    send_encrypted(shared, creds, io, transport, &base, device, &mut session, &wmi, true).await
}

/// Attach a quoted reply (extendedTextMessage + contextInfo) to a built WMI.
fn apply_quote(wmi: &mut proto::WebMessageInfo, qid: &str, qauthor: &str, qbody: &str) {
    let outgoing = wmi
        .message
        .as_ref()
        .and_then(|m| m.conversation.clone())
        .unwrap_or_default();
    if let Some(msg) = &mut wmi.message {
        msg.conversation = None;
        msg.extended_text_message = Some(proto::ExtendedTextMessage {
            text: Some(outgoing),
            context_info: Some(Box::new(proto::ContextInfo {
                stanza_id: Some(qid.to_string()),
                participant: Some(qauthor.to_string()),
                quoted_message: Some(Box::new(proto::Message {
                    conversation: Some(qbody.to_string()),
                    ..Default::default()
                })),
                ..Default::default()
            })),
            ..Default::default()
        });
    }
}

fn parse_key_bundle(node: &proto::Node) -> Option<signal::RemoteBundleWithSig> {
    let user = node.child("list").and_then(|list| list.child("user"))
        .or_else(|| node.child("user")).unwrap_or(node);
    let id = |n: &proto::Node| -> Option<u32> {
        let raw = n.child("id")?.bytes()?;
        if raw.is_empty() || raw.len() > 4 { return None; }
        Some(raw.iter().fold(0u32, |acc, b| (acc << 8) | u32::from(*b)))
    };
    let key = |bytes: &[u8]| -> Option<Vec<u8>> {
        if bytes.len() != 32 && !(bytes.len() == 33 && bytes[0] == 5) { return None; }
        Some(signal::strip(bytes).to_vec())
    };
    let skey = user.child("skey")?;
    let opk = user.child("key");
    let signature = skey.child("signature")?.bytes()?;
    if signature.len() != 64 { return None; }
    Some(signal::RemoteBundleWithSig {
        identity: key(user.child("identity")?.bytes()?)?,
        signed_prekey_id: id(skey)?,
        signed_prekey: key(skey.child("value")?.bytes()?)?,
        signed_prekey_sig: signature.to_vec(),
        prekey: if let Some(k) = opk { Some(key(k.child("value")?.bytes()?)?) } else { None },
        prekey_id: if let Some(k) = opk { Some(id(k)?) } else { None },
    })
}

fn db_of(shared: &Arc<Shared>) -> std::sync::MutexGuard<'_, crate::store::Store> {
    shared.db.lock().unwrap()
}

/// Store an outgoing message row + chat bump + UI event.
fn store_outgoing(shared: &Arc<Shared>, id: &str, chat: &str, body: &str, kind: &str, ts: i64, meta: String) {
    let row = crate::store::MessageRow {
        id: id.to_string(),
        chat_id: chat.to_string(),
        from_me: true,
        ts,
        body: body.to_string(),
        kind: kind.to_string(),
        deleted: false,
        view_once: false,
        status: "sent".into(),
        meta,
        sender: String::new(),
        edited: false,
        reactions: String::new(),
    };
    let chat_row = crate::store::ChatRow {
        jid: chat.to_string(),
        name: String::new(),
        last_message: body.to_string(),
        ts,
        unread: 0,
        muted: false,
        pinned: false,
        archived: false,
        favorite: false,
    };
    {
        let db = db_of(shared);
        db.insert_message(&row).ok();
        upsert_chat_preserving(&db, &chat_row);
    }
    shared.emit("message.new", json!({
        "id": id, "chatId": chat, "fromMe": true, "ts": ts,
        "body": body, "kind": kind, "status": "sent", "meta": row.meta,
    }));
}

/// Upsert chat while preserving the stored name / flags / unread count.
fn upsert_chat_preserving(db: &crate::store::Store, chat: &crate::store::ChatRow) {
    let existing = db.list_chat_row(&chat.jid);
    let (name, muted, pinned, archived, unread, favorite) = match existing {
        Some(prev) => (if prev.name.is_empty() { chat.name.clone() } else { prev.name },
            prev.muted, prev.pinned, prev.archived, prev.unread, prev.favorite),
        None => (chat.name.clone(), false, false, false, chat.unread, false),
    };
    db.upsert_chat(&crate::store::ChatRow {
        jid: chat.jid.clone(),
        name,
        last_message: chat.last_message.clone(),
        ts: chat.ts,
        unread,
        muted,
        pinned,
        archived,
        favorite,
    })
    .ok();
}

// ---------------- inbound message pipeline ----------------

// History sync wraps each message in WebMessageInfo. For a live stanza the
// envelope is carried by the node attributes, outside the encrypted Message.
fn live_envelope(node: &proto::Node, reference: &crate::pipeline::MsgRef, payload: &[u8])
    -> Result<proto::WebMessageInfo, prost::DecodeError> {
    let message = proto::Message::decode(payload)?;
    Ok(proto::WebMessageInfo {
        key: Some(proto::MessageKey {
            id: node.attr("id").map(str::to_string),
            remote_jid: Some(reference.chat_id.clone()),
            from_me: Some(reference.from_me),
            participant: node.attr("participant").map(str::to_string),
        }),
        message: Some(message),
        message_timestamp: node.attr("t").and_then(|v| v.parse().ok()),
        push_name: node.attr("notify").map(str::to_string),
        ..Default::default()
    })
}

#[test]
fn live_text_uses_stanza_for_metadata() {
    let node = proto::Node::new("message", vec![
        ("id", "abc"), ("from", "123:2@lid"), ("notify", "Demo"), ("t", "42")
    ]);
    let r = crate::pipeline::decode_message_node(&node, "888@lid").unwrap();
    // Baileys proto.Message.encode({conversation: 'Hi'}).
    let w = live_envelope(&node, &r, &[10, 2, 72, 105]).unwrap();
    assert_eq!(w.message.unwrap().conversation.as_deref(), Some("Hi"));
    assert_eq!(w.key.unwrap().id.as_deref(), Some("abc"));
    assert_eq!(w.message_timestamp, Some(42));
    assert_eq!(w.push_name.as_deref(), Some("Demo"));
}

#[allow(clippy::too_many_arguments)]
async fn handle_message_stanza(
    shared: &Arc<Shared>,
    creds: &mut Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    tag_epoch: &mut u32,
    tag_prefix: &str,
    node: &proto::Node,
) -> Result<(), String> {
    let me = creds.phone_jid().unwrap_or_default();
    let lid = creds.me.as_ref().map(|m| m.lid.as_str()).unwrap_or("");
    let sender = node.attr("participant").or_else(|| node.attr("from")).unwrap_or("");
    let own = if sender.ends_with("@lid") && !lid.is_empty() { lid } else { me.as_str() };
    let mut mref = match crate::pipeline::decode_message_node(node, own) {
        Some(r) => r,
        None => return Ok(()),
    };
    mref.chat_id = crate::pipeline::strip_device(&mref.chat_id);
    let mut handled = false;

    for child in node.children() {
        if child.tag != "enc" {
            continue;
        }
        let enc_type = child.attr("type").unwrap_or("");
        let payload = match child.bytes() {
            Some(b) if !b.is_empty() => b.to_vec(),
            _ => continue,
        };

        let plaintext = match enc_type {
            "skmsg" => {
                // group / broadcast: sender-key state per (group, author)
                let mut state = match signal::load_sender_key(&db_of(shared), &mref.chat_id, &mref.author) {
                    Some(s) => s,
                    None => continue,
                };
                match signal::decrypt_group_message(&mut state, &payload) {
                    Ok(pt) => {
                        signal::save_sender_key(&db_of(shared), &mref.chat_id, &mref.author, &state);
                        pt
                    }
                    Err(e) => {
                        warn!("group decrypt failed ({}): {e}", mref.author);
                        continue;
                    }
                }
            }
            "pkmsg" | "msg" => {
                let device = crate::pipeline::device_of(&mref.author);
                let base = crate::pipeline::strip_device(&mref.author);
                let mut session = signal::load_session(&db_of(shared), &base, device)
                    .unwrap_or_default();
                let pt = match enc_type {
                    "pkmsg" => {
                        let pkm = match crate::pipeline::payload_prekey_message(&payload) {
                            Some(p) => p,
                            None => {
                                warn!("pkmsg decode failed from {}", mref.author);
                                continue;
                            }
                        };
                        let lookup = match build_prekey_lookup(&db_of(shared), &pkm) {
                            Some(l) => l,
                            None => {
                                warn!("unknown prekey from {} — cannot decrypt", mref.author);
                                continue;
                            }
                        };
                        match signal::receive_prekey_message(&mut session, &pkm, &lookup) {
                            Ok(pt) => {
                                // The one-time key is consumed only after the
                                // Signal session and plaintext are successfully
                                // established. This avoids destroying a key on
                                // a failed delivery/retry.
                                if let Some(id) = pkm.pre_key_id.filter(|id| *id > 0) {
                                    let db = db_of(shared);
                                    if let Err(e) = db.delete_pref(&format!("prekey:{id}")) {
                                        warn!("could not consume one-time prekey {id}: {e}");
                                    }
                                }
                                pt
                            }
                            Err(e) => {
                                warn!("pkmsg x3dh failed from {}: {e}", mref.author);
                                continue;
                            }
                        }
                    }
                    _ => {
                        match signal::decrypt_signal_message(&mut session, &payload) {
                            Ok(pt) => pt,
                            Err(e) => {
                                warn!("msg decrypt failed from {}: {e}", mref.author);
                                continue;
                            }
                        }
                    }
                };
                signal::save_session(&db_of(shared), &base, device, &session);
                pt
            }
            _ => continue,
        };

        let wmi = match live_envelope(node, &mref, &plaintext) {
            Ok(w) => w,
            Err(e) => {
                warn!("message decode: {e}");
                continue;
            }
        };
        {
            let db = db_of(shared);
            for (address, alternate) in [
                ("from", "sender_pn"), ("from", "sender_lid"),
                ("participant", "participant_pn"), ("participant", "participant_lid"),
                ("recipient", "recipient_pn"), ("recipient", "recipient_lid"),
            ] {
                if let (Some(a), Some(b)) = (node.attr(address), node.attr(alternate)) {
                    db.remember_number(a, b);
                }
            }
        }
        let is_peer = node.attr("category").unwrap_or("") == "peer";
        process_decrypted(shared, creds, io, transport, &mref, &wmi, tag_epoch, tag_prefix, is_peer).await?;
        handled = true;
    }

    if !handled && !mref.is_status {
        // could not decrypt anything in this stanza — ask for a retry.
        // whatsmeow SendRetryReceipt parity: the edge re-encrypts the message
        // to one of our registered prekeys only when the receipt carries our
        // registration id and a decryption error class — a bare retry node is
        // ignored. The re-encrypted redelivery arrives as a PreKeyMessage,
        // which is exactly how a device that lost its session state (or was
        // adopted from the relay) rebuilds its peer sessions organically.
        let id = node.attr("id").unwrap_or("").to_string();
        if !id.is_empty() {
            let to = if mref.is_group {
                mref.chat_id.clone()
            } else {
                mref.author.clone()
            };
            if !to.is_empty() {
                let mut retry = proto::Node::new("receipt", vec![
                    ("id", id.as_str()),
                    ("to", to.as_str()),
                    ("type", "retry"),
                ]);
                if mref.is_group && !mref.author.is_empty() {
                    retry.attrs.push(("participant".into(), mref.author.clone()));
                }
                let mut err = proto::Node::new("error", vec![("type", "decryption")]);
                err.content = proto::NodeContent::None;
                retry.content = proto::NodeContent::Children(vec![
                    child_bytes("registration", &be32(creds.registration_id)),
                    err,
                ]);
                let _ = send_node(io, transport, &retry).await;
                info!("retry receipt sent for {id}");
            }
        }
    }
    Ok(())
}

/// Look up the prekey pair an inbound pkmsg used; consume one-time keys.
fn build_prekey_lookup(db: &crate::store::Store, pkm: &proto::SigPreKeyMessage) -> Option<signal::PreKeyLookup> {
    let spk_private = db.load_pref("prekey:signed").ok()?;
    // Do not consume the one-time key until the PreKeyMessage actually
    // decrypts. A transient/malformed delivery must remain retryable.
    let one_time = pkm
        .pre_key_id
        .filter(|id| *id > 0)
        .and_then(|id| {
            let key = format!("prekey:{id}");
            let priv_hex = db.load_pref(&key).ok()?;
            Some(signal::PreKey { id, private: priv_hex })
        });
    Some(signal::PreKeyLookup {
        one_time,
        signed_prekey: signal::PreKey {
            id: 1,
            private: spk_private,
        },
        identity_private: db
            .load_pref("creds")
            .ok()
            .and_then(|json| crate::creds::identity_seed_pref(&json))
            .unwrap_or_default(),
    })
}

/// Everything after successful decryption: unwrap, extract, store, emit,
/// receipt, media, history.
#[allow(clippy::too_many_arguments)]
async fn process_decrypted(
    shared: &Arc<Shared>,
    creds: &mut Creds,
    io: &mut SessionIo,
    transport: &mut Transport,
    mref: &crate::pipeline::MsgRef,
    wmi: &proto::WebMessageInfo,
    tag_epoch: &mut u32,
    tag_prefix: &str,
    is_peer: bool,
) -> Result<(), String> {
    let _ = (tag_epoch, tag_prefix);
    let msg_id = wmi.key.as_ref().and_then(|k| k.id.clone()).unwrap_or_default();
    let ts = (wmi.message_timestamp.unwrap_or(0) as i64) * 1000;
    let ts = if ts <= 0 { crate::pipeline::now_millis() } else { ts };

    // peer-protocol stanzas (category="peer") must be answered with a
    // peer_msg receipt — history sync chunks, app-state key shares and
    // on-demand requests all ride this category; the phone waits for it
    // before sending anything else (whatsmeow message.go:941)
    if is_peer && !msg_id.is_empty() {
        let to = mref.chat_id.clone();
        let receipt = proto::Node::new("receipt", vec![
            ("id", msg_id.as_str()),
            ("to", to.as_str()),
            ("type", "peer_msg"),
        ]);
        let _ = send_node(io, transport, &receipt).await;
    }

    // chat + author resolution (device-sent messages retarget the chat)
    let mut chat_id = mref.chat_id.clone();
    let mut from_me = mref.from_me;
    let mut author = mref.author.clone();
    let mut inner = wmi.message.clone().unwrap_or_default();

    if let Some(dsm) = inner.device_sent_message.take() {
        if let (Some(dest), Some(message)) = (dsm.destination_jid, dsm.message) {
            if !dest.is_empty() {
                chat_id = crate::pipeline::strip_device(&dest);
                from_me = true;
                inner = *message;
            }
        }
    }

    // Prefer an existing thread if the server switched addressing modes.
    if !mref.is_group && !mref.is_status {
        chat_id = db_of(shared).existing_thread(&chat_id);
    }

    // pushname → contact name (history sync + live)
    if let Some(pn) = &wmi.push_name {
        if !pn.is_empty() && !from_me {
            let db = db_of(shared);
            let contact = if mref.is_group || mref.is_status {
                crate::pipeline::strip_device(&author)
            } else { chat_id.clone() };
            db.save_pref(&format!("contact:{contact}"), pn).ok();
        }
    }

    let ext = crate::pipeline::extract_message(&inner);

    // sender key distribution rides pairwise inside a group chat message
    if let Some(skd) = &ext.skd {
        let group = inner.sender_key_distribution_message.as_ref()
            .and_then(|d| d.group_id.as_deref()).unwrap_or(&chat_id);
        if (group.ends_with("@g.us") || group == "status@broadcast") &&
            (!(mref.is_group || mref.is_status) || group == chat_id) {
            let state = signal::sender_key_from_distribution(skd);
            let db = db_of(shared);
            let old = signal::load_sender_key(&db,group,&author);
            if !old.is_some_and(|key| key.id == state.id && key.iteration >= state.iteration) {
                signal::save_sender_key(&db,group,&author,&state);
            }
        }
        // distribution messages carry no user-visible content
        if ext.body.is_empty() && ext.kind == "text" && ext.proto_revoke.is_none() && ext.proto_history.is_none() {
            return Ok(());
        }
    }

    // history sync notifications ride protocol messages from our own jid
    if let Some(hist) = &ext.proto_history {
        // MANDATORY hist_sync receipt (whatsmeow message.go:913): without it
        // the primary phone never marks the chunk as delivered, keeps the
        // bootstrap open, and a freshly linked device sits on "No chats yet"
        // forever even though the chunks arrived.
        let hid = msg_id.clone();
        if !hid.is_empty() {
            if let Some(me) = creds.phone_jid() {
                let me = crate::pipeline::strip_device(&me);
                let hreceipt = proto::Node::new("receipt", vec![
                    ("id", hid.as_str()),
                    ("to", me.as_str()),
                    ("type", "hist_sync"),
                ]);
                let _ = send_node(io, transport, &hreceipt).await;
                info!("hist_sync receipt sent for chunk {}", hist.chunk_order.unwrap_or(0));
            }
        }
        let notif = hist.clone();
        let shared2 = Arc::clone(shared);
        tokio::spawn(async move {
            process_history(shared2, &notif).await;
        });
        // mark the triggering message processed
        return Ok(());
    }

    // revokes (delete-for-everyone)
    if let Some(pm) = &ext.proto_revoke {
        let target = pm.key.as_ref().and_then(|k| k.id.clone()).unwrap_or_default();
        if !target.is_empty() {
            let anti = shared.privacy.read().unwrap().anti_delete;
            let db = db_of(shared);
            if db.revoke_message(&chat_id, &target, anti).unwrap_or(false) {
                let kept = db.message_by_id(&target).ok().flatten()
                    .is_some_and(|row| !row.body.is_empty());
                shared.emit("message.update", json!({
                    "id": target, "chatId": chat_id, "deleted": true, "kept": kept,
                }));
            }
            return Ok(());
        }
    }

    // edits
    if let Some(pm) = &ext.proto_edit {
        let target = pm.key.as_ref().and_then(|k| k.id.clone()).unwrap_or_default();
        let new_text = pm
            .edited_message
            .as_ref()
            .map(|m| crate::pipeline::extract_message(m).body)
            .filter(|t| !t.is_empty());
        if !target.is_empty() {
            if let Some(t) = new_text {
                let db = db_of(shared);
                db.set_message_body(&target, &t, true).ok();
                shared.emit("message.update", json!({
                    "id": target, "chatId": chat_id, "body": t, "edited": true,
                }));
            }
            return Ok(());
        }
    }

    // reactions
    if ext.kind == "reaction" {
        let target = ext.meta.get("targetId").and_then(|v| v.as_str()).unwrap_or("");
        if !target.is_empty() {
            let db = db_of(shared);
            db.add_reaction(&target, &author, &ext.body).ok();
            let reactions = db.message_by_id(&target).ok().flatten().map(|m| m.reactions).unwrap_or_default();
            shared.emit("message.update", json!({
                "id": target, "chatId": chat_id, "reactions": reactions,
            }));
            return Ok(());
        }
    }

    let kind: String = if mref.is_status { "status".to_string() } else { ext.kind.clone() };
    let row = crate::store::MessageRow {
        id: msg_id.clone(),
        chat_id: chat_id.clone(),
        from_me,
        ts,
        body: ext.body.clone(),
        kind: kind.clone(),
        deleted: false,
        view_once: ext.view_once,
        status: if from_me { "delivered" } else { "sent" }.into(),
        meta: ext.meta.to_string(),
        sender: if mref.is_group || mref.is_status { author.clone() } else { String::new() },
        edited: false,
        reactions: String::new(),
    };

    // chat bookkeeping
    let name = {
        let db = db_of(shared);
        db.load_pref(&format!("contact:{chat_id}")).unwrap_or_default()
    };
    let chat_row = crate::store::ChatRow {
        jid: chat_id.clone(),
        name,
        last_message: if ext.body.is_empty() { kind.to_string() } else { ext.body.clone() },
        ts,
        unread: if !from_me && !mref.is_status { 1 } else { 0 },
        muted: false,
        pinned: false,
        archived: false,
        favorite: false,
    };
    let (muted, duplicate) = {
        let db = db_of(shared);
        let current = db.list_chat_row(&chat_id);
        let duplicate = db.message_by_id(&msg_id).ok().flatten().is_some();
        if !duplicate {
            db.insert_message(&row).map_err(|_| "Failed to save message".to_string())?;
            if !from_me && !mref.is_status {
                db.bump_unread(&chat_id).ok();
            }
            upsert_chat_preserving(&db, &chat_row);
            if mref.is_status {
                db.set_chat_flags(&chat_id, Some(true), None, None, None).ok();
            }
        }
        (current.is_some_and(|c| c.muted),duplicate)
    };

    if !duplicate { shared.emit("message.new", json!({
        "muted": muted, "pushName": wmi.push_name.as_deref().unwrap_or(""), "meta": row.meta,
        "id": msg_id, "chatId": chat_id, "fromMe": from_me, "ts": ts,
        "body": ext.body, "kind": kind, "sender": row.sender, "viewOnce": row.view_once,
        "isGroup": mref.is_group, "isStatus": mref.is_status,
    })); }

    // receipt: delivery for regular chats; nothing for statuses (incognito
    // status viewing — a receipt means "seen")
    if !mref.is_status {
        let receipt = crate::pipeline::build_receipt(&chat_id, &msg_id, &author, "");
        let _ = send_node(io, transport, &receipt).await;
    }

    // media download (images/videos/audio/docs/stickers)
    if let Some(path) = ext.meta.get("directPath").and_then(|v| v.as_str()) {
        if !path.is_empty() {
            if let Some(mk_b64) = ext.meta.get("mediaKey").and_then(|v| v.as_str()) {
                if !mk_b64.is_empty() {
                    let info = match kind.as_str() {
                        "image" | "sticker" => "image",
                        "video" => "video",
                        "ptt" | "audio" => "audio",
                        "document" => "document",
                        _ => "",
                    };
                    if !info.is_empty() {
                        let shared2 = Arc::clone(shared);
                        let msg_id2 = msg_id.clone();
                        let path = path.to_string();
                        let mk = crate::creds::b64_decode(mk_b64);
                        let kind2 = kind.to_string();
                        tokio::spawn(async move {
                            download_and_store_media(shared2, &msg_id2, &path, &mk, info, &kind2).await;
                        });
                    }
                }
            }
        }
    }
    Ok(())
}

async fn download_and_store_media(
    shared: Arc<Shared>,
    msg_id: &str,
    direct_path: &str,
    media_key: &[u8],
    info: &str,
    kind: &str,
) {
    match crate::pipeline::download_media(direct_path, media_key, info).await {
        Ok(data) => {
            let hash = hex::encode(crate::crypto::sha256(&data))[..24].to_string();
            let ext = match info {
                "image" => "jpg",
                "video" => "mp4",
                "audio" => "opus",
                "document" => "bin",
                _ => "bin",
            };
            let dir = format!("{}/{kind}s", shared.config.media_path);
            let _ = std::fs::create_dir_all(&dir);
            let file = format!("{dir}/{hash}.{ext}");
            let saved = std::fs::write(&file, &data).is_ok();
            if saved {
                let db = db_of(&shared);
                db.update_message_meta(&msg_id, &json!({ "localPath": file }).to_string()).ok();
                shared.emit("media.ready", json!({ "id": msg_id, "path": file, "bytes": data.len() }));
            }
        }
        Err(e) => warn!("media download for {msg_id} failed: {e}"),
    }
}

/// History sync chunk → chats + messages in the store.
async fn process_history(shared: Arc<Shared>, notif: &proto::HistorySyncNotification) {
    match crate::pipeline::download_history_chunk(notif).await {
        Ok(sync) => {
            let mut chat_count = 0usize;
            let mut msg_count = 0usize;
            for pair in &sync.phone_mappings {
                if let (Some(lid), Some(pn)) = (&pair.lid_jid, &pair.pn_jid) {
                    db_of(&shared).remember_number(lid, pn);
                }
            }
            for conv in &sync.conversations {
                let cid = match &conv.id {
                    Some(c) if !c.is_empty() => c.clone(),
                    _ => continue,
                };
                let name = conv
                    .display_name
                    .clone()
                    .or_else(|| conv.name.clone())
                    .unwrap_or_default();
                let last = conv
                    .messages
                    .last()
                    .and_then(|m| m.message.as_ref())
                    .map(|m| {
                        crate::pipeline::extract_message(&m.message.clone().unwrap_or_default()).body
                    })
                    .unwrap_or_default();
                let ts = conv
                    .messages
                    .last()
                    .and_then(|m| m.message.as_ref())
                    .and_then(|m| m.message_timestamp)
                    .unwrap_or(0) as i64
                    * 1000;
                let chat_row = crate::store::ChatRow {
                    jid: cid.clone(),
                    name: name.clone(),
                    last_message: last,
                    ts,
                    unread: conv.unread_count.unwrap_or(0) as i64,
                    muted: false,
                    pinned: conv.pinned.unwrap_or(0) > 0,
                    archived: conv.archived.unwrap_or(false),
                    favorite: false,
                };
                {
                    let db = db_of(&shared);
                    if let Some(pn) = &conv.pn_jid { db.remember_number(&cid, pn); }
                    if let Some(lid) = &conv.lid_jid { db.remember_number(&cid, lid); }
                    // history rows keep the server-provided flags wholesale
                    db.upsert_chat(&chat_row).ok();
                }
                chat_count += 1;

                for hmsg in &conv.messages {
                    let w = match &hmsg.message {
                        Some(w) => w,
                        None => continue,
                    };
                    let id = w.key.as_ref().and_then(|k| k.id.clone()).unwrap_or_default();
                    if id.is_empty() {
                        continue;
                    }
                    let fm = w.key.as_ref().and_then(|k| k.from_me).unwrap_or(false);
                    let sender = w
                        .key
                        .as_ref()
                        .and_then(|k| k.participant.clone())
                        .or_else(|| w.participant.clone())
                        .unwrap_or_default();
                    let mts = (w.message_timestamp.unwrap_or(0) as i64) * 1000;
                    let body_msg = w.message.clone().unwrap_or_default();
                    let ext = crate::pipeline::extract_message(&body_msg);
                    let is_status_chat = cid == "status@broadcast";
                    let kind: String = if is_status_chat { "status".to_string() } else { ext.kind.clone() };
                    let row = crate::store::MessageRow {
                        id: id.clone(),
                        chat_id: cid.clone(),
                        from_me: fm,
                        ts: if mts > 0 { mts } else { crate::pipeline::now_millis() },
                        body: ext.body.clone(),
                        kind: kind.clone(),
                        deleted: false,
                        view_once: ext.view_once,
                        status: "delivered".into(),
                        meta: ext.meta.to_string(),
                        sender,
                        edited: false,
                        reactions: String::new(),
                    };
                    let db = db_of(&shared);
                    db.insert_message(&row).ok();
                    msg_count += 1;
                }
            }

            // pushnames enrich contact names
            for pn in &sync.pushnames {
                if let (Some(jid), Some(name)) = (&pn.user_jid, &pn.pushname) {
                    if !name.is_empty() {
                        let db = db_of(&shared);
                        db.save_pref(&format!("contact:{jid}"), name).ok();
                    }
                }
            }

            info!("history chunk: {chat_count} chats, {msg_count} messages (progress {})", notif.progress.unwrap_or(0));
            shared.emit("history.progress", json!({
                "progress": notif.progress.unwrap_or(0),
                "chunkOrder": notif.chunk_order.unwrap_or(0),
                "chats": chat_count,
                "messages": msg_count,
            }));
            shared.emit("chats.updated", json!({ "source": "history" }));
        }
        Err(e) => {
            warn!("history chunk failed: {e}");
            shared.emit("history.progress", json!({ "progress": -1, "error": e }));
        }
    }
}

/// Inbound receipts → our outgoing message statuses.
fn handle_receipt(shared: &Arc<Shared>, node: &proto::Node) {
    let id = node.attr("id").unwrap_or("").to_string();
    if id.is_empty() {
        return;
    }
    let rtype = node.attr("type").unwrap_or("");
    let status = match rtype {
        "read" => "read",
        "played" => "played",
        "" | "delivery" => "delivered",
        _ => return,
    };
    let db = db_of(shared);
    if db.set_message_status(&id, status).unwrap_or(false) {
        let chat = db.message_by_id(&id).ok().flatten().map(|m| m.chat_id).unwrap_or_default();
        shared.emit("message.status", json!({ "id": id, "chatId": chat, "status": status }));
    }
}

// ---------------- tests: relay handoff / sync bootstrap ----------------

#[cfg(test)]
mod relay_handoff_tests {
    use super::*;
    use crate::store::Store;
    use prost::Message as _;

    #[test]
    fn direct_stanza_targets_device_and_includes_public_identity() {
        let mut node = proto::Node::new("message", vec![]);
        node.content = direct_content("123@lid", 2, proto::Node::new("enc", vec![]), "abcd").unwrap();
        let to = node.child("participants").unwrap().child("to").unwrap();
        assert!(to.child("enc").is_some());
        assert_eq!(to.attrs[0].1, "123:2@lid");
        assert_eq!(node.child("device-identity").unwrap().bytes().unwrap(), &[0xab,0xcd]);
        node.content = direct_content("123@lid", 0, proto::Node::new("enc", vec![]), "").unwrap();
        assert!(node.child("device-identity").is_none());
    }

    /// Looking up a one-time key must not delete it before Signal has
    /// successfully authenticated and decrypted the PreKeyMessage. Failed
    /// attempts need the same key available for WhatsApp's retry delivery.
    #[test]
    fn prekey_lookup_keeps_one_time_key_until_success() {
        let tmp = std::env::temp_dir().join(format!(
            "exwa-prekey-lookup-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap_or_default()
                .as_nanos()
        ));
        let _ = std::fs::create_dir_all(&tmp);
        let db_path = tmp.join("test.db");
        let store = Store::open(db_path.to_str().unwrap()).expect("store");
        let signed = hex::encode([0xA1u8; 32]);
        let one_time = hex::encode([0xB2u8; 32]);
        store.save_pref("prekey:signed", &signed).expect("save signed prekey");
        store.save_pref("prekey:7", &one_time).expect("save one-time prekey");

        let msg = proto::SigPreKeyMessage {
            pre_key_id: Some(7),
            ..Default::default()
        };
        let lookup = build_prekey_lookup(&store, &msg).expect("prekey lookup");
        assert_eq!(
            lookup.one_time.as_ref().map(|key| key.private.as_str()),
            Some(one_time.as_str())
        );
        assert_eq!(
            store.load_pref("prekey:7").expect("key must remain available"),
            one_time
        );

        drop(store);
        let _ = std::fs::remove_dir_all(&tmp);
    }

    /// The adopted session must install the relay's one-time prekeys: without
    /// them every inbound PreKeyMessage (first contact message, retry
    /// redeliveries, sender-key distributions, history sync) fails to decrypt
    /// — the "messages don't come" bug.
    #[test]
    fn import_installs_relay_prekeys() {
        let tmp = std::env::temp_dir().join(format!("exwa-import-test-{}", std::process::id()));
        let _ = std::fs::create_dir_all(&tmp);
        let db_path = tmp.join("test.db");
        let _ = std::fs::remove_file(&db_path);
        let store = Store::open(db_path.to_str().unwrap()).expect("store");
        let (ev_tx, _ev_rx) = tokio::sync::broadcast::channel::<String>(8);
        let shared = std::sync::Arc::new(Shared {
            config: crate::EngineConfig {
                ipc_key: String::new(),
                db_path: String::new(),
                media_path: String::new(),
                logs_path: String::new(),
                wa_version: None,
            },
            db: std::sync::Mutex::new(store),
            privacy: std::sync::RwLock::new(crate::PrivacyFlags::default()),
            events: ev_tx,
            connected: std::sync::atomic::AtomicBool::new(false),
            api_port: std::sync::atomic::AtomicU16::new(0),
            session_api: std::sync::Mutex::new(None),
            wa_version: std::sync::RwLock::new([2, 32, 12]),
            reconnect: tokio::sync::Notify::new(),
        });

        let ops: Vec<String> = (1..=5).map(|i| hex::encode([i as u8; 32])).collect();
        let historical_wmi = proto::WebMessageInfo {
            key: Some(proto::MessageKey {
                remote_jid: Some("2348012345678@s.whatsapp.net".into()),
                from_me: Some(false),
                id: Some("HISTORY-MESSAGE-1".into()),
                participant: None,
            }),
            message: Some(proto::Message {
                conversation: Some("Historic message from WhatsApp".into()),
                ..Default::default()
            }),
            message_timestamp: Some(1_700_000_000),
            push_name: Some("Alice".into()),
            ..Default::default()
        };
        let mut history_bytes = Vec::new();
        historical_wmi.encode(&mut history_bytes).expect("encode history WMI");
        let history_message = crate::creds::b64_encode(&history_bytes);

        let payload = serde_json::json!({
            "noise_key": hex::encode([0x11u8; 32]),
            "pairing_ephemeral": hex::encode([0x22u8; 32]),
            "signed_identity": hex::encode([0x33u8; 32]),
            "signed_prekey": {
                "private": hex::encode([0x44u8; 32]),
                "key_id": 1,
                "signature": hex::encode([0x55u8; 64]),
            },
            "registration_id": 9001,
            "adv_secret_key": "YWJj",
            "next_prekey_id": 6,
            "registered": true,
            "me": { "id": "2348012345678.0@s.whatsapp.net", "name": "Test", "lid": "" },
            "push_name": "Test",
            "history": {
                "chats": [{
                    "id": "2348012345678@s.whatsapp.net",
                    "name": "Alice",
                    "ts": 1700000000000i64,
                    "unread": 1,
                    "muted": false,
                    "pinned": false,
                    "archived": false,
                    "favorite": false
                }],
                "contacts": [{
                    "id": "2348012345678@s.whatsapp.net",
                    "name": "Alice"
                }],
                "messages": [history_message]
            },
            "prekeys": [
                { "id": 1, "private": ops[0] },
                { "id": 2, "private": ops[1] },
                // malformed entries must be skipped, not fatal
                { "id": 3, "private": "zz-not-hex" },
                { "id": 4, "private": hex::encode([0x04u8; 8]) }, // wrong length
                { "id": 5, "private": ops[4].to_uppercase() },
            ],
        });

        let rt = tokio::runtime::Runtime::new().unwrap();
        let res = rt.block_on(import_linked_creds(&shared, payload));
        assert!(res.is_ok(), "import failed: {res:?}");

        let db = shared.db.lock().unwrap();
        // every valid prekey is installed under the exact pref the pkmsg
        // lookup reads
        assert_eq!(db.load_pref("prekey:1").unwrap(), ops[0]);
        assert_eq!(db.load_pref("prekey:2").unwrap(), ops[1]);
        assert_eq!(db.load_pref("prekey:5").unwrap(), ops[4]); // upper-case hex normalized
        // malformed ones are absent
        assert!(db.load_pref("prekey:3").is_err());
        assert!(db.load_pref("prekey:4").is_err());
        // the signed prekey lands too — build_prekey_lookup requires it
        // before the first post-import prekey upload
        assert_eq!(db.load_pref("prekey:signed").unwrap(), hex::encode([0x44u8; 32]));
        // the adopted creds are in place
        let creds_json = db.load_pref("creds").unwrap();
        assert!(creds_json.contains("\"registered\":true"));
        let chats = db.list_chats(20).expect("list imported chats");
        assert!(chats.iter().any(|chat| {
            chat.jid == "2348012345678@s.whatsapp.net" && chat.name == "Alice"
        }));
        let messages = db
            .recent_messages("2348012345678@s.whatsapp.net", 20)
            .expect("list imported messages");
        assert_eq!(messages.len(), 1);
        assert_eq!(messages[0].id, "HISTORY-MESSAGE-1");
        assert_eq!(messages[0].body, "Historic message from WhatsApp");
        assert_eq!(
            db.list_chat_row("2348012345678@s.whatsapp.net")
                .expect("imported chat row")
                .last_message,
            "Historic message from WhatsApp"
        );
        drop(db);
        let _ = std::fs::remove_dir_all(&tmp);
    }
}
