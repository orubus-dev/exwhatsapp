//! Explicit, single-shot creation requests. These mutations never enter the
//! message outbox. Losing an acknowledgement must not create a second space.
use super::*;
use crate::proto::{Node, NodeContent};
use serde_json::Value;

const UNKNOWN: &str = "Creation unconfirmed";
const INVALID: &str = "Check creation details";
const DENIED: &str = "Creation declined";
const OWNER: &str = "Account changed";
// Protocol query identifier used by the bundled Baileys newsletter mutation.
// A changed or unsupported response must fail closed, never create a local mock.
const NEWSLETTER_CREATE: &str = "8823471724422422";

fn node(tag: &str, attrs: Vec<(&str, &str)>, children: Vec<Node>) -> Node {
    let mut n = Node::new(tag, attrs);
    n.content = NodeContent::Children(children);
    n
}

fn request(params: &Value, own_lid: &str) -> Result<Node, &'static str> {
    if params["confirmed"] != true {
        return Err(INVALID);
    }
    let kind = params["kind"].as_str().ok_or(INVALID)?;
    let name = params["name"].as_str().ok_or(INVALID)?.trim();
    let description = params["description"].as_str().ok_or(INVALID)?.trim();
    let members = params["members"].as_array().ok_or(INVALID)?;
    if name.is_empty()
        || name.chars().count() > 100
        || name.chars().any(char::is_control)
        || description.chars().count() > 512
        || description.chars().any(|c| c.is_control() && c != '\n')
        || (kind != "group" && !members.is_empty())
    {
        return Err(INVALID);
    }
    let id = hex::encode_upper(crypto::random_bytes(12));
    let key = format!("3EB0{}", hex::encode_upper(crypto::random_bytes(9)));
    let content = match kind {
        "group" => {
            if !description.is_empty() || !(1..=256).contains(&members.len()) {
                return Err(INVALID);
            }
            let mut seen = std::collections::HashSet::new();
            let mut roster = Vec::with_capacity(members.len());
            let me = format!(
                "{}@s.whatsapp.net",
                params["owner"].as_str().ok_or(INVALID)?
            );
            for member in members {
                let jid = member.as_str().ok_or(INVALID)?;
                if !group::valid_member(jid)
                    || jid == me
                    || jid == own_lid
                    || !seen.insert(jid)
                    || jid
                        .strip_suffix("@s.whatsapp.net")
                        .is_some_and(|n| n.starts_with('0') || !(7..=15).contains(&n.len()))
                {
                    return Err(INVALID);
                }
                roster.push(Node::new("participant", vec![("jid", jid)]));
            }
            node("create", vec![("subject", name), ("key", &key)], roster)
        }
        "community" => {
            let mut body = Node::new("body", vec![]);
            body.content = NodeContent::Bytes(description.as_bytes().to_vec());
            node(
                "create",
                vec![("subject", name)],
                vec![
                    node("description", vec![("id", &key[..12])], vec![body]),
                    Node::new(
                        "parent",
                        vec![("default_membership_approval_mode", "request_required")],
                    ),
                    Node::new("allow_non_admin_sub_group_creation", vec![]),
                    Node::new("create_general_chat", vec![]),
                ],
            )
        }
        "channel" => {
            let mut query = Node::new("query", vec![("query_id", NEWSLETTER_CREATE)]);
            let details = (!description.is_empty()).then_some(description);
            query.content = NodeContent::Bytes(
                json!({"variables":{"input":{"name":name,"description":details}}})
                    .to_string()
                    .into_bytes(),
            );
            return Ok(node(
                "iq",
                vec![
                    ("id", &id),
                    ("type", "get"),
                    ("to", "@s.whatsapp.net"),
                    ("xmlns", "w:mex"),
                ],
                vec![query],
            ));
        }
        _ => return Err(INVALID),
    };
    Ok(node(
        "iq",
        vec![
            ("id", &id),
            ("type", "set"),
            ("to", "@g.us"),
            ("xmlns", "w:g2"),
        ],
        vec![content],
    ))
}

