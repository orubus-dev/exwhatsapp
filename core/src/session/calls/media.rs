//! Loss-tolerant in-memory media ports. Frames are private RPC responses,
//! never chat messages, log lines, broadcast events or files.
use super::*;
use async_channel::{bounded, Receiver, Sender};
use direct::{DirectAudio, DirectVideo};
use whatsapp_rust::voip::{
    AudioSink, AudioSource, TimedVideoFrame, VideoFrame, VideoSink, VideoSource,
};

struct Mic(Receiver<Vec<i16>>);
struct Speaker(Sender<Vec<i16>>);
struct Camera(Receiver<TimedVideoFrame>);
struct Screen(Sender<VideoFrame>);
impl AudioSource for Mic {
    fn frames(&self) -> Receiver<Vec<i16>> {
        self.0.clone()
    }
}
impl AudioSink for Speaker {
    fn playout(&self) -> Sender<Vec<i16>> {
        self.0.clone()
    }
}
impl VideoSource for Camera {
    fn frames(&self) -> Receiver<Vec<u8>> {
        bounded(1).1
    }
    fn timed_frames(&self) -> Option<Receiver<TimedVideoFrame>> {
        Some(self.0.clone())
    }
}
impl VideoSink for Screen {
    fn playout(&self) -> Sender<VideoFrame> {
        self.0.clone()
    }
}

// Keep capture cadence across irregular RPC delivery. Re-anchor on camera
// switches, large pauses or invalid device clocks, never moving RTP backwards
// except for its natural 32-bit wrap.
#[derive(Default)]
struct CaptureClock {
    last_us: Option<u64>,
    capture_us: Option<u64>,
}
impl CaptureClock {
    fn timestamp(&mut self, arrival_us: u64, capture_us: Option<u64>) -> u32 {
        let predicted = capture_us
            .zip(self.capture_us)
            .and_then(|(now, prev)| now.checked_sub(prev))
            .filter(|delta| (1_000..=500_000).contains(delta))
            .and_then(|delta| self.last_us?.checked_add(delta))
            .filter(|value| value.abs_diff(arrival_us) <= 150_000);
        let floor = self.last_us.map_or(0, |last| last.saturating_add(12));
        let us = predicted.unwrap_or(arrival_us).max(floor);
        self.last_us = Some(us);
        self.capture_us = capture_us;
        (u128::from(us) * 9 / 100) as u32
    }
}

pub(super) struct Ports {
    mic: Sender<Vec<i16>>,
    speaker: Receiver<Vec<i16>>,
    camera: Sender<TimedVideoFrame>,
    screen: Receiver<VideoFrame>,
    pub need_key: AtomicBool,
    pub muted: AtomicBool,
    pub connected: AtomicBool,
    pub heartbeat: Mutex<Instant>,
    started: Instant,
    clock: Mutex<CaptureClock>,
    video: bool,
}

fn bytes(p: &Value, name: &str, limit: usize) -> Result<Option<Vec<u8>>, String> {
    let Some(raw) = p.get(name) else {
        return Ok(None);
    };
    let input = raw
        .as_str()
        .filter(|s| !s.is_empty() && s.len() <= limit.div_ceil(3) * 4 && s.len() % 4 == 0)
        .ok_or("Invalid media")?;
    let out = crate::creds::b64_decode(input);
    if out.len() > limit || crate::pipeline::b64(&out) != input {
        return Err("Invalid media".into());
    }
    Ok(Some(out))
}

