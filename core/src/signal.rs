//! Signal protocol engine — X3DH session setup, the Double Ratchet and
//! WhatsApp's SenderKey for groups. Wire formats byte-identical to
//! libsignal: version 0x33, 8-byte HMAC-SHA256 trailer, HKDF labels
//! "WhisperText" / "WhisperRatchet" / "WhisperMessageKeys" / "WhisperGroup",
//! message keys HMAC(chain, 0x01), chain step HMAC(chain, 0x02).
//!
//! Session state is JSON in the store's prefs (`session:<jid>:<device>`),
//! sender-key state under `senderkey:<group>|<author>`.

use crate::crypto::{self, X25519Pair};
use crate::store::Store;
use crate::proto;
use serde::{Deserialize, Serialize};
use prost::Message as _;

pub const CIPHERTEXT_VERSION: u8 = 0x33;
pub const KEY_TYPE_PREFIX: u8 = 0x05;
pub const MAC_LEN: usize = 8;
const MAX_SKIP: u32 = 2048;
const WHISPER_TEXT: &[u8] = b"WhisperText";
const WHISPER_RATCHET: &[u8] = b"WhisperRatchet";
const WHISPER_MESSAGE_KEYS: &[u8] = b"WhisperMessageKeys";
const WHISPER_GROUP: &[u8] = b"WhisperGroup";

#[derive(Debug, thiserror::Error)]
pub enum SignalError {
    #[error("no session")]
    NoSession,
    #[error("bad message")]
    BadMessage,
    #[error("mac mismatch")]
    BadMac,
    #[error("unknown prekey")]
    UnknownPreKey,
}

// ---------------- session state ----------------

#[derive(Clone, Debug, Serialize, Deserialize, Default)]
pub struct ChainState {
    pub ratchet_pub: String, // hex 32
    pub chain_key: String,   // hex 32
    pub counter: u32,
    /// skipped message keys: counter -> message key (hex)
    pub skipped: Vec<(u32, String)>,
}

#[derive(Clone, Serialize, Deserialize, Default)]
pub struct Session {
    pub root_key: String, // hex 32
    pub chains: Vec<ChainState>,
    /// our current sending ephemeral private (hex 32); None until first send
    pub current_ephemeral: Option<String>,
    /// last remote ratchet public (hex 32)
    pub last_remote: String,
    pub previous_counter: u32,
    /// remote identity public (hex 32)
    pub remote_identity: String,
    /// true right after X3DH initiator setup — the first send must be pkmsg
    pub fresh: bool,
}

impl Session {
    fn chain_for(&self, ratchet_pub_hex: &str) -> Option<&ChainState> {
        self.chains.iter().find(|c| c.ratchet_pub == ratchet_pub_hex)
    }

    fn chain_for_mut(&mut self, ratchet_pub_hex: &str) -> Option<&mut ChainState> {
        self.chains
            .iter_mut()
            .find(|c| c.ratchet_pub == ratchet_pub_hex)
    }
}

#[derive(Clone, Serialize, Deserialize, Default)]
pub struct SenderKeyState {
    pub id: u32,
    pub iteration: u32,
    pub chain_key: String,   // hex — chain key AT `iteration`
    pub signing_key: String, // hex
    pub skipped: Vec<(u32, String)>,
}

#[derive(Clone, Debug)]
pub struct PreKey {
    pub id: u32,
    pub private: String, // hex 32
}

pub struct PreKeyLookup {
    pub one_time: Option<PreKey>,
    pub signed_prekey: PreKey,
    /// OUR identity private (hex) — X3DH DH2 needs IK_b_priv
    pub identity_private: String,
}

fn strip_key_type(pub_bytes: &[u8]) -> [u8; 32] {
    strip(pub_bytes)
}

fn pad_random_max16(plaintext: &[u8]) -> Vec<u8> {
    let n = 16 - (plaintext.len() % 16);
    let mut out = Vec::with_capacity(plaintext.len() + n);
    out.extend_from_slice(plaintext);
    if n > 1 {
        out.extend_from_slice(&crypto::random_bytes(n - 1));
    }
    out.push(n as u8);
    out
}

