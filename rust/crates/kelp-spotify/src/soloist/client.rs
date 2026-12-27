//! Starts or joins the user's own Soloist and exchanges messages with it.
//!
//! Calls here block. Soloist's socket has no sign-in of its own, so Kelpline
//! only ever connects to 127.0.0.1.

use std::{
    fs,
    io::{self, Write},
    net::{Ipv4Addr, SocketAddr, TcpStream},
    path::{Path, PathBuf},
    process::{Child, Stdio},
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc::{Receiver, TryRecvError},
    },
    time::{Duration, Instant},
};

use tungstenite::{Message, WebSocket};

use super::protocol::{Command, Event};

/// The name this PC has in Spotify's device list.
pub const DEVICE_NAME: &str = "Kelpline";
/// How long a read waits before checking for commands to send.
const TICK: Duration = Duration::from_millis(100);
const EXPIRED_BUILD: i32 = 10;
const KEY_TIMEOUT: Duration = Duration::from_secs(20);

#[derive(Debug, thiserror::Error)]
pub enum PlayerError {
    #[error("The player wasn't found at {0}.")]
    NotInstalled(PathBuf),
    #[error("Spotify has a newer player, and this one has stopped working.")]
    Expired,
    #[error("The player closed while starting. Check that its key is set up.")]
    StoppedEarly,
    #[error("The player didn't become ready in time.")]
    NotReady,
    #[error("The player didn't take this key. Copy it again and make sure you get all of it.")]
    KeyRefused,
    #[error("The connection to the player was lost: {0}")]
    Lost(String),
    #[error("The player couldn't be started: {0}")]
    Io(#[from] io::Error),
}

/// Soloist's default data folder on Windows.
pub fn default_data_dir() -> Option<PathBuf> {
    std::env::var_os("LOCALAPPDATA").map(|dir| Path::new(&dir).join("soloist").join("data"))
}

/// How Soloist should sound. It only reads these when it starts.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Voice {
    /// `off`, `quiet`, `normal` or `loud`. `None` keeps Soloist's last choice.
    pub loudness: Option<&'static str>,
    /// A Windows sound output. `None` follows Windows' own choice.
    pub output: Option<String>,
    /// Keeps other programs off the output, for sound Windows doesn't touch.
    pub exclusive: bool,
    /// In percent. Without it Soloist always starts at 40.
    pub volume: Option<u8>,
}

impl Voice {
    fn args(&self) -> Vec<String> {
        let mut args = Vec::new();
        let mut add = |name: &str, value: &str| args.extend([name.to_owned(), value.to_owned()]);
        if let Some(loudness) = self.loudness {
            add("--volume-normalization", loudness);
        }
        if let Some(output) = &self.output {
            add("--audio-device", output);
        }
        if let Some(volume) = self.volume {
            add("--initial-volume", &volume.min(100).to_string());
        }
        if self.exclusive {
            args.push("--exclusive".to_owned());
        }
        args
    }
}

/// A connection to a running player.
pub struct Player {
    socket: WebSocket<TcpStream>,
    /// Set only when Kelpline started the process, so it never stops another one.
    _process: Option<OwnedProcess>,
}

struct OwnedProcess(Child);

impl Drop for OwnedProcess {
    fn drop(&mut self) {
        let _ = self.0.kill();
        let _ = self.0.wait();
    }
}

/// Hands Soloist the user's key, which it keeps in its own folder. The key goes to
/// its input, and never into a file, a log or a command line from here.
pub fn save_key(exe: &Path, data_dir: &Path, key: &str) -> Result<(), PlayerError> {
    if !exe.is_file() {
        return Err(PlayerError::NotInstalled(exe.to_owned()));
    }
    let mut command = hidden(exe);
    command.arg("setup-api-key").arg("--data-dir").arg(data_dir);
    let mut process = OwnedProcess(command.stdin(Stdio::piped()).spawn()?);
    if let Some(mut input) = process.0.stdin.take() {
        // One that has already closed says why with its exit code.
        let _ = writeln!(input, "{key}");
    }
    let deadline = Instant::now() + KEY_TIMEOUT;
    while Instant::now() < deadline {
        match process.0.try_wait()? {
            Some(status) if status.success() => return Ok(()),
            Some(status) if status.code() == Some(EXPIRED_BUILD) => {
                return Err(PlayerError::Expired);
            }
            Some(_) => return Err(PlayerError::KeyRefused),
            None => std::thread::sleep(TICK),
        }
    }
    Err(PlayerError::KeyRefused)
}

