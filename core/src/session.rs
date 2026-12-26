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

mod group;
pub(crate) mod about;
#[cfg(feature="native-calls")]
pub(crate) mod calls;
pub(crate) mod create;
mod retry;
mod catchup;
mod delivery;
mod action;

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
    #[cfg(feature="native-calls")]
    CallTask(Box<dyn FnOnce(&crate::store::Store, &Creds) + Send>),
    #[cfg(feature="native-calls")]
    CallNode { node:proto::Node, sent:oneshot::Sender<bool> },
    SendEncrypted {
        plan: Box<group::Plan>,
        reply: oneshot::Sender<Result<proto::Node, String>>,
    },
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
        let cycle_result = {
            let _guard = shared.cycle.lock().await;
            connect_cycle(&shared).await
        };
        match cycle_result {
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
    let (ws, _resp) = tokio_tungstenite::connect_async_with_config(request, None, true)
        .await
        .map_err(|e| format!("connect: {e}"))?;
    info!("edge socket open");

    // ---------- credentials ----------
    let mut creds = load_creds(shared);
    if creds.registered {
        bind_history(&db_of(shared),&creds)?;
        info!("companion health: {}",if identity_ready(&creds) {"ready"} else {"repair required"});
    }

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
    shared.connected.store(false, Ordering::SeqCst);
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
                info!("resuming pairing");
                let _ = cmd_tx.send(Cmd::PairRequest { phone, reply: None });
            }
        }
    }

    let mut pending: HashMap<String, oneshot::Sender<Result<proto::Node, String>>> = HashMap::new();
    // outbound sends waiting for a prekey bundle (tag -> request)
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
    let mut backlog = delivery::CatchUp::default();

    let mut result: Result<(), String> = Ok(());
    loop {
        pending.retain(|_,tx| !tx.is_closed());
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
                    #[cfg(feature="native-calls")]
                    Some(Cmd::CallTask(task)) => task(&db_of(shared), &creds),
                    #[cfg(feature="native-calls")]
                    Some(Cmd::CallNode{node,sent}) => {
                        if !sent.is_closed() {
                            let ok=send_node(&mut io, &mut transport, &node).await.is_ok();
                            let _=sent.send(ok);
                            if !ok {result=Err("Call transport closed".into());break}
                        }
                    }
                    Some(Cmd::SendEncrypted { plan, reply }) => {
                        if reply.is_closed() { continue; }
                        let sealed = plan.seal(&db_of(shared), &creds);
                        match sealed {
                            Err(e) => { let _ = reply.send(Err(e)); }
                            Ok(node) => {
                                let id = node.attr("id").unwrap_or_default();
                                if reply.is_closed() { continue; }
                                match send_node(&mut io, &mut transport, &node).await {
                                    Ok(()) => {
                                        pending.retain(|_, waiter| !waiter.is_closed());
                                        if node.attr("category")!=Some("peer") && node.attr("edit").is_none() && node.attr("type")!=Some("reaction") {
                                            db_of(shared).submitting(id);
                                        }
                                        info!("outgoing: submitted");
                                        pending.insert(format!("message-ack:{id}"), reply);
                                    }
                                    Err(e) => { let _ = reply.send(Err(e)); }
                                }
                            }
                        }
                    }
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
                    Some(Cmd::PairReset) => {
                        creds.pairing_code = None;
                        creds.me = None;
                        save_creds(shared, &creds);
                    }
                    Some(Cmd::SendRead { chat, author, ids }) => {
                        let hide = !shared.privacy.read().unwrap().reads_for(&chat);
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
            _ = async {
                if let Some(deadline) = backlog.deadline { tokio::time::sleep_until(deadline).await; }
            }, if backlog.deadline.is_some() => {
                if let Err(e) = send_node(&mut io, &mut transport, &backlog.request()).await {
                    result = Err(e);
                    break;
                }
                info!("sync: batch requested");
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
                            backlog.observe(&node);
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
    #[cfg(feature="native-calls")]
    calls::stop(shared);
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
    pair_finish_tag: &mut Option<String>,
    tag_epoch: &mut u32,
    tag_prefix: &str,
    node: &proto::Node,
) -> Result<(), String> {
    if matches!(node.tag.as_str(), "notification" | "receipt") {
        if let Some(ack) = delivery::ack(node) { send_node(io, transport, &ack).await?; }
    }
    match node.tag.as_str() {
        "iq" => handle_iq(shared, creds, io, transport, pending, pair_finish_tag, tag_epoch, tag_prefix, node).await,
        "success" => {
            #[cfg(feature="native-calls")]
            calls::start(shared,creds);
            shared.connected.store(true, Ordering::SeqCst);
            if let Some(owner)=creds.phone_jid(){ catchup::start(shared,owner.clone()); resume_history(shared,owner); }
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
            let last_contacts = db_of(shared).load_pref("contacts_sync_v3_ts").ok()
                .and_then(|s| s.parse::<i64>().ok()).unwrap_or(0);
            if crate::pipeline::now_millis().saturating_sub(last_contacts) >= 24 * 3600 * 1000 {
                let _ = db_of(shared).save_pref("contacts_sync_v3_ts",&(crate::pipeline::now_millis() - 23 * 3600 * 1000).to_string());
                let service = Arc::clone(shared);
                tokio::spawn(async move { group::refresh_contacts(&service).await; });
            }
            let presence = presence_node(shared.privacy.read().unwrap().ghost_last_seen);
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
        "message" | "status" => {
            if node.tag=="status" { info!("sync: status envelope"); }
            info!("sync: inbound");
            handle_message_stanza(shared, creds, io, transport, tag_epoch, tag_prefix, node).await
        }
        "ack" if node.attr("class") == Some("message") => {
            if let Some(tx) = node.attr("id").and_then(|id| pending.remove(&format!("message-ack:{id}"))) {
                let _ = tx.send(Ok(node.clone()));
            }
            Ok(())
        }
        #[cfg(feature="native-calls")]
        "ack" if node.attr("class")==Some("call") => {
            calls::response(shared,node);
            Ok(())
        }
        "call" => {
            #[cfg(feature="native-calls")]
            if calls::ingress(shared,node) {return Ok(())}
            if let Some(data) = call_alert(node) { shared.emit("call.alert", data); }
            Ok(())
        }
        "chatstate" => {
            if let Some((address,state))=activity_event(node){
                let mut event = presence_target(&db_of(shared), &address);
                event["state"] = json!(state);
                shared.emit("presence.activity", event);
            }
            Ok(())
        }
        "presence" => {
            if let Some((address,online,last))=contact_presence(node,crate::pipeline::now_millis()/1000) {
                let mut event = presence_target(&db_of(shared), &address);
                event["online"] = json!(online);
                event["last"] = json!(last);
                shared.emit("presence.contact", event);
            }
            Ok(())
        }
        "receipt" => {
            let own = creds.me.as_ref().map(|v| [crate::pipeline::strip_device(&v.id), crate::pipeline::strip_device(&v.lid)]).unwrap_or_default();
            handle_receipt(shared, node, &own);
            Ok(())
        }
        "ib" => Ok(()),
        "notification" => {
            #[cfg(feature="native-calls")]
            if node.attr("type")==Some("privacy_token"){
                calls::learn_token(shared,node);
                if let Some(address)=node.attr("from").map(crate::pipeline::strip_device).filter(|s|presence_address(s)){
                    let target=presence_target(&db_of(shared), &address);
                    shared.emit("presence.refresh",target);
                }
            }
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
            #[cfg(feature="native-calls")]
            calls::response(shared,node);
            if iq_type == "error" {
                let err_node = node.child("error");
                let ecode = err_node.and_then(|e| e.attr("code")).unwrap_or("");
                let etext = err_node.and_then(|e| e.attr("text")).unwrap_or("");
                if ecode != "" || etext != "" {
                    info!("iq error detail: code={ecode}");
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
                        "iq error reply: code={}", code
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
                    bind_history(&db_of(shared),creds)?;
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
    // Commit the complete batch and cursor before advertising any of it.
    // One transaction also avoids 100 separate syncs at every reconnect.
    let mut updates = Vec::with_capacity(BATCH as usize + 2);
    for id in start_id..start_id + BATCH {
        let pair = crypto::X25519Pair::generate();
        let mut key = proto::Node::new("key", vec![]);
        key.content = proto::NodeContent::Children(vec![
            child_bytes("id", &be24(id)),
            child_bytes("value", &pair.public),
        ]);
        list.push(key);
        updates.push((format!("prekey:{id}"), hex::encode(pair.private)));
    }
    let mut staged = creds.clone();
    staged.next_prekey_id = start_id + BATCH;
    updates.push(("prekey:signed".into(), staged.signed_prekey.private.clone()));
    updates.push(("creds".into(), serde_json::to_string(&staged).map_err(|_| "Prekey storage")?));
    db_of(shared).save_pref_batch(&updates).map_err(|_| "Prekey storage")?;
    *creds = staged;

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
                support_inline_contacts: Some(true),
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

// This installation retains its history on logout. Remember the verified
// account independently of credentials, including across companion changes.
fn bind_history(db:&crate::store::Store,creds:&Creds) -> Result<(),String> {
    let jid=creds.me.as_ref().ok_or("Missing linked account")?.id.as_str();
    let raw=jid.strip_suffix("@s.whatsapp.net").ok_or("Invalid linked account")?;
    let number=raw.split([':', '.']).next().unwrap_or("");
    if !(7..=15).contains(&number.len()) || !number.bytes().all(|b|b.is_ascii_digit()) ||
        !raw.bytes().all(|b|b.is_ascii_digit() || b==b':' || b==b'.') {
        return Err("Invalid linked account".into());
    }
    match db.load_pref("history_owner") {
        Ok(owner) if owner==number => Ok(()),
        Ok(_) => Err("This installation already has history for another account".into()),
        Err(rusqlite::Error::QueryReturnedNoRows) =>
            db.save_pref("history_owner",number).map_err(|_|"Could not save history owner".into()),
        Err(_) => Err("Could not verify history owner".into())
    }
}

fn save_creds(shared: &Arc<Shared>, creds: &Creds) {
    if let Ok(json) = serde_json::to_string(creds) {
        shared.db.lock().unwrap().save_pref("creds", &json).ok();
    }
}

// Verify both WhatsApp companion signatures before replacing any state.
fn identity_ready(c:&Creds)->bool {
    if !matches!(hex::decode(&c.signed_identity), Ok(v) if v.len()==32) || c.device_identity.len()>8192 {return false;}
    let Ok(encoded)=hex::decode(&c.device_identity) else {return false};
    let Ok(signed)=proto::AdvSignedDeviceIdentity::decode(encoded.as_slice()) else {return false};
    let (Some(details),Some(key),Some(account),Some(device))=
        (signed.details,signed.account_signature_key,signed.account_signature,signed.device_signature) else {return false};
    if details.is_empty() || key.len()!=32 {return false;}
    let Ok(info)=proto::AdvDeviceIdentity::decode(details.as_slice()) else {return false};
    let prefix=if info.device_type==Some(proto::AdvEncryptionType::Hosted as i32) { [6,5] } else {[6,0]};
    let public=c.identity_public();
    crypto::djb_verify(&key,&[prefix.as_slice(),&details,&public].concat(),&account) &&
        crypto::djb_verify(&public,&[&[6u8,1][..],&details,&public,&key].concat(),&device)
}

#[cfg(test)]
fn sign_fixture(c:&Creds)->String {
    let details=proto::AdvDeviceIdentity{raw_id:Some(7),..Default::default()}.encode_to_vec();
    let public=c.identity_public();
    let (account,key)=crypto::djb_sign(&[42u8;32],&[&[6u8,0][..],&details,&public].concat());
    let (device,_)=crypto::djb_sign(&c.identity_seed(),&[&[6u8,1][..],&details,&public,&key].concat());
    hex::encode(proto::AdvSignedDeviceIdentity{
        details:Some(details),account_signature_key:Some(key.to_vec()),
        account_signature:Some(account.to_vec()),device_signature:Some(device.to_vec())
    }.encode_to_vec())
}

#[test]
fn accepts_synthetic_baileys_device_identity() {
    let mut c=Creds::generate();
    // Generated offline by Baileys Curve and ADVSignedDeviceIdentity with throwaway test keys.
    c.signed_identity="d8c5c1faf837847df6f89ad2abb721adccd864117d2ddbeeb036074d51578e4f".into();
    c.device_identity="0a040807180112209d6cf9a74ed4c5067c12b1ef0c88f8258cd4e1d0b46fc1d96253d7e4857066421a40ef14bb34c6454f3fb7c966604f27f6912815d552579952ff49922991f05329c2682b74c9ac0a289063c6cc0b0dfc090bacfd642616ba3c9a8dc345c9b59de00a224003f017df49d4a52975964c21667d058a68487487c988ae8ba5b11fdc0e1d818597f820925c399c366bac70e9cc7de3354c9adda17bc1bd0b961bcb123104a50d".into();
    assert!(identity_ready(&c));
}

#[test]
fn signed_link_must_match_this_device() {
    let mut c=Creds::generate();
    assert!(!identity_ready(&c));
    c.device_identity=sign_fixture(&c);
    assert!(identity_ready(&c));
    c.signed_identity=hex::encode([0x55u8;32]);
    assert!(!identity_ready(&c));
}

/// Exported for the API router: current pairing state summary.
pub async fn pair_status(shared: &Arc<Shared>) -> serde_json::Value {
    let creds = load_creds(shared);
    json!({
        "connected": shared.connected.load(Ordering::SeqCst),
        "registered": creds.registered,
        "needsRepair": creds.registered && !identity_ready(&creds),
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

    if !identity_ready(&creds) {return Err("The new link did not include a valid signed device identity".into());}
    if relay_prekeys.is_empty(){return Err("The new link is missing message keys".into());}
    let encoded=serde_json::to_string(&creds).map_err(|_|"Invalid account")?;
    // Queue behind the running cycle before waking it. No old transport
    // may save ratchets or credentials while the replacement is installed.
    let lock=shared.cycle.lock();
    tokio::pin!(lock);
    let _guard=tokio::select! {
        biased;
        guard=&mut lock=>guard,
        _=tokio::task::yield_now()=>{
            shared.reconnect.notify_one();
            tokio::time::timeout(std::time::Duration::from_secs(20),&mut lock).await
                .map_err(|_|"Could not pause the old connection")?
        }
    };
    {
        let mut db=db_of(shared);
        if let Ok(saved)=db.load_pref("creds") {
            if let Ok(old)=serde_json::from_str::<Creds>(&saved) {
                if old.registered {bind_history(&db,&old)?;}
            }
        }
        bind_history(&db,&creds)?;
        db.adopt_companion(&encoded,&creds.signed_prekey.private,&relay_prekeys)
            .map_err(|_|"New link not saved. Previous link retained.")?;
        info!("companion replacement saved");
    }
    let (history_chats, history_messages) = import_relay_history(shared, &relay_history);
    if relay_history["partial"].as_bool()==Some(true){
        let _=db_of(shared).save_pref(&format!("history:recent:{}",me.id),"0");
    }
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
            status: if key.from_me.unwrap_or(false) && extracted.view_once &&
                (wmi.status==Some(5) || wmi.user_receipt.iter().any(|r|r.played_ts.unwrap_or(0)>0)) {
                "played".into()
            } else if key.from_me.unwrap_or(false) { "delivered".into() } else { "sent".into() },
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
            if db.merge_history_chat(&chat).is_ok(){imported_chats += 1;}
        }

        for row in &message_rows {
            if matches!(db.message_by_id(&row.id),Ok(Some(_))) {continue;}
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

// A media upload host need not serve downloads. Only accept a WhatsApp
// HTTPS URL from the upload response, never arbitrary redirect targets.
fn voice_download_url(value:Option<&str>, path:&str) -> Result<String,String> {
    if !path.starts_with('/') || path.starts_with("//") || path.len()>8192 ||
       path.contains('\\') || path.bytes().any(|b| b<=32 || b==127) {return Err("Invalid media path".into());}
    let Some(url)=value.filter(|v|!v.is_empty()) else {
        return Ok(format!("{}{path}",crate::pipeline::MEDIA_HOST));
    };
    let host=url.strip_prefix("https://").and_then(|s|s.split_once('/')).map(|s|s.0).unwrap_or("");
    if !host.ends_with(".whatsapp.net") || host.contains("..") || !host.bytes().all(|b|
        b.is_ascii_alphanumeric() || b==b'.' || b==b'-') || url.len()>8192 || url.contains('\\') ||
        url.bytes().any(|b|b<=32 || b==127) { return Err("Invalid media URL".into()); }
    Ok(url.into())
}

#[test]
fn media_target_and_signal_checks() {
    let cdn="https://mmg.whatsapp.net/media?id=1";
    assert_eq!(voice_download_url(Some(cdn),"/data").unwrap(),cdn);
    assert_eq!(voice_download_url(None,"/data").unwrap(),"https://mmg.whatsapp.net/data");
    assert!(voice_download_url(Some("https://x.whatsapp.net@invalid.example/a"),"/a").is_err());
    assert!(voice_download_url(None,"//invalid").is_err());
    assert_eq!(presence_node(true).attr("type"),Some("unavailable"));
    assert_eq!(presence_node(false).attr("type"),Some("available"));
    // The Android player independently authenticates and decrypts this vector.
    let key=[9u8;32];
    assert_eq!(crate::pipeline::b64(&seal_voice(b"test audio",&key)),
        "S+w/+DVQIKgHwjCJOTxdzvSenNDL10LV2/Y=");
}

#[cfg(test)]
fn seal_voice(data:&[u8],key:&[u8])->Vec<u8>{seal_upload(data,key,"audio")}
#[cfg(test)]
fn seal_upload(data: &[u8], key: &[u8], kind:&str) -> Vec<u8> {
    let (iv, cipher_key, mac_key) = crate::pipeline::media_keys(key, kind);
    let mut encrypted = crypto::aes_cbc_encrypt(&cipher_key, &iv, data);
    let tag = crypto::hmac_sha256(&mac_key, &[iv.as_slice(), encrypted.as_slice()].concat());
    encrypted.extend_from_slice(&tag[..10]);
    encrypted
}

// Constant-memory upload preparation. The transport needs the completed
// digest before its POST, so spool ciphertext to an unlinked private file.
struct PreparedMedia {
    data:std::fs::File,
    size:u64,
    plain_hash:Vec<u8>,
    encrypted_hash:Vec<u8>,
    encrypted_size:u64,
}
fn prepare_media(mut input:impl std::io::Read,dir:&std::path::Path,key:&[u8],kind:&str)->std::io::Result<PreparedMedia>{
    use std::io::{Write,Seek};
    use sha2::{Sha256,Digest};
    use hmac::{Hmac,Mac};
    use cbc::cipher::{KeyIvInit,BlockEncryptMut,block_padding::Pkcs7};
    std::fs::create_dir_all(dir)?;
    let temp=dir.join(format!(".transfer-{}",hex::encode(crypto::random_bytes(16))));
    let mut data=std::fs::OpenOptions::new().read(true).write(true).create_new(true).open(&temp)?;
    std::fs::remove_file(temp)?;
    let (iv,ck,mk)=crate::pipeline::media_keys(key,kind);
    let mut cipher=cbc::Encryptor::<aes::Aes256>::new(&ck.into(),&iv.into());
    let mut mac=Hmac::<Sha256>::new_from_slice(&mk).expect("fixed key");
    mac.update(&iv);
    let mut plain=Sha256::new();
    let mut sealed=Sha256::new();
    let mut size=0u64;
    const CHUNK:usize=65536;
    let mut block=vec![0u8;CHUNK+16];
    loop{
        let mut used=0;
        while used<CHUNK{
            match input.read(&mut block[used..CHUNK]) {
                Ok(0)=>break,Ok(n)=>used+=n,
                Err(e) if e.kind()==std::io::ErrorKind::Interrupted=>continue,
                Err(e)=>return Err(e),
            }
        }
        plain.update(&block[..used]);
        size+=used as u64;
        if used<CHUNK{
            let tail=cipher.encrypt_padded_mut::<Pkcs7>(&mut block,used).expect("extra block for padding");
            mac.update(tail);sealed.update(tail);data.write_all(tail)?;
            break;
        }
        for b in block[..used].chunks_exact_mut(16){cipher.encrypt_block_mut(b.into());}
        mac.update(&block[..used]);sealed.update(&block[..used]);data.write_all(&block[..used])?;
    }
    let auth=mac.finalize().into_bytes();
    data.write_all(&auth[..10])?;
    sealed.update(&auth[..10]);
    let encrypted_size=data.stream_position()?;
    data.rewind()?;
    Ok(PreparedMedia{data,size,encrypted_size,plain_hash:plain.finalize().to_vec(),encrypted_hash:sealed.finalize().to_vec()})
}
#[test]
fn streamed_upload_matches_existing_format(){
    use std::io::Read;
    for n in [1,15,16,17,65535,65536,65537,131072]{
        let bytes=vec![0x2a;n];
        let key=[33u8;32];
        for kind in ["image","video","audio","document"]{
            let mut got=prepare_media(bytes.as_slice(),&std::env::temp_dir(),&key,kind).unwrap();
            let mut result=Vec::new();got.data.read_to_end(&mut result).unwrap();
            assert_eq!(result,seal_upload(&bytes,&key,kind));
            assert_eq!(got.plain_hash,crypto::sha256(&bytes));
            assert_eq!(got.encrypted_hash,crypto::sha256(&result));
            assert_eq!(got.encrypted_size,result.len() as u64);
        }
    }
}
#[test]
fn stage_large_video_with_bounded_buffers(){
    use std::io::Read;
    let n=80u64*1024*1024+37;
    let staged=prepare_media(std::io::repeat(7).take(n),&std::env::temp_dir(),&[5;32],"video").unwrap();
    assert_eq!(staged.size,n);
    assert_eq!(staged.encrypted_size,(n/16+1)*16+10);
    assert_eq!(staged.data.metadata().unwrap().len(),staged.encrypted_size);
}

pub async fn send_voice(shared: &Arc<Shared>, to: &str, seconds: u32, bytes: Vec<u8>)
    -> Result<serde_json::Value, String> {
    if !bytes.starts_with(b"OggS") || !bytes.windows(8).take(128).any(|w| w == b"OpusHead") {
        return Err("Expected Opus audio".into());
    }
    send_upload(shared,to,std::io::Cursor::new(bytes),"voice","audio/ogg; codecs=opus".into(),seconds,"".into(),"".into(),false,None,0,String::new(),VideoInfo::default(),None).await
}

pub async fn status_check(shared:&Arc<Shared>,params:&serde_json::Value)->Result<serde_json::Value,String>{
    let ids:Vec<String>=serde_json::from_value(params["audience"].clone()).map_err(|_|"Check audience")?;
    tokio::time::timeout(std::time::Duration::from_secs(50),group::status_check(shared,ids)).await
        .map_err(|_|"Status lookup timeout".to_string())?
}

pub async fn compose(shared:&Arc<Shared>, params:&serde_json::Value, story:bool) -> Result<serde_json::Value,String>{
    let val=|k:&str|params.get(k).and_then(|x|x.as_str()).unwrap_or("");
    let to=if story {"status@broadcast"}else{val("to")};
    if story{info!("status post: preparing");}
    let audience=if story {
        let list:Vec<String>=serde_json::from_value(params["audience"].clone()).map_err(|_|"Choose audience")?;
        if !group::valid_audience(&list){return Err("Check audience".into())}
        Some(list)
    }else{None};
    let text=val("text");
    if text.chars().count()>4096 {return Err("Caption too long".into());}
    let kind=val("kind");
    if story && kind=="text" && !text.trim().is_empty(){
        return group::deliver(shared,to,text,None,None,None,audience,0).await;
    }
    let once=params["once"].as_bool().unwrap_or(false);
    if once && (story || !matches!(kind,"image"|"video"|"voice")) || story && !matches!(kind,"image"|"video"|"voice") {
        return Err("Unsupported media".into());
    }
    let id=val("file");
    if id.len()!=32 || !id.bytes().all(|b|b.is_ascii_hexdigit()){return Err("Invalid file".into())}
    let path=std::path::Path::new(&shared.config.media_path).join("outbox").join(id);
    let meta=path.symlink_metadata().map_err(|_|"Missing file")?;
    if !meta.is_file() || meta.len()==0{return Err("Check file size".into())}
    use std::io::{Read,Seek};
    let mut source=std::fs::File::open(&path).map_err(|_|"File unavailable")?;
    let mut bytes=vec![0;meta.len().min(256) as usize];
    source.read_exact(&mut bytes).map_err(|_|"File unavailable")?;
    source.rewind().map_err(|_|"File unavailable")?;
    let mime=val("mime");
    let valid=match kind {
        "image"=>mime=="image/jpeg" && bytes.starts_with(&[255,216,255]),
        "sticker"=>mime=="image/webp" && bytes.get(8..12)==Some(b"WEBP"),
        "video"=>mime=="video/mp4" && bytes.get(4..8)==Some(b"ftyp"),
        "audio"=>mime.starts_with("audio/"),
        "voice"=>bytes.starts_with(b"OggS") && bytes.windows(8).take(128).any(|w|w==b"OpusHead"),
        "document"=>true,_=>false,
    };
    if !valid || mime.len()>100 || mime.contains(['\r','\n']) {return Err("Unsupported file".into());}
    let quote = if kind == "voice" && !story && !val("quoteId").is_empty() {
        let id = val("quoteId");
        let author = val("quoteAuthor");
        if !group::valid_member(author) { return Err("Missing reply author".into()); }
        let original = db_of(shared).message_by_id(id).map_err(|_| "Store")?
            .filter(|m| group::can_quote_voice(m, to, author, crate::pipeline::now_millis()))
            .ok_or("Original message unavailable")?;
        Some((id, author, if original.view_once {"View once".to_string()} else {original.body}))
    } else { None };
    let ack=send_upload(shared,to,source,kind,mime.into(),params["seconds"].as_u64().unwrap_or(0).min(86400) as u32,
        text.into(),val("name").chars().take(128).collect(),once,audience,params["expiration"].as_u64().unwrap_or(0) as u32,val("stagedHash").to_string(),VideoInfo::parse(params,once),quote).await?;
    // The outbox will delete its staging file on success. Keep the exact sent
    // file for normal chat playback without downloading a second copy.
    if !once && !story && matches!(kind,"image"|"video"|"document"|"voice") {
        if let Some(message_id)=ack["id"].as_str() {
            let saved=keep_sent_attachment(&db_of(shared),message_id,to,if kind=="voice" {"ptt"} else {kind},&path);
            if let Some(meta)=saved {
                shared.emit("media.ready",json!({"id":message_id,"meta":meta,"path":meta["localPath"]}));
            }
        }
    }
    Ok(ack)
}

fn keep_sent_attachment(db:&crate::store::Store,id:&str,chat:&str,kind:&str,path:&std::path::Path)
    ->Option<serde_json::Value>{
    let row=db.message_by_id(id).ok()??;
    if row.chat_id!=chat || row.kind!=kind || !row.from_me || row.deleted || row.view_once ||
        chat=="status@broadcast" || path.parent()?.file_name()? != "outbox" {return None}
    let (folder,ext)=match kind{"image"=>("images","jpg"),"video"=>("videos","mp4"),
        "document"=>("documents","bin"),"ptt"=>("audio","ogg"),_=>return None};
    let mut meta:serde_json::Value=serde_json::from_str(&row.meta).ok()?;
    if !meta.is_object() || meta["expiration"].as_u64().unwrap_or(0)>0 {return None}
    let dir=path.parent()?.parent()?.join(folder);
    std::fs::create_dir_all(&dir).ok()?;
    let dest=dir.join(format!("sent-{}.{}",path.file_name()?.to_str()?,ext));
    let attr=path.symlink_metadata().ok()?;
    if !attr.is_file() || attr.len()==0 || dest.exists(){return None}
    meta["localPath"]=json!(dest.to_str()?);
    std::fs::rename(path,&dest).ok()?;
    if db.update_message_meta(id,&meta.to_string()).is_err(){
        let _=std::fs::remove_file(dest);
        return None
    }
    Some(meta)
}

#[test]
fn sent_media_uses_acknowledged_file_only_for_ordinary_chats(){
    let db=crate::store::Store::open(":memory:").unwrap();
    let dir=std::env::temp_dir().join(format!("exwa-sent-{}",hex::encode(crypto::random_bytes(12))));
    let stage=dir.join("outbox").join("sample");
    std::fs::create_dir_all(stage.parent().unwrap()).unwrap();
    std::fs::write(&stage,b"fixture").unwrap();
    for (id,once,deleted,meta) in [("single",true,false,"{}"),("deleted",false,true,"{}"),
        ("timed",false,false,r#"{"expiration":60}"#),("sent",false,false,r#"{"seconds":12}"#)]{
        db.insert_message(&crate::store::MessageRow{id:id.into(),chat_id:"chat".into(),from_me:true,ts:1,
            body:"".into(),kind:"video".into(),deleted,view_once:once,status:"sent".into(),
            meta:meta.into(),sender:"".into(),edited:false,reactions:"".into()}).unwrap();
        assert!(keep_sent_attachment(&db,id,"wrong","video",&stage).is_none());
        let out=keep_sent_attachment(&db,id,"chat","video",&stage);
        if id!="sent"{assert!(out.is_none() && stage.exists());continue;}
        let data=out.unwrap();
        assert_eq!(data["seconds"],12);
        assert!(!stage.exists());
        assert_eq!(std::fs::read(data["localPath"].as_str().unwrap()).unwrap(),b"fixture");
        assert!(db.message_by_id(id).unwrap().unwrap().meta.contains("localPath"));
    }
    std::fs::remove_dir_all(dir).unwrap();
}

#[derive(Default)]
struct VideoInfo {width:Option<u32>,height:Option<u32>,preview:Option<Vec<u8>>}
impl VideoInfo {
    fn parse(p:&serde_json::Value,once:bool)->Self{
        let dim=|key:&str|p[key].as_u64().filter(|v|(1..=65535).contains(v)).map(|v|v as u32);
        let preview=p["thumbnail"].as_str().filter(|v|!once && v.len()<=44000)
            .and_then(|v|decode_base64(v).ok()).filter(|b|b.len()<=32768 && b.starts_with(&[255,216,255]));
        Self{width:dim("width"),height:dim("height"),preview}
    }
}

async fn send_upload(shared:&Arc<Shared>,to:&str,source:impl std::io::Read+Send+'static,kind:&str,mime:String,seconds:u32,
    caption:String,name:String,once:bool,audience:Option<Vec<String>>,expiration:u32,expected_hash:String,video:VideoInfo,quote:Option<(&str,&str,String)>) -> Result<serde_json::Value,String>{
    if !identity_ready(&load_creds(shared)) {return Err("Repair link".into());}
    if audience.is_none() && !group::valid_member(to) && (!to.ends_with("@g.us") || db_of(shared).list_chat_row(to).is_none()){
        return Err("Unknown chat".into());
    }
    if !shared.connected.load(Ordering::SeqCst){return Err("Offline".into());}
    let story=audience.is_some();
    let upload=async move {
        let channel=match kind {"voice"|"audio"=>"audio","image"|"sticker"=>"image","video"=>"video",_=>"document"};
        let tag = hex::encode_upper(crypto::random_bytes(12));
        let mut iq = proto::Node::new("iq", vec![
            ("to", "@s.whatsapp.net"), ("type", "set"), ("id", &tag), ("xmlns", "w:m"),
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
        let dir=std::path::Path::new(&shared.config.media_path).join("outbox");
        let audio = tokio::task::spawn_blocking(move || -> Result<proto::AudioMessage,String> {
            let key = crypto::random_bytes(32);
            let upload=prepare_media(source,&dir,&key,channel).map_err(|_|"Check storage space")?;
            verify_staged(&expected_hash,&upload.plain_hash)?;
            let digest=upload.encrypted_hash;
            let token = crate::pipeline::b64(&digest).trim_end_matches('=').replace('+', "-").replace('/', "_");
            let url = format!("https://{host}/mms/{channel}/{token}");
            let response = ureq::AgentBuilder::new().redirects(0).timeout_connect(std::time::Duration::from_secs(30)).timeout_read(std::time::Duration::from_secs(90)).timeout_write(std::time::Duration::from_secs(90)).timeout(std::time::Duration::from_secs(3600))
                .build().post(&url).query("auth", &auth).query("token", &token)
                .set("Origin","https://web.whatsapp.com").set("Content-Type","application/octet-stream")
                .set("Content-Length",&upload.encrypted_size.to_string())
                .send(upload.data).map_err(|_| "Media upload failed")?;
            use std::io::Read;
            let result: serde_json::Value = serde_json::from_reader(response.into_reader().take(65536))
                .map_err(|_| "Invalid media response")?;
            let path = result.get("direct_path").and_then(|v| v.as_str()).filter(|p| p.starts_with('/') && !p.starts_with("//"))
                .ok_or("Missing uploaded media")?;
            let download = voice_download_url(result.get("url").and_then(|s|s.as_str()),path)?;
            Ok(proto::AudioMessage {
                url: Some(download), direct_path: Some(path.into()),
                media_key: Some(key), file_sha256: Some(upload.plain_hash),
                file_enc_sha256: Some(digest), seconds: Some(seconds), file_length: Some(upload.size),
                mimetype: Some("audio/ogg; codecs=opus".into()), ptt: Some(true),
                media_key_ts: Some(crate::pipeline::now_millis()/1000), ..Default::default()
            })
        }).await.map_err(|_| "Upload interrupted")??;
        if story{info!("status post: upload complete");}
        let mut msg=proto::Message::default();
        macro_rules! file { ($t:ident) => {proto::$t{
            url:audio.url,direct_path:audio.direct_path,media_key:audio.media_key,
            file_sha256:audio.file_sha256,file_enc_sha256:audio.file_enc_sha256,
            file_length:audio.file_length,mimetype:Some(mime),..Default::default()
        }};}
        match kind{
            "image"=>msg.image_message=Some(proto::ImageMessage{width:video.width,height:video.height,jpeg_thumbnail:video.preview,caption:Some(caption),view_once:Some(once),media_key_ts:audio.media_key_ts,..file!(ImageMessage)}),
            "video"=>msg.video_message=Some(proto::VideoMessage{width:video.width,height:video.height,jpeg_thumbnail:video.preview,caption:Some(caption),seconds:Some(seconds),view_once:Some(once),media_key_ts:audio.media_key_ts,..file!(VideoMessage)}),
            "document"=>{
                let caption=(!caption.trim().is_empty()).then_some(caption);
                let wrapped=caption.is_some();
                msg.document_message=Some(proto::DocumentMessage{file_name:Some(name),jpeg_thumbnail:video.preview,caption,..file!(DocumentMessage)});
                if wrapped {
                    msg=proto::Message{document_with_caption_message:Some(proto::FutureProofMessage{
                        message:Some(Box::new(msg))
                    }),..Default::default()};
                }
            },
            "sticker"=>msg.sticker_message=Some(file!(StickerMessage)),
            _=>msg.audio_message=Some(proto::AudioMessage{ptt:Some(kind=="voice"),view_once:once.then_some(true),mimetype:Some(mime),..audio}),
        }
        if once {
            let wrapper=Some(proto::FutureProofMessage{message:Some(Box::new(msg))});
            msg=if kind=="voice" {
                proto::Message{view_once_message_v2_extension:wrapper,..Default::default()}
            } else {
                proto::Message{view_once_message_v2:wrapper,..Default::default()}
            };
        }
        Ok::<_,String>(Some(msg))
    };
    if story {
        return group::deliver_pending(shared,to,"",None,upload,None,audience,expiration,&[]).await
    }
    let media=upload.await?;
    let reply=quote.as_ref().map(|(id,author,body)| (*id,*author,body.as_str()));
    group::deliver(shared,to,"",reply,media,None,None,expiration).await
}

pub async fn send_text(shared: &Arc<Shared>, to: &str, text: &str,expiry:u32,mentions:&[String]) -> Result<serde_json::Value, String> {
    group::deliver_pending(shared,to,text,None,async { Ok(None) },None,None,expiry,mentions).await
}

pub async fn send_reply(shared: &Arc<Shared>, to: &str, text: &str, qid: &str, qauthor: &str, qbody: &str,expiry:u32,mentions:&[String]) -> Result<serde_json::Value, String> {
    group::deliver_pending(shared,to,text,Some((qid,qauthor,qbody)),async { Ok(None) },None,None,expiry,mentions).await
}

pub async fn delete_status(shared:&Arc<Shared>,id:&str)->Result<serde_json::Value,String>{
    let creds=load_creds(shared);
    let owner=crate::pipeline::strip_device(&creds.me.as_ref().ok_or("Not linked")?.id);
    let targets=db_of(shared).status_targets(id,&owner,crate::pipeline::now_millis())
        .ok_or("Status audience unavailable")?;
    if !group::valid_audience(&targets) {return Err("Status audience unavailable".into())}
    group::deliver(shared,"status@broadcast","",None,None,Some((id,action::Action::Revoke)),Some(targets),0).await
}

pub async fn send_revoke(shared: &Arc<Shared>, chat:&str,id:&str) -> Result<serde_json::Value,String> {
    group::send(shared,chat,"",None,None,Some((id,action::Action::Revoke))).await
}

pub async fn send_edit(shared: &Arc<Shared>, chat:&str,id:&str,text:&str) -> Result<serde_json::Value,String> {
    group::send(shared,chat,"",None,None,Some((id,action::Action::Edit(text)))).await
}

#[cfg(test)]
mod reaction_tests;

fn toggled_reaction<'a>(reactions:&str, own:&[String], emoji:&'a str)->&'a str {
    if reactions.lines().filter_map(|line|line.split_once(':'))
        .any(|(who,existing)|existing==emoji && own.iter().any(|id|id==who && !id.is_empty())) {
        ""
    } else {emoji}
}

pub async fn send_reaction(shared: &Arc<Shared>, chat:&str,id:&str,emoji:&str,toggle:bool) -> Result<serde_json::Value,String> {
    let emoji=if toggle {
        let creds=load_creds(shared);
        let me=creds.me.as_ref().ok_or("Not linked")?;
        let row=db_of(shared).message_by_id(id).ok().flatten().filter(|r|r.chat_id==chat).ok_or("Unknown target")?;
        toggled_reaction(&row.reactions,&[crate::pipeline::strip_device(&me.id),crate::pipeline::strip_device(&me.lid)],emoji)
    }else{emoji};
    group::send(shared,chat,"",None,None,Some((id,action::Action::React(emoji)))).await
}

// Only associate two addresses when the account's mapping is unambiguous
// in both directions. A phone number may have more than one historic LID.
pub(crate) fn presence_alias(db: &crate::store::Store, jid: &str) -> Option<String> {
    let (lid, phone) = db.peer_links(jid);
    if jid.ends_with("@lid") {
        (phone.ends_with("@s.whatsapp.net") && presence_address(&phone)
            && db.peer_links(&phone).0 == jid).then_some(phone)
    } else {
        presence_address(&lid).then_some(lid)
    }
}

fn presence_target(db: &crate::store::Store, jid: &str) -> serde_json::Value {
    let mut data = json!({"chatId":jid});
    #[cfg(feature="native-calls")]
    if let Some(alias) = presence_alias(db, jid).filter(|a|db.list_chat_row(a).is_some()) {
        data["alias"] = json!(alias);
    }
    #[cfg(not(feature="native-calls"))]
    { data["chatId"] = json!(db.existing_thread(jid)); }
    data
}

// History and live notifications share the account-local token cache.
// Only import a server-supplied token for the exact direct chat. Never use
// the sender timestamp (which tracks our own issuance) as a received token.
#[cfg(feature="native-calls")]
fn import_presence_token(db: &crate::store::Store, conv: &proto::HistorySyncConversation) {
    let (Some(jid), Some(token), Some(ts)) = (
        conv.id.as_deref(), conv.tc_token.as_deref(), conv.tc_token_timestamp,
    ) else { return };
    if presence_address(jid) {
        if let Ok(seconds) = i64::try_from(ts) {
            calls::cache_token(db, jid, seconds, token);
        }
    }
}

#[cfg(feature="native-calls")]
fn contact_token(db: &crate::store::Store, chat: &str) -> Option<proto::Node> {
    let lookup = |id: &str| {
        let value = db.load_pref(&format!("tc-call:{id}")).ok()?;
        let (ts, raw) = value.split_once(':')?;
        let seconds = ts.parse::<i64>().ok()?;
        if seconds < wacore::iq::tctoken::tc_token_expiration_cutoff()
            || seconds > crate::pipeline::now_millis()/1000+60 || raw.is_empty() || raw.len()>8192 {
            return None;
        }
        Some((seconds, hex::decode(raw).ok()?))
    };
    // A newer notification can arrive on the alternate address of the same
    // contact. Do not shadow it with an older but still unexpired history token.
    let other = presence_alias(db, chat).and_then(|alias| lookup(&alias));
    let (_, token) = match (lookup(chat), other) {
        (Some(a), Some(b)) if b.0 > a.0 => b,
        (Some(a), _) => a,
        (None, b) => b?,
    };
    Some(child_bytes("tctoken", &token))
}

pub(crate) fn presence_subscription(db: &crate::store::Store, chat: &str) -> proto::Node {
    let mut node=proto::Node::new("presence",vec![("to",chat),("type","subscribe")]);
    #[cfg(feature="native-calls")]
    if let Some(token) = contact_token(db, chat) {
        node.content=proto::NodeContent::Children(vec![token]);
    }
    node
}

#[test]
#[cfg(feature="native-calls")]
fn presence_subscribes_with_current_contact_token_only() {
    let db=crate::store::Store::open(":memory:").unwrap();
    let number="12025550123@s.whatsapp.net";
    assert!(db.remember_number("13@lid",number));
    assert_eq!(presence_alias(&db,number).as_deref(),Some("13@lid"));
    let key="tc-call:13@lid";
    db.save_pref(key,"1:aabb").unwrap();
    assert!(presence_subscription(&db,number).child("tctoken").is_none());
    db.save_pref(key,&format!("{}:aabb",crate::pipeline::now_millis()/1000)).unwrap();
    let watch=presence_subscription(&db,number);
    assert_eq!(watch.attr("to"),Some(number));
    assert_eq!(watch.child("tctoken").unwrap().bytes().unwrap(),&[0xaa,0xbb]);
    assert!(db.remember_number("14@lid",number));
    assert!(presence_alias(&db,"13@lid").is_none());
    assert!(presence_subscription(&db,number).child("tctoken").is_none());
}

#[test]
#[cfg(feature="native-calls")]
fn synced_presence_token_has_peer_scope_and_prefers_recent_updates() {
    use prost::Message;
    let db = crate::store::Store::open(":memory:").unwrap();
    let number = "12025550123@s.whatsapp.net";
    assert!(db.remember_number("13@lid", number));
    let mut row = proto::HistorySyncConversation {
        id: Some(number.into()),
        tc_token: Some(vec![0x11]),
        tc_token_timestamp: Some((crate::pipeline::now_millis()/1000) as u64),
        ..Default::default()
    };
    let encoded = row.encode_to_vec();
    let synced = proto::HistorySyncConversation::decode(encoded.as_slice()).unwrap();
    import_presence_token(&db, &synced);
    assert_eq!(contact_token(&db, "13@lid").unwrap().bytes().unwrap(), &[0x11]);
    row.id = Some("13@lid".into());
    row.tc_token = Some(vec![0x22]);
    row.tc_token_timestamp = row.tc_token_timestamp.map(|s| s + 1);
    import_presence_token(&db, &row);
    assert_eq!(contact_token(&db, number).unwrap().bytes().unwrap(), &[0x22]);
    for bad in ["14@g.us", "status@broadcast", "13:1@lid"] {
        row.id = Some(bad.into());
        import_presence_token(&db, &row);
        assert!(db.load_pref(&format!("tc-call:{bad}")).is_err());
    }
    assert!(contact_token(&db, "14@lid").is_none());
}

pub fn presence_address(jid:&str)->bool {
    jid.split_once('@').is_some_and(|(user,host)|matches!(host,"lid"|"s.whatsapp.net")
        && (1..=20).contains(&user.len()) && user.bytes().all(|c|c.is_ascii_digit()))
}

// Presence is transient. Never turn a missing or restricted timestamp into a
// locally inferred last-seen time, or persist an activity log.
fn activity_event(node:&proto::Node)->Option<(String,&'static str)>{
    let peer=crate::pipeline::strip_device(node.attr("from")?);
    if !presence_address(&peer) || node.attr("participant").is_some(){return None}
    let state=if let Some(composing)=node.child("composing"){
        if composing.attr("media")==Some("audio"){"recording"}else{"typing"}
    }else if node.child("paused").is_some(){"paused"}else{return None};
    Some((peer,state))
}

#[test]
fn activity_is_scoped_to_the_direct_chat(){
    let event=|peer,action| {
        let mut n=proto::Node::new("chatstate",vec![("from",peer)]);
        n.content=proto::NodeContent::Children(vec![action]);
        activity_event(&n)
    };
    assert_eq!(event("23:2@lid",proto::Node::new("composing",vec![("media","audio")])),Some(("23@lid".into(),"recording")));
    assert_eq!(event("23@lid",proto::Node::new("composing",vec![])).unwrap().1,"typing");
    assert!(event("23@g.us",proto::Node::new("composing",vec![])).is_none());
}

fn contact_presence(node:&proto::Node,now:i64)->Option<(String,bool,Option<i64>)> {
    let from=crate::pipeline::strip_device(node.attr("from")?);
    if !presence_address(&from) || node.attr("participant").is_some(){return None;}
    let last=node.attr("last");
    let online=match node.attr("type") {
        Some("available")=>true,
        None=>last.is_none(),
        Some("unavailable")=>false,
        _=>return None,
    };
    let last=last.and_then(|v|v.parse::<i64>().ok()).filter(|&v|v>0 && v<=now);
    Some((from,online,last))
}

#[test]
fn presence_respects_hidden_times_and_never_exposes_group_presence() {
    let build=|jid,kind,last|proto::Node::new("presence",vec![("from",jid),("type",kind),("last",last)]);
    assert_eq!(contact_presence(&build("12@lid","unavailable","deny"),100),Some(("12@lid".into(),false,None)));
    assert_eq!(contact_presence(&build("12@lid","unavailable","90"),100).unwrap().2,Some(90));
    assert_eq!(contact_presence(&build("12@lid","unavailable","101"),100).unwrap().2,None);
    assert!(contact_presence(&build("12@g.us","available","90"),100).is_none());
    assert!(contact_presence(&proto::Node::new("presence",vec![("from","12@lid")]),100).unwrap().1);
    let store=crate::store::Store::open(":memory:").unwrap();
    let mut flags=store.load_privacy().unwrap();
    assert!(flags.inactive_receipts && flags.hide_read_receipts && flags.ghost_last_seen);
    flags.inactive_receipts=false;
    store.save_privacy(&flags).unwrap();
    assert!(!store.load_privacy().unwrap().inactive_receipts);
}

pub fn presence_node(hidden: bool) -> proto::Node {
    proto::Node::new("presence", vec![("type", if hidden { "unavailable" } else { "available" })])
}
pub fn queue_signal(shared: &Arc<Shared>, node: proto::Node) -> Result<(), String> {
    if !shared.connected.load(Ordering::SeqCst) { return Err("Offline".into()); }
    shared.session_api.lock().unwrap().as_ref().ok_or("Offline")?
        .send(Cmd::SendNode { node, reply: None }).map_err(|_| "Offline".into())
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
    send_iq_on(tx, node).await
}

async fn send_iq_on(tx: mpsc::UnboundedSender<Cmd>, node: proto::Node) -> Result<proto::Node, String> {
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
    let mut row = crate::store::MessageRow {
        id: id.to_string(),
        chat_id: chat.to_string(),
        from_me: true,
        ts,
        body: body.to_string(),
        kind: kind.to_string(),
        deleted: false,
        view_once: kind=="view_once",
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
    let mut db=db_of(shared);
    row.status=db.take_receipt(id).into();
    if let Ok(Some(prior))=db.message_by_id(id) {
        if prior.deleted || prior.chat_id!=chat || !prior.from_me { return; }
        if crate::store::advances(&row.status,&prior.status) {row.status=prior.status;}
    }
    if db.insert_message(&row).is_err() {
        warn!("outgoing: acknowledged but local save failed");
        return;
    }
    upsert_chat_preserving(&db, &chat_row);
    shared.emit("message.new", json!({
        "id": id, "chatId": chat, "fromMe": true, "ts": ts,
        "body": body, "kind": kind, "status": row.status, "meta": row.meta, "viewOnce": row.view_once,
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
    let sender = if node.tag=="status" && node.attr("from")!=Some("status@broadcast"){
        node.attr("from").unwrap_or("")
    }else{node.attr("participant").or_else(||node.attr("from")).unwrap_or("")};
    let own = if sender.ends_with("@lid") && !lid.is_empty() { lid } else { me.as_str() };
    let mut mref = match crate::pipeline::decode_message_node(node, own) {
        Some(r) => r,
        None => return Ok(()),
    };
    if mref.is_status { info!("sync: status incoming"); }
    mref.chat_id = crate::pipeline::strip_device(&mref.chat_id);
    if delivery::once_notice(node,&mref) {
        let ts=node.attr("t").and_then(|v|v.parse::<i64>().ok()).and_then(|v|v.checked_mul(1000))
            .filter(|t|*t>0).unwrap_or_else(crate::pipeline::now_millis);
        let id=node.attr("id").unwrap_or_default();
        {
            let db=db_of(shared);
            if db.message_by_id(id).ok().flatten().is_some(){return Ok(());}
            let chat=db.existing_thread(&mref.chat_id);
            let row=crate::store::MessageRow {
                id:id.into(),chat_id:chat.clone(),from_me:false,ts,body:String::new(),
                kind:"view_once_notice".into(),deleted:false,view_once:true,status:"sent".into(),
                meta:"{}".into(),sender:if mref.is_group {crate::pipeline::strip_device(&mref.author)} else {String::new()},
                edited:false,reactions:String::new(),
            };
            db.insert_message(&row).map_err(|_|"Cannot save attachment notice".to_string())?;
            let name=db.load_pref(&format!("contact:{chat}")).unwrap_or_default();
            db.bump_unread(&chat).ok();
            upsert_chat_preserving(&db,&crate::store::ChatRow{jid:chat,name,last_message:"View once".into(),
                ts,unread:1,muted:false,pinned:false,archived:false,favorite:false});
        }
        info!("sync: protected notice only");
        shared.emit("chats.updated",json!({"source":"attachment-notice"}));
        return Ok(());
    }
    if node.child("enc").is_none() && !mref.is_status {
        info!("sync: no encrypted body, unavailable={}",node.child("unavailable").is_some());
    }
    let mut handled = false;
    // Retried ciphertext can be undecryptable after the original message
    // advanced the ratchet. Keep authentication checks, but classify a replay
    // only after matching the stored ID, chat, direction and participant.
    let mut direct_error=None;
    let mut encrypted: Vec<_> = node.children().iter().filter(|c| c.tag == "enc").collect();
    let has_group_payload = encrypted.iter().any(|c| c.attr("type") == Some("skmsg"));
    // The pairwise distribution can appear after the encrypted group body on the wire.
    encrypted.sort_by_key(|c| c.attr("type") == Some("skmsg"));
    for child in encrypted {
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
                    None => { info!("sync: missing group key"); continue; },
                };
                match signal::decrypt_group_message(&mut state, &payload) {
                    Ok(pt) => {
                        signal::save_sender_key(&db_of(shared), &mref.chat_id, &mref.author, &state);
                        pt
                    }
                    Err(e) => {
                        warn!("group decrypt failed: {e}");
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
                                warn!("pkmsg decode failed");
                                continue;
                            }
                        };
                        let lookup = match build_prekey_lookup(&db_of(shared), &pkm) {
                            Some(l) => l,
                            None => {
                                warn!("unknown prekey");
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
                                direct_error=Some(("pkmsg x3dh",e));
                                continue;
                            }
                        }
                    }
                    _ => {
                        match signal::decrypt_signal_message(&mut session, &payload) {
                            Ok(pt) => pt,
                            Err(e) => {
                                direct_error=Some(("msg decrypt",e));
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
        if !has_group_payload || enc_type == "skmsg" { handled = true; }
    }

    let duplicate = !handled && delivery::stored(&db_of(shared), node, &mref);
    if !duplicate {
        if let Some((stage,error))=direct_error {warn!("{stage} failed: {error}");}
    }
    if handled || duplicate {
        let thread = if mref.is_group || mref.is_status || mref.from_me {
            mref.chat_id.clone()
        } else { db_of(shared).existing_thread(&mref.chat_id) };
        let confirmation=delivery::confirmation(node,&mref,&thread,&shared.privacy.read().unwrap());
        if let Some(receipt) = confirmation {
            send_node(io, transport, &receipt).await?;
            if mref.is_status {info!("sync: status delivered");}
        }
        if duplicate { info!("sync: duplicate"); }
    } else if (!mref.is_status || recoverable_status(node,&mref,crate::pipeline::now_millis()))
        && node.children().iter().any(|c|
        c.tag == "enc" && matches!(c.attr("type"), Some("pkmsg" | "msg" | "skmsg"))) {
        let receipt = retry::request(&db_of(shared), creds, node);
        if let Some(receipt) = receipt {
            send_node(io, transport, &receipt).await?;
            info!("retry receipt sent");
        } else {
            warn!("sync: retry exhausted");
        }
    }
    Ok(())
}

pub(crate) fn valid_status_sender(raw:&str)->bool{
    group::valid_member(&crate::pipeline::strip_device(raw))
}

// Recover a failed live delivery using the same bounded transport retry as chats.
// A retry is never a view receipt. Never request an expired or unidentified item.
fn recoverable_status(node:&proto::Node,m:&crate::pipeline::MsgRef,now:i64)->bool{
    let Some(ts)=node.attr("t").and_then(|v|v.parse::<i64>().ok()).and_then(|n|n.checked_mul(1000)) else{return false};
    m.is_status && !m.from_me && node.attr("from")==Some("status@broadcast") &&
        group::valid_member(&crate::pipeline::strip_device(&m.author)) &&
        ts>now-86400000 && ts<=now+60000 && node.attr("category")!=Some("peer")
}

#[test]
fn status_redelivery_is_scoped_and_expires(){
    let n=proto::Node::new("message",vec![("from","status@broadcast"),("participant","45:3@lid"),("id","abc"),("t","100")]);
    let m=crate::pipeline::decode_message_node(&n,"9@s.whatsapp.net").unwrap();
    assert!(recoverable_status(&n,&m,101000));
    assert!(!recoverable_status(&n,&m,86500000));
    assert!(!recoverable_status(&n,&m,1000));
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

    // chat + author resolution (device-sent messages retarget the chat)
    let mut chat_id = mref.chat_id.clone();
    let mut from_me = mref.from_me;
    let author = mref.author.clone();
    let mut inner = wmi.message.clone().unwrap_or_default();

    if let Some(dsm) = inner.device_sent_message.take() {
        if !mref.from_me || mref.is_group {
            warn!("sync: invalid device copy");
            return Ok(());
        }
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

    if let Some(pm)=inner.protocol_message.as_ref().filter(|pm|pm.ptype==Some(17)) {
        if mref.from_me && !mref.is_group && !mref.is_status {
            if let Some(reply)=pm.peer_response.as_deref().and_then(history_response) {
                info!("history response: {reply}");
                shared.emit("history.answer",json!({"state":reply}));
            }
        }
        return Ok(());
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

    let ext = if mref.is_status { crate::pipeline::extract_status(&inner) } else { crate::pipeline::extract_message(&inner) };
    // Persist incoming history work before acknowledging the peer stanza.
    if let Some(hist)=&ext.proto_history {
        if !mref.from_me || mref.is_group || mref.is_status{return Ok(())}
        if !matches!(hist.sync_type,Some(7|8)){
            let owner=creds.phone_jid().ok_or("Unlinked history")?;
            let key=if msg_id.is_empty(){crate::pipeline::generate_message_id()}else{msg_id.clone()};
            db_of(shared).enqueue_history(&owner,&key,&hist.encode_to_vec()).map_err(|_|"History checkpoint failed")?;
        }
    }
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

    if mref.is_status && from_me && (ext.kind != "reaction" || ext.meta["targetChat"] != "status@broadcast") {
        return Ok(());
    }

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
        if !mref.from_me || mref.is_group || mref.is_status {return Ok(());}
        if matches!(hist.sync_type,Some(7|8)) {
            let state=if hist.sync_type==Some(7){"no_history"}else{"access_status"};
            info!("history response: {state}");
            shared.emit("history.answer",json!({"state":state}));
            return Ok(());
        }
        info!("history notification: type={:?}",hist.sync_type);
        // MANDATORY hist_sync receipt (whatsmeow message.go:913): without it
        // the primary phone never marks the chunk as delivered, keeps the
        // bootstrap open, and a freshly linked device sits on "No chats yet"
        // forever even though the chunks arrived.
        let hid = msg_id.clone();
        let owner=creds.phone_jid().ok_or("Unlinked history")?;
        resume_history(shared,owner);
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
        // mark the triggering message processed
        return Ok(());
    }

    // revokes (delete-for-everyone)
    if let Some(pm) = &ext.proto_revoke {
        let target = pm.key.as_ref().and_then(|k| k.id.clone()).unwrap_or_default();
        if !target.is_empty() {
            let flags = shared.privacy.read().unwrap().clone();
            let anti = if mref.is_status { flags.keep_status } else { flags.anti_delete };
            let db = db_of(shared);
            if mref.is_status && !db.message_by_id(&target).ok().flatten().is_some_and(|row|
                row.from_me == from_me && crate::pipeline::strip_device(&row.sender)==crate::pipeline::strip_device(&author)
            ) { return Ok(()); }
            if db.revoke_message(&chat_id, &target, anti).unwrap_or(false) {
                let kept = db.message_by_id(&target).ok().flatten()
                    .is_some_and(|row| !row.body.is_empty() || !row.meta.is_empty());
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
                if !db.message_by_id(&target).ok().flatten().is_some_and(|row|
                    row.chat_id==chat_id && row.from_me==from_me && !row.deleted && !row.view_once && row.kind=="text" &&
                    (!mref.is_group || from_me || crate::pipeline::strip_device(&row.sender)==crate::pipeline::strip_device(&author))
                ) { return Ok(()); }
                if !db.set_message_body(&target, &t, true).unwrap_or(false) { return Ok(()); }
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
            let Some(row)=db.message_by_id(target).ok().flatten() else{return Ok(())};
            if row.deleted || row.view_once { return Ok(()); }
            let reactor = crate::pipeline::strip_device(&author);
            if row.chat_id == "status@broadcast" {
                if ext.meta["targetChat"] != "status@broadcast" || row.kind != "status"
                    || row.from_me == from_me || !group::valid_member(&reactor) || mref.is_group
                    || !(0..86400000).contains(&crate::pipeline::now_millis().saturating_sub(row.ts))
                { return Ok(()); }
                if from_me {
                    let poster = crate::pipeline::strip_device(&row.sender);
                    let participant = ext.meta["targetParticipant"].as_str().unwrap_or("");
                    if !group::valid_member(&poster) ||
                        (participant != poster && presence_alias(&db, &poster).as_deref() != Some(participant))
                    { return Ok(()); }
                }
            } else if row.chat_id != chat_id || ext.meta["targetChat"] == "status@broadcast" || mref.is_status {
                return Ok(());
            }
            let chat_id=&row.chat_id;
            db.add_reaction(target, &reactor, &ext.body).map_err(|_| "Could not save reaction".to_string())?;
            let reactions = db.message_by_id(&target).ok().flatten().map(|m| m.reactions).unwrap_or_default();
            shared.emit("message.update", json!({
                "id": target, "chatId": chat_id, "reactions": reactions,
            }));
            return Ok(());
        }
        return Ok(()); // Never show a malformed reaction as a standalone message.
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
    let (muted, archived, duplicate) = {
        let db = db_of(shared);
        let current = db.list_chat_row(&chat_id);
        let previous = db.message_by_id(&msg_id).map_err(|_|"Cannot check message")?;
        let duplicate = previous.is_some();
        let resolved = previous.as_ref().is_some_and(|v|v.kind=="view_once_notice")
            && db.resolve_once_notice(&row).unwrap_or(false);
        if !duplicate {
            db.commit_inbox(&row,&chat_row).map_err(|_| "Failed to save message and chat".to_string())?;
        }
        if (!duplicate || resolved) && row.view_once && !from_me && !mref.is_status {
            if let Some((path,key,digest,lifetime))=crate::pipeline::protected_attachment(&inner){
                db.pending_photo(&row.id,&path,&key,&digest,row.ts.saturating_add(lifetime))
                    .map_err(|_|"Cannot register protected attachment".to_string())?;
                info!("sync: protected attachment received");
            }else{info!("sync: protected attachment without media");}
            if resolved { shared.emit("chats.updated",json!({"source":"attachment-ready"})); }
        }
        (current.as_ref().is_some_and(|c| c.muted),current.is_some_and(|c| c.archived),duplicate)
    };

    if !duplicate { info!("sync: stored"); shared.emit("message.new", json!({
        "muted": muted, "archived": archived, "pushName": wmi.push_name.as_deref().unwrap_or(""), "meta": row.meta,
        "id": msg_id, "chatId": chat_id, "fromMe": from_me, "ts": ts,
        "body": ext.body, "kind": kind, "sender": row.sender, "viewOnce": row.view_once,
        "isGroup": mref.is_group, "isStatus": mref.is_status,
    })); }

    // media download (images/videos/audio/docs/stickers)
    if ext.view_once { return Ok(()); }
    // Large attachments are fetched on demand by the streaming viewer.
    if ext.meta["fileLength"].as_u64().unwrap_or(0)>8*1024*1024 {return Ok(());}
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
                if let Ok(Some(row))=db.message_by_id(msg_id) {
                    if row.deleted || row.view_once {return;}
                    let mut meta=serde_json::from_str::<serde_json::Value>(&row.meta).ok()
                        .filter(|v|v.is_object()).unwrap_or_else(||json!({}));
                    meta["localPath"]=json!(file);
                    if db.update_message_meta(msg_id,&meta.to_string()).is_ok(){
                        shared.emit("media.ready",json!({"id": msg_id,"path":file,"bytes":data.len(),"meta":meta}));
                    }
                }
            }
        }
        Err(e) => warn!("media download for {msg_id} failed: {e}"),
    }
}

/// History sync chunk → chats + messages in the store.
fn history_owner(shared:&Arc<Shared>)->Option<String>{
    let raw=db_of(shared).load_pref("creds").ok()?;
    serde_json::from_str::<Creds>(&raw).ok()?.phone_jid()
}

fn resume_history(shared:&Arc<Shared>,owner:String){
    static LOCK:tokio::sync::Mutex<()>=tokio::sync::Mutex::const_new(());
    let shared=Arc::clone(shared);
    tokio::spawn(async move{
        for delay in [0,5,30,120,600] {
            tokio::time::sleep(std::time::Duration::from_secs(delay)).await;
            let _guard=LOCK.lock().await;
            let Ok(keys)=db_of(&shared).history_keys(&owner) else{continue};
            let mut incomplete=false;
            for key in keys {
                if !shared.connected.load(Ordering::SeqCst) || history_owner(&shared).as_ref()!=Some(&owner){return;}
                let Ok(bytes)=db_of(&shared).history_payload(&owner,&key) else{incomplete=true;continue};
                let Ok(notif)=proto::HistorySyncNotification::decode(bytes.as_slice()) else{incomplete=true;continue};
                if process_history(Arc::clone(&shared),&owner,&notif).await.is_err() ||
                    db_of(&shared).finish_history(&owner,&key).is_err(){incomplete=true;}
            }
            if !incomplete{return;}
        }
    });
}

async fn process_history(shared: Arc<Shared>, owner:&str, notif: &proto::HistorySyncNotification) -> rusqlite::Result<()> {
    match crate::pipeline::download_history_chunk(notif).await {
        Ok(sync) => {
            if history_owner(&shared).as_deref()!=Some(owner){return Err(rusqlite::Error::InvalidQuery);}
            let mut complete=true;
            let mut chat_count = 0usize;
            let mut msg_count = 0usize;
            if import_history_extras(&db_of(&shared), &sync).is_err() {
                complete=false; warn!("sync: could not store contact and sticker metadata");
            }
            match import_status_history(&db_of(&shared), &sync, crate::pipeline::now_millis()) {
                Ok(n) => msg_count += n,
                Err(_) => {complete=false; warn!("sync: could not store Status updates");},
            }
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
                let cid={
                    let db=db_of(&shared);
                    if let Some(pn)=&conv.pn_jid {db.remember_number(&cid,pn);}
                    if let Some(lid)=&conv.lid_jid {db.remember_number(&cid,lid);}
                    db.existing_thread(&crate::pipeline::strip_device(&cid))
                };
                let name = conv
                    .display_name
                    .clone()
                    .or_else(|| conv.name.clone())
                    .unwrap_or_default();
                let latest=conv.messages.iter().filter_map(|x|x.message.as_ref())
                    .max_by_key(|w|w.message_timestamp.unwrap_or_default());
                let last=latest.and_then(|w|w.message.as_ref()).map(|m|crate::pipeline::extract_message(m).body).unwrap_or_default();
                let ts=latest.and_then(|w|w.message_timestamp).unwrap_or_default().saturating_mul(1000) as i64;
                let mut chat_row = crate::store::ChatRow {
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
                    #[cfg(feature="native-calls")]
                    import_presence_token(&db, conv);
                    // A history replay is not an unarchive or unmute action.
                    if let Some(previous)=db.list_chat_row(&cid) {
                        chat_row.archived=previous.archived || conv.archived==Some(true);
                        chat_row.muted=previous.muted;
                    }
                    db.merge_history_chat(&chat_row)?;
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
                    let Some(mts)=w.message_timestamp.and_then(|t|i64::try_from(t).ok()).and_then(|t|t.checked_mul(1000)) else{continue};
                    let body_msg = w.message.clone().unwrap_or_default();
                    let is_status_chat = cid == "status@broadcast";
                    let ext = if is_status_chat { crate::pipeline::extract_status(&body_msg) } else { crate::pipeline::extract_message(&body_msg) };
                    let kind: String = if is_status_chat { "status".to_string() } else { ext.kind.clone() };
                    let row = crate::store::MessageRow {
                        id: id.clone(),
                        chat_id: cid.clone(),
                        from_me: fm,
                        ts: mts.max(0),
                        body: ext.body.clone(),
                        kind: kind.clone(),
                        deleted: false,
                        view_once: ext.view_once,
                        status: if fm && ext.view_once && (w.status==Some(5) ||
                            w.user_receipt.iter().any(|r|r.played_ts.unwrap_or(0)>0)){
                            "played".into()
                        }else{"delivered".into()},
                        meta: ext.meta.to_string(),
                        sender,
                        edited: false,
                        reactions: String::new(),
                    };
                    let db = db_of(&shared);
                    if let Some(previous)=db.message_by_id(&id)? {
                        // Fill an empty historical stub only. Never resurrect deleted or consumed media.
                        if previous.chat_id!=cid || previous.deleted || previous.edited || previous.view_once ||
                            previous.kind!="text" || !previous.body.trim().is_empty() || row.view_once ||
                            (row.kind=="text" && row.body.trim().is_empty()) {continue;}
                    }
                    db.insert_message(&row)?;
                    if is_status_chat && fm {sync_views(&db,&id,&w,crate::pipeline::now_millis()).ok();}
                    msg_count += 1;
                }
            }

            // pushnames enrich contact names
            for pn in &sync.pushnames {
                if let (Some(jid), Some(name)) = (&pn.user_jid, &pn.pushname) {
                    if !name.is_empty() {
                        let db = db_of(&shared);
                        db.save_pref(&format!("contact:{jid}"), name)?;
                    }
                }
            }

            if !complete{return Err(rusqlite::Error::InvalidQuery);}
            if msg_count>0 && matches!(notif.sync_type,Some(3|6)){
                let _=db_of(&shared).delete_pref(&format!("history:recent:{owner}"));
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
            warn!("history chunk download deferred");
            shared.emit("history.progress", json!({ "progress": -1, "error": e }));
            return Err(rusqlite::Error::InvalidQuery);
        }
    }
    Ok(())
}

fn status_views(db:&crate::store::Store,node:&proto::Node,now:i64,own:&[String])->rusqlite::Result<bool>{
    if !matches!(node.attr("type"),Some("read"|"played")) {return Ok(false)}
    let mut changed=false;
    let mut record=|id:&str,who:&str,t:Option<&str>|->rusqlite::Result<()>{
        if !id.is_empty() && id.len()<=256 && !own.contains(&crate::pipeline::strip_device(who)) {
            if let Some(time)=t.and_then(|v|v.parse().ok()){
                changed|=db.record_view(id,who,time,now)?;
            }
        }
        Ok(())
    };
    if node.attr("from")==Some("status@broadcast") {
        for batch in node.children().iter().filter(|n|n.tag=="participants").take(1024){
            if let Some(id)=batch.attr("key"){
                for person in batch.children().iter().filter(|n|n.tag=="user").take(4096){
                    record(id,person.attr("jid").unwrap_or(""),person.attr("t").or_else(||node.attr("t")))?;
                }
            }
        }
    }
    let who=match node.attr("from"){
        Some("status@broadcast")=>node.attr("participant"),
        // Direct reads sometimes omit class. record_view only accepts a matching,
        // unexpired, own status ID and a valid, independent viewer address.
        Some(peer) if node.attr("participant").is_none() &&
            matches!(node.attr("recipient"), None | Some("status@broadcast")) &&
            presence_address(&crate::pipeline::strip_device(peer)) => Some(peer),
        _=>None
    };
    if let Some(who)=who{
        record(node.attr("id").unwrap_or(""),who,node.attr("t"))?;
        for item in node.child("list").into_iter().flat_map(|n|n.children()).filter(|n|n.tag=="item").take(1024){
            record(item.attr("id").unwrap_or(""),who,item.attr("t").or_else(||node.attr("t")))?;
        }
    }
    Ok(changed)
}

fn sync_views(db:&crate::store::Store,id:&str,w:&proto::WebMessageInfo,now:i64)->rusqlite::Result<()>{
    for v in &w.user_receipt{
        if let (Some(peer),Some(time))=(&v.user_jid,v.read_ts.filter(|v|*v>0).or(v.played_ts)){
            db.record_view(id,peer,time,now)?;
        }
    }
    Ok(())
}

/// Inbound receipts → our outgoing message statuses.
fn handle_receipt(shared: &Arc<Shared>, node: &proto::Node, own:&[String]) {
    // A Status has multiple independent viewers. The aggregate read state
    // cannot short circuit processing, even when a batch has no top-level ID.
    if matches!(node.attr("type"),Some("read"|"played")){
        if status_views(&db_of(shared),node,crate::pipeline::now_millis(),own).unwrap_or(false){
            shared.emit("status.activity",json!({}));
        }
    }
    let id = node.attr("id").unwrap_or("").to_string();
    if id.is_empty() { return; }
    let rtype = node.attr("type").unwrap_or("");
    let status = match rtype {
        "read" => "read",
        "played" => "played",
        "" | "delivery" => "delivered",
        _ => return,
    };
    let mut db = db_of(shared);
    let extra = node.child("list").into_iter().flat_map(|l| l.children())
        .filter(|i| i.tag == "item").filter_map(|i| i.attr("id")).take(1024);
    for mid in std::iter::once(id.as_str()).chain(extra) {
        let Ok(Some(m)) = db.message_by_id(mid) else { db.early_receipt(mid,status); continue };
        if !m.from_me || !crate::store::advances(&m.status,status) { continue; }
        if db.set_message_status(mid, status).unwrap_or(false) {
            shared.emit("message.status", json!({ "id": mid, "chatId": m.chat_id, "status": status }));
        }
    }
}

// ---------------- tests: relay handoff / sync bootstrap ----------------

#[cfg(test)]
mod relay_handoff_tests {
    use super::*;
    use crate::store::Store;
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
            #[cfg(feature="native-calls")]
            calls: std::sync::Mutex::new(None),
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
            cycle:tokio::sync::Mutex::new(()),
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
        let mut payload=payload;
        assert!(rt.block_on(import_linked_creds(&shared,payload.clone())).is_err());
        let c:Creds=serde_json::from_value(payload.clone()).unwrap();
        payload["device_identity"]=json!(sign_fixture(&c));
        let res = rt.block_on(import_linked_creds(&shared, payload.clone()));
        assert!(res.is_ok(), "import failed: {res:?}");
        let mut foreign=payload;
        foreign["me"]["id"]=json!("12025550127:7@s.whatsapp.net");
        foreign["prekeys"][0]["private"]=json!(hex::encode([0xaau8;32]));
        assert!(rt.block_on(import_linked_creds(&shared,foreign)).unwrap_err().contains("another account"));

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

        // A recents transfer can arrive newest first, on another identifier
        // for an existing thread, and overlap both the initial sync and itself.
        use std::io::Write;
        let phone="2348012345678@s.whatsapp.net";
        let owner=history_owner(&shared).unwrap();
        let mut latest=historical_wmi.clone();
        latest.message_timestamp=Some(1_700_007_200);
        latest.key.as_mut().unwrap().id=Some("RECENT-2".into());
        latest.message.as_mut().unwrap().conversation=Some("New on the primary".into());
        let batch=proto::HistorySync {
            sync_type:Some(9),
            conversations:vec![proto::HistorySyncConversation {
                id:Some("1234@lid".into()),
                pn_jid:Some(phone.into()),
                messages:[latest,historical_wmi].into_iter().map(|message|
                    proto::HistorySyncMsg{message:Some(message),..Default::default()}).collect(),
                ..Default::default()
            }],
            ..Default::default()
        };
        let mut zip=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::fast());
        zip.write_all(&batch.encode_to_vec()).unwrap();
        let note=proto::HistorySyncNotification{
            initial_hist_bootstrap_inline_payload:Some(zip.finish().unwrap()),sync_type:Some(9),
            ..Default::default()
        };
        assert!(rt.block_on(process_history(shared.clone(),"wrong",&note)).is_err());
        assert!(db_of(&shared).message_by_id("RECENT-2").unwrap().is_none());
        for _ in 0..2 {
            rt.block_on(process_history(shared.clone(),&owner,&note)).unwrap();
        }
        let db=db_of(&shared);
        assert!(db.list_chat_row("1234@lid").is_none());
        let chat=db.list_chat_row(phone).unwrap();
        assert_eq!(chat.ts,1_700_007_200_000);
        assert_eq!(chat.last_message,"New on the primary");
        assert_eq!(db.recent_messages(phone,20).unwrap().len(),2);
        drop(db);
        let _ = std::fs::remove_dir_all(&tmp);
    }
}

// Separate transferred address-book names from self-reported push names.
// Keep sticker references account-local and fetch bytes only in the picker.
fn import_history_extras(db: &crate::store::Store, sync: &proto::HistorySync) -> rusqlite::Result<()> {
    let mut updates = Vec::new();
    for entry in &sync.inline_contacts {
        if let (Some(lid), Some(pn)) = (&entry.lid_jid, &entry.pn_jid) {
            db.remember_number(lid, pn);
        }
        let Some(name) = [&entry.full_name,&entry.first_name,&entry.username].into_iter()
            .filter_map(|v| v.as_deref()).map(str::trim)
            .find(|v| !v.is_empty() && *v != "null") else { continue };
        for raw in [&entry.pn_jid, &entry.lid_jid].into_iter().flatten(){
            let id = crate::pipeline::strip_device(raw);
            let Some(digits)=id.strip_suffix("@s.whatsapp.net").or_else(||id.strip_suffix("@lid")) else { continue };
            if !(1..=20).contains(&digits.len()) || !digits.bytes().all(|b| b.is_ascii_digit()) {continue}
            updates.push((format!("address:{id}"),name.chars().take(120).collect()));
        }
    }
    for (group, items) in [("recent",&sync.recent_stickers), ("favorite",&sync.favorite_stickers)] {
        for sticker in items {
            let (Some(key),Some(path))=(&sticker.media_key,&sticker.direct_path) else { continue };
            if key.len()!=32 || !path.starts_with('/') || path.starts_with("//") || path.len()>4096 ||
                sticker.is_lottie.unwrap_or(false) || sticker.mimetype.as_deref().unwrap_or("image/webp")!="image/webp" { continue }
            let digest=sticker.file_sha256.as_deref().filter(|v| v.len()==32).map(hex::encode);
            let index=digest.clone().unwrap_or_else(||{ use sha2::Digest; hex::encode(sha2::Sha256::digest(path.as_bytes())) });
            let payload=json!({"kind":"sticker","mimetype":"image/webp","directPath":path,
                "mediaKey":crate::pipeline::b64(key),"fileLength":sticker.file_length.unwrap_or_default(),
                "digest":digest.unwrap_or_default(),"sent":sticker.sent_at.unwrap_or_default()});
            updates.push((format!("pack:{group}:{index}"),payload.to_string()));
        }
    }
    if updates.is_empty(){Ok(())}else{db.save_sessions(&updates)}
}

#[test]
fn imported_contact_and_sticker_history_is_idempotent() {
    use prost::Message;
    let db=crate::store::Store::open(":memory:").unwrap();
    let contact=proto::InlineContact{pn_jid:Some("12025550122@s.whatsapp.net".into()),lid_jid:Some("19@lid".into()),
        first_name:Some("Al".into()),full_name:Some("Alex Lin".into()),..Default::default()};
    let favorite=proto::StickerMetadata{file_sha256:Some(vec![4;32]),media_key:Some(vec![7;32]),
        direct_path:Some("/media".into()),..Default::default()};
    let chunk=proto::HistorySync{inline_contacts:vec![contact],favorite_stickers:vec![favorite.clone()],
        recent_stickers:vec![favorite,proto::StickerMetadata::default()],..Default::default()};
    let sync=proto::HistorySync::decode(chunk.encode_to_vec().as_slice()).unwrap();
    for _ in 0..2 {import_history_extras(&db,&sync).unwrap();}
    assert_eq!(db.load_pref("address:19@lid").unwrap(),"Alex Lin");
    assert_eq!(db.load_pref("number:19@lid").unwrap(),"12025550122@s.whatsapp.net");
    for group in ["recent","favorite"] {
        let s=db.load_pref(&format!("pack:{group}:{}", "04".repeat(32))).unwrap();
        assert!(s.contains("/media"));
    }
}

// Preserve support for already-queued files created by earlier versions.
fn verify_staged(expected:&str, actual:&[u8]) -> Result<(),String> {
    if !expected.is_empty() && expected != hex::encode(actual) { return Err("File changed".into()); }
    Ok(())
}

#[test]
fn detect_attachment_changes_before_upload() {
    let digest = crypto::sha256(b"original");
    assert!(verify_staged("",&digest).is_ok());
    assert!(verify_staged(&hex::encode(&digest),&digest).is_ok());
    assert!(verify_staged(&hex::encode(&digest),&crypto::sha256(b"changed")).is_err());
}

// Status history is a sibling of conversations in a HistorySync chunk.
fn import_status_history(db:&crate::store::Store, sync:&proto::HistorySync, now:i64) -> rusqlite::Result<usize> {
    let mut count=0;
    for row in &sync.status_v3_messages {
        let (Some(key),Some(content),Some(seconds))=(&row.key,&row.message,row.message_timestamp) else {continue};
        let Some(id)=key.id.as_deref().filter(|s| !s.is_empty()) else {continue};
        let remote=key.remote_jid.as_deref().unwrap_or("");
        let direct=crate::pipeline::strip_device(remote);
        if !remote.is_empty() && remote!="status@broadcast" && !group::valid_member(&direct){continue;}
        let Some(ts)=seconds.checked_mul(1000).and_then(|t| i64::try_from(t).ok()) else {continue};
        if ts<=now-86_400_000 || ts>now+60_000 {continue;}
        let from_me=key.from_me.unwrap_or(false);
        if db.message_by_id(id)?.is_some(){
            if from_me{sync_views(db,id,row,now)?;}
            continue;
        }
        // Some statusV3 history items identify the poster in the direct JID.
        // Accept this only inside the dedicated status collection.
        let author=key.participant.as_deref().filter(|s| !s.is_empty())
            .or(row.participant.as_deref().filter(|s| !s.is_empty())).unwrap_or(remote);
        let sender=crate::pipeline::strip_device(author);
        if group::valid_member(&direct) && sender!=direct{continue;}
        if !from_me && !group::valid_member(&sender){continue;}
        let data=crate::pipeline::extract_status(content);
        if data.view_once || !matches!(data.kind.as_str(),"image"|"video"|"ptt"|"audio"|"text") ||
            (data.kind=="text" && data.body.trim().is_empty()) {continue;}
        db.insert_message(&crate::store::MessageRow{
            id:id.into(), chat_id:"status@broadcast".into(), from_me, ts,body:data.body,
            kind:"status".into(),deleted:false,view_once:false,status:"delivered".into(),
            meta:data.meta.to_string(),sender,edited:false,reactions:String::new()
        })?;
        if from_me{sync_views(db,id,row,now)?;}
        count+=1;
    }
    Ok(count)
}

#[test]
fn transferred_statuses_keep_distinct_people_and_expire(){
    let db=crate::store::Store::open(":memory:").unwrap();
    let entry=|id:&str,who:&str,sec:u64|proto::WebMessageInfo{
        key:Some(proto::MessageKey{remote_jid:Some("status@broadcast".into()),id:Some(id.into()),
            participant:Some(who.into()),..Default::default()}),
        message:Some(proto::Message{conversation:Some("Test".into()),..Default::default()}),
        message_timestamp:Some(sec),..Default::default()
    };
    let sync=proto::HistorySync{status_v3_messages:vec![
        entry("a","12025550122:1@s.whatsapp.net",99999),entry("b","12025550123@s.whatsapp.net",99998),
        entry("old","12025550124@s.whatsapp.net",100),entry("missing","",99999)],
        ..Default::default()};
    assert_eq!(import_status_history(&db,&sync,100000000).unwrap(),2);
    assert_eq!(import_status_history(&db,&sync,100000000).unwrap(),0);
    let rows=db.messages_of_kind("status",200).unwrap();
    assert_eq!(rows.len(),2);
    assert_eq!(rows[0].sender,"12025550122@s.whatsapp.net");
    assert_ne!(rows[0].sender,rows[1].sender);
}

#[test]
fn separate_status_views_and_linked_history(){
    use prost::Message;
    use proto::Node;
    let db=crate::store::Store::open(":memory:").unwrap();
    let now=120_000_000;
    let mut row=crate::store::MessageRow{id:"post".into(),chat_id:"status@broadcast".into(),kind:"status".into(),
        from_me:true,ts:now-100_000,deleted:false,view_once:false,edited:false,body:"hello".into(),
        sender:String::new(),reactions:String::new(),status:"read".into(),meta:"{}".into()};
    db.insert_message(&row).unwrap();
    let receipt=Node::new("receipt",vec![("type","read"),("id","post"),("from","status@broadcast"),("participant","23:2@lid"),("t","119970")]);
    assert!(status_views(&db,&receipt,now,&[]).unwrap());
    assert!(!status_views(&db,&receipt,now,&[]).unwrap());
    let direct=|id,kind|Node::new("receipt",vec![("type",kind),("id",id),("from","30:1@lid"),("t","119975")]);
    assert!(!status_views(&db,&direct("post","delivery"),now,&[]).unwrap());
    assert!(!status_views(&db,&direct("post","read"),now,&["30@lid".to_string()]).unwrap());
    assert!(!status_views(&db,&direct("unknown","read"),now,&[]).unwrap());
    assert!(status_views(&db,&direct("post","read"),now,&[]).unwrap());
    assert!(!status_views(&db,&direct("post","played"),now,&[]).unwrap());
    let mut batch=Node::new("receipt",vec![("type","read"),("from","status@broadcast")]);
    let mut users=Node::new("participants",vec![("key","post")]);
    users.content=proto::NodeContent::Children(vec![Node::new("user",vec![("jid","24@lid"),("t","119980")])]);
    batch.content=proto::NodeContent::Children(vec![users]);
    assert!(status_views(&db,&batch,now,&[]).unwrap());
    assert!(!db.record_view("post","24@lid",119981,now).unwrap());
    assert!(!db.record_view("post","25@lid",119981,now+86400000).unwrap());
    assert!(!db.record_view("post","bad@g.us",119981,now).unwrap());
    let v=proto::UserReceipt::decode(&[10u8,6,50,54,64,108,105,100,24,192,169,7,42,1,49][..]).unwrap();
    assert_eq!(v.read_ts,Some(120000));
    let w=proto::WebMessageInfo{user_receipt:vec![v],..Default::default()};
    sync_views(&db,"post",&w,now).unwrap();
    assert!(!db.record_view("post","26@lid",120000,now).unwrap());
    row.id="other".into();row.from_me=false;db.insert_message(&row).unwrap();
    assert!(!db.record_view("other","24@lid",119981,now).unwrap());
}
#[test]
fn video_metadata_does_not_expose_once(){
    let data=json!({"width":720,"height":1280,"thumbnail":crate::pipeline::b64(&[255,216,255,0])});
    let info=VideoInfo::parse(&data,false);
    assert_eq!((info.width,info.height),(Some(720),Some(1280)));
    assert!(info.preview.is_some());
    assert!(VideoInfo::parse(&data,true).preview.is_none());
}

mod blocks;
pub(crate) use blocks::blocklist;
pub(crate) use group::registration;


pub async fn request_history(shared:&Arc<Shared>,recent:bool)->Result<serde_json::Value,String>{
    group::request_history(shared,recent).await
}

fn history_response(bytes:&[u8])->Option<&'static str>{
    use waproto::{protobuf::Message as Pb,whatsapp::message as wa};
    use wa::peer_data_operation_request_response_message::peer_data_operation_result::FullHistorySyncOnDemandResponseCode as Code;
    let answer=wa::PeerDataOperationRequestResponseMessage::decode_from_slice(bytes).ok()?;
    match answer.peer_data_operation_request_type? {
        wa::PeerDataOperationRequestType::FULL_HISTORY_SYNC_ON_DEMAND=>{
            let code=answer.peer_data_operation_result.iter().find_map(|item|item.full_history_sync_on_demand_request_response.response_code);
            Some(match code {
                Some(Code::REQUEST_SUCCESS)=>"accepted",
                Some(Code::DECLINED_SHARING_HISTORY)=>"declined",
                Some(Code::REQUEST_TIME_EXPIRED)=>"expired",
                Some(Code::ERROR_REQUEST_ON_NON_SMB_PRIMARY)=>"business_only",
                Some(Code::ERROR_HOSTED_DEVICE_NOT_CONNECTED)=>"offline",
                _=>"unavailable"
            })
        }
        wa::PeerDataOperationRequestType::RECENT_CONVERSATIONS_ON_DEMAND_REQUEST=>Some("recent_answer"),
        _=>None
    }
}

#[test]
fn peer_answers_are_not_import_confirmations(){
    assert_eq!(history_response(&[8,6,26,4,50,2,16,4]),Some("business_only"));
    assert_eq!(history_response(&[8,6,26,4,50,2,16,2]),Some("declined"));
    assert_eq!(history_response(&[8,6,26,4,50,2,16,0]),Some("accepted"));
    assert_eq!(history_response(&[8,15]),Some("recent_answer"));
    assert_eq!(history_response(&[8,1]),None);
    assert_eq!(history_response(&[255]),None);
}
