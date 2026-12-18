//! WhatsApp binary node codec — the XML-like stanza layer above protobuf.
//!
//! Faithful port of Baileys 7.2.0 WABinary encode/decode (protococktail
//! dictionaries, dictVersion 3). Wire details:
//! - sent node plaintext = [0x00 flag][node bytes] (flag bit 0x02 = deflate)
//! - received node plaintext = [flag][node bytes]; flag & 0x02 -> raw DEFLATE
//! - node = list header (2*attrs + 1 [+1 if content]) then tag string, attrs, content
//! - tokens: single-byte dict, 4 double-byte dicts, nibble/hex packing, JIDs

use crate::dict::{DOUBLE_BYTE_TOKENS, SINGLE_BYTE_TOKENS};
use crate::proto::{Node, NodeContent};

pub const NOISE_PATTERN: &[u8; 32] = b"Noise_XX_25519_AESGCM_SHA256\0\0\0\0";

/// ['W', 'A', 6, DICT_VERSION] — the connection header authenticated at start.
pub fn wa_conn_header() -> Vec<u8> {
    vec![87, 65, 6, crate::dict::DICT_VERSION]
}

const TAG_LIST_EMPTY: u8 = 0;
const TAG_DICT_0: u8 = 236;
const TAG_AD_JID: u8 = 247;
const TAG_LIST_8: u8 = 248;
const TAG_LIST_16: u8 = 249;
const TAG_JID_PAIR: u8 = 250;
const TAG_HEX_8: u8 = 251;
const TAG_BINARY_8: u8 = 252;
const TAG_BINARY_20: u8 = 253;
const TAG_BINARY_32: u8 = 254;
const TAG_NIBBLE_8: u8 = 255;
const PACKED_MAX: usize = 127;

// ---------------- encode ----------------

struct Encoder {
    buf: Vec<u8>,
}

impl Encoder {
    fn push_byte(&mut self, v: u8) {
        self.buf.push(v & 0xff);
    }
    fn push_int(&mut self, v: usize, n: usize) {
        for i in 0..n {
            let shift = (n - 1 - i) * 8;
            self.buf.push((v >> shift) as u8);
        }
    }
    fn push_int16(&mut self, v: usize) {
        self.buf.push((v >> 8) as u8);
        self.buf.push(v as u8);
    }
    fn push_int20(&mut self, v: usize) {
        self.buf.push(((v >> 16) & 0x0f) as u8);
        self.buf.push((v >> 8) as u8);
        self.buf.push(v as u8);
    }
    fn write_byte_length(&mut self, len: usize) {
        if len >= 1 << 20 {
            self.push_byte(TAG_BINARY_32);
            self.push_int(len, 4);
        } else if len >= 256 {
            self.push_byte(TAG_BINARY_20);
            self.push_int20(len);
        } else {
            self.push_byte(TAG_BINARY_8);
            self.push_byte(len as u8);
        }
    }

    fn token_index(&self, s: &str) -> Option<(Option<u8>, u8)> {
        // single-byte dict (index 0 is the empty-list marker, token i = byte i+1)
        for (i, t) in SINGLE_BYTE_TOKENS.iter().enumerate() {
            if *t == s {
                return Some((None, i as u8 + 1));
            }
        }
        for (d, page) in DOUBLE_BYTE_TOKENS.iter().enumerate() {
            for (i, t) in page.iter().enumerate() {
                if *t == s {
                    return Some((Some(d as u8), i as u8));
                }
            }
        }
        None
    }

    fn write_jid(&mut self, user: &str, server: &str, device: Option<u8>, domain_type: u8) {
        match device {
            Some(dev) => {
                self.push_byte(TAG_AD_JID);
                self.push_byte(domain_type);
                self.push_byte(dev);
                self.write_string(user);
            }
            None => {
                self.push_byte(TAG_JID_PAIR);
                if !user.is_empty() {
                    self.write_string(user);
                } else {
                    self.push_byte(TAG_LIST_EMPTY);
                }
                self.write_string(server);
            }
        }
    }

