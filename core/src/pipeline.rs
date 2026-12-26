//! The live message pipeline: stanza decode → signal decrypt → protobuf
//! unwrap → store → UI events → receipts. Also the history-sync blob
//! downloader, media fetch and the outbound path (X3DH initiator).

use crate::proto::{self, Node};
use prost::Message as _;
use crate::signal;
use serde_json::json;

pub const MEDIA_HOST: &str = "https://mmg.whatsapp.net";

// ---------------- stanza decode ----------------

#[derive(Debug, Clone)]
pub struct MsgRef {
    pub chat_id: String,
    pub author: String,
    pub from_me: bool,
    pub is_group: bool,
    pub is_status: bool,
}

fn jid_user(jid: &str) -> &str {
    jid.split('@').next().unwrap_or(jid)
}

fn same_user(a: &str, b: &str) -> bool {
    strip_device(a) == strip_device(b)
}

/// Port of baileys decodeMessageNode — chat/author/from-me resolution
/// across pn, lid, group, broadcast and status addressing.
pub fn decode_message_node(node: &Node, me_jid: &str) -> Option<MsgRef> {
    let msg_id = node.attr("id").unwrap_or("");
    if msg_id.is_empty() {
        return None;
    }
    let from = node.attr("from").unwrap_or("");
    if from.is_empty() {
        return None;
    }
    let participant = node.attr("participant").unwrap_or("");
    let recipient = node.attr("recipient").unwrap_or("");
    let is_group = from.ends_with("@g.us");
    let is_broadcast = from.ends_with("@broadcast") && from != "status@broadcast";
    let direct_status = node.tag == "status" && from != "status@broadcast";
    if node.tag=="status" && (node.attr("id").unwrap_or("").is_empty() ||
        node.attr("category")==Some("peer") ||
        node.child("meta").and_then(|m|m.attr("is_group_status"))==Some("true") ||
        direct_status && (!recipient.is_empty() || !crate::session::valid_status_sender(from))) {
        return None;
    }
    let is_status = from == "status@broadcast" || direct_status;

    if is_group || is_broadcast {
        let author = participant.to_string();
        if author.is_empty() {
            return None;
        }
        let from_me = !me_jid.is_empty() && same_user(&author, me_jid);
        return Some(MsgRef {
            chat_id: from.to_string(),
            author,
            from_me,
            is_group: true,
            is_status: false,
        });
    }

    if is_status {
        let author = if direct_status {from} else {participant}.to_string();
        if !crate::session::valid_status_sender(&author) {return None;}
        let from_me = !me_jid.is_empty() && !author.is_empty() && same_user(&author, me_jid);
        // Own status posts are echoes. A linked device's status reaction
        // instead updates the heart on an existing received post.
        if author.is_empty() || (from_me && node.attr("type") != Some("reaction")) {
            return None;
        }
        return Some(MsgRef {
            chat_id: "status@broadcast".to_string(),
            author,
            from_me,
            is_group: false,
            is_status: true,
        });
    }

    // 1:1 (pn or lid addressing)
    let from_me = !me_jid.is_empty() && same_user(from, me_jid);
    if from_me && !recipient.is_empty() {
        return Some(MsgRef {
            chat_id: recipient.to_string(),
            author: from.to_string(),
            from_me: true,
            is_group: false,
            is_status: false,
        });
    }
    Some(MsgRef {
        chat_id: from.to_string(),
        author: from.to_string(),
        from_me,
        is_group: false,
        is_status: false,
    })
}

pub fn device_of(jid: &str) -> u32 {
    jid_user(jid)
        .split_once(':')
        .and_then(|(_, d)| d.parse().ok())
        .unwrap_or(0)
}

pub fn strip_device(jid: &str) -> String {
    let (user, domain) = jid.split_once('@').unwrap_or((jid, "s.whatsapp.net"));
    match user.split_once(':') {
        Some((u, _)) => format!("{u}@{domain}"),
        None => jid.to_string(),
    }
}

// ---------------- payload framing ----------------

/// Inbound "msg" payload: version||proto||8-byte mac — the raw wire bytes
/// go straight into the signal decrypt (MAC verified inside).

/// Inbound "pkmsg" payload: version||proto (the embedded WhisperMessage
/// carries its own MAC).
pub fn payload_prekey_message(payload: &[u8]) -> Option<proto::SigPreKeyMessage> {
    if payload.len() < 2 {
        return None;
    }
    proto::SigPreKeyMessage::decode(&payload[1..]).ok()
}

// ---------------- message extraction ----------------

