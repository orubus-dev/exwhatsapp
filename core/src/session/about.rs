//! Live About lookups and single-shot updates for the linked account.
//! About text and privacy decisions are never stored or broadcast.
use super::*;
use crate::pipeline::{now_millis, strip_device};
use crate::proto::{Node, NodeContent};
use crate::store::Store;
use serde_json::Value;

#[cfg(feature = "native-calls")]
use wacore::iq::mex_operations::update_text_status::DOC_ID;
#[cfg(not(feature = "native-calls"))]
const DOC_ID: &str = "9152604461510864";

const UNAVAILABLE: &str = "About unavailable";
const INVALID: &str = "Check About";
const UNCONFIRMED: &str = "About update unconfirmed";

fn branch(tag: &str, attrs: Vec<(&str, &str)>, children: Vec<Node>) -> Node {
    let mut node = Node::new(tag, attrs);
    node.content = NodeContent::Children(children);
    node
}

fn iq(namespace: &str, query: Node) -> Node {
    let id = hex::encode(crypto::random_bytes(12));
    branch(
        "iq",
        vec![
            ("id", &id),
            ("type", "get"),
            ("to", "@s.whatsapp.net"),
            ("xmlns", namespace),
        ],
        vec![query],
    )
}

fn lookup(db: &Store, jid: &str) -> Node {
    let sid = hex::encode(crypto::random_bytes(12));
    let query = branch(
        "query",
        vec![],
        vec![
            Node::new("status", vec![]),
            Node::new("text_status", vec![]),
        ],
    );
    let mut user = Node::new("user", vec![("jid", jid)]);
    #[cfg(feature = "native-calls")]
    if let Some(token) = contact_token(db, jid) {
        user.content = NodeContent::Children(vec![token]);
    }
    iq(
        "usync",
        branch(
            "usync",
            vec![
                ("mode", "query"),
                ("context", "interactive"),
                ("sid", &sid),
                ("last", "true"),
                ("index", "0"),
            ],
            vec![query, branch("list", vec![], vec![user])],
        ),
    )
}

fn payload(node: &Node) -> Option<&[u8]> {
    match &node.content {
        NodeContent::Bytes(bytes) => Some(bytes),
        NodeContent::Str(text) => Some(text.as_bytes()),
        _ => None,
    }
}

fn about(text: &str, emoji: &str, expires: i64) -> Value {
    json!({"text": text, "emoji": emoji, "expiresAt": expires})
}

fn denied(node: &Node) -> bool {
    node.child("error").is_some()
        || node.attr("error").is_some()
        || node.attr("code").is_some_and(|c| c != "200")
}

fn read(iq: &Node, jid: &str, alias: Option<&str>, now: i64) -> Result<Value, &'static str> {
    let sync = iq.child("usync").ok_or(UNAVAILABLE)?;
    let user = sync
        .child("list")
        .ok_or(UNAVAILABLE)?
        .children()
        .iter()
        .find(|node| {
            node.tag == "user"
                && node
                    .attr("jid")
                    .is_some_and(|id| id == jid || Some(id) == alias)
        })
        .ok_or(UNAVAILABLE)?;
    let empty = || about("", "", 0);
    // A privacy response or cleared/expired modern About must never reveal
    // an older value from the legacy status field.
    for scope in [Some(sync), sync.child("result"), Some(user)]
        .into_iter()
        .flatten()
    {
        if denied(scope)
            || scope.child("text_status").is_some_and(denied)
            || scope.child("status").is_some_and(denied)
        {
            return Ok(empty());
        }
    }
    if let Some(status) = user.child("text_status") {
        let text = status.attr("text").unwrap_or_default();
        let emoji = status
            .child("emoji")
            .and_then(|n| n.attr("content"))
            .unwrap_or_default();
        if text.is_empty() && emoji.is_empty() {
            return Ok(empty());
        }
        let expires = match status.attr("ephemeral_duration_sec") {
            None | Some("-1") => 0,
            Some(raw) => {
                let duration = raw.parse::<u32>().map_err(|_| UNAVAILABLE)?;
                if duration == 0 {
                    return Ok(empty());
                }
                let mut updated = status
                    .attr("last_update_time")
                    .and_then(|t| t.parse::<i64>().ok())
                    .ok_or(UNAVAILABLE)?;
                if updated >= 1_000_000_000_000 {
                    updated /= 1000;
                }
                let expiry = updated + i64::from(duration);
                if expiry <= now {
                    return Ok(empty());
                }
                expiry
            }
        };
        return Ok(about(text, emoji, expires));
    }
    let bytes = user.child("status").and_then(payload).unwrap_or_default();
    Ok(about(
        std::str::from_utf8(bytes).map_err(|_| UNAVAILABLE)?,
        "",
        0,
    ))
}