impl Ports {
    pub fn new(video: bool) -> (Self, DirectAudio, Option<DirectVideo>) {
        let (mic, input) = bounded(4);
        let (output, speaker) = bounded(6);
        let (camera, feed) = bounded(3);
        let (display, screen) = bounded(3);
        let media = DirectAudio::Pcm {
            source: Arc::new(Mic(input)),
            sink: Arc::new(Speaker(output)),
        };
        let visual = video.then(|| DirectVideo {
            source: Arc::new(Camera(feed)),
            sink: Arc::new(Screen(display)),
        });
        (
            Self {
                mic,
                speaker,
                camera,
                screen,
                video,
                need_key: AtomicBool::new(video),
                muted: AtomicBool::new(false),
                connected: AtomicBool::new(false),
                heartbeat: Mutex::new(Instant::now()),
                started: Instant::now(),
                clock: Mutex::new(CaptureClock::default()),
            },
            media,
            visual,
        )
    }
    pub fn frame(&self, p: &Value) -> Result<Value, String> {
        let audio = bytes(p, "audio", 1920)?;
        if audio.as_ref().is_some_and(|b| b.len() != 1920) {
            return Err("Invalid PCM frame".into());
        }
        let video = bytes(p, "video", 512 * 1024)?;
        let rotation = p["rotation"].as_u64().unwrap_or(0);
        if video.as_ref().is_some_and(|b| {
            !self.video
                || !matches!(rotation, 0 | 90 | 180 | 270)
                || !(b.starts_with(&[0, 0, 0, 1]) || b.starts_with(&[0, 0, 1]))
        }) {
            return Err("Invalid H.264 frame".into());
        }
        *self.heartbeat.lock().unwrap() = Instant::now();
        let connected = self.connected.load(Ordering::Acquire);
        let mut result = json!({"state":if connected{"connected"}else{"connecting"}});
        if connected {
            if let Some(data) = audio {
                if !self.muted.load(Ordering::Acquire) {
                    let samples = data
                        .chunks_exact(2)
                        .map(|s| i16::from_le_bytes([s[0], s[1]]))
                        .collect();
                    let _ = self.mic.force_send(samples);
                }
            }
            if let Some(data) = video {
                let timestamp = self.clock.lock().unwrap().timestamp(
                    self.started.elapsed().as_micros() as u64,
                    p["captureUs"].as_u64(),
                );
                let f = TimedVideoFrame::builder()
                    .timestamp(timestamp)
                    .data(data)
                    .build();
                if self.camera.try_send(f).is_err() {
                    result["videoQueueFull"] = json!(true);
                    self.need_key.store(true, Ordering::Release);
                }
            }
            if self.need_key.swap(false, Ordering::AcqRel) {
                result["needKeyframe"] = json!(true)
            }
            if let Ok(mut data) = self.speaker.try_recv() {
                // The decoder produces one 320-sample block every 20ms.
                // A slow RPC may return up to three blocks in one reply.
                while data.len() < 960 {
                    let Ok(next) = self.speaker.try_recv() else {
                        break;
                    };
                    if next.is_empty() {
                        break;
                    }
                    data.extend(next);
                }
                let raw: Vec<u8> = data.into_iter().flat_map(i16::to_le_bytes).collect();
                result["audio"] = json!(crate::pipeline::b64(&raw))
            }
            if let Ok(frame) = self.screen.try_recv() {
                if frame.data.len() <= 1024 * 1024 {
                    result["video"] = json!(crate::pipeline::b64(&frame.data));
                    result["keyframe"] = json!(frame.keyframe);
                    result["rotation"] = json!(u16::from(frame.orientation) * 90);
                }
            }
        }
        Ok(result)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn capture_clock_tolerates_jitter_and_camera_resets() {
        let mut clock = CaptureClock::default();
        assert_eq!(clock.timestamp(100_000, Some(800_000)), 9_000);
        assert_eq!(clock.timestamp(155_000, Some(833_334)), 12_000);
        assert_eq!(clock.timestamp(170_000, Some(866_667)), 15_000);
        assert_eq!(clock.timestamp(197_000, Some(0)), 17_730);
        assert_eq!(clock.timestamp(200_000, Some(u64::MAX)), 18_000);
        assert_eq!(clock.timestamp(300_000, None), 27_000);
        assert!(clock.timestamp(300_000, None) > 27_000);
        assert_eq!(clock.timestamp(2_000_000, Some(10)), 180_000);
    }

    #[test]
    fn frame_shape_mute_and_capture_gate() {
        let (ports, DirectAudio::Pcm { source, sink }, _) = Ports::new(false) else {
            unreachable!()
        };
        let mic = source.frames();
        let data = crate::pipeline::b64(&[3, 1].repeat(960));
        let p = json!({"audio":data});
        assert!(ports.frame(&json!({"audio":"AA=="})).is_err());
        assert!(ports.frame(&json!({"video":"AAAAAQ=="})).is_err());
        ports.frame(&p).unwrap();
        assert!(mic.is_empty());
        ports.connected.store(true, Ordering::Release);
        sink.playout().try_send(vec![259; 960]).unwrap();
        assert_eq!(ports.frame(&p).unwrap()["audio"], data);
        assert_eq!(mic.try_recv().unwrap(), vec![259; 960]);
        ports.muted.store(true, Ordering::Release);
        ports.frame(&p).unwrap();
        assert!(mic.is_empty());
    }
}