pub struct Extracted {
    pub view_once: bool,
    pub body: String,
    pub kind: String,
    pub meta: serde_json::Value,
    pub proto_revoke: Option<proto::ProtocolMessage>,
    pub proto_edit: Option<proto::ProtocolMessage>,
    pub proto_history: Option<proto::HistorySyncNotification>,
    pub skd: Option<proto::SigSenderKeyDistribution>,
}

/// Flatten FutureProof wrappers (viewOnce/ephemeral/edited).
fn unwrap_message(m: &proto::Message, depth: usize, once: &mut bool) -> proto::Message {
    *once |= m.view_once_message.is_some() || m.view_once_message_v2.is_some() || m.view_once_message_v2_extension.is_some();
    if depth > 4 {
        return m.clone();
    }
    for key in [
        m.view_once_message.as_ref(),
        m.view_once_message_v2.as_ref(),
        m.view_once_message_v2_extension.as_ref(),
        m.ephemeral_message.as_ref(),
        m.edited_message.as_ref(),
        m.document_with_caption_message.as_ref(),
    ]
    .into_iter()
    .flatten()
    {
        if let Some(inner) = &key.message {
            return unwrap_message(inner, depth + 1, once);
        }
    }
    m.clone()
}

// Some photo envelopes carry the signed CDN URL without a separate directPath.
// Preserve the signature verbatim, and never let the sender choose a fetch host.
fn image_path(photo: &proto::ImageMessage) -> Option<&str> {
    [photo.direct_path.as_deref(), photo.url.as_deref()]
        .into_iter()
        .flatten()
        .map(|value| value.strip_prefix(MEDIA_HOST).unwrap_or(value))
        .find(|path| {
            path.starts_with('/') && !path.starts_with("//") && (2..=4096).contains(&path.len())
                && !path.contains(['\\', '#']) && !path.bytes().any(|b| b <= 32 || b == 127)
        })
}

pub(crate) fn protected_attachment(m:&proto::Message)->Option<(String,Vec<u8>,Vec<u8>,i64)>{
    let mut once=false;
    let inner=unwrap_message(m,0,&mut once);
    let (path,key,hash,context)=match (inner.image_message,inner.video_message,inner.audio_message) {
        (Some(p),None,None) if once || p.view_once.unwrap_or(false)=>
            (image_path(&p)?.to_owned(),p.media_key?,p.file_sha256?,p.context_info),
        (None,Some(v),None) if once || v.view_once.unwrap_or(false)=>
            (v.direct_path?,v.media_key?,v.file_sha256?,v.context_info),
        (None,None,Some(a)) if a.ptt == Some(true) && (once || a.view_once.unwrap_or(false)) =>
            (a.direct_path?,a.media_key?,a.file_sha256?,a.context_info),
        _=>return None,
    };
    let timer=context.and_then(|v|v.expiration).filter(|v|*v>0).unwrap_or(1209600);
    Some((path,key,hash,i64::from(timer.min(1209600))*1000))
}

#[test]
fn photo_url_fallback_preserves_signature_and_single_use() {
    use prost::Message;
    let mut photo = proto::ImageMessage {
        url: Some("https://mmg.whatsapp.net/v/photo.enc?one=a%2Fb&two=2".into()),
        direct_path: Some(String::new()), caption: Some("private".into()),
        media_key: Some(vec![7; 32]), file_sha256: Some(vec![9; 32]),
        context_info: Some(Box::new(proto::ContextInfo { expiration: Some(60), ..Default::default() })),
        ..Default::default()
    };
    let inner = proto::Message { image_message: Some(photo.clone()), ..Default::default() };
    assert!(protected_attachment(&inner).is_none());
    assert_eq!(extract_message(&inner).meta["directPath"], "/v/photo.enc?one=a%2Fb&two=2");
    let wrapped = proto::Message {
        view_once_message_v2: Some(proto::FutureProofMessage { message: Some(Box::new(inner)) }),
        ..Default::default()
    };
    let decoded = proto::Message::decode(wrapped.encode_to_vec().as_slice()).unwrap();
    let row = extract_message(&decoded);
    assert!(row.view_once && row.body.is_empty());
    assert_eq!(row.meta, serde_json::json!({"protectedKind":"image"}));
    assert_eq!(protected_attachment(&decoded).unwrap(),
        ("/v/photo.enc?one=a%2Fb&two=2".into(), vec![7;32], vec![9;32], 60_000));
    photo.direct_path = Some("/original".into());
    assert_eq!(image_path(&photo), Some("/original"));
    photo.direct_path = None;
    for url in ["https://mmg.whatsapp.net@other.example/p", "https://mmg.whatsapp.net.evil/p",
        "https://mmg.whatsapp.net//other/p", "http://mmg.whatsapp.net/p", "/bad path", "/bad\\path"] {
        photo.url = Some(url.into());
        assert!(image_path(&photo).is_none());
    }
}