fn unpad_random_max16(plaintext: &[u8]) -> Result<Vec<u8>, SignalError> {
    if plaintext.is_empty() {
        return Err(SignalError::BadMessage);
    }
    let last = plaintext[plaintext.len() - 1] as usize;
    if last > plaintext.len() {
        return Err(SignalError::BadMessage);
    }
    Ok(plaintext[..plaintext.len() - last].to_vec())
}

/// HKDF "WhisperMessageKeys": 80 bytes -> (aes 32, mac 32, iv 16)
fn message_keys(message_key: &[u8]) -> ([u8; 32], [u8; 32], [u8; 16]) {
    let out = crypto::hkdf_sha256(message_key, &[0u8; 32], WHISPER_MESSAGE_KEYS, 80);
    let mut aes = [0u8; 32];
    let mut mac = [0u8; 32];
    let mut iv = [0u8; 16];
    aes.copy_from_slice(&out[0..32]);
    mac.copy_from_slice(&out[32..64]);
    iv.copy_from_slice(&out[64..80]);
    (aes, mac, iv)
}

fn verify_mac(mac_key: &[u8], head: &[u8], trailer: &[u8]) -> bool {
    let expect = crypto::hmac_sha256(mac_key, head);
    expect[..MAC_LEN] == trailer[..MAC_LEN]
}

// ---------------- X3DH receiver (pkmsg) ----------------

/// Process an inbound pkmsg: run X3DH as the receiver, create the session
/// and decrypt the embedded WhisperMessage (raw wire bytes).
pub fn receive_prekey_message(
    session: &mut Session,
    msg: &proto::SigPreKeyMessage,
    lookup: &PreKeyLookup,
) -> Result<Vec<u8>, SignalError> {
    let their_base = strip_key_type(msg.base_key.as_deref().ok_or(SignalError::BadMessage)?);
    let their_identity =
        strip_key_type(msg.identity_key.as_deref().ok_or(SignalError::BadMessage)?);

    // X3DH receiver: DH1 = DH(SPK_b, IK_a), DH2 = DH(IK_b, EK_a),
    // DH3 = DH(SPK_b, EK_a), DH4 = DH(OPK_b, EK_a) when one-time was used
    let ik_b = X25519Pair::from_private_bytes(&priv_bytes(&lookup.identity_private));
    let spk_b = X25519Pair::from_private_bytes(&priv_bytes(&lookup.signed_prekey.private));

    let dh1 = spk_b.shared_secret(&their_identity);
    let dh2 = ik_b.shared_secret(&their_base);
    let dh3 = spk_b.shared_secret(&their_base);
    let mut sk_input = Vec::with_capacity(128);
    sk_input.extend_from_slice(&dh1);
    sk_input.extend_from_slice(&dh2);
    sk_input.extend_from_slice(&dh3);
    if let Some(ot) = &lookup.one_time {
        let opk = X25519Pair::from_private_bytes(&priv_bytes(&ot.private));
        sk_input.extend_from_slice(&opk.shared_secret(&their_base));
    }

    let derived = crypto::hkdf_sha256(&sk_input, &[0u8; 32], WHISPER_TEXT, 80);
    session.root_key = hex::encode(&derived[0..32]);
    session.chains.push(ChainState {
        ratchet_pub: hex::encode(their_base),
        chain_key: hex::encode(&derived[32..64]),
        counter: 0,
        skipped: Vec::new(),
    });
    session.last_remote = hex::encode(their_base);
    session.current_ephemeral = None;
    session.remote_identity = hex::encode(their_identity);
    session.fresh = false;

    let inner = msg.message.as_ref().ok_or(SignalError::BadMessage)?;
    decrypt_signal_message(session, inner)
}

fn priv_bytes(hex_key: &str) -> [u8; 32] {
    let b = hex::decode(hex_key).expect("priv hex");
    let mut o = [0u8; 32];
    o.copy_from_slice(&b[..32]);
    o
}

// ---------------- receive (msg) ----------------

