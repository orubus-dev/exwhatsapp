// Offline interoperability check. All participants are freshly generated test identities.
use exwa_core::{signal::*, pipeline::payload_prekey_message};
fn main() {
    let v: serde_json::Value = serde_json::from_reader(std::io::stdin()).unwrap();
    let get = |field: &str| v[field].as_str().unwrap().to_owned();
    let packet = payload_prekey_message(&hex::decode(get("packet")).unwrap()).unwrap();
    let keys = PreKeyLookup {
        identity_private: get("identity"),
        signed_prekey: PreKey { id: 1, private: get("signed") },
        one_time: Some(PreKey { id: 42, private: get("ot") }),
    };
    let mut session = Session::default();
    let text = receive_prekey_message(&mut session, &packet, &keys).unwrap();
    assert_eq!(text, b"offline fixture");
    println!("{}",hex::encode(encrypt_message(&mut session, b"offline reply").payload));
}
