//! The real WhatsApp Noise_XX_25519_AESGCM_SHA256 handshake + transport.
//!
//! Faithful port of the reference implementations (whatsmeow noisehandshake.go /
//! noisesocket.go, Baileys 7.2.0 noise-handler):
//!
//! - hash chain starts at the 32-byte pattern `Noise_XX_25519_AESGCM_SHA256\0\0\0\0`
//!   (NOT hashed — it is exactly 32 bytes), then `Authenticate(WA_CONN_HEADER)`.
//! - every Encrypt/Decrypt during the handshake uses the CURRENT hash as AAD and
//!   an IV of `counter` (big-endian u32 in the last 4 bytes of 12 zero bytes),
//!   then mixes the ciphertext back into the hash.
//! - MixIntoKey: HKDF-SHA256(ikm=data, salt=salt, info=empty) -> 64 bytes;
//!   salt = first 32, cipher key = second 32; counter resets to 0.
//! - Finish: HKDF(ikm=empty, salt=salt) -> write|read transport keys.
//!
//! Wire framing: 3-byte big-endian length prefix; handshake payloads are raw
//! protobuf HandshakeMessage; transport payloads are AES-GCM ciphertext with the
//! tag appended and no AAD. Server transport frames plaintext = [flag][node],
//! flag bit 0x02 = raw-DEFLATE compressed.

use crate::codec::{wa_conn_header, NOISE_PATTERN};
use crate::crypto::{self, X25519Pair};
use prost::Message as _;

pub const IV_LEN: usize = 12;

fn counter_iv(counter: u32) -> [u8; IV_LEN] {
    let mut iv = [0u8; IV_LEN];
    iv[8..12].copy_from_slice(&counter.to_be_bytes());
    iv
}

/// Noise handshake state (client role, Noise XX pattern as WhatsApp uses it).
pub struct NoiseHandshake {
    pub ephemeral: X25519Pair,
    hash: Vec<u8>,
    salt: Vec<u8>,
    key: [u8; 32],
    counter: u32,
}

impl NoiseHandshake {
    pub fn start() -> Self {
        let mut s = NoiseHandshake {
            ephemeral: X25519Pair::generate(),
            hash: NOISE_PATTERN.to_vec(),
            salt: Vec::new(),
            key: [0u8; 32],
            counter: 0,
        };
        s.salt = s.hash.clone();
        s.key.copy_from_slice(&s.hash);
        s.authenticate(&wa_conn_header());
        s
    }

    pub fn authenticate(&mut self, data: &[u8]) {
        self.hash = crypto::sha256_chain(&self.hash, data);
    }

    /// Handshake-phase encrypt (AAD = current hash, counter IV).
    pub fn encrypt(&mut self, plaintext: &[u8]) -> Vec<u8> {
        let ct = crypto::gcm_seal(
            &self.key,
            &counter_iv(self.counter),
            plaintext,
            &self.hash,
        )
        .expect("noise seal");
        self.counter += 1;
        self.authenticate(&ct);
        ct
    }

    /// Handshake-phase decrypt (AAD = current hash, counter IV).
    pub fn decrypt(&mut self, ciphertext: &[u8]) -> Result<Vec<u8>, String> {
        let pt = crypto::gcm_open(&self.key, &counter_iv(self.counter), ciphertext, &self.hash)
            .map_err(|_| "noise open failed".to_string())?;
        self.counter += 1;
        self.authenticate(ciphertext);
        Ok(pt)
    }

    pub fn mix_shared(&mut self, private: &[u8; 32], public: &[u8; 32]) {
        let shared = X25519Pair {
            private: *private,
            public: [0u8; 32],
        }
        .shared_secret(public);
        self.mix_into_key(&shared);
    }

    pub fn mix_into_key(&mut self, data: &[u8]) {
        self.counter = 0;
        let okm = crypto::hkdf_sha256(data, &self.salt, &[], 64);
        self.salt = okm[0..32].to_vec();
        self.key.copy_from_slice(&okm[32..64]);
    }