#[test]
fn protected_ptt_has_no_reusable_history_payload() {
    use prost::Message;
    let mut voice = proto::Message { audio_message: Some(proto::AudioMessage {
        ptt: Some(true), direct_path: Some("/note".into()), media_key: Some(vec![3;32]),
        file_sha256: Some(vec![4;32]), ..Default::default()
    }), ..Default::default() };
    assert!(protected_attachment(&voice).is_none());
    voice.audio_message.as_mut().unwrap().view_once = Some(true);
    let wrapped = proto::Message { view_once_message_v2_extension: Some(proto::FutureProofMessage {
        message: Some(Box::new(voice.clone())) }), ..Default::default() };
    for message in [voice,wrapped] {
        let decoded = proto::Message::decode(message.encode_to_vec().as_slice()).unwrap();
        let row = extract_message(&decoded);
        assert!(row.view_once && row.body.is_empty());
        assert_eq!(row.meta, serde_json::json!({"protectedKind":"ptt"}));
        assert_eq!(protected_attachment(&decoded).unwrap().0, "/note");
    }
}

#[test]
fn protected_video_keeps_only_type_in_history(){
    let video=proto::Message{video_message:Some(proto::VideoMessage{
        direct_path:Some("/clip".into()),media_key:Some(vec![3;32]),file_sha256:Some(vec![4;32]),
        caption:Some("private".into()),..Default::default()
    }),..Default::default()};
    assert!(protected_attachment(&video).is_none());
    let wrapped=proto::Message{view_once_message_v2_extension:Some(proto::FutureProofMessage{
        message:Some(Box::new(video))}),..Default::default()};
    let got=extract_message(&wrapped);
    assert!(got.view_once && got.body.is_empty());
    assert_eq!(got.meta,serde_json::json!({"protectedKind":"video"}));
    assert_eq!(protected_attachment(&wrapped).unwrap().0,"/clip");
}

pub fn extract_status(m: &proto::Message) -> Extracted {
    extract_message(m)
}

fn preview_meta(e:&mut Extracted, preview:Option<&Vec<u8>>, width:Option<u32>, height:Option<u32>) {
    if e.view_once {return;}
    if let Some(bytes)=preview.filter(|b|b.len()<=32768 && b.starts_with(&[0xff,0xd8])) {
        e.meta["thumbnail"]=json!(b64(bytes));
    }
    if let (Some(w @ 1..=65535),Some(h @ 1..=65535))=(width,height) {
        e.meta["width"]=json!(w);
        e.meta["height"]=json!(h);
    }
}

#[test]
fn streaming_tags_only_survive_on_regular_media() {
    let mut message=proto::Message{video_message:Some(proto::VideoMessage{
        file_length:Some(135000),streaming_sidecar:Some(vec![5;30]),..Default::default()
    }),..Default::default()};
    assert!(extract_message(&message).meta["streamingSidecar"].is_string());
    assert!(extract_status(&message).meta["streamingSidecar"].is_string());
    message.video_message.as_mut().unwrap().view_once=Some(true);
    assert!(extract_message(&message).meta.get("streamingSidecar").is_none());
    message.video_message.as_mut().unwrap().view_once=None;
    message.video_message.as_mut().unwrap().streaming_sidecar=Some(vec![3;22]);
    assert!(extract_message(&message).meta.get("streamingSidecar").is_none());
}

#[test]
fn inline_video_has_preview_without_exposing_view_once() {
    let mut msg=proto::Message::default();
    msg.video_message=Some(proto::VideoMessage{
        width:Some(720),height:Some(1280),seconds:Some(12),
        jpeg_thumbnail:Some(vec![255,216,255,217]),..Default::default()
    });
    let data=extract_message(&msg);
    assert!(data.meta["thumbnail"].is_string());
    assert_eq!(data.meta["width"],720);
    assert_eq!(data.meta["height"],1280);
    assert_eq!(data.meta["seconds"],12);
    msg.video_message.as_mut().unwrap().view_once=Some(true);
    assert!(extract_message(&msg).meta["thumbnail"].is_null());
}

