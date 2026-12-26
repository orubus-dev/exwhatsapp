//! Minimal protobuf layer (hand-written prost structs — no protoc in the
//! build chain). Field numbers match the real WA protos exactly:
//! WAWebProtobufsWa6 (handshake/client payload), WACert, WAAdv,
//! WACompanionReg.DeviceProps.


// ---------------- handshake (Wa6) ----------------

#[derive(Clone, PartialEq, prost::Message)]
pub struct ClientHello {
    #[prost(bytes = "vec", optional, tag = "1")]
    pub ephemeral: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ServerHello {
    #[prost(bytes = "vec", optional, tag = "1")]
    pub ephemeral: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "2")]
    pub r#static: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub payload: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ClientFinish {
    #[prost(bytes = "vec", optional, tag = "1")]
    pub r#static: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "2")]
    pub payload: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct HandshakeMessage {
    #[prost(message, optional, tag = "2")]
    pub client_hello: Option<ClientHello>,
    #[prost(message, optional, tag = "3")]
    pub server_hello: Option<ServerHello>,
    #[prost(message, optional, tag = "4")]
    pub client_finish: Option<ClientFinish>,
}

// ---------------- client payload (Wa6) ----------------

#[derive(Clone, Copy, Debug, PartialEq, Eq, prost::Enumeration)]
#[repr(i32)]
pub enum ConnectType {
    CellularUnknown = 0,
    WifiUnknown = 1,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, prost::Enumeration)]
#[repr(i32)]
pub enum ConnectReason {
    Push = 0,
    UserActivated = 1,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, prost::Enumeration)]
#[repr(i32)]
pub enum UaPlatform {
    Android = 0,
    Web = 14,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, prost::Enumeration)]
#[repr(i32)]
pub enum WebSubPlatform {
    WebBrowser = 0,
    Darwin = 3,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct AppVersion {
    #[prost(uint32, optional, tag = "1")]
    pub primary: Option<u32>,
    #[prost(uint32, optional, tag = "2")]
    pub secondary: Option<u32>,
    #[prost(uint32, optional, tag = "3")]
    pub tertiary: Option<u32>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct UserAgent {
    #[prost(enumeration = "UaPlatform", optional, tag = "1")]
    pub platform: Option<i32>,
    #[prost(message, optional, tag = "2")]
    pub app_version: Option<AppVersion>,
    #[prost(string, optional, tag = "3")]
    pub mcc: Option<String>,
    #[prost(string, optional, tag = "4")]
    pub mnc: Option<String>,
    #[prost(string, optional, tag = "5")]
    pub os_version: Option<String>,
    #[prost(string, optional, tag = "7")]
    pub device: Option<String>,
    #[prost(string, optional, tag = "8")]
    pub os_build_number: Option<String>,
    #[prost(int32, optional, tag = "10")]
    pub release_channel: Option<i32>,
    #[prost(string, optional, tag = "11")]
    pub locale_language_iso6391: Option<String>,
    #[prost(string, optional, tag = "12")]
    pub locale_country_iso31661_alpha2: Option<String>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct WebInfo {
    #[prost(int32, optional, tag = "4")]
    pub web_sub_platform: Option<i32>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct DevicePairingRegistrationData {
    #[prost(bytes = "vec", optional, tag = "1")]
    pub e_regid: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "2")]
    pub e_keytype: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub e_ident: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "4")]
    pub e_skey_id: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "5")]
    pub e_skey_val: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "6")]
    pub e_skey_sig: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "7")]
    pub build_hash: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "8")]
    pub device_props: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ClientPayload {
    #[prost(uint64, optional, tag = "1")]
    pub username: Option<u64>,
    #[prost(bool, optional, tag = "3")]
    pub passive: Option<bool>,
    #[prost(message, optional, tag = "5")]
    pub user_agent: Option<UserAgent>,
    #[prost(message, optional, tag = "6")]
    pub web_info: Option<WebInfo>,
    #[prost(string, optional, tag = "7")]
    pub push_name: Option<String>,
    #[prost(enumeration = "ConnectType", optional, tag = "12")]
    pub connect_type: Option<i32>,
    #[prost(enumeration = "ConnectReason", optional, tag = "13")]
    pub connect_reason: Option<i32>,
    #[prost(uint32, optional, tag = "18")]
    pub device: Option<u32>,
    #[prost(message, optional, tag = "19")]
    pub device_pairing_data: Option<DevicePairingRegistrationData>,
    #[prost(bool, optional, tag = "33")]
    pub pull: Option<bool>,
    #[prost(bool, optional, tag = "41")]
    pub lid_db_migrated: Option<bool>,
}