fn address(raw: &str, domain: &str) -> Result<String, &'static str> {
    let digits = raw.strip_suffix(domain).unwrap_or(raw);
    if !(1..=20).contains(&digits.len()) || !digits.bytes().all(|c| c.is_ascii_digit()) {
        return Err(UNKNOWN);
    }
    Ok(format!("{digits}{domain}"))
}

fn confirmed(kind: &str, iq: &Node, expected_id: &str) -> Result<(String, usize), &'static str> {
    if iq.tag != "iq" || iq.attr("id") != Some(expected_id) || iq.attr("type") != Some("result") {
        return Err(UNKNOWN);
    }
    if kind == "channel" {
        let payload = iq.child("result").and_then(Node::bytes).ok_or(UNKNOWN)?;
        let response: Value = serde_json::from_slice(payload).map_err(|_| UNKNOWN)?;
        if response["errors"].as_array().is_some_and(|a| !a.is_empty()) {
            return Err(DENIED);
        }
        let raw = response["data"]["xwa2_newsletter_create"]["id"]
            .as_str()
            .ok_or(UNKNOWN)?;
        Ok((address(raw, "@newsletter")?, 0))
    } else {
        let group = iq.child("group").ok_or(UNKNOWN)?;
        let failed = group
            .children()
            .iter()
            .filter(|p| p.tag == "participant" && p.attr("error").is_some())
            .count();
        Ok((address(group.attr("id").ok_or(UNKNOWN)?, "@g.us")?, failed))
    }
}

pub(crate) async fn space(shared: &Arc<Shared>, params: &Value) -> Result<Value, String> {
    let owner = params["owner"].as_str().ok_or(OWNER)?;
    if !(7..=15).contains(&owner.len()) || !owner.bytes().all(|c| c.is_ascii_digit()) {
        return Err(OWNER.into());
    }
    if !shared.connected.load(Ordering::SeqCst) {
        return Err("Offline".into());
    }
    // Bind the command to the current connection. A reconnect cannot replay
    // the operation on a different device session.
    let tx = wait_session(shared, 0).await.ok_or("Offline")?;
    let command = {
        let db = db_of(shared);
        if db.load_pref("history_owner").ok().as_deref() != Some(owner) {
            return Err(OWNER.into());
        }
        let creds: Creds =
            serde_json::from_str(&db.load_pref("creds").map_err(|_| OWNER)?).map_err(|_| OWNER)?;
        let me = creds.me.filter(|_| creds.registered).ok_or(OWNER)?;
        if me.id.split([':', '.', '@']).next() != Some(owner) {
            return Err(OWNER.into());
        }
        request(params, &crate::pipeline::strip_device(&me.lid))?
    };
    let id = command.attr("id").ok_or(INVALID)?.to_owned();
    let (reply, rx) = oneshot::channel();
    tx.send(Cmd::SendNode {
        node: command,
        reply: Some(reply),
    })
    .map_err(|_| "Offline")?;
    let iq = tokio::time::timeout(std::time::Duration::from_secs(25), rx)
        .await
        .map_err(|_| UNKNOWN)?
        .map_err(|_| UNKNOWN)?
        .map_err(|e| {
            if e.starts_with("Failed (") || e == "Code refused" || e == "Wait a moment" {
                DENIED
            } else {
                UNKNOWN
            }
        })?;
    let kind = params["kind"].as_str().ok_or(INVALID)?;
    let (jid, failed) = confirmed(kind, &iq, &id)?;
    let stored = {
        let db = db_of(shared);
        if db.load_pref("history_owner").ok().as_deref() != Some(owner) {
            return Err(UNKNOWN.into());
        }
        // A sync event may have inserted the chat before the IQ arrived.
        // Do not replace a real row or touch flags, unread count or messages.
        let name = params["name"].as_str().ok_or(INVALID)?.trim();
        db.add_created_chat(&jid, name, crate::pipeline::now_millis())
            .is_ok()
    };
    shared.emit("chats.updated", json!({}));
    Ok(json!({"jid":jid,"kind":kind,"stored":stored,"failedMembers":failed}))
}

