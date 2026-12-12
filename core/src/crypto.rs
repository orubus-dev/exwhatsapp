//! Cryptographic primitives for the exwa core.
//! Mirrors what the WhatsApp multidevice protocol needs:
//! x25519 (Noise static/ephemeral), ed25519 (identity + signed prekeys),
//! HKDF-SHA256, AES-GCM (modern) and AES-CBC + HMAC-SHA256 (legacy transport).

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::Aes256Gcm;
use rand::rngs::OsRng;
use rand::RngCore;
use sha2::{Digest, Sha256, Sha512};

#[derive(Debug, thiserror::Error)]
pub enum CryptoError {
    #[error("cryptography failure")]
    Failure,
}

pub fn random_bytes(n: usize) -> Vec<u8> {
    let mut buf = vec![0u8; n];
    OsRng.fill_bytes(&mut buf);
    buf
}

/// 32-byte x25519 keypair used for Noise ephemeral + static keys.
#[derive(Clone)]
pub struct X25519Pair {
    pub private: [u8; 32],
    pub public: [u8; 32],
}

impl X25519Pair {
    pub fn generate() -> Self {
        let mut sk = [0u8; 32];
        OsRng.fill_bytes(&mut sk);
        let sk = x25519_dalek::StaticSecret::from(sk);
        X25519Pair {
            private: sk.to_bytes(),
            public: x25519_dalek::PublicKey::from(&sk).to_bytes(),
        }
    }

    pub fn shared_secret(&self, their_public: &[u8; 32]) -> [u8; 32] {
        let sk = x25519_dalek::StaticSecret::from(self.private);
        let pk = x25519_dalek::PublicKey::from(*their_public);
        sk.diffie_hellman(&pk).to_bytes()
    }
}

/// ed25519 identity (like WA's account identity key).
#[derive(Clone)]
pub struct IdentityKeyPair {
    pub signing: ed25519_dalek::SigningKey,
    pub public: [u8; 32],
}

impl IdentityKeyPair {
    pub fn generate() -> Self {
        let mut seed = [0u8; 32];
        OsRng.fill_bytes(&mut seed);
        let signing = ed25519_dalek::SigningKey::from_bytes(&seed);
        IdentityKeyPair {
            public: signing.verifying_key().to_bytes(),
            signing,
        }
    }

    pub fn sign(&self, msg: &[u8]) -> [u8; 64] {
        use ed25519_dalek::Signer;
        self.signing.sign(msg).to_bytes()
    }

    pub fn serialize(&self) -> Vec<u8> {
        self.signing.to_bytes().to_vec()
    }

    pub fn deserialize(bytes: &[u8]) -> Option<Self> {
        let arr: [u8; 32] = bytes.get(0..32)?.try_into().ok()?;
        let signing = ed25519_dalek::SigningKey::from_bytes(&arr);
        Some(IdentityKeyPair {
            public: signing.verifying_key().to_bytes(),
            signing,
        })
    }
}

pub fn sha256(data: &[u8]) -> Vec<u8> {
    Sha256::digest(data).to_vec()
}

/// Concatenate-and-hash step of the WA noise handshake: SHA256(chain || data).
pub fn sha256_chain(chain: &[u8], data: &[u8]) -> Vec<u8> {
    let mut buf = Vec::with_capacity(chain.len() + data.len());
    buf.extend_from_slice(chain);
    buf.extend_from_slice(data);
    Sha256::digest(&buf).to_vec()
}

pub fn hmac_sha256(key: &[u8], data: &[u8]) -> Vec<u8> {
    use hmac::{Hmac, Mac};
    let mut mac = <Hmac<Sha256> as Mac>::new_from_slice(key).expect("hmac key");
    mac.update(data);
    mac.finalize().into_bytes().to_vec()
}

