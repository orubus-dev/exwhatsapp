//! Native one-to-one calling via whatsapp-rust's external-session interface.
//! No second login, WebRTC chat packets or copies of credentials. Each Host
//! is bound to a single authenticated connection and dies on disconnect.
use super::{db_of, proto, Cmd, Creds, Shared};
use direct::{AckOwnership, CallNotice, DirectCallHost, DirectCallState};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc, Mutex, Weak,
};
use std::time::{Duration, Instant};
use tokio::sync::{mpsc, oneshot, Notify};
use wacore::types::call::{CallAction, IncomingCall};
use wacore_binary::{Jid, Node};
use whatsapp_rust::voip::{direct, registry::CallRegistry, CallEvent, CallHandle};
use whatsapp_rust::voip_control::wacore_backend::{MediaBackendHost, WacoreVoipMediaBackend};
use whatsapp_rust::{CallError, TokioRuntime};

mod adapter;
mod media;
pub(crate) use adapter::{cache_token, learn_token};
type Waiters = HashMap<String, oneshot::Sender<Node>>;

pub(crate) struct Host {
    shared: Weak<Shared>,
    tx: mpsc::UnboundedSender<Cmd>,
    ingress: mpsc::Sender<proto::Node>,
    waiters: Arc<Mutex<Waiters>>,
    state: DirectCallState,
    live: AtomicBool,
    lid: Jid,
    pn: Jid,
    ringing: Mutex<Option<IncomingCall>>,
    active: Mutex<Option<Arc<Live>>>,
}

struct Live {
    token: String,
    to: String,
    video: bool,
    incoming: bool,
    ports: media::Ports,
    handle: Mutex<Option<CallHandle>>,
    rotation: std::sync::atomic::AtomicU8,
    connected_at: std::sync::OnceLock<Instant>,
    stop: Notify,
}

fn host(shared: &Shared) -> Option<Arc<Host>> {
    shared.calls.lock().unwrap().clone()
}

pub(super) fn start(shared: &Arc<Shared>, creds: &Creds) {
    stop(shared);
    let Some(me) = &creds.me else { return };
    let (Ok(mut lid), Ok(pn)) = (me.lid.parse::<Jid>(), me.id.parse::<Jid>()) else {
        return;
    };
    if !me.lid.ends_with("@lid") || !me.id.ends_with("@s.whatsapp.net") {
        return;
    }
    if lid.device == 0 {
        lid.device = pn.device
    }
    let Some(tx) = shared.session_api.lock().unwrap().clone() else {
        return;
    };
    let (ingress, mut rx) = mpsc::channel(64);
    let instance = Arc::new(Host {
        shared: Arc::downgrade(shared),
        tx,
        ingress,
        waiters: Default::default(),
        state: DirectCallState::new(Arc::new(CallRegistry::new())),
        live: AtomicBool::new(true),
        lid,
        pn,
        ringing: Mutex::new(None),
        active: Mutex::new(None),
    });
    let weak = Arc::downgrade(&instance);
    let backend = WacoreVoipMediaBackend::with_host(
        Arc::new(TokioRuntime),
        weak.clone() as Weak<dyn MediaBackendHost>,
    );
    if !instance.state.registry().install_backend(Arc::new(backend)) {
        return;
    }
    *shared.calls.lock().unwrap() = Some(instance);
    // Never await ingress on the socket loop: the library drives typed ACKs
    // and store operations through that same loop.
    tokio::spawn(async move {
        while let Some(node) = rx.recv().await {
            let Some(h) = weak.upgrade() else { break };
            if !h.live.load(Ordering::Acquire) {
                break;
            }
            h.ingest(node).await;
        }
    });
}