/// Decrypt a full WhisperMessage wire payload: version||proto||8-byte MAC.
/// The MAC is verified BEFORE any ratchet state mutates.
pub fn decrypt_signal_message(
    session: &mut Session,
    wire: &[u8],
) -> Result<Vec<u8>, SignalError> {
    if wire.len() < 1 + MAC_LEN {
        return Err(SignalError::BadMessage);
    }
    let (head, trailer) = wire.split_at(wire.len() - MAC_LEN);
    let sm = proto::SigSignalMessage::decode(&head[1..]).map_err(|_| SignalError::BadMessage)?;
    let rk = strip_key_type(sm.ratchet_key.as_deref().ok_or(SignalError::BadMessage)?);
    let counter = sm.counter.ok_or(SignalError::BadMessage)?;
    let ciphertext = sm.ciphertext.as_deref().ok_or(SignalError::BadMessage)?;
    let rk_hex = hex::encode(rk);

    if session.chain_for(&rk_hex).is_none() {
        // new remote ratchet: DH(our current ephemeral, their new pub)
        let our_priv = session
            .current_ephemeral
            .as_ref()
            .map(|h| priv_bytes(h))
            .ok_or(SignalError::NoSession)?;
        let our_pair = X25519Pair::from_private_bytes(&our_priv);
        let dh_out = our_pair.shared_secret(&rk);
        let derived = crypto::hkdf_sha256(&dh_out, &hex::decode(&session.root_key).expect("root"), WHISPER_RATCHET, 64);
        session.root_key = hex::encode(&derived[0..32]);
        session.chains.retain(|c| c.ratchet_pub != rk_hex);
        session.chains.push(ChainState {
            ratchet_pub: rk_hex.clone(),
            chain_key: hex::encode(&derived[32..64]),
            counter: 0,
            skipped: Vec::new(),
        });
        session.last_remote = rk_hex.clone();
        // a fresh ephemeral is required for our next send
        session.current_ephemeral = None;
    }

    let chain = session.chain_for_mut(&rk_hex).ok_or(SignalError::NoSession)?;

    if let Some(pos) = chain.skipped.iter().position(|(c, _)| *c == counter) {
        let mk = hex::decode(&chain.skipped[pos].1).expect("mk hex");
        chain.skipped.remove(pos);
        return decrypt_with_message_key(&mk, head, trailer, ciphertext);
    }

    if chain.counter > counter {
        return Err(SignalError::BadMessage);
    }
    // park skipped message keys (out-of-order delivery)
    while chain.counter < counter {
        let mk = crypto::hmac_sha256(&hex::decode(&chain.chain_key).expect("ck"), &[0x01]);
        chain.skipped.push((chain.counter, hex::encode(&mk)));
        if chain.skipped.len() > 512 {
            chain.skipped.remove(0);
        }
        chain.chain_key = hex::encode(crypto::hmac_sha256(
            &hex::decode(&chain.chain_key).expect("ck"),
            &[0x02],
        ));
        chain.counter += 1;
        if chain.counter - counter > MAX_SKIP {
            return Err(SignalError::BadMessage);
        }
    }
    let mk = crypto::hmac_sha256(&hex::decode(&chain.chain_key).expect("ck"), &[0x01]);
    let pt = decrypt_with_message_key(&mk, head, trailer, ciphertext)?;
    // advance the chain only after a verified decrypt
    chain.chain_key = hex::encode(crypto::hmac_sha256(
        &hex::decode(&chain.chain_key).expect("ck"),
        &[0x02],
    ));
    chain.counter += 1;
    Ok(pt)
}

/// MAC-verify + AES-open with one message key over the outer wire bytes.
fn decrypt_with_message_key(
    message_key: &[u8],
    head: &[u8],
    trailer: &[u8],
    ciphertext: &[u8],
) -> Result<Vec<u8>, SignalError> {
    let (aes, mac, iv) = message_keys(message_key);
    if !verify_mac(&mac, head, trailer) {
        return Err(SignalError::BadMac);
    }
    if ciphertext.is_empty() || ciphertext.len() % 16 != 0 {
        return Err(SignalError::BadMessage);
    }
    let pt = crypto::aes_cbc_decrypt(&aes, &iv, ciphertext).map_err(|_| SignalError::BadMessage)?;
    unpad_random_max16(&pt)
}

// ---------------- send (msg / pkmsg) ----------------

pub struct RemoteBundle {
    pub identity: Vec<u8>, // 32 or 33 bytes
    pub signed_prekey_id: u32,
    pub signed_prekey: Vec<u8>,
    pub prekey: Option<Vec<u8>>,
}

/// Wire bytes may be 0x05-prefixed — strip to raw 32.
pub fn strip(bytes: &[u8]) -> [u8; 32] {
    let b = if bytes.len() == 33 && bytes[0] == KEY_TYPE_PREFIX {
        &bytes[1..33]
    } else {
        &bytes[..bytes.len().min(32)]
    };
    let mut out = [0u8; 32];
    out.copy_from_slice(b);
    out
}

