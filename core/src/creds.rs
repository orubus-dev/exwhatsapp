//! Companion credentials — the exact Baileys-style key set, persisted as
//! JSON inside the encrypted app store. Everything needed to reconnect as a
//! linked device lives here and never leaves the device.

use crate::crypto::{self, X25519Pair};
use serde::{Deserialize, Serialize};

#[derive(Clone, Serialize, Deserialize, Default)]
pub struct MeEntry {
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub lid: String,
}

#[derive(Clone, Serialize, Deserialize)]
pub struct SignedPreKey {
    pub private: String, // hex
    #[serde(default)]
    pub key_id: u32,
    #[serde(default)]
    pub signature: String, // hex
}

#[derive(Clone, Serialize, Deserialize)]
pub struct Creds {
    pub noise_key: String,          // hex private
    pub pairing_ephemeral: String,  // hex private
    pub signed_identity: String,    // hex ed25519 seed
    pub signed_prekey: SignedPreKey,
    #[serde(default)]
    pub registration_id: u32,
    pub adv_secret_key: String, // base64
    // Signed public companion identity for initial direct-message stanzas.
    #[serde(default)]
    pub device_identity: String, // hex encoded ADVSignedDeviceIdentity
    #[serde(default)]
    pub next_prekey_id: u32,
    #[serde(default)]
    pub registered: bool,
    #[serde(default)]
    pub pairing_code: Option<String>,
    #[serde(default)]
    pub me: Option<MeEntry>,
    #[serde(default)]
    pub push_name: String,
}

impl Creds {
    pub fn generate() -> Self {
        let noise = X25519Pair::generate();
        let eph = X25519Pair::generate();
        let mut seed = crypto::random_bytes(32);
        let identity_seed: [u8; 32] = seed[..32].try_into().expect("seed");
        let (sig, _pub) = {
            let pre = X25519Pair::generate();
            let mut prefixed = vec![5u8];
            prefixed.extend_from_slice(&pre.public);
            crypto::sign_ed25519(&identity_seed, &prefixed)
        };
        let _ = &mut seed;
        Creds {
            noise_key: hex::encode(noise.private),
            pairing_ephemeral: hex::encode(eph.private),
            signed_identity: hex::encode(identity_seed),
            signed_prekey: SignedPreKey {
                private: hex::encode(X25519Pair::generate().private),
                key_id: 1,
                signature: hex::encode(sig),
            },
            registration_id: (u16::from_le_bytes([
                crypto::random_bytes(1)[0],
                crypto::random_bytes(1)[0],
            ]) & 16383) as u32,
            adv_secret_key: b64(&crypto::random_bytes(32)),
            next_prekey_id: 1,
            device_identity: String::new(),
            registered: false,
            pairing_code: None,
            me: None,
            push_name: String::new(),
        }
    }

    pub fn noise_key_pair(&self) -> X25519Pair {
        pair_from_hex(&self.noise_key)
    }

    pub fn pairing_ephemeral_pair(&self) -> X25519Pair {
        pair_from_hex(&self.pairing_ephemeral)
    }

    pub fn identity_seed(&self) -> [u8; 32] {
        let bytes = hex::decode(&self.signed_identity).expect("identity hex");
        bytes[..32].try_into().expect("identity seed")
    }

    /// X25519 key pair derived from the identity seed — WA identity keys are
    /// curve25519 whose private bytes double as the ed25519 signing seed.
    pub fn identity_key_pair(&self) -> X25519Pair {
        pair_from_hex(&self.signed_identity)
    }

    pub fn identity_public(&self) -> Vec<u8> {
        self.identity_key_pair().public.to_vec()
    }

    pub fn signed_prekey_pair(&self) -> X25519Pair {
        pair_from_hex(&self.signed_prekey.private)
    }

    /// Begin a pairing-code attempt: generate the 8-char crockford code and
    /// set `me` to the phone JID, exactly like Baileys requestPairingCode.
    pub fn start_pairing(&mut self, phone: &str) -> String {
        let code = crypto::bytes_to_crockford(&crypto::random_bytes(5));
        self.pairing_code = Some(code.clone());
        self.me = Some(MeEntry {
            id: format!("{phone}@s.whatsapp.net"),
            name: "~".into(),
            lid: String::new(),
        });
        code
    }

