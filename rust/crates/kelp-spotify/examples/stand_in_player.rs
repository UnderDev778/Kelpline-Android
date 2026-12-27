//! A test double for Soloist, used only for on-screen checks. It plays no audio
//! and is never part of a release build.
//!
//! Usage: `stand_in_player <data-dir> [cover-base]`. It serves one client, logs
//! each command to `<data-dir>/commands.log`, and then exits. Covers come from
//! `<cover-base>/cover/<n>`, which `stand_in_api` provides.
//!
//! Started the way Kelpline starts Soloist, with `--data-dir <data-dir>`, it
//! starts out unlinked and stays after its client has left, as Soloist does. It
//! notes its options in `<data-dir>/started.log`. `STAND_IN_LINKED` in the
//! environment makes it start linked, and gives the covers' address. Without it,
//! it is linked once `<data-dir>/link` exists. With
//! `STAND_IN_IDLE` as well, nothing is loaded until it is told to play.

use std::{
    fs::{self, File},
    io::{ErrorKind, Write},
    net::TcpListener,
    path::PathBuf,
    time::{SystemTime, UNIX_EPOCH},
};

use serde_json::{Value, json};
use tungstenite::Message;

const SONGS: [(&str, &str); 5] = [
    ("Harbour Lights Off", "Mara Venn"),
    ("Second Bus Home", "Ilinca Dor"),
    (
        "Everything You Left on the Stairs Tonight",
        "The Night Clerks",
    ),
    ("Neon Pharmacy", "Glass Tram"),
    ("Tin Roof Rain", "June Okafor"),
];

struct Player {
    covers: Option<String>,
    song: usize,
    /// A song it was told to play by its address.
    asked: Option<String>,
    /// Songs that were added by hand. They come before the list goes on.
    added: Vec<String>,
    playing: bool,
    position: u64,
    volume: u64,
}

impl Player {
    fn entity(&self, n: usize) -> Value {
        let (name, artist) = SONGS[n % SONGS.len()];
        let cover: Vec<Value> = self
            .covers
            .iter()
            .flat_map(|base| {
                let sizes = [("small", 64), ("default", 300), ("large", 640)];
                sizes.map(|(name, side)| {
                    json!({"url": format!("{base}/cover/{}?side={side}", n + 1), "size": name})
                })
            })
            .collect();
        json!({
            "uri": format!("spotify:track:standin{n}"),
            "entity_type": "track",
            "decorations": {
                "identity": {"name": name},
                "visual_identity": {"cover": cover},
                "parent": {"entity": {"uri": format!("spotify:album:made{}", n + 1), "decorations": {"identity": {"name": "Rooms We Rented"}}}},
                "creators": [{"entity": {"uri": format!("spotify:artist:made{}", n + 1), "decorations": {"identity": {"name": artist}}}}],
                "playback": {"duration_ms": 200_000, "content_ratings": []}
            }
        })
    }

    fn state(&self) -> Value {
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .expect("clock is past 1970")
            .as_millis() as u64;
        let main = if self.playing { "pause" } else { "play" };
        let mut item = self.entity(self.song);
        if let Some(uri) = &self.asked {
            item["uri"] = json!(uri);
        }
        json!({
            "type": "playback_state",
            "status": if self.playing { "playing" } else { "paused" },
            "item": item,
            "context": {"uri": "spotify:playlist:made1", "entity_type": "playlist"},
            "position": {
                "position_ms": self.position,
                "timestamp_ms": now,
                "speed": if self.playing { 1.0 } else { 0.0 }
            },
            "volume": self.volume,
            "audio_quality": {"tier": "lossless", "source_bit_depth": 24},
            "is_active": true,
            "options": {"shuffle": true, "repeat": "off"},
            "available_actions": {
                main: {}, "seek": {}, "skip_next": {}, "skip_prev": {},
                "shuffle": {}, "set_repeat": {}, "add_to_queue": {}
            }
        })
    }

