//! Minimal protobuf message layer (hand-written prost structs — no protoc
//! dependency anywhere in the build chain).
//!
//! TODO(PROTOCOL): grow this file field-by-field against the real
//! WAWebMessageProtobuf schema as features land (replies, media, reactions).

use prost::Message as _;

/// What the app persists / exposes over the socket API.
#[derive(Clone, PartialEq, prost::Message)]
pub struct MessageKey {
    #[prost(string, optional, tag = "1")]
    pub remote_jid: Option<String>,
    #[prost(bool, optional, tag = "2")]
    pub from_me: Option<bool>,
    #[prost(string, optional, tag = "3")]
    pub id: Option<String>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct Conversation {
    #[prost(string, optional, tag = "1")]
    pub text: Option<String>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ExtendedTextMessage {
    #[prost(string, optional, tag = "1")]
    pub text: Option<String>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ImageMessage {
    #[prost(string, optional, tag = "1")]
    pub url: Option<String>,
    #[prost(string, optional, tag = "2")]
    pub mimetype: Option<String>,
    #[prost(string, optional, tag = "3")]
    pub caption: Option<String>,
    #[prost(uint32, optional, tag = "4")]
    pub file_length: Option<u32>,
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct ProtocolMessage {
    #[prost(message, optional, tag = "1")]
    pub key: Option<MessageKey>,
    #[prost(enumeration = "protocol_message::Type", tag = "2")]
    pub r#type: i32,
    #[prost(uint64, optional, tag = "3")]
    pub ephemeral_expiry_timestamp: Option<u64>,
}

pub mod protocol_message {
    #[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, prost::Enumeration)]
    #[repr(i32)]
    pub enum Type {
        Revoke = 0,
        EphemeralSyncResponse = 1,
    }
}

#[derive(Clone, PartialEq, prost::Message)]
pub struct Message {
    #[prost(message, optional, tag = "1")]
    pub conversation: Option<Conversation>,
    #[prost(message, optional, tag = "2")]
    pub extended_text_message: Option<ExtendedTextMessage>,
    #[prost(message, optional, tag = "3")]
    pub image_message: Option<ImageMessage>,
    #[prost(message, optional, tag = "4")]
    pub protocol_message: Option<ProtocolMessage>,
}

/// Envelope for anything moving through the transport.
#[derive(Clone, PartialEq, prost::Message)]
pub struct WebMessageInfo {
    #[prost(message, optional, tag = "1")]
    pub key: Option<MessageKey>,
    #[prost(message, optional, tag = "3")]
    pub message: Option<Message>,
    #[prost(uint64, optional, tag = "4")]
    pub timestamp: Option<u64>,
    #[prost(string, optional, tag = "5")]
    pub status: Option<String>,
}

/// WhatsApp "binary node" tree (list/attrs semantics), the XML-like layer
/// above protobuf. Used for IQ/ack/pairing stanzas.
#[derive(Clone, Debug, PartialEq)]
pub struct Node {
    pub tag: String,
    pub attrs: Vec<(String, String)>,
    pub content: NodeContent,
}

#[derive(Clone, Debug, PartialEq)]
pub enum NodeContent {
    None,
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

    pub fn attr(&self, key: &str) -> Option<&str> {
        self.attrs
            .iter()
            .find(|(k, _)| k == key)
            .map(|(_, v)| v.as_str())
    }

    /// IQ stanza wrapper: <iq to="s.whatsapp.net" type="set" id=".."><node/></iq>
    pub fn iq_set(to: &str, id: &str, inner: Node) -> Node {
        Node {
            tag: "iq".to_string(),
            attrs: vec![
                ("to".to_string(), to.to_string()),
                ("type".to_string(), "set".to_string()),
                ("id".to_string(), id.to_string()),
            ],
            content: NodeContent::Children(vec![inner]),
        }
    }

    /// Pairing-code request: <pair-code ... /> inside <iq>.
    /// TODO(PROTOCOL): final attr set is confirmed during on-device testing.
    pub fn pair_code_request(phone: &str, code_id: &str) -> Node {
        Node {
            tag: "pair-code".to_string(),
            attrs: vec![
                ("jid".to_string(), format!("{phone}@s.whatsapp.net")),
                ("id".to_string(), code_id.to_string()),
            ],
            content: NodeContent::None,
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
        let tag = &self.tag;
        let head = format!("{pad}<{tag} {attrs}>");
        match &self.content {
            NodeContent::None => head,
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

pub fn encode_web_message(msg: &WebMessageInfo) -> Vec<u8> {
    let mut buf = Vec::with_capacity(msg.encoded_len());
    msg.encode(&mut buf).expect("encode web message");
    buf
}

pub fn decode_web_message(bytes: &[u8]) -> Option<WebMessageInfo> {
    WebMessageInfo::decode(bytes).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn web_message_roundtrip() {
        let msg = WebMessageInfo {
            key: Some(MessageKey {
                remote_jid: Some("1234@s.whatsapp.net".into()),
                from_me: Some(false),
                id: Some("EXWA0001".into()),
            }),
            message: Some(Message {
                conversation: Some(Conversation { text: Some("liquid glass".into()) }),
                ..Default::default()
            }),
            timestamp: Some(1_765_000_000_000),
            status: None,
        };
        let bytes = encode_web_message(&msg);
        let back = decode_web_message(&bytes).unwrap();
        assert_eq!(
            back.message.unwrap().conversation.unwrap().text.unwrap(),
            "liquid glass"
        );
    }

    #[test]
    fn node_dump() {
        let n = Node::iq_set("s.whatsapp.net", "EXWAID1", Node::pair_code_request("+2348012345678", "c1"));
        let s = n.dump(0);
        assert!(s.contains("<iq"));
        assert!(s.contains("pair-code"));
    }
}