pub(super) fn stop(shared: &Shared) {
    let Some(h) = shared.calls.lock().unwrap().take() else {
        return;
    };
    h.live.store(false, Ordering::Release);
    h.waiters.lock().unwrap().clear();
    if let Some(p) = h.ringing.lock().unwrap().take() {
        h.alert(&p, false)
    }
    if let Some(c) = h.active.lock().unwrap().take() {
        h.emit(&c, "failed", Some("Call connection lost"));
        c.stop.notify_one()
    }
    direct::disconnect(&*h);
}

pub(super) fn response(shared: &Shared, node: &proto::Node) {
    let Some(id) = node.attr("id") else { return };
    let Some(h) = host(shared) else { return };
    let waiter = h.waiters.lock().unwrap().remove(id);
    if let Some(tx) = waiter {
        let response = adapter::convert(node);
        direct::observe_response(&*h, &response.as_node_ref());
        let _ = tx.send(response);
    }
}

pub(super) fn ingress(shared: &Shared, node: &proto::Node) -> bool {
    let Some(h) = host(shared) else { return false };
    h.ingress.try_send(node.clone()).is_ok()
}

fn offer_info(call: &IncomingCall, ringing: bool) -> Value {
    json!({"id":call.action.call_id(),"chatId":call.from.to_non_ad_string(),"native":true,"ringing":ringing,
        "video":matches!(call.action,CallAction::Offer{is_video:true,..})})
}

// Keep wire identifiers, contact data and arbitrary peer-provided reasons out of logs.
fn control_label(action: &CallAction) -> Option<&'static str> {
    Some(match action {
        CallAction::Offer { .. } => "offer",
        CallAction::PreAccept { .. } => "preaccept",
        CallAction::Accept { .. } => "accept",
        CallAction::Reject { reason, .. } => match reason.as_deref() {
            Some("busy") => "device-busy",
            Some("enc") => "device-unavailable",
            None => "decline",
            _ => "other-rejection",
        },
        CallAction::Terminate { reason, .. } => match reason.as_deref() {
            Some("rejected_elsewhere") => "declined-elsewhere",
            Some("accepted_elsewhere") => "answered-elsewhere",
            Some("timeout") => "timeout",
            None => "terminate",
            _ => "other-termination",
        },
        _ => return None,
    })
}

fn clears_incoming(action: &CallAction) -> bool {
    // A sibling's reject is local to that device. The caller sends a
    // terminate when the call has actually been resolved elsewhere.
    matches!(action, CallAction::Terminate { .. } | CallAction::Accept { .. })
}

impl Host {
    fn emit(&self, c: &Live, state: &str, reason: Option<&str>) {
        if let Some(shared) = self.shared.upgrade() {
            let mut data = json!({"token":c.token,"state":state});
            if let Some(text) = reason {
                data["reason"] = json!(text)
            }
            shared.emit("call.state", data)
        }
    }
    fn alert(&self, call: &IncomingCall, ringing: bool) {
        if let Some(shared) = self.shared.upgrade() {
            shared.emit("call.alert", offer_info(call, ringing))
        }
    }
    // Local inability to take an offer is not a user decline. Sending a
    // global reject here cancels ringing on the account's other phones.
    fn dismiss_local_offer(&self, id: &str, generation: u64) -> bool {
        self.state.registry().take_current_ringing_offer(id, generation)
    }