#[test]
fn status_thumbnail_is_bounded_and_private() {
    let mut msg = proto::Message::default();
    msg.image_message = Some(proto::ImageMessage {
        jpeg_thumbnail: Some(vec![255,216,255,217]), ..Default::default()
    });
    assert!(extract_status(&msg).meta["thumbnail"].is_string());
    assert!(extract_message(&msg).meta["thumbnail"].is_string());
    msg.image_message.as_mut().unwrap().view_once = Some(true);
    assert!(extract_status(&msg).meta["thumbnail"].is_null());
    let image = msg.image_message.as_mut().unwrap();
    image.view_once = Some(false);
    image.jpeg_thumbnail.as_mut().unwrap().resize(32769, 1);
    assert!(extract_status(&msg).meta["thumbnail"].is_null());
}

// Only render the small card delivered with the reply. Never copy a media
// URL, key, nested context or a view-once/ephemeral payload into chat history.
fn status_reply_card(m:&proto::Message)->Option<serde_json::Value>{
    if m.view_once_message.is_some() || m.view_once_message_v2.is_some() || m.view_once_message_v2_extension.is_some() || m.ephemeral_message.is_some()
        || m.image_message.as_ref().and_then(|i|i.view_once)==Some(true)
        || m.video_message.as_ref().and_then(|v|v.view_once)==Some(true)
        || m.audio_message.as_ref().and_then(|v|v.view_once)==Some(true) {return None}
    let (kind,caption,thumb)=if let Some(i)=&m.image_message {
        ("image",i.caption.as_deref(),i.jpeg_thumbnail.as_deref())
    } else if let Some(v)=&m.video_message {
        ("video",v.caption.as_deref(),v.jpeg_thumbnail.as_deref())
    } else {
        ("text",m.conversation.as_deref().or_else(||m.extended_text_message.as_ref()?.text.as_deref()),None)
    };
    let text:String=caption.unwrap_or("").chars().take(256).collect();
    if text.is_empty() && kind=="text" {return None}
    let mut card=json!({"kind":kind,"text":text});
    if let Some(jpeg)=thumb.filter(|b|b.len()<=32768 && b.starts_with(&[255,216,255])){
        card["thumbnail"]=json!(b64(jpeg));
    }
    Some(card)
}

#[test]
fn status_replies_keep_only_the_supplied_card(){
    let mut src=proto::Message{video_message:Some(proto::VideoMessage{
        caption:Some("Sunrise".into()),direct_path:Some("/private".into()),
        jpeg_thumbnail:Some(vec![255,216,255,217]),..Default::default()
    }),..Default::default()};
    let card=status_reply_card(&src).unwrap();
    assert_eq!(card["text"],"Sunrise");
    assert!(card["thumbnail"].is_string() && !card.to_string().contains("private"));
    src.video_message.as_mut().unwrap().jpeg_thumbnail=Some(vec![0;40000]);
    assert!(status_reply_card(&src).unwrap()["thumbnail"].is_null());
    src.video_message.as_mut().unwrap().view_once=Some(true);
    assert!(status_reply_card(&src).is_none());
}

fn unwrap_protected(m:&proto::Message)->(proto::Message,bool) {
    let mut view_once = false;
    let m = unwrap_message(m, 0, &mut view_once);
    view_once |= m.image_message.as_ref().and_then(|v|v.view_once).unwrap_or(false)
        || m.video_message.as_ref().and_then(|v|v.view_once).unwrap_or(false)
        || m.audio_message.as_ref().and_then(|v|v.view_once).unwrap_or(false);
    (m,view_once)
}