/// HKDF-SHA256 expand with the exact label salts the protocol uses.
pub fn hkdf_sha256(ikm: &[u8], salt: &[u8], info: &[u8], len: usize) -> Vec<u8> {
    let hk = hkdf::Hkdf::<Sha256>::new(Some(salt), ikm);
    let mut out = vec![0u8; len];
    hk.expand(info, &mut out).expect("hkdf expand");
    out
}

/// HKDF-SHA256 with an EMPTY info string (used by the pairing adv secret).
pub fn hkdf_sha256_noinfo(ikm: &[u8], salt: &[u8], len: usize) -> Vec<u8> {
    let hk = hkdf::Hkdf::<Sha256>::new(Some(salt), ikm);
    let mut out = vec![0u8; len];
    hk.expand(&[], &mut out).expect("hkdf expand");
    out
}

/// PBKDF2-HMAC-SHA256 — used for the pairing-code key (2<<16 iterations).
pub fn pbkdf2_sha256(password: &[u8], salt: &[u8], iterations: u32, out_len: usize) -> Vec<u8> {
    use hmac::{Hmac, Mac};
    let mut out = Vec::with_capacity(out_len);
    let mut block_index: u32 = 1;
    while out.len() < out_len {
        let mut mac = <Hmac<Sha256> as Mac>::new_from_slice(password).expect("hmac key");
        mac.update(salt);
        mac.update(&block_index.to_be_bytes());
        let mut u = mac.finalize().into_bytes();
        let mut t = u.clone();
        for _ in 1..iterations {
            let mut mac = <Hmac<Sha256> as Mac>::new_from_slice(password).expect("hmac key");
            mac.update(&u);
            u = mac.finalize().into_bytes();
            for (a, b) in t.iter_mut().zip(u.iter()) {
                *a ^= b;
            }
        }
        out.extend_from_slice(&t);
        block_index += 1;
    }
    out.truncate(out_len);
    out
}

/// AES-256-CTR (pairing key wrap/unwrap).
pub fn aes256_ctr(key: &[u8; 32], iv: &[u8; 16], data: &[u8]) -> Vec<u8> {
    use aes::cipher::{KeyIvInit, StreamCipher};
    type Ctr = ctr::Ctr64BE<aes::Aes256>;
    let mut cipher = Ctr::new(key.into(), iv.into());
    let mut out = data.to_vec();
    cipher.apply_keystream(&mut out);
    out
}

/// AES-256-GCM seal with an explicit 12-byte IV, tag appended (WA wire format).
pub fn gcm_seal(key: &[u8; 32], iv: &[u8; 12], plaintext: &[u8], aad: &[u8]) -> Result<Vec<u8>, CryptoError> {
    let cipher = Aes256Gcm::new(key.into());
    cipher
        .encrypt(
            aes_gcm::Nonce::from_slice(iv),
            Payload { msg: plaintext, aad },
        )
        .map_err(|_| CryptoError::Failure)
}

/// AES-256-GCM open with an explicit 12-byte IV, tag suffixed (WA wire format).
pub fn gcm_open(key: &[u8; 32], iv: &[u8; 12], data: &[u8], aad: &[u8]) -> Result<Vec<u8>, CryptoError> {
    if data.len() < 16 {
        return Err(CryptoError::Failure);
    }
    let cipher = Aes256Gcm::new(key.into());
    cipher
        .decrypt(
            aes_gcm::Nonce::from_slice(iv),
            Payload { msg: data, aad },
        )
        .map_err(|_| CryptoError::Failure)
}

