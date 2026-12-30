//! Music that its makers give away. It comes from the netlabels in the Internet Archive,
//! which put their releases under Creative Commons licences or into the public domain.
//! Only a release that says so in its own details is offered.

use std::{
    fs::{self, File},
    io::{self, Read, Write},
    path::Path,
    sync::{
        LazyLock,
        atomic::{AtomicBool, AtomicU64, Ordering},
    },
    time::Duration,
};

use serde_json::{Value, json};
use ureq::{Body, http::Response};
use url::Url;

const MOST_REPLY: u64 = 24 * 1024 * 1024;
const MOST_PICTURE: u64 = 4 * 1024 * 1024;
const MOST_SONG: u64 = 400 * 1024 * 1024;
/// How many releases are on a page of the list.
pub const PAGE: usize = 30;

static AGENT: LazyLock<ureq::Agent> = LazyLock::new(|| {
    ureq::Agent::config_builder()
        .timeout_connect(Some(Duration::from_secs(15)))
        .timeout_recv_response(Some(Duration::from_secs(40)))
        .timeout_recv_body(Some(Duration::from_secs(20 * 60)))
        // Each place that it leads to is looked at first.
        .max_redirects(0)
        .build()
        .into()
});

/// How far the song has come that is on its way, in bytes, and how large it is.
#[derive(Default)]
pub struct Way {
    pub done: AtomicU64,
    pub whole: AtomicU64,
    pub stop: AtomicBool,
}

pub struct Archive {
    site: Url,
}

impl Default for Archive {
    fn default() -> Self {
        Self::at("https://archive.org").expect("the address is right")
    }
}

impl Archive {
    /// Checks have an archive of their own.
    pub fn at(site: &str) -> Option<Self> {
        let site = Url::parse(site).ok()?;
        Some(Self { site })
    }

    /// Songs lie on many machines, all of them the archive's own.
    pub fn knows(&self, url: &Url) -> bool {
        let below = |host: &str| host == "archive.org" || host.ends_with(".archive.org");
        url.origin() == self.site.origin()
            || url.scheme() == "https" && url.host_str().is_some_and(below)
    }

    fn get(&self, mut at: Url) -> Result<Response<Body>, String> {
        for _ in 0..6 {
            if !self.knows(&at) {
                return Err("The Internet Archive led to somewhere else.".to_owned());
            }
            let reply = AGENT.get(at.as_str()).call().map_err(trouble)?;
            if !reply.status().is_redirection() {
                return Ok(reply);
            }
            let to = reply
                .headers()
                .get("location")
                .and_then(|l| l.to_str().ok());
            at = to
                .and_then(|to| at.join(to).ok())
                .ok_or("The Internet Archive didn't say where the song is.")?;
        }
        Err("The Internet Archive led around in circles.".to_owned())
    }

    fn page(&self, path: &str) -> Result<Url, String> {
        self.site.join(path).map_err(|e| e.to_string())
    }

    fn json(&self, at: Url) -> Result<Value, String> {
        let mut reply = self.get(at)?;
        let bytes = reply
            .body_mut()
            .with_config()
            .limit(MOST_REPLY)
            .read_to_vec()
            .map_err(trouble)?;
        serde_json::from_slice(&bytes)
            .map_err(|_| "The Internet Archive's answer can't be read.".to_owned())
    }

    /// Releases with these words. Without any it is what many listen to just now.
    pub fn search(&self, text: &str, from: usize) -> Result<Value, String> {
        let mut what = "mediatype:audio AND collection:netlabels AND \
             licenseurl:*creativecommons.org*"
            .to_owned();
        // Signs mean something to the search, so only the words of the text are used.
        for word in text.split(|c: char| !c.is_alphanumeric()) {
            if !word.is_empty() {
                what.push_str(&format!(" AND \"{word}\""));
            }
        }
        let order = if text.trim().is_empty() {
            "week desc"
        } else {
            "downloads desc"
        };
        let mut at = self.page("/advancedsearch.php")?;
        {
            let mut with = at.query_pairs_mut();
            with.append_pair("q", &what)
                .append_pair("sort[]", order)
                .append_pair("rows", &PAGE.to_string())
                .append_pair("page", &(from / PAGE + 1).to_string())
                .append_pair("output", "json");
            for field in ["identifier", "title", "creator", "licenseurl", "year"] {
                with.append_pair("fl[]", field);
            }
        }
        let found = &self.json(at)?["response"];
        let releases = found["docs"].as_array().into_iter().flatten();
        let releases: Vec<Value> = releases.filter_map(|r| self.release(r)).collect();
        Ok(json!({ "releases": releases, "total": found["numFound"].as_u64().unwrap_or(0) }))
    }