    fn write_string(&mut self, s: &str) {
        if let Some((dict, index)) = self.token_index(s) {
            if let Some(d) = dict {
                self.push_byte(TAG_DICT_0 + d);
            }
            self.push_byte(index);
            return;
        }
        if is_nibble(s) {
            self.write_packed(s, TAG_NIBBLE_8);
            return;
        }
        if is_hex(s) {
            self.write_packed(s, TAG_HEX_8);
            return;
        }
        if let Some((user, server, device, domain)) = parse_jid(s) {
            self.write_jid(&user, &server, device, domain);
            return;
        }
        let bytes = s.as_bytes();
        self.write_byte_length(bytes.len());
        self.buf.extend_from_slice(bytes);
    }

    fn write_packed(&mut self, s: &str, tag: u8) {
        self.push_byte(tag);
        let is_nib = tag == TAG_NIBBLE_8;
        let mut rounded = s.len().div_ceil(2);
        if s.len() % 2 != 0 {
            rounded |= 128;
        }
        self.push_byte(rounded as u8);
        let pack = |c: char| -> u8 {
            if is_nib {
                match c {
                    '-' => 10,
                    '.' => 11,
                    '\0' => 15,
                    _ => c.to_digit(10).unwrap_or(15) as u8,
                }
            } else {
                c.to_digit(16).unwrap_or(15) as u8
            }
        };
        let chars: Vec<char> = s.chars().collect();
        let mut i = 0;
        while i + 1 < chars.len() {
            self.push_byte((pack(chars[i]) << 4) | pack(chars[i + 1]));
            i += 2;
        }
        if chars.len() % 2 != 0 {
            self.push_byte((pack(chars[chars.len() - 1]) << 4) | 0x0f);
        }
    }

    fn write_list_start(&mut self, size: usize) {
        if size == 0 {
            self.push_byte(TAG_LIST_EMPTY);
        } else if size < 256 {
            self.push_byte(TAG_LIST_8);
            self.push_byte(size as u8);
        } else {
            self.push_byte(TAG_LIST_16);
            self.push_int16(size);
        }
    }

    fn encode_node(&mut self, node: &Node) {
        let attrs: Vec<&(String, String)> = node.attrs.iter().collect();
        let has_content = !matches!(node.content, NodeContent::None);
        self.write_list_start(2 * attrs.len() + 1 + if has_content { 1 } else { 0 });
        self.write_string(&node.tag);
        for (k, v) in attrs {
            self.write_string(k);
            self.write_string(v);
        }
        match &node.content {
            NodeContent::None => {}
            NodeContent::Str(v) => self.write_string(v),
            NodeContent::Bytes(b) => {
                self.write_byte_length(b.len());
                self.buf.extend_from_slice(b);
            }
            NodeContent::Children(children) => {
                self.write_list_start(children.len());
                for c in children {
                    self.encode_node(c);
                }
            }
        }
    }
}

/// Encode a node into the frame plaintext the transport expects: [0x00 flag][node].
pub fn encode_node(node: &Node) -> Vec<u8> {
    let mut enc = Encoder { buf: vec![0x00] };
    enc.encode_node(node);
    enc.buf
}

/// JID split: (user, server, device, domainType) — covers the common forms.
fn parse_jid(s: &str) -> Option<(String, String, Option<u8>, u8)> {
    let (user_device, server) = s.split_once('@')?;
    if server != "g.us" && server != "broadcast" && server != "s.whatsapp.net" && server != "lid" && server != "hosted" && server != "hosted.lid" {
        return None;
    }
    if !server.chars().all(|c| c.is_ascii_lowercase() || c == '.') {
        return None;
    }
    let (user, device) = match user_device.split_once(':') {
        Some((u, d)) => match d.parse::<u8>() {
            Ok(v) => (u.to_string(), Some(v)),
            Err(_) => return None,
        },
        None => (user_device.to_string(), None),
    };
    // empty user is valid — Baileys 7.2.1's S_WHATSAPP_NET is '@s.whatsapp.net'
    // and the edge requires the JID_PAIR form for the md handler
    if server == "g.us" && device.is_none() && user.chars().all(|c| c.is_ascii_digit() || c=='-') {
        return Some((user,server.to_string(),None,0));
    }
    if server == "broadcast" && device.is_none() && user == "status" {
        return Some((user,server.to_string(),None,0));
    }
    if !user.is_empty() && !user.chars().all(|c| c.is_ascii_digit()) {
        return None;
    }
    let domain = match server {
        "s.whatsapp.net" => 0,
        "lid" => 1,
        "hosted" => 128,
        "hosted.lid" => 129,
        _ => 0,
    };
    Some((user, server.to_string(), device, domain))
}

