//! Newer versions of Kelpline, from its releases on GitHub.
//!
//! It asks for the newest release, and takes a file from it only if GitHub also says which
//! fingerprint (SHA-256) that file has. What arrives is compared with it before anybody can
//! open it. Nothing is sent but the question itself.

use std::{
    fs::{self, File},
    io::{self, Read, Write},
    path::{Path, PathBuf},
    sync::{
        LazyLock,
        atomic::{AtomicBool, AtomicU64, Ordering},
    },
    time::Duration,
};

use serde::Deserialize;
use sha2::{Digest, Sha256};
use ureq::{Body, http::Response};
use url::Url;

const MOST_REPLY: u64 = 4 * 1024 * 1024;
const MOST_FILE: u64 = 400 * 1024 * 1024;
/// What a stopped download ends with.
pub const STOPPED: &str = "Stopped.";
const NOT_YET: &str = "A new version is on its way, but not all of it is there yet. Try it later.";
const OFFLINE: &str = "GitHub doesn't answer. Check your internet connection.";

static AGENT: LazyLock<ureq::Agent> = LazyLock::new(|| {
    ureq::Agent::config_builder()
        .timeout_connect(Some(Duration::from_secs(15)))
        .timeout_recv_response(Some(Duration::from_secs(30)))
        .timeout_recv_body(Some(Duration::from_secs(30 * 60)))
        // Each place that it leads to is looked at first.
        .max_redirects(0)
        .http_status_as_error(false)
        .user_agent("Kelpline")
        .build()
        .into()
});

/// A version that is newer than this one, with the file that is right here.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Release {
    /// Without a `v` in front, like `5.1.0`.
    pub version: String,
    /// What is new, as its author wrote it.
    pub notes: String,
    /// Its page for people.
    pub page: String,
    file: Url,
    /// The name of the file, which is safe to use here.
    pub name: String,
    pub size: u64,
    sha256: String,
}

/// How far the file has come, in bytes, and whether it should stop.
#[derive(Default)]
pub struct Way {
    pub done: AtomicU64,
    pub stop: AtomicBool,
}

#[derive(Deserialize)]
struct Told {
    tag_name: String,
    body: Option<String>,
    html_url: String,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    prerelease: bool,
    assets: Vec<Asset>,
}

#[derive(Deserialize)]
struct Asset {
    name: String,
    size: u64,
    digest: Option<String>,
    browser_download_url: String,
}

/// The numbers of a version, if it is one: `v5.0.0` or `5.0.0`.
fn numbers(version: &str) -> Option<[u32; 3]> {
    let mut parts = version.strip_prefix('v').unwrap_or(version).split('.');
    let mut next = || parts.next()?.parse().ok();
    let all = [next()?, next()?, next()?];
    parts.next().is_none().then_some(all)
}

/// Where the releases of one project are.
pub struct Shop {
    api: Url,
    /// Whether this is a made-up one on this PC, for checks.
    pretend: bool,
}

impl Shop {
    /// A project on GitHub, like `UnderDev778/Kelpline`.
    pub fn of(project: &str) -> Self {
        let api = format!("https://api.github.com/repos/{project}/releases/latest");
        Self {
            api: Url::parse(&api).expect("the address is right"),
            pretend: false,
        }
    }

    /// Checks have one of their own, which can only be on this computer.
    pub fn pretend(address: &str) -> Option<Self> {
        let api = Url::parse(address).ok()?;
        (api.host_str() == Some("127.0.0.1")).then_some(Self { api, pretend: true })
    }

    /// Whether files may come from there. GitHub keeps them on machines of its own.
    fn knows(&self, url: &Url) -> bool {
        if self.pretend {
            return url.origin() == self.api.origin();
        }
        let host = url.host_str().unwrap_or_default();
        let own = ["github.com", "api.github.com"].contains(&host)
            || host.ends_with(".githubusercontent.com");
        url.scheme() == "https" && own
    }