#[cfg(test)]
mod tests {
    use super::*;
    fn sample(kind: &str) -> Value {
        json!({"kind":kind,"confirmed":true,"owner":"2341111222333","name":"Studio","description":"","members":[]})
    }
    #[test]
    fn creation_ack_preserves_synced_chat() {
        let db = crate::store::Store::open(":memory:").unwrap();
        db.add_created_chat("123@g.us", "Current name", 200)
            .unwrap();
        db.add_created_chat("123@g.us", "Old name", 150).unwrap();
        let row = db.list_chat_row("123@g.us").unwrap();
        assert_eq!(row.name, "Current name");
        assert_eq!(row.ts, 200);
    }
    #[test]
    fn group_requires_confirmation_and_real_members() {
        let mut p = sample("group");
        for invalid in [
            json!([]),
            json!(["100@lid", "100@lid"]),
            json!(["200@lid"]),
            json!(["2341111222333@s.whatsapp.net"]),
            json!(["123@g.us"]),
            json!(["status@broadcast"]),
        ] {
            p["members"] = invalid;
            assert!(request(&p, "200@lid").is_err());
        }
        p["members"] = json!(["100@lid", "2341111444555@s.whatsapp.net"]);
        let iq = request(&p, "200@lid").unwrap();
        assert_eq!(iq.attr("xmlns"), Some("w:g2"));
        assert_eq!(iq.child("create").unwrap().children().len(), 2);
        p["confirmed"] = json!(false);
        assert!(request(&p, "200@lid").is_err());
    }
    #[test]
    fn community_policy_and_group_acknowledgment() {
        let mut p = sample("community");
        p["description"] = json!("A group\nfor friends");
        let iq = request(&p, "").unwrap();
        let create = iq.child("create").unwrap();
        assert_eq!(
            create
                .child("parent")
                .unwrap()
                .attr("default_membership_approval_mode"),
            Some("request_required")
        );
        assert!(create.child("create_general_chat").is_some());
        let result = node(
            "iq",
            vec![("type", "result"), ("id", "A")],
            vec![node(
                "group",
                vec![("id", "1222")],
                vec![Node::new("participant", vec![("error", "403")])],
            )],
        );
        assert_eq!(
            confirmed("group", &result, "A"),
            Ok(("1222@g.us".into(), 1))
        );
        assert!(confirmed("community", &result, "B").is_err());
        assert!(confirmed("channel", &result, "A").is_err());
    }
    #[test]
    fn channel_accepts_only_valid_newsletter_ack() {
        let iq = request(&sample("channel"), "").unwrap();
        assert_eq!(iq.attr("xmlns"), Some("w:mex"));
        let query: Value =
            serde_json::from_slice(iq.child("query").unwrap().bytes().unwrap()).unwrap();
        assert_eq!(query["variables"]["input"]["name"], "Studio");
        for (body, expected) in [
            (
                json!({"data":{"xwa2_newsletter_create":{"id":"123@newsletter"}}}),
                Ok(("123@newsletter".into(), 0)),
            ),
            (
                json!({"data":{"xwa2_newsletter_create":{"id":"123@g.us"}}}),
                Err(UNKNOWN),
            ),
            (json!({"errors":[{"message":"refused"}]}), Err(DENIED)),
            (json!({}), Err(UNKNOWN)),
        ] {
            let mut result = Node::new("result", vec![]);
            result.content = NodeContent::Bytes(body.to_string().into_bytes());
            let iq = node("iq", vec![("type", "result"), ("id", "A")], vec![result]);
            assert_eq!(confirmed("channel", &iq, "A"), expected)
        }
    }
}