    fn take(&self, id: &str) -> Option<IncomingCall> {
        let mut p = self.ringing.lock().unwrap();
        if p.as_ref()?.action.call_id() != id {
            return None;
        }
        let offer = p.take()?;
        self.alert(&offer, false);
        Some(offer)
    }
    fn log(&self, id: &str, peer: &str, mine: bool, video: bool, status: &str) {
        self.log_duration(id, peer, mine, video, status, None)
    }
    fn log_duration(
        &self,
        id: &str,
        peer: &str,
        mine: bool,
        video: bool,
        status: &str,
        duration: Option<u64>,
    ) {
        if !self.live.load(Ordering::Acquire)
            || id.is_empty()
            || id.len() > 160
            || !super::group::valid_member(peer)
        {
            return;
        }
        let Some(shared) = self.shared.upgrade() else {
            return;
        };
        let db = db_of(&shared);
        let key = format!("native-call-{peer}-{id}");
        let thread = db.existing_thread(peer);
        if let Ok(Some(old)) = db.message_by_id(&key) {
            if old.kind != "call" || old.chat_id != thread || old.deleted {
                return;
            }
        }
        let row = crate::store::MessageRow {
            id: key,
            chat_id: thread,
            from_me: mine,
            ts: crate::pipeline::now_millis(),
            body: if video { "Video call" } else { "Voice call" }.into(),
            kind: "call".into(),
            deleted: false,
            view_once: false,
            status: "read".into(),
            meta: json!({"callResult":status,"video":video,"durationSeconds":duration}).to_string(),
            sender: peer.into(),
            edited: false,
            reactions: String::new(),
        };
        if db.insert_message(&row).is_ok() {
            shared.emit(
                "message.update",
                json!({"kind":"call","chatId":row.chat_id,"id":row.id}),
            )
        }
    }
    async fn ingest(self: Arc<Self>, node: proto::Node) {
        let wire = adapter::convert(&node);
        let event = match direct::ingest_call(self.clone(), &wire.as_node_ref()).await {
            Ok(v) => v,
            Err(_) => {
                // Group calls are alert-only until the group host exists.
                if let (Some(s), Some(data)) = (self.shared.upgrade(), super::call_alert(&node)) {
                    s.emit("call.alert", data)
                }
                return;
            }
        };
        if !self.live.load(Ordering::Acquire) {
            return;
        }
        if matches!(event.ack, AckOwnership::Host) {
            if let Some(ack) = super::delivery::ack(&node) {
                let _ = self.tx.send(Cmd::SendNode {
                    node: ack,
                    reply: None,
                });
            }
        }
        for item in event.notices {
            match item {
                CallNotice::Missed(m) => {
                    let p = self.take(&m.call_id);
                    let video = p.as_ref().is_some_and(|p| {
                        matches!(p.action, CallAction::Offer { is_video: true, .. })
                    });
                    self.log(
                        &m.call_id,
                        &m.from.to_non_ad_string(),
                        false,
                        video,
                        "missed",
                    );
                }
                CallNotice::EndedElsewhere(m) => {
                    // Only a matched pending offer tells us which peer and
                    // media type this outcome belongs to. Never infer a duration.
                    if let Some(offer) = self.take(&m.call_id) {
                        use wacore::types::call::ElsewhereOutcome;
                        let status = match m.outcome {
                            ElsewhereOutcome::Accepted => "answered_elsewhere",
                            ElsewhereOutcome::Rejected => "declined_elsewhere",
                            _ => continue,
                        };
                        self.log(
                            &m.call_id,
                            &offer.from.to_non_ad_string(),
                            false,
                            matches!(offer.action, CallAction::Offer { is_video: true, .. }),
                            status,
                        );
                    }
                }
                _ => {}
            }
        }
        let Some(call) = event.call else { return };
        let id = call.action.call_id().to_owned();
        if id.is_empty() || id.len() > 160 {
            return;
        }
        if let Some(label) = control_label(&call.action) {
            log::info!("direct call control: {label}");
        }
        match &call.action {
            CallAction::Offer { .. }
                if !call.is_stale_offer() && call.ringing_generation().is_some() =>
            {
                if !super::group::valid_member(&call.from.to_non_ad_string()) {
                    return;
                }
                let busy = {
                    let active = self.active.lock().unwrap();
                    let mut p = self.ringing.lock().unwrap();
                    if let Some(old) = p.as_mut().filter(|old| old.action.call_id() == id) {
                        // Redelivery replaces the registry generation. Keep the original
                        // deadline and notification, but answer the current offer.
                        if old.from == call.from && old.action.call_creator() == call.action.call_creator() {
                            *old = call.clone();
                        }
                        return;
                    }
                    if active.is_some() || p.is_some() {
                        true
                    } else {
                        *p = Some(call.clone());
                        self.alert(&call, true);
                        false
                    }
                };
                if busy {
                    if let Some(generation) = call.ringing_generation() {
                        self.dismiss_local_offer(&id, generation);
                    }
                    return;
                }
                let h = Arc::downgrade(&self);
                tokio::spawn(async move {
                    tokio::time::sleep(Duration::from_secs(60)).await;
                    let Some(host) = h.upgrade() else { return };
                    if let Some(p) = host.take(&id) {
                        host.log(
                            &id,
                            &p.from.to_non_ad_string(),
                            false,
                            matches!(p.action, CallAction::Offer { is_video: true, .. }),
                            "missed",
                        );
                        if let Some(generation) = p.ringing_generation() {
                            host.dismiss_local_offer(&id, generation);
                        }
                    }
                });
            }
            action if clears_incoming(action) => {
                self.take(&id);
            }
            _ => {}
        }
    }
    async fn drive(&self, c: &Live, h: &CallHandle) -> Result<(), &'static str> {
        let mut events = h.take_events().ok_or("Call events unavailable")?;
        let mut tick = tokio::time::interval(Duration::from_millis(250));
        tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        let start = Instant::now();
        let mut last_media = start;
        let mut received = (0, 0);
        let mut progress = None;
        loop {
            tokio::select! {
                _=c.stop.notified()=>return Ok(()),
                _=tick.tick()=>{
                    if !self.live.load(Ordering::Acquire){return Err("Call connection lost")}
                    if c.ports.heartbeat.lock().unwrap().elapsed()>Duration::from_secs(15){return Err("Call media timed out")}
                    if !c.ports.connected.load(Ordering::Acquire){
                        let phase = h.phase();
                        if !c.incoming && progress != phase {
                            use wacore::voip_control::CallPhase;
                            progress = phase;
                            match phase {
                                Some(CallPhase::Calling) => self.emit(c,"calling",None),
                                Some(CallPhase::Ringing) => self.emit(c,"ringing",None),
                                Some(CallPhase::Connecting) => self.emit(c,"connecting",None),
                                _ => {}
                            }
                        }
                        if h.media_connected(){
                            last_media=Instant::now();
                            c.connected_at.get_or_init(Instant::now);
                            c.ports.connected.store(true,Ordering::Release);
                            self.emit(c,"connected",None);
                        }else if start.elapsed()>Duration::from_secs(65){return Err("No answer")}
                    }else{
                        let stats=h.media_stats();
                        let next=(stats.rtp_received,stats.video_rtp_received);
                        if next!=received{
                            received=next;
                            last_media=Instant::now();
                        }else if last_media.elapsed()>Duration::from_secs(30){
                            return Err("Call media timed out")
                        }
                    }
                }
                message=events.recv()=>match message{
                    Ok(CallEvent::VideoKeyframeNeeded)=>c.ports.need_key.store(true,Ordering::Release),
                    Ok(CallEvent::AudioFormatMismatch{..}|CallEvent::AudioCodecSourceIsFixed{..}|
                        CallEvent::AudioSilent{..})=>return Err("Call audio format unavailable"),
                    Ok(CallEvent::RelayAllocateFailed(_)|CallEvent::RelayAllocateTimedOut|CallEvent::MediaSetupFailed(_))
                        =>return Err("Couldn’t reach the call relay"),
                    Ok(CallEvent::RelayReconnectTimedOut)=>return Err("Call connection lost"),
                    // A muted peer can continue to send authenticated RTCP.
                    Ok(CallEvent::RtcpReceived{..})=>last_media=Instant::now(),
                    Ok(CallEvent::Closed(wacore::voip_control::MediaCloseReason::Local))=>{
                        log::info!("direct call: signaling closed");
                        return Ok(())
                    }
                    Err(_)=>{
                        log::info!("direct call: media event stream closed");
                        return Ok(())
                    }
                    Ok(CallEvent::Closed(_))=>return Err("Call connection lost"),
                    _=>{}
                }
            }
        }
    }
    async fn run(
        self: Arc<Self>,
        c: Arc<Live>,
        offer: Option<IncomingCall>,
        audio: direct::DirectAudio,
        video: Option<direct::DirectVideo>,
    ) {
        let setup = async {
            if let Some(incoming) = offer.as_ref() {
                direct::accept(self.clone(), incoming, audio, video, false).await
            } else {
                let peer =
                    c.to.parse::<Jid>()
                        .map_err(|_| CallError::Media("Invalid number"))?;
                direct::call(self.clone(), &peer, audio, video).await
            }
        };
        let mut log_id = c.token.clone();
        let mut duration = None;
        let inactive = async {
            loop {
                tokio::time::sleep(Duration::from_secs(5)).await;
                if c.ports.heartbeat.lock().unwrap().elapsed() > Duration::from_secs(15) {
                    break;
                }
            }
        };
        let result = tokio::select! {
            biased;
            _=c.stop.notified()=>Ok(()),
            _=inactive=>Err("Call media timed out"),
            _=tokio::time::sleep(Duration::from_secs(45))=>Err("Call setup timed out"),
            outcome=setup=>match outcome{
                Ok(handle)=>{
                    log_id=handle.call_id().to_owned();
                    *c.handle.lock().unwrap()=Some(handle.clone());
                    if c.ports.muted.load(Ordering::Acquire){
                        let _=tokio::time::timeout(Duration::from_secs(3),handle.set_muted(true)).await;
                    }
                    let result=self.drive(&c,&handle).await;
                    duration=c.connected_at.get().map(|start|start.elapsed().as_secs());
                    c.handle.lock().unwrap().take();
                    let _=tokio::time::timeout(Duration::from_secs(4),handle.terminate()).await;
                    result
                }
                Err(CallError::AudioFormatNotOffered(_))=>Err("Call audio format unavailable"),
                Err(CallError::Connect(_))=>Err("Couldn’t reach the call relay"),
                Err(CallError::MissingDeviceIdentity)=>Err("Linked device identity unavailable"),
                Err(CallError::Media("missing linked identity"))=>Err("Contact identity unavailable"),
                Err(_)=>Err("Couldn’t start the WhatsApp call")
            }
        };
        let mut active = self.active.lock().unwrap();
        if active.as_ref().is_some_and(|a| Arc::ptr_eq(a, &c)) {
            active.take();
            log::info!("direct call: finished, connected={}, result={}", duration.is_some(), result.err().unwrap_or("ended"));
            self.log_duration(
                &log_id,
                &c.to,
                !c.incoming,
                c.video,
                if c.ports.connected.load(Ordering::Acquire) {
                    "answered"
                } else {
                    "unanswered"
                },
                duration,
            );
            match result {
                Ok(()) => self.emit(&c, "ended", None),
                Err(text) => self.emit(&c, "failed", Some(text)),
            }
        }
    }
}