    fn get(&self, mut at: Url, accept: &str) -> Result<Response<Body>, String> {
        for _ in 0..6 {
            if !self.knows(&at) {
                return Err("GitHub led to somewhere else.".to_owned());
            }
            let ask = AGENT
                .get(at.as_str())
                .header("accept", accept)
                .header("x-github-api-version", "2022-11-28");
            let reply = ask.call().map_err(|_| OFFLINE)?;
            let status = reply.status();
            if status.is_success() {
                return Ok(reply);
            }
            if !status.is_redirection() {
                return Err(match status.as_u16() {
                    // So many questions an hour are free for each address in the internet.
                    403 | 429 => "GitHub was asked too often from here. Try it in an hour.",
                    404 => "There is no release yet.",
                    _ => "GitHub has a problem just now. Try it later.",
                }
                .to_owned());
            }
            let to = reply.headers().get("location");
            at = to
                .and_then(|to| at.join(to.to_str().ok()?).ok())
                .ok_or("GitHub didn't say where the file is.")?;
        }
        Err("GitHub led around in circles.".to_owned())
    }

    /// The newest release if it is newer than `now`. `ending` is how the name of the file
    /// for this computer ends.
    pub fn newer(&self, now: &str, ending: &str) -> Result<Option<Release>, String> {
        let mut reply = self.get(self.api.clone(), "application/vnd.github+json")?;
        let bytes = reply
            .body_mut()
            .with_config()
            .limit(MOST_REPLY)
            .read_to_vec()
            .map_err(|_| OFFLINE)?;
        let told: Told =
            serde_json::from_slice(&bytes).map_err(|_| "GitHub's answer can't be read.")?;
        let new = numbers(&told.tag_name).filter(|_| !told.draft && !told.prerelease);
        let (Some(new), Some(old)) = (new, numbers(now)) else {
            return Ok(None);
        };
        if new <= old {
            return Ok(None);
        }
        let file = told.assets.into_iter().find(|a| a.name.ends_with(ending));
        // A release is there a moment before all of its files are.
        let file = file.ok_or(NOT_YET)?;
        let sha256 = file
            .digest
            .as_deref()
            .and_then(|d| d.strip_prefix("sha256:"))
            .filter(|d| d.len() == 64 && d.bytes().all(|b| b.is_ascii_hexdigit()))
            .ok_or("The new version can't be checked, so it isn't offered here.")?
            .to_ascii_lowercase();
        let plain = |c: char| c.is_ascii_alphanumeric() || "-_.".contains(c);
        if !file.name.chars().all(plain) || file.name.starts_with('.') || file.size > MOST_FILE {
            return Err("The new version has a file that Kelpline doesn't take.".to_owned());
        }
        Ok(Some(Release {
            version: new.map(|n| n.to_string()).join("."),
            notes: told.body.unwrap_or_default().replace("\r\n", "\n"),
            page: told.html_url,
            file: Url::parse(&file.browser_download_url)
                .map_err(|_| "GitHub's answer can't be read.")?,
            name: file.name,
            size: file.size,
            sha256,
        }))
    }

    /// Puts the file into `folder`. It only gets its name once it is whole and right. One
    /// that is there already isn't downloaded again.
    pub fn fetch(&self, release: &Release, folder: &Path, way: &Way) -> Result<PathBuf, String> {
        way.stop.store(false, Ordering::Relaxed);
        way.done.store(0, Ordering::Relaxed);
        fs::create_dir_all(folder).map_err(|e| no_room(&e))?;
        let there = folder.join(&release.name);
        if is_right(&there, release) {
            way.done.store(release.size, Ordering::Relaxed);
            return Ok(there);
        }
        // One that was stopped may still hold its own for a moment.
        static TURN: AtomicU64 = AtomicU64::new(0);
        let turn = TURN.fetch_add(1, Ordering::Relaxed);
        let part = folder.join(format!(
            "{}.{}-{turn}.part",
            release.name,
            std::process::id()
        ));
        let done = self.bring(release, &part, way).and_then(|()| {
            let _ = fs::remove_file(&there);
            fs::rename(&part, &there).map_err(|e| no_room(&e))
        });
        if done.is_err() {
            let _ = fs::remove_file(&part);
        }
        done.map(|()| there)
    }