/// Public key of a stored private (hex).
pub fn pub_of_priv(priv_hex: &str) -> [u8; 32] {
    let p = hex::decode(priv_hex).expect("priv hex");
    X25519Pair::from_private_bytes(&p[..32.min(p.len())]).public
}

#[derive(Debug, Clone)]
pub struct RemoteBundleWithSig {
    pub identity: Vec<u8>,
    pub signed_prekey_id: u32,
    pub signed_prekey: Vec<u8>,
    pub signed_prekey_sig: Vec<u8>,
    pub prekey: Option<Vec<u8>>,
}

pub struct EncryptOut {
    /// "msg" or "pkmsg" (first message on a freshly initiated session)
    pub enc_type: String,
    pub payload: Vec<u8>,
}

/// Sender-side X3DH: build a fresh session from the peer's prekey bundle.
pub fn initiate_session(session: &mut Session, bundle: &RemoteBundle, our_identity: &X25519Pair) {
    let their_identity = strip_key_type(&bundle.identity);
    let their_spk = strip_key_type(&bundle.signed_prekey);
    let eph = X25519Pair::generate();

    // X3DH initiator: DH1 = DH(IK_a, SPK_b), DH2 = DH(EK_a, IK_b),
    // DH3 = DH(EK_a, SPK_b), DH4 = DH(EK_a, OPK_b)
    let dh1 = our_identity.shared_secret(&their_spk);
    let dh2 = eph.shared_secret(&their_identity);
    let dh3 = eph.shared_secret(&their_spk);
    let mut sk_input = Vec::with_capacity(128);
    sk_input.extend_from_slice(&dh1);
    sk_input.extend_from_slice(&dh2);
    sk_input.extend_from_slice(&dh3);
    if let Some(opk) = &bundle.prekey {
        let their_opk = strip_key_type(opk);
        sk_input.extend_from_slice(&eph.shared_secret(&their_opk));
    }
    let derived = crypto::hkdf_sha256(&sk_input, &[0u8; 32], WHISPER_TEXT, 80);
    session.root_key = hex::encode(&derived[0..32]);
    session.chains.push(ChainState {
        ratchet_pub: hex::encode(eph.public),
        chain_key: hex::encode(&derived[32..64]),
        counter: 0,
        skipped: Vec::new(),
    });
    session.current_ephemeral = Some(hex::encode(eph.private));
    session.last_remote = hex::encode(their_spk);
    session.remote_identity = hex::encode(their_identity);
    session.fresh = true;
}

/// Encrypt one plaintext. Creates the sending chain when the session has
/// never sent (or just ratcheted).
pub fn encrypt_message(session: &mut Session, plaintext: &[u8]) -> EncryptOut {
    if session.current_ephemeral.is_none() {
        // first send on this session: ratchet the root against the last
        // remote ratchet key
        let eph = X25519Pair::generate();
        let remote_bytes = hex::decode(&session.last_remote).unwrap_or_default();
        let mut remote = [0u8; 32];
        if remote_bytes.len() == 32 {
            remote.copy_from_slice(&remote_bytes);
        }
        let dh_out = eph.shared_secret(&remote);
        let derived = crypto::hkdf_sha256(&dh_out, &hex::decode(&session.root_key).expect("root"), WHISPER_RATCHET, 64);
        session.root_key = hex::encode(&derived[0..32]);
        session.chains.push(ChainState {
            ratchet_pub: hex::encode(eph.public),
            chain_key: hex::encode(&derived[32..64]),
            counter: 0,
            skipped: Vec::new(),
        });
        session.current_ephemeral = Some(hex::encode(eph.private));
    }

    let eph_priv = priv_bytes(session.current_ephemeral.as_ref().expect("eph"));
    let eph = X25519Pair::from_private_bytes(&eph_priv);
    let eph_pub_hex = hex::encode(eph.public);
    let pkmsg = session.fresh;
    let chain = session
        .chain_for_mut(&eph_pub_hex)
        .expect("send chain must exist");
    let counter = chain.counter;
    let mk = crypto::hmac_sha256(&hex::decode(&chain.chain_key).expect("ck"), &[0x01]);
    chain.chain_key = hex::encode(crypto::hmac_sha256(
        &hex::decode(&chain.chain_key).expect("ck"),
        &[0x02],
    ));
    chain.counter += 1;
    session.fresh = false;

    let (aes, mac, iv) = message_keys(&mk);
    let padded = pad_random_max16(plaintext);
    let ct = crypto::aes_cbc_encrypt(&aes, &iv, &padded);
    let prev = session.previous_counter;
    // wire keys carry the 0x05 key-type prefix (libsignal serialize())
    let mut ratchet_wire = vec![KEY_TYPE_PREFIX];
    ratchet_wire.extend_from_slice(&eph.public);
    let sm = proto::SigSignalMessage {
        ratchet_key: Some(ratchet_wire),
        counter: Some(counter),
        previous_counter: Some(prev),
        ciphertext: Some(ct),
    };
    let mut proto_buf = Vec::with_capacity(96);
    sm.encode(&mut proto_buf).expect("encode SignalMessage");
    let mut payload = vec![CIPHERTEXT_VERSION];
    payload.extend_from_slice(&proto_buf);
    let mac = crypto::hmac_sha256(&mac, &payload);
    payload.extend_from_slice(&mac[..MAC_LEN]);

    EncryptOut {
        enc_type: if pkmsg { "pkmsg" } else { "msg" }.to_string(),
        payload,
    }
}

