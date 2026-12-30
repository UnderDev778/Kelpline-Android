//! Takes songs from the user's PC over the network at home. While it is open, the phone
//! has a small page that any browser can show. Songs that are dropped on it come here.
//!
//! The page can only be found with a code that is new each time. Nothing can be read from
//! the phone with it, and only songs can be left.

use std::{
    fs::{self, File},
    io::{self, BufRead, BufReader, Read, Write},
    net::{IpAddr, SocketAddr, TcpListener, TcpStream},
    path::{Path, PathBuf},
    sync::{
        Arc, Mutex, MutexGuard, PoisonError,
        atomic::{AtomicBool, AtomicU32, AtomicUsize, Ordering},
    },
    thread,
    time::Duration,
};

use url::Url;

use crate::free::no_room;

const PAGE: &str = include_str!("send.html");
const KINDS: [&str; 8] = ["mp3", "m4a", "aac", "flac", "ogg", "opus", "oga", "wav"];
const MOST_SONG: u64 = 1024 * 1024 * 1024;
const MOST_HEAD: u64 = 16 * 1024;
/// How many may talk to it at once.
const MOST_GUESTS: usize = 8;
/// After this many wrong codes somebody is trying them out, and it closes.
const MOST_WRONG: u32 = 25;
/// Letters and numbers that aren't mistaken for each other.
const SIGNS: &[u8; 31] = b"abcdefghjkmnpqrstuvwxyz23456789";

/// A song that has come.
#[derive(Clone, Debug, PartialEq)]
pub struct Song {
    pub name: String,
    pub file: PathBuf,
}

struct State {
    folder: PathBuf,
    host: String,
    code: String,
    open: AtomicBool,
    guests: AtomicUsize,
    wrong: AtomicU32,
    next: AtomicU32,
    songs: Mutex<Vec<Song>>,
    /// The song that is on its way, and how much of it is here, from 0 to 1.
    coming: Mutex<Option<(String, f64)>>,
}

/// Is open for as long as it lives.
pub struct Door {
    state: Arc<State>,
}

fn lock<T>(what: &Mutex<T>) -> MutexGuard<'_, T> {
    what.lock().unwrap_or_else(PoisonError::into_inner)
}

impl Drop for Door {
    fn drop(&mut self) {
        self.shut();
    }
}

impl Door {
    /// Opens it on this address of the phone's. Songs come into this folder.
    pub fn open(ip: IpAddr, folder: &Path) -> Result<Self, String> {
        fs::create_dir_all(folder).map_err(|e| no_room(&e))?;
        // The same number each time is easier to type, if nobody else has it.
        let listener = TcpListener::bind((ip, 8080)).or_else(|_| TcpListener::bind((ip, 0)));
        let ready = listener.and_then(|l| {
            l.set_nonblocking(true)?;
            Ok((l.local_addr()?, l))
        });
        let (at, listener) = ready.map_err(|e| format!("The phone can't be reached: {e}"))?;
        let state = Arc::new(State {
            folder: folder.to_owned(),
            host: at.to_string(),
            code: new_code()?,
            open: AtomicBool::new(true),
            guests: AtomicUsize::new(0),
            wrong: AtomicU32::new(0),
            next: AtomicU32::new(0),
            songs: Mutex::new(Vec::new()),
            coming: Mutex::new(None),
        });
        let own = state.clone();
        thread::spawn(move || own.wait(&listener));
        Ok(Self { state })
    }

    /// What has to be typed into the browser on the PC.
    pub fn address(&self) -> String {
        format!("http://{}/{}", self.state.host, self.state.code)
    }

    /// The songs that have come since the last time.
    pub fn take(&self) -> Vec<Song> {
        std::mem::take(&mut lock(&self.state.songs))
    }

    pub fn coming(&self) -> Option<(String, f64)> {
        lock(&self.state.coming).clone()
    }

    /// Nobody can come in any more. What is here already can still be taken.
    pub fn shut(&self) {
        self.state.open.store(false, Ordering::Relaxed);
    }

    pub fn is_open(&self) -> bool {
        self.state.open.load(Ordering::Relaxed)
    }
}