async fn session(
    shared: &Arc<Shared>,
) -> Result<(mpsc::UnboundedSender<Cmd>, crate::creds::MeEntry), String> {
    if !shared.connected.load(Ordering::SeqCst) {
        return Err("Offline".into());
    }
    // Bind to this session so a reconnect cannot replay an edit or token.
    let tx = wait_session(shared, 0).await.ok_or("Offline")?;
    let creds = load_creds(shared);
    let me = creds.me.filter(|_| creds.registered).ok_or("Not linked")?;
    Ok((tx, me))
}

pub(crate) async fn get(shared: &Arc<Shared>, params: &Value) -> Result<Value, String> {
    let (tx, me) = session(shared).await?;
    let own = strip_device(&me.id);
    let lid = strip_device(&me.lid);
    let jid = match params.get("jid") {
        None => own.as_str(),
        Some(value) => value.as_str().ok_or("Invalid contact")?,
    };
    if !presence_address(jid) {
        return Err("Invalid contact".into());
    }
    let (request, alias) = {
        let db = db_of(shared);
        let alias = if jid == own {
            presence_address(&lid).then_some(lid)
        } else if jid == lid {
            presence_address(&own).then_some(own.clone())
        } else {
            let alias = presence_alias(&db, jid);
            let known = |id: &str| {
                db.list_chat_row(id).is_some() || db.load_pref(&format!("contact:{id}")).is_ok()
            };
            if !known(jid) && !alias.as_deref().is_some_and(known) {
                return Err("Unknown contact".into());
            }
            alias
        };
        (lookup(&db, jid), alias)
    };
    let result = send_iq_on(tx, request).await?;
    Ok(read(&result, jid, alias.as_deref(), now_millis() / 1000)?)
}

fn edit(params: &Value) -> Result<Value, &'static str> {
    if params.get("jid").is_some() {
        return Err(INVALID);
    }
    let text = params["text"].as_str().ok_or(INVALID)?.trim();
    let emoji = match params.get("emoji") {
        Some(value) => value.as_str().ok_or(INVALID)?.trim(),
        None => "",
    };
    let duration = params["duration"].as_i64().ok_or(INVALID)?;
    if !(-1..=i64::from(i32::MAX)).contains(&duration)
        || (duration == 0) != (text.is_empty() && emoji.is_empty())
        || text.chars().count() > 139
        || emoji.chars().count() > 32
        || text.chars().any(|c| c.is_control() && c != '\n')
        || emoji.chars().any(char::is_control)
    {
        return Err(INVALID);
    }
    let mut input =
        json!({"text": (!text.is_empty()).then_some(text), "ephemeral_duration_sec": duration});
    if !emoji.is_empty() {
        input["emoji"] = json!({"content": emoji});
    }
    Ok(input)
}

fn mutation(input: &Value) -> Node {
    let mut query = Node::new("query", vec![("query_id", DOC_ID)]);
    query.content = NodeContent::Bytes(
        json!({"variables":{"input": input}})
            .to_string()
            .into_bytes(),
    );
    iq("w:mex", query)
}

fn acknowledged(iq: &Node) -> Result<(), &'static str> {
    let bytes = iq.child("result").and_then(payload).ok_or(UNCONFIRMED)?;
    let response: Value = serde_json::from_slice(bytes).map_err(|_| UNCONFIRMED)?;
    if iq.attr("type") != Some("result")
        || !(response["errors"].is_null()
            || response["errors"].as_array().is_some_and(Vec::is_empty))
        || response["data"]["xwa2_update_text_status"]["result"] != "SUCCESS"
    {
        return Err(UNCONFIRMED);
    }
    Ok(())
}

