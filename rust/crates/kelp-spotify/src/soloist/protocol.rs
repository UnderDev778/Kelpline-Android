//! Typed messages for Soloist's local WebSocket.
//!
//! The protocol has no version field, so decoding is lenient: unknown events and
//! enum values become `Unknown`, and optional data may be missing. Commands have
//! no request id. A `CommandResult` means "accepted", never "finished", so the
//! interface must wait for a state event before showing a change.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(tag = "command", rename_all = "snake_case")]
pub enum Command {
    GetAuthState,
    GetState,
    GetQueue {
        #[serde(skip_serializing_if = "Option::is_none")]
        limit: Option<u32>,
    },
    Play {
        #[serde(skip_serializing_if = "Option::is_none")]
        uri: Option<String>,
    },
    Pause,
    SkipNext,
    SkipPrev,
    Seek {
        position_ms: u64,
    },
    SetVolume {
        volume: Volume,
    },
    SetShuffle {
        enabled: bool,
    },
    SetRepeatContext {
        enabled: bool,
    },
    SetRepeatTrack {
        enabled: bool,
    },
    AddToQueue {
        uri: String,
    },
    Activate,
    Deactivate,
}

impl Command {
    /// Encodes the command as one WebSocket text frame.
    pub fn to_frame(&self) -> serde_json::Result<String> {
        #[derive(Serialize)]
        struct Envelope<'a> {
            r#type: &'static str,
            #[serde(flatten)]
            command: &'a Command,
        }
        serde_json::to_string(&Envelope {
            r#type: "command",
            command: self,
        })
    }

    /// Soloist has no single repeat command. The other mode is cleared first, so
    /// both are never on together.
    pub fn repeat(mode: RepeatMode) -> Option<[Command; 2]> {
        let track = |enabled| Command::SetRepeatTrack { enabled };
        let context = |enabled| Command::SetRepeatContext { enabled };
        match mode {
            RepeatMode::Off => Some([track(false), context(false)]),
            RepeatMode::Context => Some([track(false), context(true)]),
            RepeatMode::Track => Some([context(false), track(true)]),
            RepeatMode::Unknown => None,
        }
    }
}

/// A volume that is always within Soloist's 0 to 100 range.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(transparent)]
pub struct Volume(u8);

impl Volume {
    pub fn new(percent: u8) -> Self {
        Self(percent.min(100))
    }