pub fn extract_message(m: &proto::Message) -> Extracted {
    let (m,view_once)=unwrap_protected(m);
    let mut e = Extracted {
        view_once,
        body: String::new(),
        kind: "text".into(),
        meta: serde_json::json!({}),
        proto_revoke: None,
        proto_edit: None,
        proto_history: None,
        skd: None,
    };

    if view_once {
        e.kind = "view_once".into();
        e.meta["protectedKind"] = serde_json::json!(if m.video_message.is_some() {"video"}
            else if m.image_message.is_some() {"image"}
            else if m.audio_message.as_ref().and_then(|a|a.ptt)==Some(true) {"ptt"} else {"unsupported"});
        return e;
    }
    let context=m.extended_text_message.as_ref().and_then(|v|v.context_info.as_deref())
        .or_else(||m.image_message.as_ref().and_then(|v|v.context_info.as_deref()))
        .or_else(||m.video_message.as_ref().and_then(|v|v.context_info.as_deref()))
        .or_else(||m.audio_message.as_ref().and_then(|v|v.context_info.as_deref()))
        .or_else(||m.document_message.as_ref().and_then(|v|v.context_info.as_deref()))
        .or_else(||m.sticker_message.as_ref().and_then(|v|v.context_info.as_deref()));
    if let Some(ctx)=context {
        let members:Vec<_>=ctx.mentioned_jid.iter().take(256).map(|v|strip_device(v))
            .filter(|v|crate::session::presence_address(v)).collect();
        if !members.is_empty(){e.meta["mentions"]=serde_json::json!(members);}
        if let Some(id)=ctx.stanza_id.as_deref().filter(|id|!id.is_empty()){
            let mut quote=json!({"stanzaId":id,"participant":ctx.participant.as_deref().unwrap_or("")});
            if ctx.quoted_message.as_deref().is_some_and(|q|unwrap_protected(q).1) {
                // Only a marker. No protected thumbnails, body, path or keys.
                quote["viewOnce"]=json!(true);
            } else if ctx.remote_jid.as_deref()==Some("status@broadcast"){
                quote["status"]=json!(true);
                if let Some(card)=ctx.quoted_message.as_deref().and_then(status_reply_card) {
                    quote["card"]=card;
                }
            }
            e.meta["quoted"]=quote;
        }
    }
    if let Some(seconds)=context.and_then(|c|c.expiration).filter(|v|matches!(v,86400|604800|7776000)){
        e.meta["expiration"]=json!(seconds);
    }
    if let Some(skd) = &m.sender_key_distribution_message {
        e.skd = skd.distribution.as_deref()
            .and_then(|d| d.strip_prefix(&[signal::CIPHERTEXT_VERSION]))
            .and_then(|bytes| proto::SigSenderKeyDistribution::decode(bytes).ok())
            .filter(|key| key.id.is_some() && key.chain_key.as_ref().is_some_and(|b| b.len()==32)
                && key.signing_key.as_ref().is_some_and(|b| b.len()==32 || (b.len()==33 && b[0]==5)));
    }

    if let Some(pm) = &m.protocol_message {
        let ptype = pm.ptype.unwrap_or(0);
        if ptype == 0 {
            e.proto_revoke = Some(pm.clone()); // REVOKE
        }
        if ptype == 14 {
            e.proto_edit = Some(pm.clone()); // MESSAGE_EDIT
        }
        if ptype == 5 {
            if let Some(h) = &pm.history_sync_notification {
                e.proto_history = Some(h.clone());
            }
        }
    }

    if let Some(t) = &m.conversation {
        e.body = t.clone();
        return e;
    }
    if let Some(t) = &m.extended_text_message {
        e.body = t.text.clone().unwrap_or_default();
        if e.body.contains("https://") || e.body.contains("http://") {
            if let Some(title)=t.title.as_deref().map(str::trim).filter(|s|!s.is_empty()){
                e.meta["linkTitle"]=json!(title.chars().take(160).collect::<String>());
            }
            preview_meta(&mut e,t.jpeg_thumbnail.as_ref(),None,None);
        }
        return e;
    }
    if let Some(im) = &m.image_message {
        e.kind = "image".into();
        e.body = im.caption.clone().unwrap_or_default();
        if let Some(hash)=&im.file_sha256 {e.meta["digest"]=json!(hex::encode(hash));}
        e.meta["mimetype"] = json!(im.mimetype.clone().unwrap_or_default());
        e.meta["fileLength"]=json!(im.file_length.unwrap_or_default());
        e.meta["mediaKey"] = json!(b64(&im.media_key.clone().unwrap_or_default()));
        e.meta["directPath"] = json!(image_path(im).unwrap_or_default());
        preview_meta(&mut e,im.jpeg_thumbnail.as_ref(),im.width,im.height);
        return e;
    }
    if let Some(v) = &m.video_message {
        e.kind = "video".into();
        e.body = v.caption.clone().unwrap_or_default();
        if let Some(hash)=&v.file_sha256 {e.meta["digest"]=json!(hex::encode(hash));}
        e.meta["mimetype"] = json!(v.mimetype.clone().unwrap_or_default());
        e.meta["fileLength"]=json!(v.file_length.unwrap_or_default());
        e.meta["mediaKey"] = json!(b64(&v.media_key.clone().unwrap_or_default()));
        e.meta["directPath"] = json!(v.direct_path.clone().unwrap_or_default());
        preview_meta(&mut e,v.jpeg_thumbnail.as_ref(),v.width,v.height);
        e.meta["seconds"]=json!(v.seconds.unwrap_or_default());
        // Retain the sender's per-chunk verification data for ordinary video only.
        // Full downloads still verify the entire envelope before cache promotion.
        if let (Some(size), Some(tags)) = (v.file_length, v.streaming_sidecar.as_deref()) {
            if (65537..=2_147_483_648).contains(&size) &&
                tags.len() as u64 >= (size/65536)*10 && tags.len() as u64 <= (size/65536+1)*10 &&
                tags.len()%10==0 {
                e.meta["streamingSidecar"]=json!(b64(tags));
            }
        }
        return e;
    }
    if let Some(a) = &m.audio_message {
        e.kind = if a.ptt.unwrap_or(false) { "ptt" } else { "audio" }.into();
        if let Some(hash)=&a.file_sha256 {e.meta["digest"]=json!(hex::encode(hash));}
        e.meta["mimetype"] = json!(a.mimetype.clone().unwrap_or_default());
        e.meta["fileLength"]=json!(a.file_length.unwrap_or_default());
        e.meta["seconds"] = json!(a.seconds.unwrap_or(0));
        e.meta["mediaKey"] = json!(b64(&a.media_key.clone().unwrap_or_default()));
        e.meta["directPath"] = json!(a.direct_path.clone().unwrap_or_default());
        return e;
    }
    if let Some(d) = &m.document_message {
        e.kind = "document".into();
        let caption=d.caption.as_deref().filter(|s| !s.trim().is_empty());
        let name=d.file_name.as_deref().filter(|s| !s.trim().is_empty())
            .or(d.title.as_deref()).unwrap_or_default();
        e.body = caption.unwrap_or(name).to_owned();
        if let Some(text)=caption { e.meta["caption"]=json!(text); }
        if let Some(pages)=d.page_count.filter(|v|*v>0) {e.meta["pages"]=json!(pages);}
        preview_meta(&mut e,d.jpeg_thumbnail.as_ref(),None,None);
        if let Some(hash)=&d.file_sha256 {e.meta["digest"]=json!(hex::encode(hash));}
        e.meta["mimetype"] = json!(d.mimetype.clone().unwrap_or_default());
        e.meta["fileName"] = json!(name);
        e.meta["fileLength"] = json!(d.file_length.unwrap_or(0));
        e.meta["mediaKey"] = json!(b64(&d.media_key.clone().unwrap_or_default()));
        e.meta["directPath"] = json!(d.direct_path.clone().unwrap_or_default());
        return e;
    }
    if let Some(s) = &m.sticker_message {
        e.kind = "sticker".into();
        if let Some(hash)=&s.file_sha256 {e.meta["digest"]=json!(hex::encode(hash));}
        e.meta["mimetype"] = json!(s.mimetype.clone().unwrap_or_default());
        e.meta["fileLength"]=json!(s.file_length.unwrap_or_default());
        e.meta["mediaKey"] = json!(b64(&s.media_key.clone().unwrap_or_default()));
        e.meta["directPath"] = json!(s.direct_path.clone().unwrap_or_default());
        return e;
    }
    if m.call_message.is_some() {
        e.kind = "call".into();
        e.body = "Call".into();
        return e;
    }
    if let Some(r) = &m.reaction_message {
        e.kind = "reaction".into();
        e.body = r.text.clone().unwrap_or_default();
        if let Some(k) = &r.key {
            e.meta["targetId"] = json!(k.id.clone().unwrap_or_default());
            e.meta["targetChat"] = json!(k.remote_jid.clone().unwrap_or_default());
            if let Some(target) = k.participant.as_deref() {
                e.meta["targetParticipant"] = json!(strip_device(target));
            }
        }
        return e;
    }
    if let Some(c) = &m.contact_message {
        e.kind = "contact".into();
        e.body = c.display_name.clone().unwrap_or_default();
        e.meta["vcard"] = json!(c.vcard.clone().unwrap_or_default());
        return e;
    }
    if let Some(l) = &m.location_message {
        e.kind = "location".into();
        e.body = l.name.clone().unwrap_or_default();
        if let (Some(lat),Some(lon))=(l.lat,l.lon) {
            if (-90.0..=90.0).contains(&lat) && (-180.0..=180.0).contains(&lon) {
                e.meta["lat"]=json!(lat);
                e.meta["lon"]=json!(lon);
            }
        }
        return e;
    }
    e
}

