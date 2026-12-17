//! Bound retry receipts across reconnects. Never replay an outgoing message.
use super::*;
use crate::store::Store;

pub(super) fn request(db: &Store, creds: &mut Creds, msg: &proto::Node) -> Option<proto::Node> {
    let id = msg.attr("id")?;
    let from = msg.attr("from")?;
    let timestamp = msg.attr("t")?;
    if id.is_empty() || from.is_empty() || timestamp.parse::<u64>().is_err() {
        return None;
    }
    let author = msg.attr("participant").unwrap_or("");
    let hash = crypto::sha256(format!("{from}\0{author}\0{id}").as_bytes());
    let key = format!("retry:{}", hex::encode(hash));
    let count = db
        .load_pref(&key)
        .ok()
        .map(|n| n.parse::<u8>().unwrap_or(3))
        .unwrap_or(0);
    if count >= 3 {
        return None;
    }
    let attempt = (count + 1).to_string();
    let mut receipt =
        proto::Node::new("receipt", vec![("id", id), ("to", from), ("type", "retry")]);
    for name in ["participant", "recipient"] {
        if let Some(addr) = msg.attr(name) {
            receipt.attrs.push((name.into(), addr.into()));
        }
    }
    let mut children = vec![
        proto::Node::new(
            "retry",
            vec![
                ("count", &attempt),
                ("id", id),
                ("t", timestamp),
                ("v", "1"),
            ],
        ),
        child_bytes("registration", &be32(creds.registration_id)),
    ];
    if count > 0 && !creds.device_identity.is_empty() {
        let device = hex::decode(&creds.device_identity).ok()?;
        let signature = hex::decode(&creds.signed_prekey.signature).ok()?;
        if signature.len() != 64 {
            return None;
        }
        let next = creds
            .next_prekey_id
            .max(db.next_unused_prekey().ok()?)
            .max(1);
        if next > 0x00ff_ffff {
            return None;
        }
        let pair = crypto::X25519Pair::generate();
        let mut prekey = proto::Node::new("key", vec![]);
        prekey.content = proto::NodeContent::Children(vec![
            child_bytes("id", &be24(next)),
            child_bytes("value", &pair.public),
        ]);
        let mut signed = proto::Node::new("skey", vec![]);
        signed.content = proto::NodeContent::Children(vec![
            child_bytes("id", &be24(creds.signed_prekey.key_id)),
            child_bytes("value", &creds.signed_prekey_pair().public),
            child_bytes("signature", &signature),
        ]);
        let mut keys = proto::Node::new("keys", vec![]);
        keys.content = proto::NodeContent::Children(vec![
            child_bytes("type", &[5]),
            child_bytes("identity", &creds.identity_public()),
            prekey,
            signed,
            child_bytes("device-identity", &device),
        ]);
        db.save_pref(&format!("prekey:{next}"), &hex::encode(pair.private))
            .ok()?;
        creds.next_prekey_id = next + 1;
        db.save_pref("creds", &serde_json::to_string(creds).ok()?)
            .ok()?;
        children.push(keys);
    }
    db.save_pref(&key, &attempt).ok()?;
    receipt.content = proto::NodeContent::Children(children);
    Some(receipt)
}

#[test]
fn retry_preserves_routing_advances_prekeys_and_stops() {
    let db = Store::open(":memory:").unwrap();
    let mut creds = Creds::generate();
    creds.device_identity = "aabb".into();
    let msg = proto::Node::new(
        "message",
        vec![
            ("id", "test"),
            ("from", "123@g.us"),
            ("participant", "1:4@lid"),
            ("t", "1234"),
        ],
    );
    let first = request(&db, &mut creds, &msg).unwrap();
    assert_eq!(first.attr("participant"), Some("1:4@lid"));
    assert_eq!(first.attr("to"), Some("123@g.us"));
    assert_eq!(first.child("retry").unwrap().attr("count"), Some("1"));
    assert!(first.child("keys").is_none());
    let second = request(&db, &mut creds, &msg).unwrap();
    let keys = second.child("keys").unwrap();
    assert_eq!(
        keys.child("key")
            .unwrap()
            .child("value")
            .unwrap()
            .bytes()
            .unwrap()
            .len(),
        32
    );
    assert_eq!(
        keys.child("skey")
            .unwrap()
            .child("signature")
            .unwrap()
            .bytes()
            .unwrap()
            .len(),
        64
    );
    let cursor = creds.next_prekey_id;
    assert!(db.load_pref(&format!("prekey:{}", cursor - 1)).is_ok());
    assert!(request(&db, &mut creds, &msg).is_some());
    assert_eq!(creds.next_prekey_id, cursor + 1);
    assert!(request(&db, &mut creds, &msg).is_none());
}