pub(crate) async fn request(shared: &Arc<Shared>, name: &str, p: &Value) -> Result<Value, String> {
    let h = host(shared).ok_or("Calling unavailable while disconnected")?;
    if !h.live.load(Ordering::Acquire) {
        return Err("Call connection lost".into());
    }
    let id = p["id"].as_str().unwrap_or("");
    match name {
        "calls.incoming" => {
            return Ok(
                json!({"offer":h.ringing.lock().unwrap().as_ref().map(|c|offer_info(c,true))}),
            )
        }
        "calls.reject" => {
            let call = h.take(id).ok_or("Call ended")?;
            h.log(
                id,
                &call.from.to_non_ad_string(),
                false,
                matches!(call.action, CallAction::Offer { is_video: true, .. }),
                "declined",
            );
            log::info!("direct call: decline requested by local UI");
            direct::reject(&*h, &call)
                .await
                .map_err(|_| "Couldn’t confirm decline")?;
            return Ok(json!({}));
        }
        _ => {}
    }
    let token = p["token"]
        .as_str()
        .filter(|s| s.len() == 32 && s.bytes().all(|b| b.is_ascii_hexdigit()))
        .ok_or("Invalid call token")?;
    if matches!(name, "calls.start" | "calls.accept") {
        let mut active = h.active.lock().unwrap();
        if let Some(c) = active.as_ref() {
            return if c.token == token {
                Ok(json!({"token":token}))
            } else {
                Err("Another call is active".into())
            };
        }
        let video = p["video"].as_bool().unwrap_or(false);
        let incoming = name == "calls.accept";
        let (to, offer) = if incoming {
            let call = h.take(id).ok_or("Call ended")?;
            (call.from.to_non_ad_string(), Some(call))
        } else {
            if h.ringing.lock().unwrap().is_some() {
                return Err("Another call is ringing".into());
            }
            (
                p["to"]
                    .as_str()
                    .filter(|s| super::group::valid_member(s))
                    .ok_or("Invalid WhatsApp number")?
                    .to_owned(),
                None,
            )
        };
        let (ports, audio, visual) = media::Ports::new(video);
        let c = Arc::new(Live {
            token: token.to_owned(),
            to,
            video,
            incoming,
            ports,
            handle: Mutex::new(None),
            rotation: 0.into(),
            connected_at: std::sync::OnceLock::new(),
            stop: Notify::new(),
        });
        *active = Some(c.clone());
        drop(active);
        h.emit(&c, "connecting", None);
        tokio::spawn(h.run(c, offer, audio, visual));
        return Ok(json!({"token":token}));
    }
    let c = h
        .active
        .lock()
        .unwrap()
        .clone()
        .filter(|a| a.token == token)
        .ok_or("Call ended")?;
    match name {
        "calls.end" => {
            log::info!("direct call: end requested by local UI");
            c.stop.notify_one();
            Ok(json!({}))
        }
        "calls.frame" => {
            let mut result = c.ports.frame(p)?;
            if c.video && c.ports.connected.load(Ordering::Acquire) {
                let handle = c.handle.lock().unwrap().clone();
                if let Some(h) = handle {
                    // Only sample once per second from the video path. Cumulative
                    // retransmits reflect peer requests, while local sink drops
                    // indicate that our decoder missed a reference picture.
                    if p["sampleVideo"].as_bool() == Some(true) {
                        let stats = h.media_stats();
                        result["retransmitted"] = json!(stats.video_retransmitted);
                        result["sinkDrops"] = json!(stats.video_sink_dropped);
                    }
                    if p["requestKeyframe"].as_bool() == Some(true) {
                        h.request_peer_keyframe(whatsapp_rust::voip::KeyframeUrgency::Coalesced);
                    }
                    if p.get("video").is_some() {
                        let rotation = (p["rotation"].as_u64().unwrap_or(0) / 90) as u8;
                        if c.rotation.swap(rotation, Ordering::AcqRel) != rotation {
                            tokio::spawn(async move {
                                let _ = h.set_video_orientation(rotation).await;
                            });
                        }
                    }
                }
            }
            Ok(result)
        }
        "calls.mute" => {
            let muted = p["muted"].as_bool().ok_or("Invalid mute control")?;
            c.ports.muted.store(muted, Ordering::Release);
            let handle = c.handle.lock().unwrap().clone();
            if let Some(h) = handle {
                h.set_muted(muted)
                    .await
                    .map_err(|_| "Couldn’t confirm microphone state")?
            }
            Ok(json!({"muted":muted}))
        }
        _ => Err("Unknown call command".into()),
    }
}

#[cfg(test)]
mod tests;
