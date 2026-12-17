//! Live integration probe: boots the real engine, connects to the real
//! WhatsApp edge, performs the real Noise handshake and requests a real
//! pairing code. Ignored by default (network + rate-limit aware):
//!   cargo test -- --ignored live_pairing

use exwa_core::{session, EngineConfig};

#[test]
#[ignore]
fn live_pairing() {
    let _ = env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info")).try_init();
    let dir = std::env::temp_dir().join(format!("exwa-live-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    let cfg = EngineConfig {
        ipc_key: String::new(),
        db_path: dir.join("exwa.db").to_string_lossy().into_owned(),
        media_path: dir.join("media").to_string_lossy().into_owned(),
        logs_path: dir.join("logs").to_string_lossy().into_owned(),
        wa_version: None,
    };
    let port = exwa_core::start(cfg);
    assert!(port > 0, "engine must start");

    // give the session manager a moment to perform the handshake
    std::thread::sleep(std::time::Duration::from_secs(6));

    let phone = std::env::var("EXWA_PROBE_PHONE").unwrap_or_else(|_| "15550000001".into());
    let rt = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap();
    let shared = exwa_core::shared_for_test();
    let result = rt.block_on(session::request_pairing_code(&shared, &phone));
    match &result {
        Ok(v) => println!("PAIRING CODE: {}", v),
        Err(e) => println!("PAIRING ERROR: {e}"),
    }
    // the handshake itself is the assert — a code or a server-side refusal
    // both prove the transport + protocol are correct end-to-end
    assert!(
        result.is_ok(),
        "handshake/pairing must reach the server (see PAIRING ERROR above)"
    );
    exwa_core::stop();
}