impl Player {
    /// Joins a Soloist that is already running, or starts one.
    pub fn open(
        exe: &Path,
        data_dir: &Path,
        voice: &Voice,
        timeout: Duration,
        cancel: &AtomicBool,
    ) -> Result<Self, PlayerError> {
        if let Some(socket) = join(data_dir) {
            return Ok(Self {
                socket,
                _process: None,
            });
        }
        if !exe.is_file() {
            return Err(PlayerError::NotInstalled(exe.to_owned()));
        }
        let mut process = OwnedProcess(start(exe, data_dir, voice)?);
        let deadline = Instant::now() + timeout;
        loop {
            if let Some(status) = process.0.try_wait()? {
                return Err(match status.code() {
                    Some(EXPIRED_BUILD) => PlayerError::Expired,
                    _ => PlayerError::StoppedEarly,
                });
            }
            if let Some(socket) = join(data_dir) {
                return Ok(Self {
                    socket,
                    _process: Some(process),
                });
            }
            if cancel.load(Ordering::Relaxed) || Instant::now() >= deadline {
                return Err(PlayerError::NotReady);
            }
            std::thread::sleep(TICK);
        }
    }

    /// Passes messages both ways until the command sender is dropped, `on_event`
    /// returns false, or the connection fails.
    pub fn run(
        mut self,
        commands: Receiver<Command>,
        mut on_event: impl FnMut(Event) -> bool,
    ) -> Result<(), PlayerError> {
        // Soloist does not promise a queue update on connecting.
        self.send(&Command::GetQueue { limit: None })?;
        loop {
            loop {
                match commands.try_recv() {
                    Ok(command) => self.send(&command)?,
                    Err(TryRecvError::Empty) => break,
                    Err(TryRecvError::Disconnected) => return Ok(()),
                }
            }
            match self.socket.read() {
                // A frame that can't be read is skipped; the next state replaces it.
                Ok(Message::Text(text)) => {
                    if let Ok(event) = Event::from_frame(text.as_str())
                        && !on_event(event)
                    {
                        return Ok(());
                    }
                }
                Ok(Message::Close(_)) => return Err(PlayerError::Lost("Soloist closed".into())),
                Ok(_) => {}
                Err(tungstenite::Error::Io(e))
                    if matches!(
                        e.kind(),
                        io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut
                    ) => {}
                Err(e) => return Err(PlayerError::Lost(e.to_string())),
            }
        }
    }

    fn send(&mut self, command: &Command) -> Result<(), PlayerError> {
        let lost = |e: &dyn std::fmt::Display| PlayerError::Lost(e.to_string());
        let frame = command.to_frame().map_err(|e| lost(&e))?;
        self.socket.send(Message::text(frame)).map_err(|e| lost(&e))
    }
}

/// A command that opens no window and says nothing.
fn hidden(exe: &Path) -> std::process::Command {
    let mut command = std::process::Command::new(exe);
    command
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        command.creation_flags(CREATE_NO_WINDOW);
    }
    command
}

fn start(exe: &Path, data_dir: &Path, voice: &Voice) -> io::Result<Child> {
    hidden(exe)
        .args([
            "--device-name",
            DEVICE_NAME,
            "--ws",
            "127.0.0.1:0",
            // In MB. Without a limit it would fill the disk over the years.
            "--cache-size",
            "1024",
            "--data-dir",
        ])
        .arg(data_dir)
        .args(voice.args())
        .spawn()
}