/// libsignal DJB signature verify — the scheme WhatsApp uses for the noise
/// certificate chain. A Curve25519 (montgomery u) public key is converted to
/// its edwards form (ed_y = (u-1)/(u+1)), the edwards sign bit moves in from
/// signature[63], and the rest is standard Ed25519 over the message.
/// Reference: libsignal-protocol-go ecc/SignCurve25519.go verify().
pub fn djb_verify(public: &[u8], message: &[u8], signature: &[u8]) -> bool {
    if public.len() != 32 || signature.len() != 64 {
        return false;
    }
    let mut pk = [0u8; 32];
    pk.copy_from_slice(public);
    let mut sig = [0u8; 64];
    sig.copy_from_slice(signature);
    pk[31] &= 0x7f;

    // Rebuild the edwards public key from the montgomery u: the birational
    // map y = (u-1)/(u+1) happens inside to_edwards, and the x-parity bit
    // comes in from signature[63]. Identical to the libsignal verifier.
    let sign = (sig[63] & 0x80) >> 7;
    let mont = curve25519_dalek::montgomery::MontgomeryPoint(pk);
    let a_point = match mont.to_edwards(sign) {
        Some(p) => p,
        None => return false,
    };
    let a_ed = a_point.compress().to_bytes();
    sig[63] &= 0x7f;

    match ed25519_dalek::VerifyingKey::from_bytes(&a_ed) {
        Ok(vk) => {
            use ed25519_dalek::Verifier;
            vk.verify(message, &ed25519_dalek::Signature::from_bytes(&sig)).is_ok()
        }
        Err(_) => false,
    }
}

/// libsignal DJB sign — TEST ONLY, mirrors the reference signer so the
/// verifier can be self-tested without a live WhatsApp cert. Signer clamps
/// the curve25519 scalar, derives the edwards base point, embeds the edwards
/// sign bit into signature[63] and returns the montgomery u as public key.
pub fn djb_sign(private: &[u8; 32], message: &[u8]) -> ([u8; 64], [u8; 32]) {
    use curve25519_dalek::edwards::EdwardsPoint;
    use curve25519_dalek::scalar::Scalar;
    use sha2::Digest as _;

    let mut clamped = *private;
    clamped[0] &= 248;
    clamped[31] &= 63;
    clamped[31] |= 64;
    let a = Scalar::from_bytes_mod_order(clamped);
    let a_point = EdwardsPoint::mul_base(&a);
    let a_ed = a_point.compress().to_bytes();
    let mont_pub = a_point.to_montgomery().to_bytes();

    let diversifier: [u8; 32] = [
        0xfe, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
        0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
        0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
        0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
    ];
    let mut r = [0u8; 64];
    r.copy_from_slice(
        Sha512::new()
            .chain_update(diversifier)
            .chain_update(private)
            .chain_update(message)
            .finalize()
            .as_slice(),
    );
    let r_scalar = Scalar::from_bytes_mod_order_wide(&r);
    let r_point = EdwardsPoint::mul_base(&r_scalar);
    let encoded_r = r_point.compress().to_bytes();

    let mut h = [0u8; 64];
    h.copy_from_slice(
        Sha512::new()
            .chain_update(encoded_r)
            .chain_update(a_ed)
            .chain_update(message)
            .finalize()
            .as_slice(),
    );
    let s = Scalar::from_bytes_mod_order_wide(&h) * a + r_scalar;

    let mut sig = [0u8; 64];
    sig[..32].copy_from_slice(&encoded_r);
    sig[32..].copy_from_slice(&s.to_bytes());
    sig[63] |= a_ed[31] & 0x80;
    (sig, mont_pub)
}

/// ed25519 verify over a 64-byte signature (WA identity keys only — the cert
/// chain uses djb_verify).
pub fn ed25519_verify(public: &[u8], message: &[u8], signature: &[u8]) -> bool {
    if public.len() != 32 || signature.len() != 64 {
        return false;
    }
    let ok: [u8; 32] = match public.try_into() {
        Ok(v) => v,
        Err(_) => return false,
    };
    let sig: [u8; 64] = match signature.try_into() {
        Ok(v) => v,
        Err(_) => return false,
    };
    match ed25519_dalek::VerifyingKey::from_bytes(&ok) {
        Ok(vk) => {
            use ed25519_dalek::Verifier;
            vk.verify(message, &ed25519_dalek::Signature::from_bytes(&sig)).is_ok()
        }
        Err(_) => false,
    }
}