#[test]
fn rich_previews_are_bounded_and_do_not_invent_a_location() {
    let message=proto::Message{
        extended_text_message:Some(proto::ExtendedTextMessage{
            text:Some("https://example.org".into()),title:Some("T".repeat(220)),
            jpeg_thumbnail:Some(vec![0xff,0xd8,0xff,0xd9]),..Default::default()
        }),..Default::default()
    };
    let parsed=extract_message(&message);
    assert_eq!(parsed.meta["linkTitle"].as_str().unwrap().len(),160);
    assert!(parsed.meta["thumbnail"].is_string());
    let missing=extract_message(&proto::Message{location_message:Some(Default::default()),..Default::default()});
    assert!(missing.meta["lat"].is_null() && missing.meta["lon"].is_null());
}

pub fn b64(data: &[u8]) -> String {
    crate::creds::b64_encode(data)
}

// ---------------- media / history download ----------------

/// WA media CDN fetch + decrypt (history blobs and message media share the
/// scheme; the HKDF info differs per media class).
pub async fn download_media(
    direct_path: &str,
    media_key: &[u8],
    info: &str,
) -> Result<Vec<u8>, String> {
    if direct_path.is_empty() || media_key.is_empty() {
        return Err("no media pointer".into());
    }
    if !direct_path.starts_with('/') || direct_path.starts_with("//") || direct_path.contains('\\') ||
        direct_path.bytes().any(|b| b<=32 || b==127) || media_key.len()!=32 { return Err("invalid media pointer".into()); }
    let url = format!("{MEDIA_HOST}{direct_path}");
    let keys = media_key.to_vec();
    let info_c = info.to_string();
    let res = tokio::task::spawn_blocking(move || fetch_and_decrypt_media(&url, &keys, &info_c))
        .await
        .map_err(|e| format!("join: {e}"))?;
    res
}