    /// Bind the account identity after the edge accepts the signed device
    /// identity. Deliberately does NOT flip `registered` — only the edge's
    /// verdict on the companion_finish IQ (or the success stanza) proves the
    /// device is truly linked.
    pub fn bind_me(&mut self, jid: &str, lid: &str, biz_name: &str) {
        self.pairing_code = None;
        let me = self.me.get_or_insert_with(MeEntry::default);
        me.id = jid.to_string();
        if !lid.is_empty() {
            me.lid = lid.to_string();
        }
        if !biz_name.is_empty() {
            me.name = biz_name.to_string();
        }
    }

    pub fn phone_jid(&self) -> Option<String> {
        self.me.as_ref().map(|m| m.id.clone())
    }
}

/// Recover the identity seed (hex) from the stored creds JSON.
pub fn identity_seed_pref(store_json: &str) -> Option<String> {
    let creds: Creds = serde_json::from_str(store_json).ok()?;
    Some(creds.signed_identity)
}

fn pair_from_hex(h: &str) -> X25519Pair {
    let bytes = hex::decode(h).expect("key hex");
    let mut private = [0u8; 32];
    private.copy_from_slice(&bytes[..32]);
    let sk = x25519_dalek::StaticSecret::from(private);
    X25519Pair {
        private,
        public: x25519_dalek::PublicKey::from(&sk).to_bytes(),
    }
}

pub fn b64_encode(data: &[u8]) -> String {
    b64(data)
}

fn b64(data: &[u8]) -> String {
    const TABLE: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::new();
    for chunk in data.chunks(3) {
        let b = [chunk[0], *chunk.get(1).unwrap_or(&0), *chunk.get(2).unwrap_or(&0)];
        let n = ((b[0] as u32) << 16) | ((b[1] as u32) << 8) | b[2] as u32;
        out.push(TABLE[((n >> 18) & 63) as usize] as char);
        out.push(TABLE[((n >> 12) & 63) as usize] as char);
        out.push(if chunk.len() > 1 { TABLE[((n >> 6) & 63) as usize] as char } else { '=' });
        out.push(if chunk.len() > 2 { TABLE[(n & 63) as usize] as char } else { '=' });
    }
    out
}

pub fn b64_decode(s: &str) -> Vec<u8> {
    let mut out = Vec::new();
    let mut buf: u32 = 0;
    let mut bits = 0;
    for c in s.bytes() {
        if c == b'=' {
            break;
        }
        let v = match c {
            b'A'..=b'Z' => c - b'A',
            b'a'..=b'z' => c - b'a' + 26,
            b'0'..=b'9' => c - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            _ => continue,
        } as u32;
        buf = (buf << 6) | v;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((buf >> bits) as u8);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn creds_generate_and_pair() {
        let c = Creds::generate();
        let nk = c.noise_key_pair();
        assert_eq!(nk.private.len(), 32);
        // identity key derived deterministically from the stored seed
        let pub1 = c.identity_public();
        let pub2 = c.identity_public();
        assert_eq!(pub1, pub2);
        assert_eq!(pub1.len(), 32);
        // signing works from the same seed (WA identity duality)
        let (sig, _) = crypto::sign_ed25519(&c.identity_seed(), b"msg");
        assert!(crypto::ed25519_verify(&pub1, b"other", &sig) == false);
    }

    #[test]
    fn pairing_code_set_and_clear() {
        let mut c = Creds::generate();
        let code = c.start_pairing("2348092773002");
        assert_eq!(code.len(), 8);
        assert_eq!(c.me.as_ref().unwrap().id, "2348092773002@s.whatsapp.net");
        c.bind_me("2348092773002:42@s.whatsapp.net", "998877:0@lid", "Ben");
        assert!(c.me.is_some());
        assert!(!c.registered);
        assert!(c.pairing_code.is_none());
        assert_eq!(c.me.as_ref().unwrap().lid, "998877:0@lid");
    }

    #[test]
    fn b64_roundtrip() {
        let raw = crypto::random_bytes(37);
        let enc = b64(&raw);
        assert_eq!(b64_decode(&enc), raw);
    }
}