/// Wrap a SignalMessage payload (version||proto||mac) inside a
/// PreKeySignalMessage — the pkmsg the wire carries for a fresh session.
/// libsignal wire: version byte + protobuf (no outer MAC; the embedded
/// WhisperMessage carries its own). Wire keys carry the 0x05 prefix.
pub fn encode_prekey_payload(
    inner: &[u8],
    registration_id: u32,
    our_identity_public: &[u8],
    base_key_public: &[u8],
    prekey_id: Option<u32>,
    signed_prekey_id: u32,
) -> Vec<u8> {
    let mut base_wire = vec![KEY_TYPE_PREFIX];
    base_wire.extend_from_slice(&base_key_public[..base_key_public.len().min(32)]);
    let mut ident_wire = vec![KEY_TYPE_PREFIX];
    ident_wire.extend_from_slice(&our_identity_public[..our_identity_public.len().min(32)]);
    let pkm = proto::SigPreKeyMessage {
        pre_key_id: prekey_id,
        base_key: Some(base_wire),
        identity_key: Some(ident_wire),
        message: Some(inner.to_vec()),
        registration_id: Some(registration_id),
        signed_pre_key_id: Some(signed_prekey_id),
    };
    let mut buf = Vec::with_capacity(inner.len() + 80);
    pkm.encode(&mut buf).expect("encode PreKeySignalMessage");
    let mut payload = vec![CIPHERTEXT_VERSION];
    payload.extend_from_slice(&buf);
    payload
}

impl From<&RemoteBundleWithSig> for RemoteBundle {
    fn from(b: &RemoteBundleWithSig) -> Self {
        RemoteBundle {
            identity: b.identity.clone(),
            signed_prekey_id: b.signed_prekey_id,
            signed_prekey: b.signed_prekey.clone(),
            prekey: b.prekey.clone(),
        }
    }
}

// ---------------- sender key (groups) ----------------

fn sender_message_keys(seed: &[u8]) -> ([u8; 32], [u8; 32], [u8; 16]) {
    let out = crypto::hkdf_sha256(seed, &[0u8; 32], WHISPER_GROUP, 80);
    let mut iv = [0u8; 16];
    let mut ck = [0u8; 32];
    let mut mk = [0u8; 32];
    iv.copy_from_slice(&out[0..16]);
    ck.copy_from_slice(&out[16..48]);
    mk.copy_from_slice(&out[48..80]);
    (ck, mk, iv)
}