    /// `None` unless it may be passed on.
    fn release(&self, about: &Value) -> Option<Value> {
        let id = about["identifier"].as_str().filter(|id| is_id(id))?;
        Some(json!({
            "id": id,
            "name": words(&about["title"]).unwrap_or_else(|| id.to_owned()),
            "artist": words(&about["creator"]).unwrap_or_default(),
            "year": about["year"].as_u64().map(|y| y.to_string()).or(words(&about["year"])),
            "licence": licence(&words(&about["licenseurl"])?)?,
            "image": self.page(&format!("/services/img/{id}")).ok()?.as_str(),
        }))
    }

    /// The songs of a release, in their order.
    pub fn songs(&self, id: &str) -> Result<Value, String> {
        if !is_id(id) {
            return Err("There is no such release.".to_owned());
        }
        let all = self.json(self.page(&format!("/metadata/{id}"))?)?;
        let release = self
            .release(&all["metadata"])
            .ok_or("This one isn't free to download.")?;
        let files = all["files"].as_array().map_or(&[][..], Vec::as_slice);
        let mut songs: Vec<(u32, String, Value)> = playable(files)
            .into_iter()
            .filter_map(|file| self.song(file, id, &release))
            .collect();
        songs.sort_by(|a, b| (a.0, &a.1).cmp(&(b.0, &b.1)));
        let songs: Vec<Value> = songs.into_iter().map(|(.., song)| song).collect();
        if songs.is_empty() {
            return Err("There are no songs in this one that a phone can play.".to_owned());
        }
        let page = self.page(&format!("/details/{id}"))?;
        Ok(json!({ "release": release, "songs": songs, "page": page.as_str() }))
    }

    fn song(&self, file: &Value, id: &str, release: &Value) -> Option<(u32, String, Value)> {
        let name = file["name"].as_str()?;
        let mut at = self.page("/download/").ok()?;
        // This also writes spaces and signs the way addresses need them.
        at.path_segments_mut()
            .ok()?
            .pop_if_empty()
            .push(id)
            .extend(name.split('/'));
        let track = words(&file["track"]).unwrap_or_default();
        let track = track.split('/').next().and_then(|n| n.trim().parse().ok());
        let artist = words(&file["creator"])
            .or_else(|| words(&file["artist"]))
            .unwrap_or_else(|| release["artist"].as_str().unwrap_or_default().to_owned());
        let album = words(&file["album"])
            .unwrap_or_else(|| release["name"].as_str().unwrap_or_default().to_owned());
        let song = json!({
            "uri": at.as_str(),
            "name": words(&file["title"]).unwrap_or_else(|| stem(name).replace('_', " ")),
            "artists": [{ "name": artist, "uri": null }],
            "album": { "name": album, "uri": null },
            "duration_ms": length_ms(&file["length"]),
            "image": release["image"],
            "playable": true,
        });
        Some((track.unwrap_or(u32::MAX), name.to_owned(), song))
    }

    /// Whether this is the address of a file in the archive, as `songs` gives them.
    fn is_file(&self, address: &str) -> Option<Url> {
        let url = Url::parse(address).ok()?;
        (url.origin() == self.site.origin() && url.path().starts_with("/download/")).then_some(url)
    }

    /// Writes a song into this file. What is there of it is gone if it doesn't work.
    pub fn fetch(&self, address: &str, to: &Path, way: &Way) -> Result<(), String> {
        let from = self
            .is_file(address)
            .ok_or("That isn't a song of the archive.")?;
        way.stop.store(false, Ordering::Relaxed);
        way.done.store(0, Ordering::Relaxed);
        way.whole.store(0, Ordering::Relaxed);
        let mut reply = self.get(from)?;
        let kind = reply
            .headers()
            .get("content-type")
            .and_then(|k| k.to_str().ok());
        if !kind.is_some_and(|k| k.starts_with("audio/") || k == "application/octet-stream") {
            return Err("The Internet Archive sent something that isn't a song.".to_owned());
        }
        let whole = reply.body().content_length().unwrap_or(0);
        if whole > MOST_SONG {
            return Err("This song is too large for a phone.".to_owned());
        }
        way.whole.store(whole, Ordering::Relaxed);
        let mut body = reply.body_mut().as_reader().take(MOST_SONG + 1);
        let done = File::create(to)
            .map_err(|e| no_room(&e))
            .and_then(|mut file| copy(&mut body, &mut file, way));
        let done = done.and_then(|got| {
            let cut = got > MOST_SONG || whole > 0 && got != whole;
            if cut {
                Err("Only a part of the song came. Try it again.".to_owned())
            } else {
                Ok(())
            }
        });
        if done.is_err() {
            let _ = fs::remove_file(to);
        }
        done
    }

    /// The picture of a release.
    pub fn picture(&self, address: &str) -> Option<Vec<u8>> {
        let url = Url::parse(address).ok()?;
        if url.origin() != self.site.origin() || !url.path().starts_with("/services/img/") {
            return None;
        }
        let mut reply = self.get(url).ok()?;
        reply
            .body_mut()
            .with_config()
            .limit(MOST_PICTURE)
            .read_to_vec()
            .ok()
    }
}