fn is_nibble(s: &str) -> bool {
    if s.is_empty() || s.len() > PACKED_MAX {
        return false;
    }
    s.chars().all(|c| c.is_ascii_digit() || c == '-' || c == '.')
}

fn is_hex(s: &str) -> bool {
    if s.is_empty() || s.len() > PACKED_MAX {
        return false;
    }
    // Packed hex has no case bit. Lowercase request IDs must use a literal
    // string, otherwise echoed IQ results never match their pending waiter.
    s.bytes().all(|b| b.is_ascii_digit() || matches!(b, b'A'..=b'F'))
}

// ---------------- decode ----------------

pub struct Decoder<'a> {
    buf: &'a [u8],
    index: usize,
}

impl<'a> Decoder<'a> {
    fn next(&mut self) -> Result<u8, String> {
        if self.index >= self.buf.len() {
            return Err("end of stream".into());
        }
        let v = self.buf[self.index];
        self.index += 1;
        Ok(v)
    }
    fn read_bytes(&mut self, n: usize) -> Result<Vec<u8>, String> {
        if self.index + n > self.buf.len() {
            return Err("end of stream".into());
        }
        let out = self.buf[self.index..self.index + n].to_vec();
        self.index += n;
        Ok(out)
    }
    fn read_int(&mut self, n: usize) -> Result<usize, String> {
        let mut v = 0usize;
        for _ in 0..n {
            v = (v << 8) | self.next()? as usize;
        }
        Ok(v)
    }
    fn read_int20(&mut self) -> Result<usize, String> {
        let a = self.next()? as usize;
        let b = self.next()? as usize;
        let c = self.next()? as usize;
        Ok(((a & 0x0f) << 16) + (b << 8) + c)
    }

    fn read_packed8(&mut self, tag: u8) -> Result<String, String> {
        let start = self.next()?;
        let mut out = String::new();
        for index in 0..(start & 127) {
            let b = self.next()?;
            let hi = unpack(tag, (b & 0xf0) >> 4)?;
            let lo = unpack(tag, b & 0x0f)?;
            out.push(hi);
            if index+1 == (start&127) && start&128 != 0 {
                if b & 15 != 15 {return Err("invalid packed padding".into());}
            } else if lo != '\0' {
                out.push(lo);
            }
        }
        Ok(out)
    }

    fn token_double(&self, dict: u8, index: u8) -> Result<String, String> {
        DOUBLE_BYTE_TOKENS
            .get(dict as usize)
            .and_then(|p| p.get(index as usize))
            .map(|s| s.to_string())
            .ok_or_else(|| "invalid double token".into())
    }

    fn read_ad_jid(&mut self) -> Result<String, String> {
        let domain_type = self.next()?;
        let device = self.next()?;
        let ut = self.next()?;
        let user = self.read_string(ut)?;
        let server = match domain_type {
            0 => "s.whatsapp.net",
            1 => "lid",
            128 => "hosted",
            129 => "hosted.lid",
            _ => "s.whatsapp.net",
        };
        let mut jid = format!("{user}@{server}");
        if device != 0 {
            jid = format!("{user}:{device}@{server}");
        }
        Ok(jid)
    }