    fn queue(&self) -> Value {
        let added = self.added.iter().enumerate().map(|(i, uri)| {
            let mut item = self.entity(i + 2);
            item["uri"] = json!(uri);
            json!({"uid": format!("added{i}"), "source": "queue", "item": item})
        });
        let rest = (1..=4).map(|n| {
            let n = self.song + n;
            json!({"uid": n.to_string(), "source": "context", "item": self.entity(n)})
        });
        let upcoming: Vec<Value> = added.chain(rest).collect();
        json!({"type": "queue_changed", "previous": [], "upcoming": upcoming})
    }
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let as_soloist = std::env::args_os().any(|a| a == "--data-dir");
    let mut args = std::env::args_os().skip(1);
    if as_soloist {
        args.find(|a| a == "--data-dir");
    }
    let dir = PathBuf::from(args.next().ok_or("give a data folder")?);
    let linked_covers = std::env::var("STAND_IN_LINKED").ok();
    let covers = match as_soloist {
        true => linked_covers.clone(),
        false => args.next().and_then(|base| base.into_string().ok()),
    };
    fs::create_dir_all(&dir)?;
    let key = dir.join("key.length");
    if std::env::args().any(|a| a == "setup-api-key") {
        let mut line = String::new();
        std::io::stdin().read_line(&mut line)?;
        fs::write(&key, line.trim().len().to_string())?;
        return Ok(());
    }
    // Soloist ends with this code once it is 90 days old. Here that is so once.
    if fs::remove_file(dir.join("expired")).is_ok() {
        std::process::exit(10);
    }
    // Soloist closes at once when it has no key.
    if std::env::var_os("STAND_IN_NEEDS_KEY").is_some() && !key.exists() {
        std::process::exit(1);
    }
    if as_soloist {
        let options: Vec<String> = std::env::args().skip(1).collect();
        let started = dir.join("started.log");
        let mut started = File::options().create(true).append(true).open(started)?;
        writeln!(started, "{}", options.join(" "))?;
    }
    let mut log = File::create(dir.join("commands.log"))?;
    let listener = TcpListener::bind("127.0.0.1:0")?;
    fs::write(
        dir.join("ws.port"),
        listener.local_addr()?.port().to_string(),
    )?;

    let (stream, _) = listener.accept()?;
    let mut ws = tungstenite::accept(stream)?;
    let mut player = Player {
        covers,
        song: 0,
        asked: None,
        added: Vec::new(),
        playing: true,
        position: 70_000,
        volume: 40,
    };
    // Soloist starts out unlinked, with nothing to play.
    let mut linked = !as_soloist || linked_covers.is_some();
    ws.send(Message::text(
        json!({"type": "auth_state", "logged_in": linked, "is_active": linked, "device_name": "Kelpline"})
            .to_string(),
    ))?;
    if linked && std::env::var_os("STAND_IN_IDLE").is_none() {
        ws.send(Message::text(player.state().to_string()))?;
    }

    let link = dir.join("link");
    if !linked {
        let pause = Some(std::time::Duration::from_millis(100));
        ws.get_ref().set_read_timeout(pause)?;
    }
    loop {
        if !linked && link.exists() {
            linked = true;
            ws.get_ref().set_read_timeout(None)?;
            ws.send(Message::text(
                json!({"type": "auth_state", "logged_in": true, "is_active": true, "device_name": "Kelpline"})
                    .to_string(),
            ))?;
            ws.send(Message::text(player.state().to_string()))?;
        }
        let message = match ws.read() {
            Ok(message) => message,
            Err(tungstenite::Error::Io(e))
                if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) =>
            {
                continue;
            }
            Err(_) => break,
        };
        let Ok(text) = message.to_text() else {
            continue;
        };
        let Ok(command) = serde_json::from_str::<Value>(text) else {
            continue;
        };
        writeln!(log, "{command}")?;
        let Some(name) = command["command"].as_str() else {
            continue;
        };
        match name {
            "get_queue" => {
                ws.send(Message::text(player.queue().to_string()))?;
                continue;
            }
            "add_to_queue" => {
                let uri = command["uri"].as_str().unwrap_or_default();
                player.added.push(uri.to_owned());
                ws.send(Message::text(player.queue().to_string()))?;
                continue;
            }
            "pause" => player.playing = false,
            "play" => {
                player.playing = true;
                if let Some(uri) = command["uri"].as_str() {
                    player.asked = Some(uri.to_owned());
                }
            }
            "skip_next" => {
                player.song += 1;
                player.asked = None;
                player.position = 0;
                ws.send(Message::text(player.queue().to_string()))?;
            }
            "seek" => player.position = command["position_ms"].as_u64().unwrap_or(player.position),
            "set_volume" => player.volume = command["volume"].as_u64().unwrap_or(player.volume),
            _ => {}
        }
        ws.send(Message::text(player.state().to_string()))?;
    }
    if as_soloist {
        std::thread::sleep(std::time::Duration::from_secs(20));
    }
    Ok(())
}