/// Crockford base32 (pairing codes): 5 bytes -> 8 chars.
pub const CROCKFORD: &[u8] = b"123456789ABCDEFGHJKLMNPQRSTVWXYZ";

pub fn bytes_to_crockford(bytes: &[u8]) -> String {
    let mut value: u32 = 0;
    let mut bits: i32 = 0;
    let mut out = Vec::new();
    for &b in bytes {
        value = (value << 8) | (b as u32 & 0xff);
        bits += 8;
        while bits >= 5 {
            bits -= 5;
            out.push(CROCKFORD[((value >> bits) & 31) as usize]);
        }
    }
    if bits > 0 {
        out.push(CROCKFORD[((value << (5 - bits)) & 31) as usize]);
    }
    String::from_utf8(out).unwrap_or_default()
}

pub fn sign_ed25519(seed: &[u8; 32], message: &[u8]) -> ([u8; 64], [u8; 32]) {
    use ed25519_dalek::Signer;
    let sk = ed25519_dalek::SigningKey::from_bytes(seed);
    let sig = sk.sign(message).to_bytes();
    let pub_bytes = sk.verifying_key().to_bytes();
    (sig, pub_bytes)
}

pub fn aes_gcm_encrypt(key: &[u8; 32], plaintext: &[u8], aad: &[u8]) -> Result<Vec<u8>, CryptoError> {
    let cipher = Aes256Gcm::new(key.into());
    let mut nonce_bytes = random_bytes(12);
    let nonce = aes_gcm::Nonce::from_slice(&nonce_bytes);
    cipher
        .encrypt(
            nonce,
            Payload {
                msg: plaintext,
                aad,
            },
        )
        .map(|ct| {
            nonce_bytes.extend_from_slice(&ct);
            nonce_bytes
        })
        .map_err(|_| CryptoError::Failure)
}

pub fn aes_gcm_decrypt(key: &[u8; 32], data: &[u8], aad: &[u8]) -> Result<Vec<u8>, CryptoError> {
    if data.len() < 12 {
        return Err(CryptoError::Failure);
    }
    let (nonce_bytes, ct) = data.split_at(12);
    let cipher = Aes256Gcm::new(key.into());
    cipher
        .decrypt(
            aes_gcm::Nonce::from_slice(nonce_bytes),
            Payload { msg: ct, aad },
        )
        .map_err(|_| CryptoError::Failure)
}

/// AES-256-CBC (used by the legacy transport framing).
pub fn aes_cbc_encrypt(key: &[u8; 32], iv: &[u8; 16], plaintext: &[u8]) -> Vec<u8> {
    use cbc::cipher::{BlockEncryptMut, KeyIvInit};
    type Enc = cbc::Encryptor<aes::Aes256>;
    Enc::new_from_slices(key, iv)
        .expect("cbc key/iv")
        .encrypt_padded_vec_mut::<cbc::cipher::block_padding::Pkcs7>(plaintext)
}

pub fn aes_cbc_decrypt(key: &[u8; 32], iv: &[u8; 16], ciphertext: &[u8]) -> Result<Vec<u8>, CryptoError> {
    use cbc::cipher::{BlockDecryptMut, KeyIvInit};
    type Dec = cbc::Decryptor<aes::Aes256>;
    if ciphertext.is_empty() || ciphertext.len() % 16 != 0 {
        return Err(CryptoError::Failure);
    }
    Dec::new_from_slices(key, iv)
        .map_err(|_| CryptoError::Failure)?
        .decrypt_padded_vec_mut::<cbc::cipher::block_padding::Pkcs7>(ciphertext)
        .map_err(|_| CryptoError::Failure)
}

/// WhatsApp transport frame: 3-byte big-endian length prefix.
pub fn frame(data: &[u8]) -> Vec<u8> {
    let len = data.len();
    let mut out = Vec::with_capacity(len + 3);
    out.push((len >> 16) as u8);
    out.push((len >> 8) as u8);
    out.push(len as u8);
    out.extend_from_slice(data);
    out
}