/// Tries the port Soloist wrote down. A crash can leave an old file behind, so
/// only a completed WebSocket handshake counts.
fn join(data_dir: &Path) -> Option<WebSocket<TcpStream>> {
    let port: u16 = fs::read_to_string(data_dir.join("ws.port"))
        .ok()?
        .trim()
        .parse()
        .ok()?;
    let address = SocketAddr::from((Ipv4Addr::LOCALHOST, port));
    let stream = TcpStream::connect_timeout(&address, Duration::from_millis(500)).ok()?;
    let limit = Some(Duration::from_secs(2));
    stream.set_read_timeout(limit).ok()?;
    stream.set_write_timeout(limit).ok()?;
    let (socket, _) = tungstenite::client(format!("ws://{address}"), stream).ok()?;
    socket.get_ref().set_read_timeout(Some(TICK)).ok()?;
    Some(socket)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{net::TcpListener, sync::mpsc, thread};

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(name: &str) -> Self {
            let dir = std::env::temp_dir().join(format!("kelp-{name}-{}", std::process::id()));
            fs::create_dir_all(&dir).unwrap();
            Self(dir)
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    /// Plays Soloist's part: one client, then whatever `script` does.
    fn stand_in(
        dir: &TempDir,
        script: impl FnOnce(WebSocket<TcpStream>) + Send + 'static,
    ) -> thread::JoinHandle<()> {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        fs::write(dir.0.join("ws.port"), format!("{port}\n")).unwrap();
        thread::spawn(move || {
            let (stream, _) = listener.accept().unwrap();
            stream
                .set_read_timeout(Some(Duration::from_secs(10)))
                .unwrap();
            script(tungstenite::accept(stream).unwrap());
        })
    }

    fn open(dir: &TempDir) -> Result<Player, PlayerError> {
        Player::open(
            Path::new("missing.exe"),
            &dir.0,
            &Voice::default(),
            Duration::from_secs(1),
            &AtomicBool::new(false),
        )
    }

    #[test]
    fn joins_a_running_player_and_exchanges_messages() {
        let dir = TempDir::new("join");
        let server = stand_in(&dir, |mut ws| {
            assert!(ws.read().unwrap().to_text().unwrap().contains("get_queue"));
            ws.send(Message::text("not json")).unwrap();
            ws.send(Message::text(r#"{"type":"volume_changed","volume":30}"#))
                .unwrap();
            assert!(
                ws.read()
                    .unwrap()
                    .to_text()
                    .unwrap()
                    .contains(r#""command":"pause""#)
            );
            ws.send(Message::text(
                r#"{"type":"playback_changed","status":"paused"}"#,
            ))
            .unwrap();
            // Stay open until the client leaves.
            let _ = ws.read();
        });

        let (commands, receiver) = mpsc::channel();
        let mut seen = Vec::new();
        open(&dir)
            .unwrap()
            .run(receiver, |event| {
                if matches!(event, Event::VolumeChanged { .. }) {
                    commands.send(Command::Pause).unwrap();
                }
                seen.push(event);
                seen.len() < 2
            })
            .unwrap();
        assert!(matches!(seen[0], Event::VolumeChanged { volume } if volume == 30.0));
        assert!(matches!(seen[1], Event::PlaybackChanged { .. }));
        server.join().unwrap();
    }

    #[test]
    fn a_dropped_connection_is_reported() {
        let dir = TempDir::new("lost");
        let server = stand_in(&dir, drop);
        let (_commands, receiver) = mpsc::channel();
        let result = open(&dir).unwrap().run(receiver, |_| true);
        assert!(matches!(result, Err(PlayerError::Lost(_))));
        server.join().unwrap();
    }

    #[test]
    fn a_stale_port_file_does_not_count_as_running() {
        let dir = TempDir::new("stale");
        let port = {
            let listener = TcpListener::bind("127.0.0.1:0").unwrap();
            listener.local_addr().unwrap().port()
        };
        fs::write(dir.0.join("ws.port"), port.to_string()).unwrap();
        assert!(matches!(open(&dir), Err(PlayerError::NotInstalled(_))));
    }

    #[cfg(windows)]
    #[test]
    fn a_player_that_exits_at_once_is_reported() {
        let dir = TempDir::new("exit");
        // `where.exe` rejects these arguments and exits, as Soloist does without a key.
        let exe = Path::new(&std::env::var("SystemRoot").unwrap()).join("System32\\where.exe");
        let result = Player::open(
            &exe,
            &dir.0,
            &Voice::default(),
            Duration::from_secs(10),
            &AtomicBool::new(false),
        );
        assert!(matches!(result, Err(PlayerError::StoppedEarly)));
        let result = save_key(&exe, &dir.0, "made-up");
        assert!(matches!(result, Err(PlayerError::KeyRefused)));
    }

    #[test]
    fn only_chosen_sound_options_are_passed_on() {
        assert!(Voice::default().args().is_empty());
        let voice = Voice {
            loudness: Some("loud"),
            output: Some("{0.0.0}.{a b}".into()),
            exclusive: true,
            volume: Some(85),
        };
        assert_eq!(
            voice.args(),
            [
                "--volume-normalization",
                "loud",
                "--audio-device",
                "{0.0.0}.{a b}",
                "--initial-volume",
                "85",
                "--exclusive"
            ]
        );
    }
}