fn new_code() -> Result<String, String> {
    let mut by_chance = [0u8; 6];
    getrandom::fill(&mut by_chance).map_err(|e| format!("The phone has no chance: {e}"))?;
    let sign = |b: &u8| char::from(SIGNS[usize::from(*b) % SIGNS.len()]);
    Ok(by_chance.iter().map(sign).collect())
}

/// What a browser wants.
struct Asked {
    way: String,
    path: String,
    host: String,
    length: Option<u64>,
    waits: bool,
}

/// An answer: a number of HTTP's with its word, and a text.
type Answer = (&'static str, String);

impl State {
    fn wait(self: Arc<Self>, listener: &TcpListener) {
        while self.open.load(Ordering::Relaxed) {
            let Ok((guest, from)) = listener.accept() else {
                thread::sleep(Duration::from_millis(120));
                continue;
            };
            if self.guests.load(Ordering::Relaxed) >= MOST_GUESTS || !is_near(from) {
                continue;
            }
            self.guests.fetch_add(1, Ordering::Relaxed);
            let own = self.clone();
            thread::spawn(move || {
                let _ = own.serve(guest);
                own.guests.fetch_sub(1, Ordering::Relaxed);
            });
        }
    }

    fn serve(&self, guest: TcpStream) -> io::Result<()> {
        guest.set_nonblocking(false)?;
        guest.set_read_timeout(Some(Duration::from_secs(30)))?;
        guest.set_write_timeout(Some(Duration::from_secs(30)))?;
        let mut reader = BufReader::with_capacity(64 * 1024, guest.try_clone()?);
        let Some(asked) = read_head(&mut reader)? else {
            return Ok(());
        };
        let (status, text) = self.answer(&asked, &mut reader, &guest);
        let kind = if text.starts_with('<') {
            "text/html"
        } else {
            "text/plain"
        };
        write!(
            &guest,
            "HTTP/1.1 {status}\r\nContent-Type: {kind}; charset=utf-8\r\n\
             Content-Length: {}\r\nConnection: close\r\nCache-Control: no-store\r\n\
             Referrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n\
             X-Frame-Options: DENY\r\nContent-Security-Policy: default-src 'none'; \
             script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; \
             img-src data:\r\n\r\n{text}",
            text.len()
        )?;
        (&guest).flush()
    }

    fn answer(&self, asked: &Asked, body: &mut impl Read, guest: &TcpStream) -> Answer {
        // A page from elsewhere can have a name that leads here, but not this address.
        if asked.host != self.host {
            return (
                "403 Forbidden",
                "Open the address that the phone shows.".to_owned(),
            );
        }
        let Ok(url) = Url::parse("http://phone").and_then(|here| here.join(&asked.path)) else {
            return ("400 Bad Request", "That can't be read.".to_owned());
        };
        let mut parts = url.path().trim_matches('/').split('/');
        let (code, what) = (parts.next().unwrap_or_default(), parts.next());
        if code != self.code {
            // Browsers ask for a little picture by themselves.
            if !code.is_empty()
                && !code.contains('.')
                && self.wrong.fetch_add(1, Ordering::Relaxed) + 1 >= MOST_WRONG
            {
                self.open.store(false, Ordering::Relaxed);
            }
            return (
                "404 Not Found",
                "Type the whole address that the phone shows, with the letters at its end."
                    .to_owned(),
            );
        }
        match (asked.way.as_str(), what) {
            ("GET", None) => ("200 OK", PAGE.to_owned()),
            ("POST", Some("song")) => {
                let name = url.query_pairs().find(|(key, _)| key == "name");
                let name = name.map(|(_, name)| name.into_owned()).unwrap_or_default();
                match self.keep(&name, asked, body, guest) {
                    Ok(()) => ("200 OK", "Here".to_owned()),
                    Err(problem) => ("422 Unprocessable Content", problem),
                }
            }
            _ => ("404 Not Found", "There is nothing here.".to_owned()),
        }
    }

    fn keep(
        &self,
        name: &str,
        asked: &Asked,
        body: &mut impl Read,
        mut guest: &TcpStream,
    ) -> Result<(), String> {
        let name = tidy_name(name)
            .ok_or("The phone only takes songs: MP3, M4A, FLAC, OGG, Opus and WAV.")?;
        let whole = asked
            .length
            .ok_or("The browser didn't say how large it is.")?;
        if whole == 0 || whole > MOST_SONG {
            return Err("This file is empty or too large.".to_owned());
        }
        if asked.waits {
            let go_on = guest.write_all(b"HTTP/1.1 100 Continue\r\n\r\n");
            go_on.map_err(|_| "The connection was lost.".to_owned())?;
        }
        let number = self.next.fetch_add(1, Ordering::Relaxed);
        // The user's own name for it is never used as a path.
        let file = self.folder.join(format!("song-{number}"));
        let done = self.write(&file, &name, body, whole);
        *lock(&self.coming) = None;
        match done {
            Ok(()) => lock(&self.songs).push(Song { name, file }),
            Err(problem) => {
                let _ = fs::remove_file(&file);
                return Err(problem);
            }
        }
        Ok(())
    }

    fn write(
        &self,
        file: &Path,
        name: &str,
        body: &mut impl Read,
        whole: u64,
    ) -> Result<(), String> {
        let mut to = File::create(file).map_err(|e| no_room(&e))?;
        let mut piece = vec![0; 64 * 1024];
        let mut left = whole;
        while left > 0 {
            if !self.open.load(Ordering::Relaxed) {
                return Err("The phone has closed the page.".to_owned());
            }
            let most = piece.len().min(usize::try_from(left).unwrap_or(usize::MAX));
            let n = body.read(&mut piece[..most]).unwrap_or(0);
            if n == 0 {
                return Err("The connection was lost.".to_owned());
            }
            to.write_all(&piece[..n]).map_err(|e| no_room(&e))?;
            left -= n as u64;
            let part = (whole - left) as f64 / whole as f64;
            *lock(&self.coming) = Some((name.to_owned(), part));
        }
        to.flush().map_err(|e| no_room(&e))
    }
}

/// Only machines in the same network at home are let in.
fn is_near(from: SocketAddr) -> bool {
    match from.ip() {
        IpAddr::V4(ip) => ip.is_private() || ip.is_loopback() || ip.is_link_local(),
        IpAddr::V6(_) => false,
    }
}

fn read_head(reader: &mut impl BufRead) -> io::Result<Option<Asked>> {
    let mut head = reader.take(MOST_HEAD);
    let mut line = String::new();
    head.read_line(&mut line)?;
    let mut first = line.split_whitespace().map(str::to_owned);
    let (Some(way), Some(path)) = (first.next(), first.next()) else {
        return Ok(None);
    };
    let mut asked = Asked {
        way,
        path,
        host: String::new(),
        length: None,
        waits: false,
    };
    loop {
        let mut line = String::new();
        if head.read_line(&mut line)? == 0 {
            return Ok(None);
        }
        let line = line.trim_end();
        if line.is_empty() {
            return Ok(Some(asked));
        }
        let Some((name, value)) = line.split_once(':') else {
            continue;
        };
        let value = value.trim();
        match name.to_ascii_lowercase().as_str() {
            "host" => value.clone_into(&mut asked.host),
            "content-length" => asked.length = value.parse().ok(),
            "expect" => asked.waits = value.eq_ignore_ascii_case("100-continue"),
            _ => {}
        }
    }
}

/// A name that is safe for a file. `None` when it isn't a song's.
pub fn tidy_name(name: &str) -> Option<String> {
    let last = name.rsplit(['/', '\\']).next()?;
    let (stem, kind) = last.rsplit_once('.')?;
    let kind = kind.to_ascii_lowercase();
    if !KINDS.contains(&kind.as_str()) {
        return None;
    }
    let fine = |c: &char| !c.is_control() && !"<>:\"|?*".contains(*c);
    let stem: String = stem.chars().filter(fine).take(120).collect();
    let stem = stem.trim().trim_matches('.').trim();
    Some(format!(
        "{}.{kind}",
        if stem.is_empty() { "Song" } else { stem }
    ))
}