pub fn unframe(buf: &[u8]) -> Option<(Vec<u8>, usize)> {
    if buf.len() < 3 {
        return None;
    }
    let len = ((buf[0] as usize) << 16) | ((buf[1] as usize) << 8) | buf[2] as usize;
    if buf.len() < 3 + len {
        return None;
    }
    Some((buf[3..3 + len].to_vec(), 3 + len))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip_gcm() {
        let key: [u8; 32] = random_bytes(32).try_into().unwrap();
        let ct = aes_gcm_encrypt(&key, b"exwa", b"aad").unwrap();
        let pt = aes_gcm_decrypt(&key, &ct, b"aad").unwrap();
        assert_eq!(pt, b"exwa");
    }

    #[test]
    fn roundtrip_cbc() {
        let key: [u8; 32] = random_bytes(32).try_into().unwrap();
        let iv: [u8; 16] = random_bytes(16).try_into().unwrap();
        let ct = aes_cbc_encrypt(&key, &iv, b"liquid glass");
        let pt = aes_cbc_decrypt(&key, &iv, &ct).unwrap();
        assert_eq!(pt, b"liquid glass");
    }

    #[test]
    fn roundtrip_frame() {
        let data = b"hello whatsapp";
        let f = frame(data);
        let (out, used) = unframe(&f).unwrap();
        assert_eq!(out, data);
        assert_eq!(used, f.len());
    }

    /// The libsignal DJB scheme (used by WA cert chains): mont u -> edwards
    /// conversion + ed25519 must roundtrip through the reference signer shape.
    #[test]
    fn djb_signature_roundtrip() {
        let secret: [u8; 32] = random_bytes(32).try_into().unwrap();
        let msg = b"intermediate details payload";
        let (sig, mont_pub) = djb_sign(&secret, msg);
        assert!(djb_verify(&mont_pub, msg, &sig), "valid signature must verify");
        let mut bad = sig;
        bad[40] ^= 0x40;
        assert!(!djb_verify(&mont_pub, msg, &bad), "tampered signature must fail");
        let mut other = mont_pub;
        other[3] ^= 1;
        assert!(!djb_verify(&other, msg, &sig), "wrong key must fail");
    }

    /// djb_verify must REJECT plain ed25519 signatures (the schemes differ).
    #[test]
    fn djb_verify_rejects_plain_ed25519() {
        let (sig, pub_bytes) = sign_ed25519(&random_bytes(32).try_into().unwrap(), b"msg");
        assert!(!djb_verify(&pub_bytes, b"msg", &sig));
    }
}

#[cfg(test)]
mod tests2 {
    use super::*;

    /// Cross-validated against Node: pbkdf2Sync('ABCD2345', salt 0x11*32,
    /// 131072, 32, 'sha256') + aes-256-ctr — the exact pairing-code KDF.
    #[test]
    fn pairing_kdf_matches_node() {
        let code = b"ABCD2345";
        let salt = [0x11u8; 32];
        let iv = [0x22u8; 16];
        let pubk = [0x33u8; 32];
        let key = pbkdf2_sha256(code, &salt, 131072, 32);
        assert_eq!(
            hex::encode(&key),
            "9c8dc882f2e97ed7857ab317c56d464b4e381f75e0935f9f8a0a11c9e3cad4e2",
            "PBKDF2-HMAC-SHA256 must match Node pbkdf2Sync"
        );
        let mut k32 = [0u8; 32];
        k32.copy_from_slice(&key);
        let ct = aes256_ctr(&k32, &iv, &pubk);
        assert_eq!(
            hex::encode(&ct),
            "d41851f26d18de71feaf9542deab60ec505001c7b7bfdebcfa0df0069be8a9f8",
            "AES-256-CTR must match Node aes-256-ctr"
        );
    }
}
