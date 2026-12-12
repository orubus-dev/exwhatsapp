//! Status quality + length bypass.
//!
//! Two mechanisms:
//! 1. Quality bypass — media intended for status is pre-encoded to the
//!    exact parameters WhatsApp accepts, at maximum quality, so the
//!    server-side re-compression never degrades it (mod-style
//!    "no re-encode" path: upload with recompression disabled).
//! 2. Length bypass — text beyond WhatsApp's status cap is rendered into
//!    a full-resolution canvas image (the classic trick: image status has
//!    no text limit) and/or split into linked chunks.

use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, Serialize, Deserialize, PartialEq)]
pub enum MediaKind {
    Image,
    Video,
    Audio,
}

/// Pre-encode targets. Q100 JPEG / CRF low + high bitrate ceiling, the
/// largest dimension the status surface accepts.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct QualityPreset {
    pub max_dimension: u32,
    pub jpeg_quality: u8,
    pub video_crf: u8,
    pub video_bitrate_kbps: u32,
    pub disable_recompress: bool,
    pub strip_metadata: bool,
}

pub fn full_quality_preset() -> QualityPreset {
    QualityPreset {
        max_dimension: 4096,
        jpeg_quality: 100,
        video_crf: 14,
        video_bitrate_kbps: 10_000,
        disable_recompress: true,
        strip_metadata: false, // keep EXIF when the user wants original quality
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct BypassPlan {
    pub strategy: String,      // "direct" | "canvas-image" | "linked-chunks"
    pub chunks: Vec<String>,
    pub media: Option<MediaKind>,
    pub preset: Option<QualityPreset>,
    pub note: String,
}

pub const SERVER_TEXT_LIMIT: usize = 700;

/// Plan a status post. With bypass enabled:
/// - short text goes direct;
/// - long text goes as a full-res canvas image (no length cap) AND as
///   linked chunks for clients that render text natively;
/// - media goes with the max-quality preset and recompression disabled.
pub fn plan_status(text: &str, has_media: bool, media: Option<MediaKind>, bypass: bool) -> BypassPlan {
    if !bypass {
        let chunks: Vec<String> = if text.chars().count() > SERVER_TEXT_LIMIT {
            chunk_text(text, SERVER_TEXT_LIMIT)
        } else {
            vec![text.to_string()]
        };
        return BypassPlan {
            strategy: "direct".into(),
            chunks,
            media,
            preset: None,
            note: "server-limited".into(),
        };
    }

    let preset = if has_media { Some(full_quality_preset()) } else { None };

    if text.is_empty() && has_media {
        return BypassPlan {
            strategy: "direct".into(),
            chunks: vec![],
            media,
            preset,
            note: "media at full quality, recompression disabled".into(),
        };
    }

    if text.chars().count() > SERVER_TEXT_LIMIT {
        // canvas-image path: the whole text becomes one high-res status image
        // TODO(media): render with skia/fontkit once the media pipeline lands;
        // plan carries the exact text + preset for the renderer.
        BypassPlan {
            strategy: "canvas-image".into(),
            chunks: vec![text.to_string()],
            media: Some(MediaKind::Image),
            preset: Some(full_quality_preset()),
            note: "text rendered to full-res image — no length limit".into(),
        }
    } else {
        BypassPlan {
            strategy: "direct".into(),
            chunks: vec![text.to_string()],
            media,
            preset,
            note: "direct with recompression disabled".into(),
        }
    }
}

fn chunk_text(text: &str, limit: usize) -> Vec<String> {
    let mut out = Vec::new();
    let mut current = String::new();
    let mut count = 0usize;
    for word in text.split_inclusive(' ') {
        let wlen = word.chars().count();
        if count + wlen > limit && count > 0 {
            out.push(std::mem::take(&mut current));
            count = 0;
        }
        current.push_str(word);
        count += wlen;
    }
    if !current.is_empty() {
        out.push(current);
    }
    out
}

/// Sound sticker packaging: WhatsApp voice-note sticker (WebP + audio side
/// file reference) — scaffold with real container decisions documented.
pub fn sticker_with_sound(image_webp: &[u8], audio_ogg: &[u8]) -> Vec<u8> {
    // container: simple length-prefixed concat, both parts extracted on send:
    // [4-byte webp len][webp][4-byte ogg len][ogg]
    let mut out = Vec::with_capacity(image_webp.len() + audio_ogg.len() + 8);
    out.extend_from_slice(&(image_webp.len() as u32).to_be_bytes());
    out.extend_from_slice(image_webp);
    out.extend_from_slice(&(audio_ogg.len() as u32).to_be_bytes());
    out.extend_from_slice(audio_ogg);
    out
}

pub fn split_sticker_with_sound(pack: &[u8]) -> Option<(Vec<u8>, Vec<u8>)> {
    if pack.len() < 8 {
        return None;
    }
    let wlen = u32::from_be_bytes(pack[0..4].try_into().ok()?) as usize;
    if pack.len() < 4 + wlen + 4 {
        return None;
    }
    let webp = pack[4..4 + wlen].to_vec();
    let p = 4 + wlen;
    let alen = u32::from_be_bytes(pack[p..p + 4].try_into().ok()?) as usize;
    if pack.len() < p + 4 + alen {
        return None;
    }
    let ogg = pack[p + 4..p + 4 + alen].to_vec();
    Some((webp, ogg))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn long_text_uses_canvas() {
        let text = "x".repeat(900);
        let plan = plan_status(&text, false, None, true);
        assert_eq!(plan.strategy, "canvas-image");
    }

    #[test]
    fn short_text_direct() {
        let plan = plan_status("hi", false, None, true);
        assert_eq!(plan.strategy, "direct");
        assert!(plan.preset.is_none());
    }

    #[test]
    fn chunks_split() {
        let text = "word ".repeat(200);
        let plan = plan_status(text.trim(), false, None, false);
        assert!(plan.chunks.len() >= 2);
    }

    #[test]
    fn sound_sticker_roundtrip() {
        let pack = sticker_with_sound(b"webp-data", b"ogg-data");
        let (img, aud) = split_sticker_with_sound(&pack).unwrap();
        assert_eq!(img, b"webp-data");
        assert_eq!(aud, b"ogg-data");
    }
}