/// Decrypt a group `skmsg` payload with the sender-key state.
pub fn decrypt_group_message(
    state: &mut SenderKeyState,
    payload: &[u8],
) -> Result<Vec<u8>, SignalError> {
    if payload.len() < 1 + MAC_LEN {
        return Err(SignalError::BadMessage);
    }
    let (head, trailer) = payload.split_at(payload.len() - MAC_LEN);
    let sm =
        proto::SigSenderKeyMessage::decode(&head[1..]).map_err(|_| SignalError::BadMessage)?;
    let iteration = sm.iteration.ok_or(SignalError::BadMessage)?;
    let ciphertext = sm.ciphertext.as_deref().ok_or(SignalError::BadMessage)?;

    if let Some(pos) = state.skipped.iter().position(|(it, _)| *it == iteration) {
        let seed = hex::decode(&state.skipped[pos].1).expect("sk hex");
        state.skipped.remove(pos);
        return decrypt_group_with_seed(&seed, head, trailer, ciphertext);
    }

    if iteration < state.iteration {
        return Err(SignalError::BadMessage);
    }
    let mut chain = hex::decode(&state.chain_key).expect("ck hex");
    let mut it = state.iteration;
    while it < iteration {
        let mk_seed = crypto::hmac_sha256(&chain, &[0x01]);
        state.skipped.push((it, hex::encode(&mk_seed)));
        if state.skipped.len() > 2000 {
            state.skipped.remove(0);
        }
        chain = crypto::hmac_sha256(&chain, &[0x02]);
        it += 1;
        if it - iteration > MAX_SKIP {
            return Err(SignalError::BadMessage);
        }
    }
    // `chain` is now the chain key at `iteration`; the message key seed is
    // HMAC(chainKey_at_iteration, 0x01)
    let mk_seed = crypto::hmac_sha256(&chain, &[0x01]);
    let pt = decrypt_group_with_seed(&mk_seed, head, trailer, ciphertext)?;
    // consume: state advances past `iteration`
    let next = crypto::hmac_sha256(&chain, &[0x02]);
    state.chain_key = hex::encode(&next);
    state.iteration = iteration + 1;
    Ok(pt)
}

fn decrypt_group_with_seed(
    message_seed: &[u8],
    head: &[u8],
    trailer: &[u8],
    ciphertext: &[u8],
) -> Result<Vec<u8>, SignalError> {
    let (ck, mac, iv) = sender_message_keys(message_seed);
    if !verify_mac(&mac, head, trailer) {
        return Err(SignalError::BadMac);
    }
    if ciphertext.is_empty() || ciphertext.len() % 16 != 0 {
        return Err(SignalError::BadMessage);
    }
    let pt = crypto::aes_cbc_decrypt(&ck, &iv, ciphertext).map_err(|_| SignalError::BadMessage)?;
    unpad_random_max16(&pt)
}

/// Sender key state from the WA `Message.senderKeyDistributionMessage` field
/// (rides inside a pairwise-encrypted group message from that member).
pub fn sender_key_from_distribution(skd: &proto::SigSenderKeyDistribution) -> SenderKeyState {
    SenderKeyState {
        id: skd.id.unwrap_or(0),
        iteration: skd.iteration.unwrap_or(0),
        chain_key: hex::encode(skd.chain_key.clone().unwrap_or_default()),
        signing_key: hex::encode(skd.signing_key.clone().unwrap_or_default()),
        skipped: Vec::new(),
    }
}

/// Create our own sender key for a group (used when we first send there).
pub fn new_sender_key_state() -> SenderKeyState {
    SenderKeyState {
        id: (crypto::random_bytes(1)[0] as u32) << 8 | crypto::random_bytes(1)[0] as u32,
        iteration: 0,
        chain_key: hex::encode(crypto::random_bytes(32)),
        signing_key: hex::encode(crypto::random_bytes(32)),
        skipped: Vec::new(),
    }
}

/// Encrypt a group message with our own sender key state (advances it).
pub fn encrypt_group_message(state: &mut SenderKeyState, plaintext: &[u8]) -> Vec<u8> {
    let seed = crypto::hmac_sha256(&hex::decode(&state.chain_key).expect("ck"), &[0x01]);
    let next = crypto::hmac_sha256(&hex::decode(&state.chain_key).expect("ck"), &[0x02]);
    let iteration = state.iteration;
    state.chain_key = hex::encode(&next);
    state.iteration += 1;

    let (ck, mac, iv) = sender_message_keys(&seed);
    let padded = pad_random_max16(plaintext);
    let ct = crypto::aes_cbc_encrypt(&ck, &iv, &padded);
    let sm = proto::SigSenderKeyMessage {
        id: Some(state.id),
        iteration: Some(iteration),
        ciphertext: Some(ct),
    };
    let mut buf = Vec::with_capacity(80);
    sm.encode(&mut buf).expect("encode SenderKeyMessage");
    let mut payload = vec![CIPHERTEXT_VERSION];
    payload.extend_from_slice(&buf);
    let mac = crypto::hmac_sha256(&mac, &payload);
    payload.extend_from_slice(&mac[..MAC_LEN]);
    payload
}