// ---------------- server certificate (WACert) ----------------

#[derive(Clone, PartialEq, prost::Message)]
pub struct CertDetails {
    #[prost(uint32, optional, tag = "1")]
    pub serial: Option<u32>,
    #[prost(uint32, optional, tag = "2")]
    pub issuer_serial: Option<u32>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub key: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct NoiseCertificate {
    #[prost(bytes = "vec", optional, tag = "1")]
    pub details: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "2")]
    pub signature: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct CertChain {
    #[prost(message, optional, tag = "1")]
    pub leaf: Option<NoiseCertificate>,
    #[prost(message, optional, tag = "2")]
    pub intermediate: Option<NoiseCertificate>,
}

// ---------------- ADV (device identity, WAAdv) ----------------

#[derive(Clone, Copy, Debug, PartialEq, Eq, prost::Enumeration)]
#[repr(i32)]
pub enum AdvEncryptionType {
    E2ee = 0,
    Hosted = 1,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct AdvSignedDeviceIdentityHmac {
    #[prost(bytes = "vec", optional, tag = "1")]
    pub details: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "2")]
    pub hmac: Option<Vec<u8>>,
    #[prost(enumeration = "AdvEncryptionType", optional, tag = "3")]
    pub account_type: Option<i32>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct AdvSignedDeviceIdentity {
    #[prost(bytes = "vec", optional, tag = "1")]
    pub details: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "2")]
    pub account_signature_key: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub account_signature: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "4")]
    pub device_signature: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct AdvDeviceIdentity {
    #[prost(uint32, optional, tag = "1")]
    pub raw_id: Option<u32>,
    #[prost(uint64, optional, tag = "2")]
    pub timestamp: Option<u64>,
    #[prost(uint32, optional, tag = "3")]
    pub key_index: Option<u32>,
    #[prost(enumeration = "AdvEncryptionType", optional, tag = "4")]
    pub account_type: Option<i32>,
    #[prost(enumeration = "AdvEncryptionType", optional, tag = "5")]
    pub device_type: Option<i32>,
}

// ---------------- device props (WACompanionReg) ----------------

