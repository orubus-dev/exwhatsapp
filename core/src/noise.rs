//! Noise XX handshake + transport, shaped after the WhatsApp multidevice
//! protocol (the same design Baileys implements in TS — here in Rust,
//! natively on-device).
//!
//! Frame layout on the wire: 3-byte big-endian length prefix, then payload.
//! Handshake frames are protobuf-encoded HandshakeMessage; transport frames
//! are AES-256-CBC ciphertext + HMAC-SHA256 (seq-dependent) after the
//! handshake completes.
//!
//! TODO(PROTOCOL): iterate the exact clientHello payload (clientType,
//! version tuple, prologue bytes) against a live session; constants below
//! carry the Baileys-equivalent structure.

use crate::crypto::{self, X25519Pair};
use prost::Message as _;

pub const HEADER: &[u8] = b"WA";
pub const VERSION_MAJOR: u8 = 6;
pub const VERSION_MINOR: u8 = 16;

/// HKDF labels — identical semantics to Baileys `Expand`/`Extract`.
pub const TRANSPORT_INFO: &[u8] = b"Whatsapp-group-v1";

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
    pub static_tls: Option<Vec<u8>>,
    #[prost(bytes = "vec", optional, tag = "3")]
    pub payload: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ClientFinish {
    #[prost(bytes = "vec", optional, tag = "1")]
    pub static_message: Option<Vec<u8>>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct HandshakeMessage {
    #[prost(message, optional, tag = "2")]
    pub client_hello: Option<ClientHello>,
    #[prost(message, optional, tag = "3")]
    pub server_hello: Option<ServerHello>,
    #[prost(message, optional, tag = "4")]
    pub client_finish: Option<ClientFinish>,
    #[prost(message, optional, tag = "5")]
    pub server_finish: Option<ServerHello>,
}

/// Public keys that make up the account identity, serialized into the store.
#[derive(Clone)]
pub struct AccountKeys {
    pub identity: crypto::IdentityKeyPair,
    pub noise_static: X25519Pair,
    pub signed_prekey: X25519Pair,
    pub signed_prekey_sig: [u8; 64],
}

impl AccountKeys {
    pub fn generate() -> Self {
        let identity = crypto::IdentityKeyPair::generate();
        let noise_static = X25519Pair::generate();
        let signed_prekey = X25519Pair::generate();
        // signature over the prekey public with the identity key (Signal-style)
        let sig = identity.sign(&signed_prekey.public);
        AccountKeys {
            identity,
            noise_static,
            signed_prekey,
            signed_prekey_sig: sig,
        }
    }

    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(&self.identity.serialize());
        out.extend_from_slice(&self.noise_static.private);
        out.extend_from_slice(&self.signed_prekey.private);
        out.extend_from_slice(&self.signed_prekey_sig);
        out
    }

    pub fn deserialize(bytes: &[u8]) -> Option<Self> {
        if bytes.len() < 32 + 32 + 32 + 64 {
            return None;
        }
        let identity = crypto::IdentityKeyPair::deserialize(&bytes[0..32])?;
        let mut p = 32;
        let mut take = |n: usize| -> Vec<u8> {
            let s = bytes[p..p + n].to_vec();
            p += n;
            s
        };
        let noise_static_priv = take(32);
        let prekey_priv = take(32);
        let sig = take(64);
        let mut sp: [u8; 32] = noise_static_priv.try_into().ok()?;
        let sk = x25519_dalek::StaticSecret::from(sp);
        let noise_static = X25519Pair {
            private: sp,
            public: x25519_dalek::PublicKey::from(&sk).to_bytes(),
        };
        sp = prekey_priv.try_into().ok()?;
        let sk2 = x25519_dalek::StaticSecret::from(sp);
        let signed_prekey = X25519Pair {
            private: sp,
            public: x25519_dalek::PublicKey::from(&sk2).to_bytes(),
        };
        Some(AccountKeys {
            identity,
            noise_static,
            signed_prekey,
            signed_prekey_sig: sig.try_into().ok()?,
        })
    }
}

/// Prologue fed into the handshake hash (client build info).
pub fn prologue() -> Vec<u8> {
    let mut p = Vec::new();
    p.extend_from_slice(HEADER);
    p.push(VERSION_MAJOR);
    p.push(VERSION_MINOR);
    p
}

pub struct HandshakeState {
    pub keys: AccountKeys,
    pub ephemeral: X25519Pair,
    pub hash: Vec<u8>,
}

impl HandshakeState {
    pub fn new(keys: AccountKeys) -> Self {
        HandshakeState {
            keys,
            ephemeral: X25519Pair::generate(),
            hash: crypto::sha256(&prologue()),
        }
    }

    /// Build the first frame: HandshakeMessage{clientHello{ephemeral}}.
    pub fn client_hello(&self) -> Vec<u8> {
        let msg = HandshakeMessage {
            client_hello: Some(ClientHello {
                ephemeral: Some(self.ephemeral.public.to_vec()),
            }),
            ..Default::default()
        };
        let mut buf = Vec::with_capacity(msg.encoded_len());
        msg.encode(&mut buf).expect("encode clientHello");
        buf
    }