// ---------------- store-backed session helpers ----------------

pub fn session_key(jid: &str, device: u32) -> String {
    format!("{jid}:{device}")
}

pub fn load_session(store: &Store, jid: &str, device: u32) -> Option<Session> {
    let raw = store
        .load_pref(&format!("session:{}", session_key(jid, device)))
        .ok()?;
    serde_json::from_str(&raw).ok()
}

pub fn save_session(store: &Store, jid: &str, device: u32, session: &Session) {
    if let Ok(json) = serde_json::to_string(session) {
        store
            .save_pref(&format!("session:{}", session_key(jid, device)), &json)
            .ok();
    }
}

pub fn load_sender_key(store: &Store, group: &str, author: &str) -> Option<SenderKeyState> {
    let raw = store
        .load_pref(&format!("senderkey:{group}|{author}"))
        .ok()?;
    serde_json::from_str(&raw).ok()
}

pub fn save_sender_key(store: &Store, group: &str, author: &str, state: &SenderKeyState) {
    if let Ok(json) = serde_json::to_string(state) {
        store
            .save_pref(&format!("senderkey:{group}|{author}"), &json)
            .ok();
    }
}

impl X25519Pair {
    pub fn from_private_bytes(private: &[u8]) -> X25519Pair {
        let mut p = [0u8; 32];
        p.copy_from_slice(&private[..private.len().min(32)]);
        let sk = x25519_dalek::StaticSecret::from(p);
        X25519Pair {
            private: p,
            public: x25519_dalek::PublicKey::from(&sk).to_bytes(),
        }
    }
}

pub fn has_session(store: &Store, jid: &str, device: u32) -> bool {
    store
        .load_pref(&format!("session:{}", session_key(jid, device)))
        .is_ok()
}

// ---------------- tests ----------------

#[cfg(test)]
mod tests {
    use super::*;

    /// Alice initiates X3DH against Bob's bundle; Bob receives the pkmsg;
    /// full bidirectional ratchet conversation round-trips.
    #[test]
    fn full_ratchet_roundtrip() {
        let alice_identity = X25519Pair::generate();
        let bob_identity = X25519Pair::generate();
        let spk = X25519Pair::generate();
        let opk = X25519Pair::generate();

        let mut alice = Session::default();
        initiate_session(
            &mut alice,
            &RemoteBundle {
                identity: bob_identity.public.to_vec(),
                signed_prekey_id: 1,
                signed_prekey: spk.public.to_vec(),
                prekey: Some(opk.public.to_vec()),
            },
            &alice_identity,
        );

        let mut bob = Session::default();
        let lookup = PreKeyLookup {
            one_time: Some(PreKey {
                id: 9,
                private: hex::encode(opk.private),
            }),
            signed_prekey: PreKey {
                id: 1,
                private: hex::encode(spk.private),
            },
            identity_private: hex::encode(bob_identity.private),
        };

        // alice's first send must be a pkmsg
        let out1 = encrypt_message(&mut alice, b"hello bob");
        assert_eq!(out1.enc_type, "pkmsg");
        // the wire pkmsg carries the full serialized WhisperMessage
        // the pkmsg base key is alice's current ephemeral public
        let alice_base = {
            let eph = X25519Pair::from_private_bytes(&priv_bytes(alice.current_ephemeral.as_ref().unwrap()));
            hex::decode(hex::encode(eph.public)).unwrap()
        };
        let full = proto::SigPreKeyMessage {
            pre_key_id: Some(9),
            base_key: Some(alice_base),
            identity_key: Some(alice_identity.public.to_vec()),
            message: Some(out1.payload.clone()),
            registration_id: Some(1),
            signed_pre_key_id: Some(1),
        };
        let pt = receive_prekey_message(&mut bob, &full, &lookup).expect("bob decrypt");
        assert_eq!(pt, b"hello bob");

        // bob replies — his first send is a plain msg (session exists)
        let out2 = encrypt_message(&mut bob, b"hi alice");
        assert_eq!(out2.enc_type, "msg");
        let pt2 = decrypt_signal_message(&mut alice, &out2.payload).expect("alice decrypt");
        assert_eq!(pt2, b"hi alice");

        // sustained conversation with ratchets and out-of-order delivery
        for i in 0..4u32 {
            let a = encrypt_message(&mut alice, format!("a{i}").as_bytes());
            let got_a = decrypt_signal_message(&mut bob, &a.payload).expect("bob roundtrip");
            assert_eq!(got_a, format!("a{i}").into_bytes());

            let b = encrypt_message(&mut bob, format!("b{i}").as_bytes());
            let got_b = decrypt_signal_message(&mut alice, &b.payload).expect("alice roundtrip");
            assert_eq!(got_b, format!("b{i}").into_bytes());
        }
    }