pub(crate) async fn set(shared: &Arc<Shared>, params: &Value) -> Result<Value, String> {
    let input = edit(params)?;
    let (tx, _) = session(shared).await?;
    let result = send_iq_on(tx, mutation(&input)).await?;
    acknowledged(&result)?;
    let duration = input["ephemeral_duration_sec"].as_i64().unwrap_or_default();
    let expires = if duration > 0 {
        now_millis() / 1000 + duration
    } else {
        0
    };
    Ok(about(
        input["text"].as_str().unwrap_or_default(),
        input["emoji"]["content"].as_str().unwrap_or_default(),
        expires,
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    const PHONE: &str = "12025550123@s.whatsapp.net";
    const LID: &str = "12@lid";

    fn response(fields: Vec<Node>) -> Node {
        let user = branch("user", vec![("jid", LID)], fields);
        let list = branch("list", vec![], vec![user]);
        branch(
            "iq",
            vec![("type", "result")],
            vec![branch("usync", vec![], vec![list])],
        )
    }

    #[test]
    #[cfg(feature = "native-calls")]
    fn lookup_sends_only_the_requested_user_and_verified_token() {
        let db = Store::open(":memory:").unwrap();
        assert!(db.remember_number(LID, PHONE));
        db.save_pref("tc-call:12@lid", &format!("{}:aabb", now_millis() / 1000))
            .unwrap();
        let iq = lookup(&db, PHONE);
        let sync = iq.child("usync").unwrap();
        let query = sync.child("query").unwrap();
        assert!(query.child("status").is_some() && query.child("text_status").is_some());
        let users = sync.child("list").unwrap().children();
        assert_eq!(users.len(), 1);
        assert_eq!(users[0].attr("jid"), Some(PHONE));
        assert_eq!(
            users[0].child("tctoken").unwrap().bytes().unwrap(),
            &[0xaa, 0xbb]
        );
        assert!(db.remember_number("13@lid", PHONE));
        let ambiguous = lookup(&db, PHONE);
        let user = ambiguous
            .child("usync")
            .unwrap()
            .child("list")
            .unwrap()
            .child("user")
            .unwrap();
        assert!(user.child("tctoken").is_none());
    }

    #[test]
    fn read_matches_verified_peer_and_prefers_live_about() {
        let current = branch(
            "text_status",
            vec![
                ("text", "Here"),
                ("ephemeral_duration_sec", "60"),
                ("last_update_time", "1700000000000"),
            ],
            vec![Node::new("emoji", vec![("content", "🌙")])],
        );
        let reply = response(vec![child_bytes("status", b"Old"), current]);
        assert!(read(&reply, PHONE, None, 1700000000).is_err());
        assert_eq!(
            read(&reply, PHONE, Some(LID), 1700000000).unwrap(),
            about("Here", "🌙", 1700000060)
        );
        assert_eq!(
            read(&reply, LID, None, 1700000060).unwrap(),
            about("", "", 0)
        );
        let legacy = response(vec![child_bytes("status", b"Hello")]);
        assert_eq!(read(&legacy, LID, None, 0).unwrap(), about("Hello", "", 0));
    }

    #[test]
    fn hidden_or_cleared_about_never_returns_old_text() {
        for node in [
            Node::new("text_status", vec![]),
            Node::new("text_status", vec![("code", "401")]),
            branch(
                "text_status",
                vec![],
                vec![Node::new("error", vec![("code", "403")])],
            ),
        ] {
            let reply = response(vec![child_bytes("status", b"Old"), node]);
            assert_eq!(read(&reply, LID, None, 1).unwrap(), about("", "", 0));
        }
    }

    #[test]
    fn own_mutation_handles_emoji_expiry_and_clear() {
        let input = edit(&json!({"text":" Here ", "emoji":"🌙","duration":60})).unwrap();
        let iq = mutation(&input);
        assert_eq!(iq.attr("xmlns"), Some("w:mex"));
        let query = iq.child("query").unwrap();
        assert_eq!(query.attr("query_id"), Some("9152604461510864"));
        let payload: Value = serde_json::from_slice(query.bytes().unwrap()).unwrap();
        assert_eq!(
            payload,
            json!({"variables":{"input":{"text":"Here","emoji":{"content":"🌙"},"ephemeral_duration_sec":60}}})
        );
        assert_eq!(
            edit(&json!({"text":"","duration":0})).unwrap(),
            json!({"text":null,"ephemeral_duration_sec":0})
        );
        assert_eq!(
            edit(&json!({"text":"","emoji":"💡","duration":-1})).unwrap(),
            json!({"text":null,"emoji":{"content":"💡"},"ephemeral_duration_sec":-1})
        );
        for params in [
            json!({"text":"Other","duration":-1,"jid":PHONE}),
            json!({"text":"Oops","duration":0}),
            json!({"text":"","duration":-1}),
            json!({"text":"Oops","duration":-2}),
        ] {
            assert!(edit(&params).is_err());
        }
    }

    #[test]
    fn edit_needs_explicit_success_without_errors() {
        let result = |body: Value| {
            branch(
                "iq",
                vec![("type", "result")],
                vec![child_bytes("result", body.to_string().as_bytes())],
            )
        };
        let mut ok = json!({"data":{"xwa2_update_text_status":{"result":"SUCCESS"}}});
        assert!(acknowledged(&result(ok.clone())).is_ok());
        ok["errors"] = json!([{"message":"denied"}]);
        assert!(acknowledged(&result(ok)).is_err());
        assert!(acknowledged(&result(
            json!({"data":{"xwa2_update_text_status":{"result":"FAILED"}}})
        ))
        .is_err());
        assert!(acknowledged(&Node::new("iq", vec![("type", "result")])).is_err());
    }
}