    /// Final transport key derivation: HKDF(ikm=empty, salt=salt) -> write|read.
    pub fn finish(&self) -> ([u8; 32], [u8; 32]) {
        let okm = crypto::hkdf_sha256(&[], &self.salt, &[], 64);
        let mut write = [0u8; 32];
        let mut read = [0u8; 32];
        write.copy_from_slice(&okm[0..32]);
        read.copy_from_slice(&okm[32..64]);
        (write, read)
    }
}

/// Post-handshake transport: seq-counted AES-256-GCM both ways, no AAD.
#[derive(Clone)]
pub struct Transport {
    pub write_key: [u8; 32],
    pub read_key: [u8; 32],
    write_counter: u32,
    read_counter: u32,
}

impl Transport {
    pub fn new(write_key: [u8; 32], read_key: [u8; 32]) -> Self {
        Transport {
            write_key,
            read_key,
            write_counter: 0,
            read_counter: 0,
        }
    }

    /// Encrypt a transport payload. Caller prefixes the 3-byte frame length.
    pub fn encrypt(&mut self, plaintext: &[u8]) -> Vec<u8> {
        let ct = crypto::gcm_seal(
            &self.write_key,
            &counter_iv(self.write_counter),
            plaintext,
            &[],
        )
        .expect("transport seal");
        self.write_counter += 1;
        ct
    }

    /// Decrypt one transport frame payload.
    pub fn decrypt(&mut self, ciphertext: &[u8]) -> Option<Vec<u8>> {
        let pt = crypto::gcm_open(&self.read_key, &counter_iv(self.read_counter), ciphertext, &[])
            .ok()?;
        self.read_counter += 1;
        Some(pt)
    }
}

/// Verify the server certificate chain the way WA Web does:
/// intermediate signed by the pinned root, leaf signed by the intermediate,
/// leaf key == the decrypted server static key.
pub fn verify_server_cert(cert_bytes: &[u8], server_static: &[u8; 32]) -> Result<(), String> {
    let chain = crate::proto::CertChain::decode(cert_bytes).map_err(|e| format!("cert: {e}"))?;
    let intermediate = chain.intermediate.ok_or("cert: no intermediate")?;
    let i_details = intermediate
        .details
        .ok_or("cert: no intermediate details")?;
    let i_sig = intermediate
        .signature
        .ok_or("cert: no intermediate signature")?;
    let i_parsed = crate::proto::CertDetails::decode(i_details.as_slice())
        .map_err(|e| format!("cert: intermediate decode: {e}"))?;

    // intermediate signed by the pinned WhatsApp root (libsignal DJB scheme)
    if !crypto::djb_verify(WA_ROOT_PUB, &i_details, &i_sig) {
        return Err("cert: intermediate signature invalid".into());
    }
    if i_parsed.issuer_serial.unwrap_or(u32::MAX) != 0 {
        return Err("cert: intermediate not issued by root".into());
    }

    let leaf = chain.leaf.ok_or("cert: no leaf")?;
    let l_details = leaf.details.ok_or("cert: no leaf details")?;
    let l_sig = leaf.signature.ok_or("cert: no leaf signature")?;
    let l_parsed = crate::proto::CertDetails::decode(l_details.as_slice())
        .map_err(|e| format!("cert: leaf decode: {e}"))?;

    let i_key: [u8; 32] = i_parsed
        .key
        .as_ref()
        .and_then(|k| k.clone().try_into().ok())
        .ok_or("cert: intermediate key")?;
    if !crypto::djb_verify(&i_key, &l_details, &l_sig) {
        return Err("cert: leaf signature invalid".into());
    }
    if l_parsed.issuer_serial.unwrap_or(u32::MAX) != i_parsed.serial.unwrap_or(u32::MAX) {
        return Err("cert: leaf not issued by intermediate".into());
    }
    if l_parsed.key.as_deref() != Some(server_static.as_slice()) {
        return Err("cert: leaf key != server static".into());
    }
    Ok(())
}