fn fetch_and_decrypt_media(url: &str, media_key: &[u8], info: &str) -> Result<Vec<u8>, String> {
    use std::io::Read;
    let resp = ureq::AgentBuilder::new().redirects(0).build().get(url)
        .set("Origin", "https://web.whatsapp.com")
        .set(
            "User-Agent",
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
        )
        .timeout(std::time::Duration::from_secs(45))
        .call()
        .map_err(|e| format!("media fetch: {e}"))?;
    let mut data = Vec::with_capacity(16 * 1024);
    resp.into_reader().take(64 * 1024 * 1024 + 1)
        .read_to_end(&mut data)
        .map_err(|e| format!("media read: {e}"))?;
    if data.len()>64 * 1024 * 1024 {return Err("media too large".into());}
    if data.len() < 26 {  // one encrypted block plus the 10-byte MAC
        return Err("media too short".into());
    }
    let (iv, ck, mk) = media_keys(media_key, info);
    // file layout is ciphertext || mac10 (no IV prefix); the MAC covers
    // iv || ciphertext (baileys/whatsmeow validateMedia)
    let (ct, mac) = data.split_at(data.len() - 10);
    let mut mac_in = Vec::with_capacity(16 + ct.len());
    mac_in.extend_from_slice(&iv);
    mac_in.extend_from_slice(ct);
    let expect = crate::crypto::hmac_sha256(&mk, &mac_in);
    if expect[..10] != *mac {
        return Err("media mac mismatch".into());
    }
    let pt = crate::crypto::aes_cbc_decrypt(&ck, &iv, ct).map_err(|e| format!("aes: {e}"))?;
    Ok(pt)
}

/// HKDF "WhatsApp <class> Keys" -> (iv 16, cipher 32, mac 32)
pub(crate) fn media_keys(media_key: &[u8], info: &str) -> ([u8; 16], [u8; 32], [u8; 32]) {
    // HKDF info uses WhatsApp's class names, not the wire/media-type ids
    let class = match info {
        "md-msg-hist" | "history" | "History" => "History",
        "md-app-state" | "App State" => "App State",
        "image" | "sticker" | "Image" => "Image",
        "video" | "Video" => "Video",
        "audio" | "ptt" | "Audio" => "Audio",
        "document" | "Document" => "Document",
        other => other,
    };
    let info_full = format!("WhatsApp {class} Keys");
    let out = crate::crypto::hkdf_sha256(media_key, &[0u8; 32], info_full.as_bytes(), 80);
    let mut iv = [0u8; 16];
    let mut ck = [0u8; 32];
    let mut mk = [0u8; 32];
    iv.copy_from_slice(&out[0..16]);
    ck.copy_from_slice(&out[16..48]);
    mk.copy_from_slice(&out[48..80]);
    (iv, ck, mk)
}

