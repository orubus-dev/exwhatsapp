//! Serial, account-bound retries independent of activity lifetime.
use super::*;
use crate::store::inbox::Anchor;

pub(super) fn start(shared: &Arc<Shared>, owner: String) {
    static GENERATION: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
    let generation = GENERATION.fetch_add(1, Ordering::SeqCst) + 1;
    let shared = Arc::clone(shared);
    tokio::spawn(async move {
        let active = || {
            GENERATION.load(Ordering::SeqCst) == generation
                && shared.connected.load(Ordering::SeqCst)
                && history_owner(&shared).as_ref() == Some(&owner)
        };
        tokio::time::sleep(std::time::Duration::from_secs(12)).await;
        let heartbeat = format!("history:online:{owner}");
        let mut startup = true;
        while active() {
            let now = crate::pipeline::now_millis();
            let key = format!("history:recent:{owner}");
            let due = db_of(&shared)
                .load_pref(&key)
                .ok()
                .and_then(|s| s.parse::<i64>().ok());
            let last = db_of(&shared)
                .load_pref(&heartbeat)
                .ok()
                .and_then(|s| s.parse::<i64>().ok());
            let resume = startup && last.is_some_and(|t| now.saturating_sub(t) > 900000);
            let transferred = startup && last.is_none() && db_of(&shared).has_exported_history();
            startup = false;
            if last.is_none_or(|t| now.saturating_sub(t) >= 300000) {
                let _ = db_of(&shared).save_pref(&heartbeat, &now.to_string());
            }
            if due.is_some_and(|t| t <= now) || (due.is_none() && (resume || transferred)) {
                // A transport ACK isn't confirmation of any messages. Retry a
                // partial handoff at most once daily until actual data arrives.
                let count_key = format!("history:attempts:{owner}");
                let attempts = if resume || due == Some(0) {
                    0
                } else {
                    db_of(&shared)
                        .load_pref(&count_key)
                        .ok()
                        .and_then(|s| s.parse::<u32>().ok())
                        .unwrap_or(0)
                };
                if attempts < 3
                    && db_of(&shared)
                        .save_pref_batch(&[
                            (key.clone(), (now + 86400000).to_string()),
                            (count_key, (attempts + 1).to_string()),
                        ])
                        .is_ok()
                {
                    let result = group::request_history(&shared, true).await;
                    info!(
                        "automatic recent sync: transport acknowledged={}",
                        result.is_ok()
                    );
                }
            }
            let windows = db_of(&shared).recovery_windows(now).unwrap_or_default();
            for a in windows {
                if !active() {
                    return;
                }
                if !group::valid_member(&a.chat) {
                    continue;
                }
                let marker = format!("history:cursor:{owner}:{}", a.chat);
                let state = db_of(&shared).load_pref(&marker).unwrap_or_default();
                let (prior, rest) = state.split_once('|').unwrap_or_default();
                let (count, when) = rest.split_once('|').unwrap_or_default();
                let count = if prior == a.id {
                    count.parse::<u32>().unwrap_or(0)
                } else {
                    0
                };
                if count >= 3 || when.parse::<i64>().unwrap_or(0) > now {
                    continue;
                }
                let next = format!(
                    "{}|{}|{}",
                    a.id,
                    count + 1,
                    now + if count == 0 { 1800000 } else { 21600000 }
                );
                if db_of(&shared).save_pref(&marker, &next).is_err() {
                    continue;
                }
                let result = group::request_window(&shared, &owner, a).await;
                info!("history window: transport acknowledged={}", result.is_ok());
                tokio::time::sleep(std::time::Duration::from_secs(5)).await;
            }
            tokio::time::sleep(std::time::Duration::from_secs(90)).await;
        }
    });
}

pub(super) fn payload(a: &Anchor) -> Result<Vec<u8>, String> {
    use waproto::{
        protobuf::{Message as Pb, MessageField},
        whatsapp as wa,
    };
    if !group::valid_member(&a.chat) || a.ts <= 0 || a.id.starts_with("local-") || a.id.is_empty() {
        return Err("Invalid cursor".into());
    }
    let mut req =
        wa::message::peer_data_operation_request_message::HistorySyncOnDemandRequest::default();
    req.chat_jid = Some(a.chat.clone());
    req.oldest_msg_id = Some(a.id.clone());
    req.oldest_msg_from_me = Some(a.mine);
    // Despite the wire field name, companion requests use Unix seconds.
    req.oldest_msg_timestamp_ms = Some(a.ts / 1000);
    req.on_demand_msg_count = Some(50);
    let mut op = wa::message::PeerDataOperationRequestMessage::default();
    op.peer_data_operation_request_type =
        Some(wa::message::PeerDataOperationRequestType::HISTORY_SYNC_ON_DEMAND);
    op.history_sync_on_demand_request = MessageField::some(req);
    let mut pm = wa::message::ProtocolMessage::default();
    pm.r#type = Some(wa::message::protocol_message::Type::PEER_DATA_OPERATION_REQUEST_MESSAGE);
    pm.peer_data_operation_request_message = MessageField::some(op);
    let mut msg = wa::Message::default();
    msg.protocol_message = MessageField::some(pm);
    msg.try_encode_to_vec()
        .map_err(|_| "Cannot encode recovery request".into())
}
#[test]
fn recovery_is_a_private_peer_request() {
    use waproto::{protobuf::Message as Pb, whatsapp as wa};
    let mut a = Anchor {
        chat: "123456789@s.whatsapp.net".into(),
        id: "original".into(),
        mine: false,
        ts: 180000,
    };
    let decoded = wa::Message::decode_from_slice(&payload(&a).unwrap()).unwrap();
    assert!(decoded.conversation.is_none());
    let w = &decoded
        .protocol_message
        .peer_data_operation_request_message
        .history_sync_on_demand_request;
    assert_eq!(w.oldest_msg_id.as_deref(), Some("original"));
    assert_eq!(w.oldest_msg_timestamp_ms, Some(180));
    a.id = "local-export-1".into();
    assert!(payload(&a).is_err());
}