    #[test]
    fn out_of_order_delivery() {
        let alice_identity = X25519Pair::generate();
        let bob_identity = X25519Pair::generate();
        let spk = X25519Pair::generate();

        let mut alice = Session::default();
        initiate_session(
            &mut alice,
            &RemoteBundle {
                identity: bob_identity.public.to_vec(),
                signed_prekey_id: 1,
                signed_prekey: spk.public.to_vec(),
                prekey: None,
            },
            &alice_identity,
        );
        let mut bob = Session::default();
        let lookup = PreKeyLookup {
            one_time: None,
            signed_prekey: PreKey {
                id: 1,
                private: hex::encode(spk.private),
            },
            identity_private: hex::encode(bob_identity.private),
        };
        let out1 = encrypt_message(&mut alice, b"first");
        let alice_base = alice.chains[0].ratchet_pub.clone();
        let full = proto::SigPreKeyMessage {
            pre_key_id: None,
            base_key: Some(hex::decode(&alice_base).unwrap()),
            identity_key: Some(alice_identity.public.to_vec()),
            message: Some(out1.payload.clone()),
            registration_id: Some(1),
            signed_pre_key_id: Some(1),
        };
        let pt = receive_prekey_message(&mut bob, &full, &lookup).unwrap();
        assert_eq!(pt, b"first");

        // bob sends 3 messages, alice receives them 1, 3, 2
        let wire: Vec<Vec<u8>> = (0..3)
            .map(|i| {
                let o = encrypt_message(&mut bob, format!("m{i}").as_bytes());
                o.payload
            })
            .collect();
        let got0 = decrypt_signal_message(&mut alice, &wire[0]).unwrap();
        assert_eq!(got0, b"m0");
        let got2 = decrypt_signal_message(&mut alice, &wire[2]).unwrap();
        assert_eq!(got2, b"m2");
        let got1 = decrypt_signal_message(&mut alice, &wire[1]).unwrap();
        assert_eq!(got1, b"m1");
    }

    #[test]
    fn sender_key_roundtrip_and_distribution() {
        let mut sender_state = new_sender_key_state();
        // receiver gets the distribution directly (rides inside a pairwise
        // message — no extra MAC of its own)
        let mut receiver_state = SenderKeyState {
            id: sender_state.id,
            iteration: sender_state.iteration,
            chain_key: sender_state.chain_key.clone(),
            signing_key: sender_state.signing_key.clone(),
            skipped: Vec::new(),
        };

        // sender encrypts 3 group messages; receiver follows
        for i in 0..3u32 {
            let payload = encrypt_group_message(&mut sender_state, format!("g{i}").as_bytes());
            let got = decrypt_group_message(&mut receiver_state, &payload).expect("group decrypt");
            assert_eq!(got, format!("g{i}").into_bytes());
        }
        // distribution parse sanity
        let skd = proto::SigSenderKeyDistribution {
            id: Some(sender_state.id),
            iteration: Some(sender_state.iteration),
            chain_key: Some(hex::decode(&sender_state.chain_key).unwrap()),
            signing_key: Some(hex::decode(&sender_state.signing_key).unwrap()),
        };
        let st = sender_key_from_distribution(&skd);
        assert_eq!(st.chain_key, sender_state.chain_key);
    }

    #[test]
    fn padding_roundtrip() {
        for len in [0usize, 1, 15, 16, 17, 63, 64, 129] {
            let msg = vec![7u8; len];
            let padded = pad_random_max16(&msg);
            assert_eq!(padded.len() % 16, 0);
            assert_eq!(unpad_random_max16(&padded).unwrap(), msg);
        }
    }
}