/// Pinned WhatsApp root certificate public key (ed25519, hex 1423755...).
pub const WA_ROOT_PUB: &[u8; 32] = &[
    0x14, 0x23, 0x75, 0x57, 0x4d, 0x0a, 0x58, 0x71, 0x66, 0xaa, 0xe7, 0x1e, 0xbe, 0x51, 0x64, 0x37,
    0xc4, 0xa2, 0x8b, 0x73, 0xe3, 0x69, 0x5c, 0x6c, 0xe1, 0xf7, 0xf9, 0x54, 0x5d, 0xa8, 0xee, 0x6b,
];

#[cfg(test)]
mod tests {
    use super::*;

    /// Self-play: run BOTH sides of the handshake through the same state
    /// machine and assert the derived transport keys match across roles.
    #[test]
    fn handshake_selfplay_derives_matching_keys() {
        let server_eph = X25519Pair::generate();
        let server_static = X25519Pair::generate();
        let client_noise = X25519Pair::generate();

        // ---- client: start (its ephemeral is internal), auth(own eph) ----
        let mut client = NoiseHandshake::start();
        let ceph_pub = client.ephemeral.public;
        client.authenticate(&ceph_pub);

        // ---- server: start, auth(client eph), auth(own eph), DH1 ----
        let mut server = NoiseHandshake::start();
        server.authenticate(&ceph_pub);
        server.authenticate(&server_eph.public);
        server.mix_shared(&server_eph.private, &ceph_pub);
        let enc_static = server.encrypt(&server_static.public);
        let enc_cert = server.encrypt(b"fake-cert-chain");
        server.mix_shared(&server_static.private, &ceph_pub);

        // ---- client: process serverHello ----
        client.authenticate(&server_eph.public);
        let ceph_priv = client.ephemeral.private;
        client.mix_shared(&ceph_priv, &server_eph.public);
        let static_plain = client.decrypt(&enc_static).unwrap();
        assert_eq!(static_plain, server_static.public.to_vec());
        let cert_plain = client.decrypt(&enc_cert).unwrap();
        assert_eq!(cert_plain, b"fake-cert-chain");
        client.mix_shared(&ceph_priv, &server_static.public);
        let enc_noise_pub = client.encrypt(&client_noise.public);
        client.mix_shared(&client_noise.private, &server_eph.public);
        let enc_payload = client.encrypt(b"client-payload");
        let (client_write, client_read) = client.finish();

        // ---- server: process clientFinish ----
        let noise_pub_plain = server.decrypt(&enc_noise_pub).unwrap();
        assert_eq!(noise_pub_plain, client_noise.public.to_vec());
        let mut client_noise_pub = [0u8; 32];
        client_noise_pub.copy_from_slice(&noise_pub_plain);
        server.mix_shared(&server_eph.private, &client_noise_pub);
        let payload_plain = server.decrypt(&enc_payload).unwrap();
        assert_eq!(payload_plain, b"client-payload");
        assert_eq!(client.salt, server.salt, "salt3 must match pre-finish");
        assert_eq!(client.hash, server.hash, "hash must match pre-finish");
        let (server_write, server_read) = server.finish();

        // Both sides derive the SAME (k1, k2) pair from the shared salt.
        // Convention: the initiator writes with k1 and reads with k2; the
        // responder swaps. The real session only ever plays the initiator.
        assert_eq!(client_write, server_write);
        assert_eq!(client_read, server_read);
        assert_ne!(client_write, client_read);
    }



    #[test]
    fn transport_roundtrip_and_counter_order() {
        let mut w = Transport::new([1u8; 32], [2u8; 32]);
        let mut r = Transport::new([2u8; 32], [1u8; 32]);
        let a = w.encrypt(b"frame one");
        let b = w.encrypt(b"frame two");
        assert_eq!(r.decrypt(&a).unwrap(), b"frame one");
        assert_eq!(r.decrypt(&b).unwrap(), b"frame two");
        assert!(r.decrypt(&a).is_none()); // replay rejected by counter
    }
}