/// Download + inflate + decode a history sync chunk.
pub async fn download_history_chunk(
    notification: &proto::HistorySyncNotification,
) -> Result<proto::HistorySync, String> {
    // Inline bootstrap first — the phone ships the opening chunk directly in
    // the protocol message when DeviceProps.inline_initial_payload_in_e2ee_msg
    // is set. Same handling as whatsmeow DownloadHistorySync: the payload is
    // the zlib stream itself, no CDN fetch, no decryption.
    if let Some(inline) = &notification.initial_hist_bootstrap_inline_payload {
        if !inline.is_empty() {
            let mut decoder = flate2::read::ZlibDecoder::new(inline.as_slice());
            let mut inflated = Vec::new();
            std::io::Read::read_to_end(&mut decoder, &mut inflated)
                .map_err(|e| format!("inflate inline: {e}"))?;
            return proto::HistorySync::decode(inflated.as_slice())
                .map_err(|e| format!("decode inline: {e}"));
        }
    }
    let blob = download_media(
        notification.direct_path.as_deref().unwrap_or(""),
        &notification.media_key.clone().unwrap_or_default(),
        "md-msg-hist",
    )
    .await?;
    let mut decoder = flate2::read::ZlibDecoder::new(blob.as_slice());
    let mut inflated = Vec::new();
    std::io::Read::read_to_end(&mut decoder, &mut inflated)
        .map_err(|e| format!("inflate: {e}"))?;
    proto::HistorySync::decode(inflated.as_slice()).map_err(|e| format!("decode: {e}"))
}

// ---------------- outbound helpers ----------------

pub fn now_millis() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as i64
}

pub fn generate_message_id() -> String {
    let raw = crate::crypto::random_bytes(9);
    format!("3EB0{}", hex::encode_upper(&raw))
}

/// Build the outbound WebMessageInfo for a plain text message.
pub fn build_text_wmi(chat_id: &str, text: &str, ts_millis: i64) -> proto::WebMessageInfo {
    proto::WebMessageInfo {
        key: Some(proto::MessageKey {
            remote_jid: Some(chat_id.to_string()),
            from_me: Some(true),
            id: Some(generate_message_id()),
            participant: None,
        }),
        message: Some(proto::Message {
            conversation: Some(text.to_string()),
            ..Default::default()
        }),
        message_timestamp: Some((ts_millis.max(0) as u64) / 1000),
        ..Default::default()
    }
}

/// Bare receipt node (delivery receipts have no type attr; reads do).
pub fn build_receipt(chat: &str, msg_id: &str, author: &str, rtype: &str) -> Node {
    let mut attrs: Vec<(&str, &str)> = vec![("id", msg_id), ("to", chat)];
    if !rtype.is_empty() {
        attrs.push(("type", rtype));
    }
    if chat=="status@broadcast" {attrs.push(("class","status"));}
    let stamp = (now_millis() / 1000).to_string();
    if matches!(rtype,"read"|"played") { attrs.push(("t",&stamp)); }
    if (chat.ends_with("@g.us") || chat.ends_with("@broadcast")) && author != chat && !author.is_empty() {
        attrs.push(("participant",author));
    }
    let receipt = Node::new("receipt", attrs);
    receipt
}

#[test]
fn attachment_replies_retain_only_the_quote_reference(){
    let mut photo=proto::ImageMessage{context_info:Some(Box::new(proto::ContextInfo{
        stanza_id:Some("original".into()),participant:Some("23@lid".into()),
        quoted_message:Some(Box::new(proto::Message{conversation:Some("private".into()),..Default::default()})),
        ..Default::default()
    })),..Default::default()};
    let msg=proto::Message{image_message:Some(photo.clone()),..Default::default()};
    let parsed=extract_message(&msg);
    assert_eq!(parsed.meta["quoted"]["stanzaId"],"original");
    assert!(!parsed.meta.to_string().contains("private"));
    photo.view_once=Some(true);
    let once=proto::Message{image_message:Some(photo),..Default::default()};
    assert!(extract_message(&once).meta["quoted"].is_null());
}

#[test]
fn captioned_document_keeps_name_preview_and_timer() {
    use prost::Message as _;
    let inner=proto::Message{ document_message:Some(proto::DocumentMessage{
        file_name:Some("notes.pdf".into()),caption:Some("Final copy".into()),
        page_count:Some(4),file_length:Some(921),mimetype:Some("application/pdf".into()),
        jpeg_thumbnail:Some(vec![255,216,255,42]),
        context_info:Some(Box::new(proto::ContextInfo{expiration:Some(86400),..Default::default()})),
        ..Default::default()
    }), ..Default::default() };
    let wire=proto::Message{document_with_caption_message:Some(proto::FutureProofMessage{
        message:Some(Box::new(inner))
    }),..Default::default()}.encode_to_vec();
    let decoded=proto::Message::decode(wire.as_slice()).unwrap();
    let extracted=extract_message(&decoded);
    assert_eq!(extracted.kind,"document");
    assert_eq!(extracted.body,"Final copy");
    assert_eq!(extracted.meta["fileName"],"notes.pdf");
    assert_eq!(extracted.meta["pages"],4);
    assert_eq!(extracted.meta["expiration"],86400);
    assert!(extracted.meta["thumbnail"].is_string());
}