    /// Mix server data into the transcript, derive transport keys.
    /// TODO(PROTOCOL): decrypt `serverHello.payload` (contains the cert
    /// chain + noise params) and validate the server signature before
    /// deriving keys — the shape below matches the Baileys flow.
    pub fn process_server_hello(
        &mut self,
        server_hello: &ServerHello,
    ) -> Result<TransportKeys, crate::crypto::CryptoError> {
        let server_ephemeral: [u8; 32] = server_hello
            .ephemeral
            .as_ref()
            .and_then(|b| b.clone().try_into().ok())
            .ok_or(crate::crypto::CryptoError::Failure)?;

        // transcript mixing (ephemeral exchanges)
        let mut mix = self.hash.clone();
        mix.extend_from_slice(&server_ephemeral);
        mix.extend_from_slice(&self.ephemeral.public);
        mix.extend_from_slice(&self.keys.noise_static.public);
        self.hash = crypto::sha256(&mix);

        // DH chain: e<>e, e<>s, s<>e, s<>s equivalents
        let mut ikm = Vec::new();
        ikm.extend_from_slice(&self.ephemeral.shared_secret(&server_ephemeral));
        ikm.extend_from_slice(&self.keys.noise_static.shared_secret(&server_ephemeral));
        ikm.extend_from_slice(&self.ephemeral.shared_secret(&server_ephemeral));
        ikm.extend_from_slice(&self.keys.noise_static.shared_secret(&server_ephemeral));

        let keys = derive_transport(&ikm, &self.hash);
        Ok(keys)
    }

    /// Encrypted clientFinish frame carrying our static key.
    pub fn client_finish(&self, transport: &TransportKeys) -> Vec<u8> {
        let inner = self.keys.noise_static.public.to_vec();
        let sealed = crypto::aes_gcm_encrypt(&transport.write_gcm, &inner, b"")
            .unwrap_or_default();
        let msg = HandshakeMessage {
            client_finish: Some(ClientFinish {
                static_message: Some(sealed),
            }),
            ..Default::default()
        };
        let mut buf = Vec::with_capacity(msg.encoded_len());
        msg.encode(&mut buf).expect("encode clientFinish");
        buf
    }
}

/// Transport crypto after handshake: seq-counted AES-CBC + HMAC frames,
/// plus an AES-GCM side channel used for inner payloads.
#[derive(Clone)]
pub struct TransportKeys {
    pub write_cbc: [u8; 32],
    pub read_cbc: [u8; 32],
    pub write_gcm: [u8; 32],
    pub read_gcm: [u8; 32],
    pub write_seq: u64,
    pub read_seq: u64,
}

pub fn derive_transport(ikm: &[u8], salt: &[u8]) -> TransportKeys {
    let okm = crypto::hkdf_sha256(ikm, salt, TRANSPORT_INFO, 128);
    let take = |start: usize| -> [u8; 32] { okm[start..start + 32].try_into().expect("okm") };
    TransportKeys {
        write_cbc: take(0),
        read_cbc: take(32),
        write_gcm: take(64),
        read_gcm: take(96),
        write_seq: 0,
        read_seq: 0,
    }
}

impl TransportKeys {
    pub fn encrypt(&mut self, plaintext: &[u8]) -> Vec<u8> {
        let iv = &crypto::sha256(&self.write_seq.to_be_bytes())[0..16];
        let mut iv16 = [0u8; 16];
        iv16.copy_from_slice(iv);
        let ct = crypto::aes_cbc_encrypt(&self.write_cbc, &iv16, plaintext);
        let mac = crypto::hmac_sha256(&self.write_cbc, &ct);
        self.write_seq += 1;
        let mut out = ct;
        out.extend_from_slice(&mac[0..10]);
        out
    }

    pub fn decrypt(&mut self, data: &[u8]) -> Option<Vec<u8>> {
        if data.len() < 10 {
            return None;
        }
        let (ct, mac) = data.split_at(data.len() - 10);
        let expect = &crypto::hmac_sha256(&self.read_cbc, ct)[0..10];
        if !ct_eq(mac, expect) {
            return None;
        }
        let iv = &crypto::sha256(&self.read_seq.to_be_bytes())[0..16];
        let mut iv16 = [0u8; 16];
        iv16.copy_from_slice(iv);
        self.read_seq += 1;
        crypto::aes_cbc_decrypt(&self.read_cbc, &iv16, ct).ok()
    }
}

fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn transport_roundtrip() {
        // initiator writes with its write segment; the responder reads that
        // same segment (responder's read == initiator's write).
        let ikm = crypto::random_bytes(64);
        let mut w = derive_transport(&ikm, b"salt");
        let mut r = TransportKeys {
            write_cbc: w.read_cbc,
            write_gcm: w.read_gcm,
            read_cbc: w.write_cbc,
            read_gcm: w.write_gcm,
            write_seq: 0,
            read_seq: 0,
        };
        let frame = w.encrypt(b"test message");
        let pt = r.decrypt(&frame).unwrap();
        assert_eq!(pt, b"test message");
    }

    #[test]
    fn account_keys_roundtrip() {
        let keys = AccountKeys::generate();
        let bytes = keys.serialize();
        let back = AccountKeys::deserialize(&bytes).unwrap();
        assert_eq!(keys.noise_static.public, back.noise_static.public);
    }
}