    pub fn percent(self) -> u8 {
        self.0
    }
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Event {
    AuthState {
        logged_in: bool,
        #[serde(default)]
        is_active: bool,
        #[serde(default)]
        device_name: String,
    },
    PlaybackState(Box<PlaybackState>),
    TrackChanged {
        item: Entity,
    },
    PlaybackChanged {
        status: Status,
    },
    VolumeChanged {
        volume: f64,
    },
    DeviceChanged {
        is_active: bool,
        #[serde(default)]
        device_name: String,
    },
    ContextChanged {
        context: Entity,
    },
    OptionsChanged {
        options: Options,
    },
    PositionSync {
        position: Position,
    },
    QueueChanged {
        #[serde(default)]
        previous: Vec<QueueEntry>,
        #[serde(default)]
        upcoming: Vec<QueueEntry>,
    },
    CommandResult {
        command: String,
    },
    Error {
        message: String,
    },
    #[serde(other)]
    Unknown,
}

impl Event {
    pub fn from_frame(frame: &str) -> serde_json::Result<Self> {
        serde_json::from_str(frame)
    }
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct PlaybackState {
    pub status: Status,
    #[serde(default)]
    pub audio_quality: Option<AudioQuality>,
    #[serde(default)]
    pub item: Option<Entity>,
    #[serde(default)]
    pub context: Option<Entity>,
    #[serde(default)]
    pub position: Option<Position>,
    #[serde(default)]
    pub volume: Option<f64>,
    #[serde(default)]
    pub is_active: bool,
    #[serde(default)]
    pub options: Option<Options>,
    /// Keys are actions the player allows now. Values may hold parameters.
    #[serde(default)]
    pub available_actions: BTreeMap<String, serde_json::Value>,
}

impl PlaybackState {
    pub fn allows(&self, action: &str) -> bool {
        self.available_actions.contains_key(action)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Status {
    Idle,
    Playing,
    Paused,
    Buffering,
    #[serde(other)]
    Unknown,
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct AudioQuality {
    pub tier: QualityTier,
    #[serde(default)]
    pub source_bit_depth: Option<u32>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum QualityTier {
    Low,
    Normal,
    High,
    VeryHigh,
    Lossless,
    #[serde(other)]
    Unknown,
}

#[derive(Debug, Clone, Copy, PartialEq, Deserialize)]
pub struct Position {
    pub position_ms: f64,
    pub timestamp_ms: f64,
    pub speed: f64,
}

impl Position {
    /// Estimated position for display. It is not evidence that audio is playing.
    ///
    /// Time before the anchor is ignored, so a clock correction cannot move the
    /// line backwards past the last reported position.
    pub fn at(&self, now_ms: f64, duration_ms: Option<f64>) -> f64 {
        let elapsed = (now_ms - self.timestamp_ms).max(0.0);
        let position = (self.position_ms + elapsed * self.speed).max(0.0);
        match duration_ms {
            Some(duration) if duration > 0.0 => position.min(duration),
            _ => position,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct Options {
    #[serde(default)]
    pub shuffle: bool,
    #[serde(default)]
    pub repeat: RepeatMode,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RepeatMode {
    #[default]
    Off,
    Context,
    Track,
    #[serde(other)]
    Unknown,
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct QueueEntry {
    pub uid: String,
    pub source: QueueSource,
    pub item: Entity,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum QueueSource {
    Context,
    Queue,
    Autoplay,
    #[serde(other)]
    Unknown,
}

#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
pub struct Entity {
    /// Empty when there is nothing loaded.
    #[serde(default)]
    pub uri: String,
    #[serde(default)]
    pub entity_type: String,
    #[serde(default)]
    pub decorations: Decorations,
}

impl Entity {
    pub fn is_empty(&self) -> bool {
        self.uri.is_empty()
    }

    pub fn name(&self) -> Option<&str> {
        self.decorations.identity.as_ref()?.name.as_deref()
    }

    pub fn duration_ms(&self) -> Option<f64> {
        self.decorations.playback.as_ref()?.duration_ms
    }

    pub fn creators(&self) -> impl Iterator<Item = &Entity> {
        self.decorations.creators.iter().map(|c| &c.entity)
    }
}

#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
#[serde(default)]
pub struct Decorations {
    pub identity: Option<Identity>,
    pub visual_identity: Option<VisualIdentity>,
    pub parent: Option<Box<Related>>,
    pub creators: Vec<Related>,
    pub playback: Option<PlaybackInfo>,
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct Identity {
    #[serde(default)]
    pub name: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct VisualIdentity {
    #[serde(default)]
    pub cover: Vec<Cover>,
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct Cover {
    pub url: String,
    #[serde(default)]
    pub size: String,
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct Related {
    pub entity: Entity,
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct PlaybackInfo {
    #[serde(default)]
    pub duration_ms: Option<f64>,
    #[serde(default)]
    pub content_ratings: Vec<String>,
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    fn frame(command: Command) -> Value {
        serde_json::from_str(&command.to_frame().unwrap()).unwrap()
    }

    #[test]
    fn commands_match_the_documented_envelope() {
        assert_eq!(
            frame(Command::Pause),
            json!({"type": "command", "command": "pause"})
        );
        assert_eq!(
            frame(Command::Seek {
                position_ms: 42_000
            }),
            json!({"type": "command", "command": "seek", "position_ms": 42_000})
        );
        assert_eq!(
            frame(Command::SetVolume {
                volume: Volume::new(35)
            }),
            json!({"type": "command", "command": "set_volume", "volume": 35})
        );
    }

    #[test]
    fn resume_omits_the_uri() {
        assert_eq!(
            frame(Command::Play { uri: None }),
            json!({"type": "command", "command": "play"})
        );
    }

    #[test]
    fn volume_cannot_exceed_the_accepted_range() {
        assert_eq!(Volume::new(255).percent(), 100);
    }

    #[test]
    fn repeat_clears_the_other_mode_first() {
        assert_eq!(
            Command::repeat(RepeatMode::Track),
            Some([
                Command::SetRepeatContext { enabled: false },
                Command::SetRepeatTrack { enabled: true },
            ])
        );
        assert_eq!(Command::repeat(RepeatMode::Unknown), None);
    }

    #[test]
    fn decodes_a_full_playback_state() {
        let event = Event::from_frame(
            &json!({
                "type": "playback_state",
                "status": "playing",
                "audio_quality": {"tier": "lossless", "source_bit_depth": 24},
                "item": {
                    "uri": "spotify:track:test",
                    "entity_type": "track",
                    "decorations": {
                        "identity": {"name": "Test Track"},
                        "creators": [{"entity": {"decorations": {"identity": {"name": "Test Artist"}}}}],
                        "playback": {"duration_ms": 180000, "content_ratings": ["explicit"]}
                    }
                },
                "position": {"position_ms": 1000, "timestamp_ms": 5000, "speed": 1.0},
                "volume": 40,
                "is_active": true,
                "options": {"shuffle": true, "repeat": "context", "playback_speed": 1.0, "modes": {}},
                "available_actions": {"pause": {}, "seek_forward": {"step_ms": 15000}}
            })
            .to_string(),
        )
        .unwrap();

        let Event::PlaybackState(state) = event else {
            panic!("wrong event: {event:?}");
        };
        let item = state.item.as_ref().unwrap();
        assert_eq!(state.status, Status::Playing);
        assert_eq!(item.name(), Some("Test Track"));
        assert_eq!(item.duration_ms(), Some(180_000.0));
        assert_eq!(
            item.creators().filter_map(Entity::name).collect::<Vec<_>>(),
            ["Test Artist"]
        );
        assert_eq!(state.options.as_ref().unwrap().repeat, RepeatMode::Context);
        assert!(state.allows("pause"));
        assert!(!state.allows("play"));
    }

    #[test]
    fn unknown_events_and_values_do_not_break_decoding() {
        assert_eq!(
            Event::from_frame(r#"{"type":"something_new","x":1}"#).unwrap(),
            Event::Unknown
        );
        assert_eq!(
            Event::from_frame(r#"{"type":"playback_changed","status":"warping"}"#).unwrap(),
            Event::PlaybackChanged {
                status: Status::Unknown
            }
        );
    }

    #[test]
    fn malformed_frames_are_errors() {
        assert!(Event::from_frame("not json").is_err());
        assert!(Event::from_frame(r#"{"type":"volume_changed"}"#).is_err());
    }

    #[test]
    fn empty_item_is_recognised() {
        let event = Event::from_frame(
            r#"{"type":"track_changed","item":{"uri":"","entity_type":"","decorations":{}}}"#,
        )
        .unwrap();
        assert!(matches!(event, Event::TrackChanged { item } if item.is_empty()));
    }

    #[test]
    fn position_advances_stops_and_clamps() {
        let playing = Position {
            position_ms: 1_000.0,
            timestamp_ms: 5_000.0,
            speed: 1.0,
        };
        assert_eq!(playing.at(7_500.0, None), 3_500.0);
        assert_eq!(playing.at(999_999.0, Some(4_000.0)), 4_000.0);
        assert_eq!(playing.at(4_000.0, None), 1_000.0);

        let paused = Position {
            speed: 0.0,
            ..playing
        };
        assert_eq!(paused.at(60_000.0, None), 1_000.0);
    }
}