    fn bring(&self, release: &Release, to: &Path, way: &Way) -> Result<(), String> {
        let mut reply = self.get(release.file.clone(), "application/octet-stream")?;
        let mut from = reply.body_mut().as_reader().take(release.size + 1);
        let mut file = File::create(to).map_err(|e| no_room(&e))?;
        let mut hash = Sha256::new();
        let mut piece = vec![0; 64 * 1024];
        let mut got = 0;
        loop {
            if way.stop.load(Ordering::Relaxed) {
                return Err(STOPPED.to_owned());
            }
            let n = match from.read(&mut piece) {
                Ok(0) => break,
                Ok(n) => n,
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                Err(_) => return Err("The connection was lost. Try it again.".to_owned()),
            };
            hash.update(&piece[..n]);
            file.write_all(&piece[..n]).map_err(|e| no_room(&e))?;
            got += n as u64;
            way.done.store(got, Ordering::Relaxed);
        }
        file.sync_all().map_err(|e| no_room(&e))?;
        if got != release.size {
            return Err("Only a part of the new version came. Try it again.".to_owned());
        }
        if hex(&hash.finalize()) != release.sha256 {
            return Err("What came isn't the file that GitHub has, so it was removed.".to_owned());
        }
        Ok(())
    }
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn is_right(file: &Path, release: &Release) -> bool {
    let Ok(mut file) = File::open(file) else {
        return false;
    };
    let mut hash = Sha256::new();
    io::copy(&mut file, &mut hash).is_ok_and(|n| n == release.size)
        && hex(&hash.finalize()) == release.sha256
}

fn no_room(problem: &io::Error) -> String {
    match problem.kind() {
        io::ErrorKind::StorageFull => "There isn't enough room for the new version.".to_owned(),
        _ => format!("The new version couldn't be saved: {problem}"),
    }
}

#[cfg(test)]
mod tests {
    use std::{
        io::{BufRead, BufReader},
        net::TcpListener,
        sync::{Arc, Mutex},
    };

    use super::*;

    const FILE: &[u8] = b"a new Kelpline";

    /// A made-up GitHub that knows what is in `pages`, and what was asked for.
    fn github(pages: impl Fn(&str, &str) -> (String, Vec<u8>) + Send + 'static) -> (Shop, Asked) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let site = format!("http://{}", listener.local_addr().unwrap());
        let shop = Shop::pretend(&format!("{site}/latest")).unwrap();
        let asked = Asked::default();
        let all = asked.clone();
        std::thread::spawn(move || {
            for stream in listener.incoming() {
                let mut stream = stream.unwrap();
                let mut lines = BufReader::new(stream.try_clone().unwrap()).lines();
                let first = lines.next().unwrap().unwrap();
                while lines.next().is_some_and(|l| !l.unwrap().is_empty()) {}
                let path = first.split(' ').nth(1).unwrap().to_owned();
                all.lock().unwrap().push(path.clone());
                let (head, body) = pages(&site, &path);
                let head = format!("HTTP/1.1 {head}\r\ncontent-length: {}\r\n", body.len());
                let _ = stream.write_all(format!("{head}connection: close\r\n\r\n").as_bytes());
                let _ = stream.write_all(&body);
            }
        });
        (shop, asked)
    }

    type Asked = Arc<Mutex<Vec<String>>>;

    fn told(site: &str, tag: &str, digest: &str) -> Vec<u8> {
        serde_json::json!({
            "tag_name": tag, "body": "### New\r\n- All of it", "html_url": "https://github.com/x/y/releases/tag/v9",
            "assets": [
                { "name": "Kelpline.exe.sha256", "size": 66, "digest": null, "browser_download_url": format!("{site}/no") },
                { "name": "Kelpline.exe", "size": FILE.len(), "digest": digest, "browser_download_url": format!("{site}/moved") },
            ],
        })
        .to_string()
        .into_bytes()
    }

    fn usual(tag: &'static str, digest: String) -> (Shop, Asked) {
        github(move |site, path| match path {
            "/latest" => ("200 OK".into(), told(site, tag, &digest)),
            "/moved" => ("302 Found\r\nlocation: /file".into(), Vec::new()),
            _ => ("200 OK".into(), FILE.to_vec()),
        })
    }

    fn right() -> String {
        format!("sha256:{}", hex(&Sha256::digest(FILE)))
    }