    fn read_string(&mut self, tag: u8) -> Result<String, String> {
        // single-byte dict: byte 1..235 maps to SINGLE_BYTE_TOKENS[tag-1]
        // (byte 0 is the empty-list marker, never a string token)
        let n = SINGLE_BYTE_TOKENS.len() as u8;
        if tag >= 1 && tag <= n {
            return Ok(SINGLE_BYTE_TOKENS[(tag - 1) as usize].to_string());
        }
        match tag {
            TAG_DICT_0..=239 => {
                let i2 = self.next()?;
                self.token_double(tag - TAG_DICT_0, i2)
            }
            TAG_LIST_EMPTY => Ok(String::new()),
            TAG_BINARY_8 => {
                let n = self.next()? as usize;
                Ok(String::from_utf8_lossy(&self.read_bytes(n)?).into_owned())
            }
            TAG_BINARY_20 => {
                let n = self.read_int20()?;
                Ok(String::from_utf8_lossy(&self.read_bytes(n)?).into_owned())
            }
            TAG_BINARY_32 => {
                let n = self.read_int(4)?;
                Ok(String::from_utf8_lossy(&self.read_bytes(n)?).into_owned())
            }
            TAG_JID_PAIR => {
                let ti = self.next()?;
                let i = self.read_string(ti)?;
                let tj = self.next()?;
                let j = self.read_string(tj)?;
                if !j.is_empty() {
                    Ok(format!("{i}@{j}"))
                } else {
                    Err("invalid jid pair".into())
                }
            }
            TAG_AD_JID => self.read_ad_jid(),
            TAG_HEX_8 | TAG_NIBBLE_8 => self.read_packed8(tag),
            other => Err(format!("invalid string tag {other}")),
        }
    }

    fn read_list_size(&mut self, tag: u8) -> Result<usize, String> {
        match tag {
            TAG_LIST_EMPTY => Ok(0),
            TAG_LIST_8 => Ok(self.next()? as usize),
            TAG_LIST_16 => self.read_int(2),
            other => Err(format!("invalid list size tag {other}")),
        }
    }

    fn decode_node(&mut self) -> Result<Node, String> {
        let lst = self.next()?;
        let list_size = self.read_list_size(lst)?;
        let tag = self.next()?;
        let header = self.read_string(tag)?;
        if list_size == 0 || header.is_empty() {
            return Err("invalid node".into());
        }
        let attrs_len = (list_size - 1) >> 1;
        let mut attrs = Vec::with_capacity(attrs_len);
        for _ in 0..attrs_len {
            let kt = self.next()?;
            let k = self.read_string(kt)?;
            let vt = self.next()?;
            let v = self.read_string(vt)?;
            attrs.push((k, v));
        }
        let content = if list_size % 2 == 1 {
            NodeContent::None
        } else {
            let t = self.next()?;
            if t == TAG_LIST_EMPTY || t == TAG_LIST_8 || t == TAG_LIST_16 {
                let size = self.read_list_size(t)?;
                let mut children = Vec::with_capacity(size);
                for _ in 0..size {
                    children.push(self.decode_node()?);
                }
                NodeContent::Children(children)
            } else {
                let len = match t {
                    TAG_BINARY_8 => self.next()? as usize,
                    TAG_BINARY_20 => self.read_int20()?,
                    TAG_BINARY_32 => self.read_int(4)?,
                    other => return Err(format!("invalid content tag {other}")),
                };
                NodeContent::Bytes(self.read_bytes(len)?)
            }
        };
        Ok(Node {
            tag: header,
            attrs,
            content,
        })
    }
}

fn unpack(tag: u8, value: u8) -> Result<char, String> {
    if tag == TAG_NIBBLE_8 {
        Ok(match value {
            0..=9 => (b'0' + value) as char,
            10 => '-',
            11 => '.',
            15 => '\0',
            other => return Err(format!("invalid nibble {other}")),
        })
    } else if tag == TAG_HEX_8 {
        Ok(match value {
            0..=9 => (b'0' + value) as char,
            10..=15 => (b'A' + value - 10) as char,
            other => return Err(format!("invalid hex {other}")),
        })
    } else {
        Err("unknown packed tag".into())
    }
}

/// Decode a node from already-unflagged bytes.
pub fn decode_node_plain(bytes: &[u8]) -> Result<Node, String> {
    let mut d = Decoder { buf: bytes, index: 0 };
    d.decode_node()
}