#[derive(Clone, PartialEq, prost::Message)]
pub struct HistorySyncConfig {
    #[prost(uint32, optional, tag = "3")]
    pub storage_quota_mb: Option<u32>,
    #[prost(bool, optional, tag = "4")]
    pub inline_initial_payload_in_e2ee_msg: Option<bool>,
    #[prost(bool, optional, tag = "7")]
    pub support_bot_user_agent_chat_history: Option<bool>,
    #[prost(bool, optional, tag = "8")]
    pub support_cag_reactions_and_polls: Option<bool>,
    #[prost(bool, optional, tag = "9")]
    pub support_biz_hosted_msg: Option<bool>,
    #[prost(bool, optional, tag = "10")]
    pub support_recent_sync_chunk_message_count_tuning: Option<bool>,
    #[prost(bool, optional, tag = "11")]
    pub support_hosted_group_msg: Option<bool>,
    #[prost(bool, optional, tag = "12")]
    pub support_fbid_bot_chat_history: Option<bool>,
    #[prost(bool, optional, tag = "14")]
    pub support_message_association: Option<bool>,
    #[prost(bool, optional, tag = "15")]
    pub support_group_history: Option<bool>,
    #[prost(bool, optional, tag = "24")]
    pub support_inline_contacts: Option<bool>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct DeviceProps {
    #[prost(string, optional, tag = "1")]
    pub os: Option<String>,
    #[prost(message, optional, tag = "2")]
    pub version: Option<AppVersion>,
    #[prost(int32, optional, tag = "3")]
    pub platform_type: Option<i32>,
    #[prost(bool, optional, tag = "4")]
    pub require_full_sync: Option<bool>,
    #[prost(message, optional, tag = "5")]
    pub history_sync_config: Option<HistorySyncConfig>,
}

// ---------------- signal wire protos (libsignal whisper.proto) ----------------

#[derive(Clone, PartialEq, prost::Message)]
pub struct SigSignalMessage {
    #[prost(bytes = "vec", optional, tag = "1")]
    pub ratchet_key: Option<Vec<u8>>,
    #[prost(uint32, optional, tag = "2")]
    pub counter: Option<u32>,
    #[prost(uint32, optional, tag = "3")]
    pub previous_counter: Option<u32>,
    #[prost(bytes = "vec", optional, tag = "4")]
    pub ciphertext: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct SigPreKeyMessage {
    #[prost(uint32, optional, tag = "1")]
    pub pre_key_id: Option<u32>,
    #[prost(bytes = "vec", optional, tag = "2")]
    pub base_key: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub identity_key: Option<Vec<u8>>,
    /// full serialized WhisperMessage (version||proto||mac)
    #[prost(bytes = "vec", optional, tag = "4")]
    pub message: Option<Vec<u8>>,
    #[prost(uint32, optional, tag = "5")]
    pub registration_id: Option<u32>,
    #[prost(uint32, optional, tag = "6")]
    pub signed_pre_key_id: Option<u32>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct SigSenderKeyMessage {
    #[prost(uint32, optional, tag = "1")]
    pub id: Option<u32>,
    #[prost(uint32, optional, tag = "2")]
    pub iteration: Option<u32>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub ciphertext: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct SenderKeyEnvelope {
    #[prost(string, optional, tag = "1")]
    pub group_id: Option<String>,
    #[prost(bytes = "vec", optional, tag = "2")]
    pub distribution: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct SigSenderKeyDistribution {
    #[prost(uint32, optional, tag = "1")]
    pub id: Option<u32>,
    #[prost(uint32, optional, tag = "2")]
    pub iteration: Option<u32>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub chain_key: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "4")]
    pub signing_key: Option<Vec<u8>>,
}

// ---------------- WA e2e message layer (WAWebProtobufsE2E) ----------------

#[derive(Clone, PartialEq, prost::Message)]
pub struct MessageKey {
    #[prost(string, optional, tag = "1")]
    pub remote_jid: Option<String>,
    #[prost(bool, optional, tag = "2")]
    pub from_me: Option<bool>,
    #[prost(string, optional, tag = "3")]
    pub id: Option<String>,
    #[prost(string, optional, tag = "4")]
    pub participant: Option<String>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct UserReceipt {
    #[prost(string, optional, tag = "1")]
    pub user_jid: Option<String>,
    #[prost(uint64, optional, tag = "2")]
    pub receipt_ts: Option<u64>,
    #[prost(uint64, optional, tag = "3")]
    pub read_ts: Option<u64>,
    #[prost(uint64, optional, tag = "4")]
    pub played_ts: Option<u64>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ContextInfo {
    #[prost(string, repeated, tag = "15")]
    pub mentioned_jid: Vec<String>,
    #[prost(uint32, optional, tag = "25")]
    pub expiration: Option<u32>,
    #[prost(string, optional, tag = "1")]
    pub stanza_id: Option<String>,
    #[prost(string, optional, tag = "2")]
    pub participant: Option<String>,
    #[prost(message, optional, tag = "3")]
    pub quoted_message: Option<Box<Message>>,
    #[prost(string, optional, tag = "4")]
    pub remote_jid: Option<String>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ImageMessage {
    #[prost(bool, optional, tag = "25")]
    pub view_once: Option<bool>,
    #[prost(string, optional, tag = "1")]
    pub url: Option<String>,
    #[prost(string, optional, tag = "2")]
    pub mimetype: Option<String>,
    #[prost(string, optional, tag = "3")]
    pub caption: Option<String>,
    #[prost(bytes = "vec", optional, tag = "4")]
    pub file_sha256: Option<Vec<u8>>,
    #[prost(uint64, optional, tag = "5")]
    pub file_length: Option<u64>,
    #[prost(uint32, optional, tag = "6")]
    pub height: Option<u32>,
    #[prost(uint32, optional, tag = "7")]
    pub width: Option<u32>,
    #[prost(bytes = "vec", optional, tag = "8")]
    pub media_key: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "9")]
    pub file_enc_sha256: Option<Vec<u8>>,
    #[prost(string, optional, tag = "11")]
    pub direct_path: Option<String>,
    #[prost(int64, optional, tag = "12")]
    pub media_key_ts: Option<i64>,
    #[prost(bytes = "vec", optional, tag = "16")]
    pub jpeg_thumbnail: Option<Vec<u8>>,
    #[prost(message, optional, tag = "17")]
    pub context_info: Option<Box<ContextInfo>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ExtendedTextMessage {
    #[prost(string, optional, tag = "1")]
    pub text: Option<String>,
    #[prost(string, optional, tag = "6")]
    pub title: Option<String>,
    #[prost(bytes = "vec", optional, tag = "16")]
    pub jpeg_thumbnail: Option<Vec<u8>>,
    #[prost(message, optional, tag = "17")]
    pub context_info: Option<Box<ContextInfo>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct DocumentMessage {
    #[prost(string, optional, tag = "1")]
    pub url: Option<String>,
    #[prost(string, optional, tag = "2")]
    pub mimetype: Option<String>,
    #[prost(string, optional, tag = "3")]
    pub title: Option<String>,
    #[prost(bytes = "vec", optional, tag = "4")]
    pub file_sha256: Option<Vec<u8>>,
    #[prost(uint64, optional, tag = "5")]
    pub file_length: Option<u64>,
    #[prost(uint32, optional, tag = "6")]
    pub page_count: Option<u32>,
    #[prost(bytes = "vec", optional, tag = "7")]
    pub media_key: Option<Vec<u8>>,
    #[prost(string, optional, tag = "8")]
    pub file_name: Option<String>,
    #[prost(bytes = "vec", optional, tag = "9")]
    pub file_enc_sha256: Option<Vec<u8>>,
    #[prost(string, optional, tag = "10")]
    pub direct_path: Option<String>,
    #[prost(bytes = "vec", optional, tag = "16")]
    pub jpeg_thumbnail: Option<Vec<u8>>,
    #[prost(message, optional, tag = "17")]
    pub context_info: Option<Box<ContextInfo>>,
    #[prost(string, optional, tag = "20")]
    pub caption: Option<String>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct AudioMessage {
    #[prost(string, optional, tag = "1")]
    pub url: Option<String>,
    #[prost(string, optional, tag = "2")]
    pub mimetype: Option<String>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub file_sha256: Option<Vec<u8>>,
    #[prost(uint64, optional, tag = "4")]
    pub file_length: Option<u64>,
    #[prost(uint32, optional, tag = "5")]
    pub seconds: Option<u32>,
    #[prost(bool, optional, tag = "6")]
    pub ptt: Option<bool>,
    #[prost(bytes = "vec", optional, tag = "7")]
    pub media_key: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "8")]
    pub file_enc_sha256: Option<Vec<u8>>,
    #[prost(string, optional, tag = "9")]
    pub direct_path: Option<String>,
    #[prost(int64, optional, tag = "10")]
    pub media_key_ts: Option<i64>,
    #[prost(message, optional, tag = "17")]
    pub context_info: Option<Box<ContextInfo>>,
    #[prost(bool, optional, tag = "21")]
    pub view_once: Option<bool>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct VideoMessage {
    #[prost(string, optional, tag = "1")]
    pub url: Option<String>,
    #[prost(string, optional, tag = "2")]
    pub mimetype: Option<String>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub file_sha256: Option<Vec<u8>>,
    #[prost(uint64, optional, tag = "4")]
    pub file_length: Option<u64>,
    #[prost(uint32, optional, tag = "5")]
    pub seconds: Option<u32>,
    #[prost(bytes = "vec", optional, tag = "6")]
    pub media_key: Option<Vec<u8>>,
    #[prost(string, optional, tag = "7")]
    pub caption: Option<String>,
    #[prost(uint32, optional, tag = "9")]
    pub height: Option<u32>,
    #[prost(uint32, optional, tag = "10")]
    pub width: Option<u32>,
    #[prost(bytes = "vec", optional, tag = "11")]
    pub file_enc_sha256: Option<Vec<u8>>,
    #[prost(string, optional, tag = "13")]
    pub direct_path: Option<String>,
    #[prost(int64, optional, tag = "14")]
    pub media_key_ts: Option<i64>,
    #[prost(bytes = "vec", optional, tag = "16")]
    pub jpeg_thumbnail: Option<Vec<u8>>,
    #[prost(message, optional, tag = "17")]
    pub context_info: Option<Box<ContextInfo>>,
    #[prost(bytes = "vec", optional, tag = "18")]
    pub streaming_sidecar: Option<Vec<u8>>,
    #[prost(bool, optional, tag = "20")]
    pub view_once: Option<bool>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct StickerMessage {
    #[prost(message, optional, tag = "17")]
    pub context_info: Option<Box<ContextInfo>>,
    #[prost(string, optional, tag = "1")]
    pub url: Option<String>,
    #[prost(bytes = "vec", optional, tag = "2")]
    pub file_sha256: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub file_enc_sha256: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "4")]
    pub media_key: Option<Vec<u8>>,
    #[prost(string, optional, tag = "5")]
    pub mimetype: Option<String>,
    #[prost(uint32, optional, tag = "6")]
    pub height: Option<u32>,
    #[prost(uint32, optional, tag = "7")]
    pub width: Option<u32>,
    #[prost(string, optional, tag = "8")]
    pub direct_path: Option<String>,
    #[prost(uint64, optional, tag = "9")]
    pub file_length: Option<u64>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct CallMessage {
    #[prost(bytes = "vec", optional, tag = "1")]
    pub call_key: Option<Vec<u8>>,
    #[prost(uint32, optional, tag = "2")]
    pub call_context: Option<u32>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct HistorySyncNotification {
    #[prost(bytes = "vec", optional, tag = "1")]
    pub file_sha256: Option<Vec<u8>>,
    #[prost(uint64, optional, tag = "2")]
    pub file_length: Option<u64>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub media_key: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "4")]
    pub file_enc_sha256: Option<Vec<u8>>,
    #[prost(string, optional, tag = "5")]
    pub direct_path: Option<String>,
    #[prost(uint32, optional, tag = "6")]
    pub sync_type: Option<u32>,
    #[prost(uint32, optional, tag = "7")]
    pub chunk_order: Option<u32>,
    #[prost(string, optional, tag = "8")]
    pub original_message_id: Option<String>,
    #[prost(uint32, optional, tag = "9")]
    pub progress: Option<u32>,
    /// Field 11 — the phone may inline the FIRST bootstrap chunk directly
    /// in the protocol message (we advertise inline_initial_payload_in_e2ee_msg).
    /// whatsmeow consumes this payload straight as the zlib stream, no CDN
    /// roundtrip. Missing this field is one of the ways a device links but
    /// "No chats yet" forever: the first (and often only) chunk never lands.
    #[prost(bytes = "vec", optional, tag = "11")]
    pub initial_hist_bootstrap_inline_payload: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ProtocolMessage {
    #[prost(bytes = "vec", optional, tag = "17")]
    pub peer_response: Option<Vec<u8>>,
    #[prost(message, optional, tag = "1")]
    pub key: Option<MessageKey>,
    #[prost(uint32, optional, tag = "2")]
    pub ptype: Option<u32>,
    #[prost(uint32, optional, tag = "4")]
    pub ephemeral_expiration: Option<u32>,
    #[prost(message, optional, tag = "6")]
    pub history_sync_notification: Option<HistorySyncNotification>,
    #[prost(message, optional, tag = "14")]
    pub edited_message: Option<Box<Message>>,
    #[prost(int64, optional, tag = "15")]
    pub timestamp_ms: Option<i64>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct DeviceSentMessage {
    #[prost(string, optional, tag = "1")]
    pub destination_jid: Option<String>,
    #[prost(message, optional, tag = "2")]
    pub message: Option<Box<Message>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ReactionMessage {
    #[prost(message, optional, tag = "1")]
    pub key: Option<MessageKey>,
    #[prost(string, optional, tag = "2")]
    pub text: Option<String>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub grouping_key: Option<Vec<u8>>,
    #[prost(int64, optional, tag = "4")]
    pub timestamp_ms: Option<i64>,
}

/// FutureProofMessage wrapper (viewOnce/edited/ephemeral ride inside).
#[derive(Clone, PartialEq, prost::Message)]
pub struct FutureProofMessage {
    #[prost(message, optional, tag = "1")]
    pub message: Option<Box<Message>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct Message {
    #[prost(string, optional, tag = "1")]
    pub conversation: Option<String>,
    #[prost(message, optional, tag = "2")]
    pub sender_key_distribution_message: Option<SenderKeyEnvelope>,
    #[prost(message, optional, tag = "3")]
    pub image_message: Option<ImageMessage>,
    #[prost(message, optional, tag = "4")]
    pub contact_message: Option<ContactMessage>,
    #[prost(message, optional, tag = "5")]
    pub location_message: Option<LocationMessage>,
    #[prost(message, optional, tag = "6")]
    pub extended_text_message: Option<ExtendedTextMessage>,
    #[prost(message, optional, tag = "7")]
    pub document_message: Option<DocumentMessage>,
    #[prost(message, optional, tag = "8")]
    pub audio_message: Option<AudioMessage>,
    #[prost(message, optional, tag = "9")]
    pub video_message: Option<VideoMessage>,
    #[prost(message, optional, tag = "10")]
    pub call_message: Option<CallMessage>,
    #[prost(message, optional, tag = "12")]
    pub protocol_message: Option<ProtocolMessage>,
    #[prost(message, optional, tag = "26")]
    pub sticker_message: Option<StickerMessage>,
    #[prost(message, optional, tag = "31")]
    pub device_sent_message: Option<DeviceSentMessage>,
    #[prost(message, optional, tag = "37")]
    pub view_once_message: Option<FutureProofMessage>,
    #[prost(message, optional, tag = "40")]
    pub ephemeral_message: Option<FutureProofMessage>,
    #[prost(message, optional, tag = "46")]
    pub reaction_message: Option<ReactionMessage>,
    #[prost(message, optional, tag = "53")]
    pub document_with_caption_message: Option<FutureProofMessage>,
    #[prost(message, optional, tag = "55")]
    pub view_once_message_v2: Option<FutureProofMessage>,
    #[prost(message, optional, tag = "59")]
    pub view_once_message_v2_extension: Option<FutureProofMessage>,
    #[prost(message, optional, tag = "58")]
    pub edited_message: Option<FutureProofMessage>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ContactMessage {
    #[prost(string, optional, tag = "1")]
    pub display_name: Option<String>,
    #[prost(string, optional, tag = "2")]
    pub vcard: Option<String>,
    #[prost(message, optional, tag = "18")]
    pub context_info: Option<Box<ContextInfo>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct LocationMessage {
    #[prost(double, optional, tag = "1")]
    pub lat: Option<f64>,
    #[prost(double, optional, tag = "2")]
    pub lon: Option<f64>,
    #[prost(string, optional, tag = "3")]
    pub name: Option<String>,
    #[prost(message, optional, tag = "18")]
    pub context_info: Option<ContextInfo>,
}

/// History envelope. Live encrypted stanzas carry the inner Message only.
#[derive(Clone, PartialEq, prost::Message)]
pub struct WebMessageInfo {
    #[prost(message, optional, tag = "1")]
    pub key: Option<MessageKey>,
    #[prost(message, optional, tag = "2")]
    pub message: Option<Message>,
    #[prost(uint64, optional, tag = "3")]
    pub message_timestamp: Option<u64>,
    #[prost(uint32, optional, tag = "4")]
    pub status: Option<u32>,
    #[prost(string, optional, tag = "5")]
    pub participant: Option<String>,
    #[prost(uint64, optional, tag = "6")]
    pub message_c2s_timestamp: Option<u64>,
    #[prost(string, optional, tag = "19")]
    pub push_name: Option<String>,
    #[prost(uint32, optional, tag = "24")]
    pub message_stub_type: Option<u32>,
    #[prost(string, repeated, tag = "26")]
    pub message_stub_parameters: Vec<String>,
    #[prost(uint32, optional, tag = "33")]
    pub ephemeral_duration: Option<u32>,
    #[prost(message, repeated, tag = "40")]
    pub user_receipt: Vec<UserReceipt>,
}

// ---------------- history sync layer ----------------

#[derive(Clone, PartialEq, prost::Message)]
pub struct HistorySyncMsg {
    #[prost(message, optional, tag = "1")]
    pub message: Option<WebMessageInfo>,
    #[prost(uint64, optional, tag = "2")]
    pub msg_order_id: Option<u64>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct HistorySyncConversation {
    #[prost(string, optional, tag = "1")]
    pub id: Option<String>,
    #[prost(message, repeated, tag = "2")]
    pub messages: Vec<HistorySyncMsg>,
    #[prost(uint32, optional, tag = "6")]
    pub unread_count: Option<u32>,
    #[prost(bool, optional, tag = "8")]
    pub end_of_history_transfer: Option<bool>,
    #[prost(uint32, optional, tag = "9")]
    pub ephemeral_expiration: Option<u32>,
    #[prost(uint64, optional, tag = "12")]
    pub conversation_timestamp: Option<u64>,
    #[prost(string, optional, tag = "13")]
    pub name: Option<String>,
    #[prost(bool, optional, tag = "16")]
    pub archived: Option<bool>,
    #[prost(bytes = "vec", optional, tag = "21")]
    pub tc_token: Option<Vec<u8>>,
    #[prost(uint64, optional, tag = "22")]
    pub tc_token_timestamp: Option<u64>,
    #[prost(uint32, optional, tag = "24")]
    pub pinned: Option<u32>,
    #[prost(string, optional, tag = "38")]
    pub display_name: Option<String>,
    #[prost(string, optional, tag = "39")]
    pub pn_jid: Option<String>,
    #[prost(string, optional, tag = "42")]
    pub lid_jid: Option<String>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct Pushname {
    #[prost(string, optional, tag = "1")]
    pub user_jid: Option<String>,
    #[prost(string, optional, tag = "2")]
    pub pushname: Option<String>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct PhoneMapping {
    #[prost(string, optional, tag = "1")]
    pub pn_jid: Option<String>,
    #[prost(string, optional, tag = "2")]
    pub lid_jid: Option<String>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct InlineContact {
    #[prost(string, optional, tag = "1")]
    pub pn_jid: Option<String>,
    #[prost(string, optional, tag = "2")]
    pub lid_jid: Option<String>,
    #[prost(string, optional, tag = "3")]
    pub full_name: Option<String>,
    #[prost(string, optional, tag = "4")]
    pub first_name: Option<String>,
    #[prost(string, optional, tag = "5")]
    pub username: Option<String>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct StickerMetadata {
    #[prost(bytes = "vec", optional, tag = "2")]
    pub file_sha256: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "4")]
    pub media_key: Option<Vec<u8>>,
    #[prost(string, optional, tag = "5")]
    pub mimetype: Option<String>,
    #[prost(string, optional, tag = "8")]
    pub direct_path: Option<String>,
    #[prost(uint64, optional, tag = "9")]
    pub file_length: Option<u64>,
    #[prost(int64, optional, tag = "11")]
    pub sent_at: Option<i64>,
    #[prost(bool, optional, tag = "12")]
    pub is_lottie: Option<bool>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct HistorySync {
    #[prost(uint32, optional, tag = "1")]
    pub sync_type: Option<u32>,
    #[prost(message, repeated, tag = "2")]
    pub conversations: Vec<HistorySyncConversation>,
    #[prost(message, repeated, tag = "3")]
    pub status_v3_messages: Vec<WebMessageInfo>,
    #[prost(uint32, optional, tag = "5")]
    pub chunk_order: Option<u32>,
    #[prost(uint32, optional, tag = "6")]
    pub progress: Option<u32>,
    #[prost(message, repeated, tag = "7")]
    pub pushnames: Vec<Pushname>,
    #[prost(message, repeated, tag = "15")]
    pub phone_mappings: Vec<PhoneMapping>,
    #[prost(message, repeated, tag = "11")]
    pub recent_stickers: Vec<StickerMetadata>,
    #[prost(message, repeated, tag = "20")]
    pub inline_contacts: Vec<InlineContact>,
    #[prost(message, repeated, tag = "22")]
    pub favorite_stickers: Vec<StickerMetadata>,
}

// ---------------- binary node ----------------

/// WhatsApp "binary node" tree (list/attrs semantics) — the stanza layer.
#[derive(Clone, Debug, PartialEq)]
pub struct Node {
    pub tag: String,
    pub attrs: Vec<(String, String)>,
    pub content: NodeContent,
}

#[derive(Clone, Debug, PartialEq)]
pub enum NodeContent {
    None,
    /// Text content — token/packed/jid encoded like Baileys' JS strings.
    Str(String),
    Bytes(Vec<u8>),
    Children(Vec<Node>),
}

impl Node {
    pub fn new(tag: &str, attrs: Vec<(&str, &str)>) -> Self {
        Node {
            tag: tag.to_string(),
            attrs: attrs
                .into_iter()
                .map(|(k, v)| (k.to_string(), v.to_string()))
                .collect(),
            content: NodeContent::None,
        }
    }

    /// Compact one-line attr summary for diagnostics.
    pub fn attr_str_summary(&self) -> String {
        self.attrs
            .iter()
            .map(|(k, v)| format!("{k}={v}", ))
            .collect::<Vec<_>>()
            .join(" ")
    }

    /// Compact one-line child-tag summary for diagnostics.
    pub fn child_tags_summary(&self) -> String {
        match &self.content {
            NodeContent::None => "-".into(),
            NodeContent::Str(v) => format!("{}ch", v.len()),
            NodeContent::Bytes(b) => format!("{}B", b.len()),
            NodeContent::Children(c) => c
                .iter()
                .map(|n| n.tag.as_str())
                .collect::<Vec<_>>()
                .join(","),
        }
    }

    pub fn attr(&self, key: &str) -> Option<&str> {
        self.attrs
            .iter()
            .find(|(k, _)| k == key)
            .map(|(_, v)| v.as_str())
    }

    /// First child with the given tag, if any.
    pub fn child(&self, tag: &str) -> Option<&Node> {
        match &self.content {
            NodeContent::Children(c) => c.iter().find(|n| n.tag == tag),
            _ => None,
        }
    }

    pub fn children(&self) -> &[Node] {
        match &self.content {
            NodeContent::Children(c) => c,
            _ => &[],
        }
    }

    /// Byte content, if any.
    pub fn bytes(&self) -> Option<&[u8]> {
        match &self.content {
            NodeContent::Bytes(b) => Some(b),
            _ => None,
        }
    }

    /// Naive human-readable dump for logs / debugging.
    pub fn dump(&self, depth: usize) -> String {
        let pad = "  ".repeat(depth);
        let attrs = self
            .attrs
            .iter()
            .map(|(k, v)| format!("{k}=\"{v}\""))
            .collect::<Vec<_>>()
            .join(" ");
        let head = format!("{pad}<{} {attrs}>", self.tag);
        match &self.content {
            NodeContent::None => head,
            NodeContent::Str(v) => format!("{head} {v}"),
            NodeContent::Bytes(b) => format!("{head} [{} bytes]", b.len()),
            NodeContent::Children(children) => {
                let mut s = head;
                for c in children {
                    s.push('\n');
                    s.push_str(&c.dump(depth + 1));
                }
                s
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use prost::Message;

    #[test]
    fn handshake_message_roundtrip() {
        let msg = HandshakeMessage {
            client_hello: Some(ClientHello {
                ephemeral: Some(vec![1u8; 32]),
            }),
            ..Default::default()
        };
        let mut buf = Vec::new();
        msg.encode(&mut buf).unwrap();
        let back = HandshakeMessage::decode(buf.as_slice()).unwrap();
        assert_eq!(back.client_hello.unwrap().ephemeral.unwrap(), vec![1u8; 32]);
    }

    #[test]
    fn client_payload_registration_shape() {
        let payload = ClientPayload {
            connect_type: Some(ConnectType::WifiUnknown as i32),
            connect_reason: Some(ConnectReason::UserActivated as i32),
            user_agent: Some(UserAgent {
                platform: Some(UaPlatform::Web as i32),
                app_version: Some(AppVersion {
                    primary: Some(2),
                    secondary: Some(3000),
                    tertiary: Some(1057620564),
                }),
                os_version: Some("0.1".into()),
                device: Some("Desktop".into()),
                os_build_number: Some("0.1".into()),
                release_channel: Some(0),
                locale_language_iso6391: Some("en".into()),
                locale_country_iso31661_alpha2: Some("US".into()),
                mcc: Some("000".into()),
                mnc: Some("000".into()),
            }),
            web_info: Some(WebInfo {
                web_sub_platform: Some(WebSubPlatform::WebBrowser as i32),
            }),
            device_pairing_data: Some(DevicePairingRegistrationData {
                e_regid: Some(vec![0, 1, 2, 3]),
                e_keytype: Some(vec![5]),
                e_ident: Some(vec![9u8; 32]),
                e_skey_id: Some(vec![0, 0, 1]),
                e_skey_val: Some(vec![8u8; 32]),
                e_skey_sig: Some(vec![7u8; 64]),
                build_hash: Some(vec![1u8; 16]),
                device_props: Some(vec![2u8; 10]),
            }),
            ..Default::default()
        };
        let mut buf = Vec::new();
        payload.encode(&mut buf).unwrap();
        assert!(buf.len() > 50);
        let back = ClientPayload::decode(buf.as_slice()).unwrap();
        assert_eq!(
            back.device_pairing_data.unwrap().e_regid.unwrap(),
            vec![0, 1, 2, 3]
        );
    }
}