    fn folder(name: &str) -> PathBuf {
        let folder =
            std::env::temp_dir().join(format!("kelp-update-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&folder);
        folder
    }

    #[test]
    fn versions_are_compared_as_numbers() {
        assert!(numbers("v0.10.0") > numbers("0.9.9") && numbers("5.0.0") > numbers("v0.4.0"));
        for wrong in ["5.0", "5.0.0.1", "v5.0.0-beta", "", "latest"] {
            assert_eq!(numbers(wrong), None, "{wrong}");
        }
    }

    #[test]
    fn a_newer_version_is_found_downloaded_and_compared() {
        let (shop, asked) = usual("v5.1.0", right());
        let new = shop.newer("5.0.0", "Kelpline.exe").unwrap().unwrap();
        assert_eq!(
            (new.version.as_str(), new.notes.as_str()),
            ("5.1.0", "### New\n- All of it")
        );
        let folder = folder("whole");
        let way = Way::default();
        let file = shop.fetch(&new, &folder, &way).unwrap();
        assert_eq!(fs::read(&file).unwrap(), FILE);
        assert_eq!(way.done.load(Ordering::Relaxed), FILE.len() as u64);
        // What is there and right isn't brought once more.
        shop.fetch(&new, &folder, &way).unwrap();
        assert_eq!(*asked.lock().unwrap(), ["/latest", "/moved", "/file"]);
        // Somebody changed it since.
        fs::write(&file, b"a bad Kelpline").unwrap();
        shop.fetch(&new, &folder, &way).unwrap();
        assert_eq!(fs::read(&file).unwrap(), FILE);
        assert_eq!(fs::read_dir(&folder).unwrap().count(), 1);
        fs::remove_dir_all(folder).unwrap();
    }

    #[test]
    fn the_same_or_an_older_version_is_no_news() {
        for (tag, now) in [
            ("v5.0.0", "5.0.0"),
            ("v0.4.0", "5.0.0"),
            ("nightly", "5.0.0"),
        ] {
            let (shop, _) = usual(tag, right());
            assert_eq!(shop.newer(now, "Kelpline.exe"), Ok(None), "{tag}");
        }
        // The files for this computer aren't there yet.
        let (shop, _) = usual("v6.0.0", right());
        assert_eq!(shop.newer("5.0.0", "Kelpline.apk"), Err(NOT_YET.to_owned()));
    }

    #[test]
    fn what_cant_be_trusted_isnt_kept() {
        // GitHub says nothing about its fingerprint.
        let (shop, _) = usual("v6.0.0", "md5:1".into());
        assert!(shop.newer("5.0.0", "Kelpline.exe").is_err());
        // Another file came than the one that it should be.
        let (shop, _) = usual("v6.0.0", format!("sha256:{}", "0".repeat(64)));
        let new = shop.newer("5.0.0", "Kelpline.exe").unwrap().unwrap();
        let folder = folder("wrong");
        let problem = shop.fetch(&new, &folder, &Way::default()).unwrap_err();
        assert!(problem.contains("isn't the file"), "{problem}");
        assert_eq!(fs::read_dir(&folder).unwrap().count(), 0);
        fs::remove_dir_all(folder).unwrap();
    }

    #[test]
    fn files_come_from_github_only() {
        let real = Shop::of("someone/something");
        let knows = |url: &str| real.knows(&Url::parse(url).unwrap());
        assert!(knows("https://github.com/a/b/releases/download/v1/c.exe"));
        assert!(knows("https://release-assets.githubusercontent.com/x"));
        for wrong in [
            "http://github.com/a",
            "https://github.com.evil.example/a",
            "https://example.org/a",
            "https://evilgithubusercontent.com/a",
            "http://127.0.0.1/a",
        ] {
            assert!(!knows(wrong), "{wrong}");
        }
        assert!(Shop::pretend("https://example.org/latest").is_none());
    }

    #[test]
    fn being_asked_too_often_is_said_in_words() {
        let (shop, _) = github(|_, _| ("403 Forbidden".into(), Vec::new()));
        assert!(
            shop.newer("5.0.0", ".exe")
                .unwrap_err()
                .contains("in an hour")
        );
    }

    #[test]
    fn a_download_can_be_stopped() {
        let (shop, _) = usual("v6.0.0", right());
        let new = shop.newer("5.0.0", "Kelpline.exe").unwrap().unwrap();
        let folder = folder("stopped");
        let way = Way::default();
        // It is only stopped once it has begun.
        let done = std::thread::scope(|s| {
            let fetch = s.spawn(|| shop.fetch(&new, &folder, &way));
            while !fetch.is_finished() {
                way.stop.store(true, Ordering::Relaxed);
            }
            fetch.join().unwrap()
        });
        assert_eq!(done, Err(STOPPED.to_owned()));
        assert_eq!(fs::read_dir(&folder).unwrap().count(), 0);
        fs::remove_dir_all(folder).unwrap();
    }
}