fn copy(from: &mut impl Read, to: &mut File, way: &Way) -> Result<u64, String> {
    let mut piece = vec![0; 64 * 1024];
    let mut got = 0;
    loop {
        if way.stop.load(Ordering::Relaxed) {
            return Err(STOPPED.to_owned());
        }
        let n = match from.read(&mut piece) {
            Ok(0) => return to.flush().map(|()| got).map_err(|e| no_room(&e)),
            Ok(n) => n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(_) => return Err("The connection was lost. Try it again.".to_owned()),
        };
        to.write_all(&piece[..n]).map_err(|e| no_room(&e))?;
        got += n as u64;
        way.done.store(got, Ordering::Relaxed);
    }
}

/// What a stopped download ends with.
pub const STOPPED: &str = "Stopped.";

pub(crate) fn no_room(problem: &io::Error) -> String {
    match problem.kind() {
        io::ErrorKind::StorageFull => "There is no room left on this phone.".to_owned(),
        _ => format!("The song can't be kept: {problem}"),
    }
}

fn trouble(problem: ureq::Error) -> String {
    match problem {
        ureq::Error::StatusCode(404) => "This isn't in the Internet Archive any more.".to_owned(),
        ureq::Error::StatusCode(code) => {
            format!("The Internet Archive can't answer now ({code}). Try again in a while.")
        }
        _ => "The Internet Archive doesn't answer. Check your internet connection.".to_owned(),
    }
}

/// The archive's names for releases have nothing else in them.
fn is_id(id: &str) -> bool {
    let plain = |b: u8| b.is_ascii_alphanumeric() || b"-_.".contains(&b);
    !id.is_empty() && id.len() <= 160 && id.bytes().all(plain) && !id.starts_with('.')
}

/// Text, or the first of several.
fn words(value: &Value) -> Option<String> {
    let text = value.as_str().or_else(|| value.get(0)?.as_str())?.trim();
    (!text.is_empty()).then(|| text.to_owned())
}

/// The short name of a free licence, and `None` for everything else.
pub fn licence(address: &str) -> Option<String> {
    let url = Url::parse(address.trim()).ok()?;
    if !matches!(
        url.host_str()?,
        "creativecommons.org" | "www.creativecommons.org"
    ) {
        return None;
    }
    let mut parts = url.path().split('/').filter(|part| !part.is_empty());
    match (parts.next()?, parts.next()?, parts.next()) {
        ("publicdomain", "zero", _) => Some("CC0".to_owned()),
        ("publicdomain", ..) | ("licenses", "publicdomain", _) => Some("Public domain".to_owned()),
        ("licenses", kind, version) => {
            let kind = kind.to_uppercase();
            Some(
                format!("CC {kind} {}", version.unwrap_or_default())
                    .trim()
                    .to_owned(),
            )
        }
        _ => None,
    }
}

/// The length of a song, which is written as seconds or as minutes and seconds.
fn length_ms(value: &Value) -> u64 {
    let text = words(value).unwrap_or_default();
    let seconds = text.split(':').try_fold(0.0, |all, part| {
        let part = part.trim().parse::<f64>();
        part.map(|part| all * 60.0 + part)
    });
    (seconds.unwrap_or(0.0).max(0.0) * 1000.0) as u64
}

fn stem(name: &str) -> &str {
    let name = name.rsplit('/').next().unwrap_or(name);
    name.rsplit_once('.').map_or(name, |(stem, _)| stem)
}

/// One MP3 file for each song. The archive often has a second one that sounds worse.
fn playable(files: &[Value]) -> Vec<&Value> {
    let format = |file: &Value| file["format"].as_str().unwrap_or_default().to_owned();
    let may =
        |file: &&Value| format(file).contains("MP3") && file["private"].as_str() != Some("true");
    let good: Vec<&Value> = files
        .iter()
        .filter(may)
        .filter(|f| !format(f).starts_with("64K"))
        .collect();
    let all = if good.is_empty() {
        files.iter().filter(may).collect()
    } else {
        good
    };
    let song = |file: &Value| {
        let from = file["original"]
            .as_str()
            .or(file["name"].as_str())
            .unwrap_or_default();
        stem(from).trim_end_matches("_vbr").to_owned()
    };
    let size = |file: &Value| {
        words(&file["size"])
            .and_then(|s| s.parse::<u64>().ok())
            .unwrap_or(0)
    };
    let mut best: Vec<&Value> = Vec::new();
    for file in all {
        match best.iter_mut().find(|other| song(other) == song(file)) {
            Some(other) if size(file) > size(other) => *other = file,
            Some(_) => {}
            None => best.push(file),
        }
    }
    best
}