/// Decode a transport plaintext: [flag][node or deflate(node)].
pub fn decode_frame_plaintext(bytes: &[u8]) -> Result<Node, String> {
    if bytes.is_empty() {
        return Err("empty frame".into());
    }
    let flag = bytes[0];
    if flag & 0x02 != 0 {
        let mut out = Vec::new();
        // WhatsApp uses zlib-framed DEFLATE for compressed query responses.
        use std::io::Read;
        const MAX: u64 = 16 * 1024 * 1024;
        let dec = flate2::read::ZlibDecoder::new(&bytes[1..]);
        dec.take(MAX+1).read_to_end(&mut out).map_err(|e|format!("inflate: {e}"))?;
        if out.len() as u64 > MAX { return Err("oversized compressed frame".into()); }
        decode_node_plain(&out)
    } else {
        decode_node_plain(&bytes[1..])
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn roundtrip(node: Node) {
        let encoded = encode_node(&node);
        // strip the 0x00 flag then decode
        let back = decode_node_plain(&encoded[1..]).expect("decode");
        assert_eq!(back.tag, node.tag);
        assert_eq!(back.attrs, node.attrs);
        match (&node.content, &back.content) {
            (NodeContent::None, NodeContent::None) => {}
            (NodeContent::Bytes(a), NodeContent::Bytes(b)) => assert_eq!(a, b),
            (NodeContent::Children(a), NodeContent::Children(b)) => {
                assert_eq!(a.len(), b.len());
                for (x, y) in a.iter().zip(b.iter()) {
                    assert_eq!(x.tag, y.tag);
                    assert_eq!(x.attrs, y.attrs);
                }
            }
            other => panic!("content mismatch: {other:?}"),
        }
    }

    #[test]
    fn compressed_contact_response_roundtrip() {
        use std::io::Write;
        let n=Node::new("iq",vec![("id","fixture"),("type","result")]);
        let mut z=flate2::write::ZlibEncoder::new(vec![2u8],flate2::Compression::fast());
        z.write_all(&encode_node(&n)[1..]).unwrap();
        let wire=z.finish().unwrap();
        assert_eq!(decode_frame_plaintext(&wire).unwrap(),n);
    }

    #[test]
    fn iq_ids_remain_case_sensitive() {
        for id in ["cefeb12345678901234ab01e", "0AbCdeF", "ABC01234", "3EB012000000", "A12BC", "ABCDFFF"] {
            let query = Node::new("iq", vec![("xmlns","usync"),("id",id)]);
            let restored = decode_frame_plaintext(&encode_node(&query)).unwrap();
            assert_eq!(restored.attr("id"), Some(id));
        }
    }

    #[test]
    fn iq_node_roundtrip() {
        let mut n = Node::new("iq", vec![
            ("to", "s.whatsapp.net"),
            ("type", "set"),
            ("id", "171245.7-"),
        ]);
        let mut child = Node::new("link_code_companion_reg", vec![
            ("jid", "2348092773002@s.whatsapp.net"),
            ("stage", "companion_hello"),
            ("should_show_push_notification", "true"),
        ]);
        child.content = NodeContent::Bytes(vec![1, 2, 3, 4, 5]);
        n.content = NodeContent::Children(vec![child]);
        roundtrip(n);
    }

    #[test]
    fn tokens_and_nibbles_roundtrip() {
        assert!(parse_jid("@g.us").is_some());
        roundtrip(Node::new("iq",vec![("to","@g.us")]));
        // tokenized strings survive roundtrips
        let mut n = Node::new("message", vec![
            ("jid", "2348092773002@s.whatsapp.net"),
            ("t", "1757222400"),
        ]);
        n.content = NodeContent::Bytes(b"payload".to_vec());
        roundtrip(n);

        let mut nib = Node::new("list", vec![("count", "12.34")]);
        nib.content = NodeContent::None;
        roundtrip(nib);
    }

    #[test]
    fn real_pairing_hello_encodes() {
        // the exact stanza the pairing flow sends must encode cleanly
        let mut inner = Node::new("link_code_companion_reg", vec![
            ("jid", "2348092773002@s.whatsapp.net"),
            ("stage", "companion_hello"),
            ("should_show_push_notification", "true"),
        ]);
        inner.content = NodeContent::Children(vec![
            Node::new("link_code_pairing_wrapped_companion_ephemeral_pub", vec![]),
            Node::new("companion_server_auth_key_pub", vec![]),
            Node::new("companion_platform_id", vec![]),
            Node::new("companion_platform_display", vec![]),
            Node::new("link_code_pairing_nonce", vec![]),
        ]);
        let mut iq = Node::new("iq", vec![
            ("to", "s.whatsapp.net"),
            ("type", "set"),
            ("id", "123.0-"),
            ("xmlns", "md"),
        ]);
        iq.content = NodeContent::Children(vec![inner]);
        let encoded = encode_node(&iq);
        assert!(encoded.len() > 10);
        assert_eq!(encoded[0], 0x00);
    }

    #[test]
    fn crockford_pairing_code() {
        let code = crate::crypto::bytes_to_crockford(&[0xff, 0xff, 0xff, 0xff, 0xff]);
        assert_eq!(code.len(), 8);
        for c in code.chars() {
            assert!("123456789ABCDEFGHJKLMNPQRSTVWXYZ".contains(c));
        }
    }
}

#[cfg(test)]
mod tests2 {
    use super::*;

    /// Byte-parity fixture: encode the pairing hello exactly like Baileys does
    /// (hex dumped from baileys-6.7.24 encodeBinaryNode) and require an exact
    /// match — this is the wire format the edge validates.
    #[test]
    fn pairing_hello_bytes_match_baileys() {
        let wrapped = vec![0xAAu8; 80];
        let noise_pub = vec![0xBBu8; 32];
        let mut reg = Node::new("link_code_companion_reg", vec![
            ("jid", "2348092773002@s.whatsapp.net"),
            ("stage", "companion_hello"),
            ("should_show_push_notification", "true"),
        ]);
        reg.content = NodeContent::Children(vec![
            Node { tag: "link_code_pairing_wrapped_companion_ephemeral_pub".into(), attrs: vec![], content: NodeContent::Bytes(wrapped) },
            Node { tag: "companion_server_auth_key_pub".into(), attrs: vec![], content: NodeContent::Bytes(noise_pub) },
            Node { tag: "companion_platform_id".into(), attrs: vec![], content: NodeContent::Str("1".into()) },
            Node { tag: "companion_platform_display".into(), attrs: vec![], content: NodeContent::Str("exwa (Android)".into()) },
            Node { tag: "link_code_pairing_nonce".into(), attrs: vec![], content: NodeContent::Str("0".into()) },
        ]);
        let iq = Node {
            tag: "iq".into(),
            attrs: vec![
                ("to".into(), "s.whatsapp.net".into()),
                ("type".into(), "set".into()),
                ("id".into(), "4982.55872-1".into()),
                ("xmlns".into(), "md".into()),
            ],
            content: NodeContent::Children(vec![reg]),
        };
        let out = encode_node(&iq);
        let baileys = "00f80a191103045a08ff064982b55872a116fc026d64f801f808fc176c696e6b5f636f64655f636f6d70616e696f6e5f7265670cfaff872348092773002f03ec8bfc0f636f6d70616e696f6e5f68656c6c6ffc1d73686f756c645f73686f775f707573685f6e6f74696669636174696f6e9bf805f802fc316c696e6b5f636f64655f70616972696e675f777261707065645f636f6d70616e696f6e5f657068656d6572616c5f707562fc50aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaf802fc1d636f6d70616e696f6e5f7365727665725f617574685f6b65795f707562fc20bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbf802fc15636f6d70616e696f6e5f706c6174666f726d5f696455f802fc1a636f6d70616e696f6e5f706c6174666f726d5f646973706c6179fc0e657877612028416e64726f696429f802fc176c696e6b5f636f64655f70616972696e675f6e6f6e63652d";
        let got = hex::encode(&out);
        println!("exwa   : {got}");
        println!("baileys: {baileys}");
        if got != baileys {
            for (i, (a, b)) in got.chars().zip(baileys.chars()).enumerate() {
                if a != b {
                    println!("first diff at byte {} (hex idx {i}): got {} want {}", i / 2, a, b);
                    break;
                }
            }
        }
        assert_eq!(got, baileys, "wire bytes must match Baileys exactly");
    }
}
