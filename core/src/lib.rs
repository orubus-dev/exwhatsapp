//! exwa-core — the on-device WhatsApp multidevice engine.
//!
//! Everything runs locally inside the app process: the Noise transport to
//! WhatsApp edge servers, the binary-node + protobuf layers, the pairing-code
//! linking flow, the SQLite session store, the privacy pipeline (anti-delete /
//! view-once / no-blue-ticks / ghost last seen), the status quality + length
//! bypass and the local socket API server the Kotlin UI talks to.

pub mod api;
pub mod codec;
pub mod creds;
pub mod crypto;
pub mod dict;
pub mod ffi;
pub mod noise;
pub mod pipeline;
pub mod proto;
pub mod session;
pub mod signal;
pub mod status;
pub mod store;

use std::sync::atomic::{AtomicBool, AtomicU16, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use tokio::sync::mpsc;

pub struct EngineConfig {
    pub db_path: String,
    pub ipc_key: String,
    pub media_path: String,
    pub logs_path: String,
    /// Live web client version probed by the app layer (baileys-style
    /// sw.js fetch). Falls back to the built-in constant when absent.
    pub wa_version: Option<[u32; 3]>,
}

impl EngineConfig {
    pub fn from_json(s: &str) -> Self {
        let v: serde_json::Value = serde_json::from_str(s).unwrap_or_default();
        let wa_version = v.get("waVersion").and_then(|x| x.as_array()).and_then(|arr| {
            let n: Vec<u32> = arr.iter().filter_map(|x| x.as_u64().map(|y| y as u32)).collect();
            if n.len() == 3 {
                Some([n[0], n[1], n[2]])
            } else {
                None
            }
        });
        EngineConfig {
            ipc_key: v.get("ipcKey").and_then(|v| v.as_str()).unwrap_or_default().to_owned(),
            db_path: v
                .get("dbPath")
                .and_then(|x| x.as_str())
                .unwrap_or("exwa.db")
                .to_string(),
            media_path: v
                .get("mediaPath")
                .and_then(|x| x.as_str())
                .unwrap_or("exwa-media")
                .to_string(),
            logs_path: v
                .get("logsPath")
                .and_then(|x| x.as_str())
                .unwrap_or("exwa-logs")
                .to_string(),
            wa_version,
        }
    }
}

pub struct Shared {
    #[cfg(feature="native-calls")]
    pub(crate) calls: Mutex<Option<Arc<session::calls::Host>>>,
    pub config: EngineConfig,
    pub db: Mutex<store::Store>,
    pub privacy: std::sync::RwLock<PrivacyFlags>,
    pub events: tokio::sync::broadcast::Sender<String>,
    pub connected: AtomicBool,
    pub api_port: AtomicU16,
    /// Live session command channel — None whenever the transport is down.
    pub cycle: tokio::sync::Mutex<()>,
    pub session_api: Mutex<Option<mpsc::UnboundedSender<session::Cmd>>>,
    /// Web client version the handshake advertises (live-probed, or fallback).
    pub wa_version: std::sync::RwLock<[u32; 3]>,
    /// Kick the session loop into reconnecting immediately (network back,
    /// app foregrounded) instead of waiting out the backoff.
    pub reconnect: tokio::sync::Notify,
}

impl Shared {
    pub fn emit(&self, event: &str, data: serde_json::Value) {
        let frame = serde_json::json!({
            "event": event,
            "data": data,
        });
        let _ = self.events.send(frame.to_string());
    }
}

#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
pub struct PrivacyFlags {
    pub anti_delete: bool,
    pub hide_recording: bool,
    pub hide_typing: bool,
    pub hide_played: bool,
    pub anonymous_status: bool,
    pub keep_status: bool,
    pub view_once: bool,
    pub hide_read_receipts: bool,
    pub inactive_receipts: bool,
    // Never expose contact identifiers in analytics or privacy.updated.
    #[serde(skip)]
    pub receipt_chats: Option<std::collections::BTreeMap<String, String>>,
    pub ghost_last_seen: bool,
    pub status_bypass: bool,
    pub sticker_sound: bool,
}

impl PrivacyFlags {
    fn rule_for(&self, chat:&str) -> Option<&str> {
        let rules=self.receipt_chats.as_ref()?;
        if !session::presence_address(chat){return Some("inactive")}
        Some(rules.get(chat).or_else(||rules.get("*")).map(String::as_str).unwrap_or("inactive"))
    }
    pub fn reads_for(&self, chat:&str) -> bool {
        self.rule_for(chat).map_or(!self.hide_read_receipts, |m| m=="read")
    }
    pub fn inactive_for(&self, chat:&str) -> bool {
        self.rule_for(chat).map_or(self.inactive_receipts, |m| !matches!(m,"read"|"delivery"))
    }
    pub fn transport_only(&self, chat:&str) -> bool {
        self.rule_for(chat)==Some("quiet")
    }
}

#[test]
fn per_chat_receipts_survive_restart_and_do_not_leak() {
    let db = store::Store::open(":memory:").unwrap();
    let mut p = PrivacyFlags::default();
    p.hide_read_receipts = false;
    p.inactive_receipts = false;
    p.receipt_chats = Some([("8@lid".into(),"read".into()),("9@s.whatsapp.net".into(),"delivery".into())].into());
    db.save_privacy(&p).unwrap();
    let p = db.load_privacy().unwrap();
    assert!(p.reads_for("8@lid") && !p.inactive_for("8@lid"));
    assert!(!p.reads_for("9@s.whatsapp.net") && !p.inactive_for("9@s.whatsapp.net"));
    for id in ["9@lid", "8@g.us", "status@broadcast"] {
        assert!(!p.reads_for(id) && p.inactive_for(id));
    }
    assert!(!serde_json::to_string(&p).unwrap().contains("@lid"));
    db.save_pref("receipt_chats","bad").unwrap();
    assert!(!db.load_privacy().unwrap().reads_for("8@lid"));
    let mut p = p;
    p.receipt_chats = None;
    db.save_privacy(&p).unwrap();
    let p = db.load_privacy().unwrap();
    assert!(p.reads_for("9@lid") && !p.inactive_for("9@lid"));
}

impl Default for PrivacyFlags {
    fn default() -> Self {
        PrivacyFlags {
            anti_delete: true,
            hide_recording: true,
            hide_typing: true,
            hide_played: true,
            anonymous_status: true,
            keep_status: true,
            view_once: true,
            hide_read_receipts: true,
            inactive_receipts: true,
            receipt_chats: None,
            ghost_last_seen: true,
            status_bypass: true,
            sticker_sound: true,
        }
    }
}

static RUNTIME: OnceLock<tokio::runtime::Runtime> = OnceLock::new();
static SHARED: OnceLock<Arc<Shared>> = OnceLock::new();

/// Start the engine: open the store, spawn the API server and the session
/// manager. Returns the local API port (0 on failure).
pub fn start(cfg: EngineConfig) -> i32 {
    // idempotent: if a fully running engine is already live, return its port
    // instead of spawning a second session (the Kotlin layer retries starts)
    if let Some(existing) = SHARED.get() {
        let port = existing.api_port.load(Ordering::SeqCst);
        if port > 0 {
            return i32::from(port);
        }
    }

    // rustls needs an explicit crypto provider — install once (ring)
    let _ = rustls::crypto::ring::default_provider().install_default();

    let runtime = RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .worker_threads(2)
            .build()
            .expect("tokio runtime")
    });

    let (events_tx, _events_rx) = tokio::sync::broadcast::channel::<String>(1024);

    // a corrupt / locked store must NEVER panic the process (that is the
    // "cleared storage then the app keeps closing" loop); recover instead.
    // TRANSIENT LOCKS must never cost the session either: SQLite can fail
    // open for a moment right after a process kill (WAL still held by the
    // dying instance) — that used to move the WHOLE session store aside,
    // erasing the credentials and auto-logging the user out on the next
    // launch. Three spaced attempts now run before any recovery.
    let db = {
        let mut opened = None;
        for attempt in 0..3 {
            match store::Store::open(&cfg.db_path) {
                Ok(db) => {
                    opened = Some(db);
                    break;
                }
                Err(e) if attempt < 2 => {
                    log::warn!("session store open attempt {} failed ({e}) — retrying", attempt + 1);
                    std::thread::sleep(std::time::Duration::from_millis(400 * (attempt as u64 + 1)));
                }
                Err(e) => {
                    log::warn!("session store failed to open ({e}) — moving it aside");
                    let ts = std::time::SystemTime::now()
                        .duration_since(std::time::UNIX_EPOCH)
                        .unwrap_or_default()
                        .as_secs();
                    let _ = std::fs::remove_file(format!("{}-wal", cfg.db_path));
                    let _ = std::fs::remove_file(format!("{}-shm", cfg.db_path));
                    let _ = std::fs::rename(&cfg.db_path, format!("{}.corrupt-{ts}", cfg.db_path));
                    match store::Store::open(&cfg.db_path) {
                        Ok(db) => {
                            opened = Some(db);
                            break;
                        }
                        Err(e2) => {
                            log::error!("session store unrecoverable ({e2})");
                            return -1;
                        }
                    }
                }
            }
        }
        opened.expect("store opened or recovered")
    };
    let privacy = db.load_privacy().ok().unwrap_or_default();
    let cfg_wa_version = cfg.wa_version;

    let shared = Arc::new(Shared {
        #[cfg(feature="native-calls")]
        calls: Mutex::new(None),
        config: cfg,
        db: Mutex::new(db),
        privacy: std::sync::RwLock::new(privacy),
        events: events_tx,
        connected: AtomicBool::new(false),
        api_port: AtomicU16::new(0),
        cycle:tokio::sync::Mutex::new(()),
        session_api: Mutex::new(None),
        wa_version: std::sync::RwLock::new(cfg_wa_version.unwrap_or(session::WA_VERSION)),
        reconnect: tokio::sync::Notify::new(),
    });

    // restore privacy overrides persisted from the UI
    {
        let flags = shared.privacy.read().unwrap().clone();
        shared.db.lock().unwrap().save_privacy(&flags).ok();
    }

    set_shared(Arc::clone(&shared));

    let port = runtime.block_on(async {
        // local API server (UI + bridges)
        let listener = match tokio::net::TcpListener::bind("127.0.0.1:0").await {
            Ok(l) => l,
            Err(e) => {
                log::error!("api bind failed: {e}");
                return 0;
            }
        };
        let port = listener.local_addr().map(|a| a.port()).unwrap_or(0);
        shared.api_port.store(port, Ordering::SeqCst);

        tokio::spawn(api::run(Arc::clone(&shared), listener));
        // WhatsApp session manager (connect / pair / receive loop)
        tokio::spawn(session::run(Arc::clone(&shared)));
        port
    });

    if port > 0 {
        i32::from(port)
    } else {
        -1
    }
}

/// Synchronous one-shot request routed straight into the API router.
pub fn request(json: &str) -> String {
    let runtime = RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .worker_threads(2)
            .build()
            .expect("tokio runtime")
    });
    runtime.block_on(async {
        let shared = match SHARED.get() {
            Some(s) => Arc::clone(s),
            None => {
                return serde_json::json!({ "ok": false, "error": "Starting" }).to_string();
            }
        };
        api::route(Arc::clone(&shared), json).await.to_string()
    })
}

pub fn stop() {
    if let Some(s) = SHARED.get() {
        s.connected.store(false, Ordering::SeqCst);
        s.emit("engine.stopped", serde_json::json!({}));
    }
}

pub fn version() -> &'static str {
    env!("CARGO_PKG_VERSION")
}

pub fn set_shared(shared: Arc<Shared>) {
    let _ = SHARED.set(shared);
}

/// Test/live-probe access to the active engine state.
pub fn shared_for_test() -> Arc<Shared> {
    SHARED
        .get()
        .cloned()
        .expect("engine not started — call start() first")
}
