//! Free music and songs from the PC, with an archive and a browser made up here.

use std::{
    fs,
    io::{BufRead, BufReader, Read, Write},
    net::{IpAddr, Ipv4Addr, TcpListener, TcpStream},
    path::PathBuf,
    sync::atomic::Ordering,
    thread,
    time::{Duration, Instant},
};

use kelp_phone::{
    free::{Archive, STOPPED, Way, licence},
    receive::{Door, tidy_name},
};
use serde_json::{Value, json};
use url::Url;

fn folder(name: &str) -> PathBuf {
    let folder = std::env::temp_dir().join(format!("kelp-{name}-{}", std::process::id()));
    fs::create_dir_all(&folder).unwrap();
    folder
}

/// An archive with two releases, of which one isn't free. Returns its address.
fn stand_in() -> String {
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    let site = format!("http://{}", listener.local_addr().unwrap());
    thread::spawn(move || {
        for guest in listener.incoming() {
            let guest = guest.unwrap();
            thread::spawn(move || {
                let mut line = String::new();
                let mut reader = BufReader::new(&guest);
                reader.read_line(&mut line).unwrap();
                let mut rest = String::new();
                while reader.read_line(&mut rest).unwrap() > 2 {
                    rest.clear();
                }
                let path = line.split(' ').nth(1).unwrap().to_owned();
                reply(&guest, &path);
            });
        }
    });
    site
}

fn reply(mut guest: &TcpStream, path: &str) {
    let free = "http://creativecommons.org/licenses/by-nc-sa/3.0/";
    let release = |id: &str, licence: &str| json!({ "identifier": id, "title": "Low Tide", "creator": ["Mara Venn", "Sel"], "year": 2012, "licenseurl": licence });
    let send = |status: &str, more: &str, body: &[u8]| {
        write!(
            &mut &*guest,
            "HTTP/1.1 {status}\r\n{more}Connection: close\r\nContent-Length: {}\r\n\r\n",
            body.len()
        )
        .unwrap();
        let _ = (&mut &*guest).write_all(body);
    };
    let song = |name: &str, format: &str, size: u32, track: &str, title: Value| {
        json!({
            "name": name, "format": format, "size": size.to_string(), "track": track, "title": title, "length": "4:01",
        })
    };
    if path.starts_with("/advancedsearch.php") {
        assert!(path.contains("collection%3Anetlabels"), "{path}");
        let docs = [
            release("one", free),
            release("two", "https://example.com/mine"),
            release("../x", free),
        ];
        let all = json!({ "response": { "numFound": 3, "docs": docs } });
        return send("200 OK", "", all.to_string().as_bytes());
    }
    match path {
        "/metadata/one" => {
            let files = [
                song(
                    "cd 1/02 Ebb & Flow.mp3",
                    "VBR MP3",
                    900,
                    "2/9",
                    json!("Ebb & Flow"),
                ),
                song("01.mp3", "VBR MP3", 900, "1", Value::Null),
                song("01_64kb.mp3", "64Kbps MP3", 90, "1", Value::Null),
                song("01.png", "PNG", 9, "", Value::Null),
            ];
            let all = json!({ "metadata": release("one", free), "files": files });
            send("200 OK", "", all.to_string().as_bytes());
        }
        "/metadata/two" => {
            let all = json!({ "metadata": release("two", "all rights reserved"), "files": [] });
            send("200 OK", "", all.to_string().as_bytes());
        }
        "/download/one/01.mp3" => send("302 Found", "Location: /there/01.mp3\r\n", b""),
        "/there/01.mp3" => send("200 OK", "Content-Type: audio/mpeg\r\n", &[7; 300_000]),
        "/download/one/away.mp3" => {
            send("302 Found", "Location: http://example.com/x.mp3\r\n", b"")
        }
        "/download/one/page.mp3" => send("200 OK", "Content-Type: text/html\r\n", b"<p>no"),
        "/download/one/half.mp3" => {
            write!(
                guest,
                "HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: 5000\r\n\r\nhalf"
            )
            .unwrap();
        }
        "/download/one/slow.mp3" => {
            write!(
                guest,
                "HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: 500000000\r\n\r\n"
            )
            .unwrap();
        }
        "/download/one/long.mp3" => {
            write!(
                guest,
                "HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: 100000000\r\n\r\n"
            )
            .unwrap();
            while guest.write_all(&[1; 4096]).is_ok() {
                thread::sleep(Duration::from_millis(5));
            }
        }
        _ => send("404 Not Found", "", b""),
    }
}

#[test]
fn only_free_releases_are_offered() {
    let archive = Archive::at(&stand_in()).unwrap();
    let found = archive.search("low: tide)", 0).unwrap();
    let all = found["releases"].as_array().unwrap();
    assert_eq!(all.len(), 1, "{found}");
    assert_eq!(all[0]["artist"], "Mara Venn");
    assert_eq!(all[0]["licence"], "CC BY-NC-SA 3.0");
    assert_eq!(all[0]["year"], "2012");

    let one = archive.songs("one").unwrap();
    let songs = one["songs"].as_array().unwrap();
    assert_eq!(songs.len(), 2, "each song is there once: {one}");
    assert_eq!(songs[0]["name"], "01");
    assert_eq!(songs[0]["album"]["name"], "Low Tide");
    assert_eq!(songs[1]["name"], "Ebb & Flow");
    assert_eq!(songs[1]["duration_ms"], 241_000);
    let address = songs[1]["uri"].as_str().unwrap();
    assert!(
        address.ends_with("/download/one/cd%201/02%20Ebb%20&%20Flow.mp3"),
        "{address}"
    );
    assert!(archive.songs("two").unwrap_err().contains("isn't free"));
    assert!(archive.songs("../two").is_err());
}

#[test]
fn licences_are_known_by_their_addresses() {
    for (address, name) in [
        (
            "http://creativecommons.org/licenses/by/4.0/",
            Some("CC BY 4.0"),
        ),
        (
            "https://creativecommons.org/publicdomain/zero/1.0/",
            Some("CC0"),
        ),
        (
            "http://creativecommons.org/publicdomain/mark/1.0/",
            Some("Public domain"),
        ),
        (
            "http://creativecommons.org/licenses/publicdomain/",
            Some("Public domain"),
        ),
        ("http://creativecommons.org/", None),
        (
            "http://creativecommons.org.example.com/licenses/by/4.0/",
            None,
        ),
        ("All rights reserved", None),
    ] {
        assert_eq!(licence(address).as_deref(), name, "{address}");
    }
}

#[test]
fn a_song_comes_whole_or_not_at_all() {
    let site = stand_in();
    let archive = Archive::at(&site).unwrap();
    let to = folder("fetch").join("song");
    let way = Way::default();
    let get = |name: &str| archive.fetch(&format!("{site}/download/one/{name}"), &to, &way);
    get("01.mp3").unwrap();
    assert_eq!(fs::read(&to).unwrap(), [7; 300_000]);
    assert_eq!(way.done.load(Ordering::Relaxed), 300_000);
    fs::remove_file(&to).unwrap();
    for (name, why) in [
        ("away.mp3", "somewhere else"),
        ("page.mp3", "isn't a song"),
        ("half.mp3", "again"),
        ("slow.mp3", "too large"),
        ("none.mp3", "any more"),
    ] {
        let problem = get(name).unwrap_err();
        assert!(problem.contains(why), "{name}: {problem}");
        assert!(!to.exists(), "{name} left something");
    }
    assert!(
        archive
            .fetch("https://example.com/download/one/01.mp3", &to, &way)
            .is_err()
    );

    // Whoever doesn't want it any more needn't wait.
    thread::scope(|scope| {
        let going = scope.spawn(|| get("long.mp3"));
        while way.done.load(Ordering::Relaxed) == 0 {
            thread::sleep(Duration::from_millis(5));
        }
        way.stop.store(true, Ordering::Relaxed);
        assert_eq!(going.join().unwrap().unwrap_err(), STOPPED);
    });
    assert!(!to.exists());
}

#[test]
fn only_the_archives_own_machines_are_asked() {
    let archive = Archive::default();
    let knows = |url: &str| archive.knows(&Url::parse(url).unwrap());
    assert!(knows("https://archive.org/details/x"));
    assert!(knows("https://ia800903.us.archive.org/1/x.mp3"));
    for bad in [
        "http://ia800903.us.archive.org/1/x.mp3",
        "https://evilarchive.org/",
        "https://archive.org.example.com/",
        "https://192.168.1.1/",
    ] {
        assert!(!knows(bad), "{bad}");
    }
}

/// What a browser says, and the answer's first line with its text.
fn say(host: &str, head: &str, body: &[u8]) -> (String, String) {
    let mut there = TcpStream::connect(host).unwrap();
    there
        .set_read_timeout(Some(Duration::from_secs(10)))
        .unwrap();
    write!(there, "{head}\r\nContent-Length: {}\r\n\r\n", body.len()).unwrap();
    let _ = there.write_all(body);
    let mut all = Vec::new();
    let _ = there.read_to_end(&mut all);
    let all = String::from_utf8_lossy(&all).into_owned();
    let (head, text) = all.split_once("\r\n\r\n").unwrap_or_default();
    (head.to_owned(), text.to_owned())
}

#[test]
fn songs_come_from_the_pc_with_the_right_code() {
    let folder = folder("door");
    let door = Door::open(IpAddr::V4(Ipv4Addr::LOCALHOST), &folder).unwrap();
    let address = door.address();
    let (host, code) = address
        .strip_prefix("http://")
        .unwrap()
        .split_once('/')
        .unwrap();
    assert_eq!(code.len(), 6);

    let (head, page) = say(host, &format!("GET /{code} HTTP/1.1\r\nHost: {host}"), b"");
    assert!(head.starts_with("HTTP/1.1 200") && page.contains("Songs for your phone"));
    assert!(head.contains("default-src 'none'"));

    let song = vec![5u8; 200_000];
    let to =
        format!("POST /{code}/song?name=..%2F..%2FEbb%20%26%20Flow.MP3 HTTP/1.1\r\nhost: {host}");
    assert_eq!(say(host, &to, &song).1, "Here");
    let got = door.take();
    assert_eq!(got.len(), 1);
    assert_eq!(got[0].name, "Ebb & Flow.mp3");
    assert_eq!(got[0].file.parent().unwrap(), folder);
    assert_eq!(fs::read(&got[0].file).unwrap(), song);
    assert!(door.take().is_empty(), "each is told once");
    assert_eq!(door.coming(), None);

    // What isn't a song, comes in part or has no code is left outside.
    let bad = format!("POST /{code}/song?name=tool.exe HTTP/1.1\r\nHost: {host}");
    assert!(say(host, &bad, b"MZ").1.contains("only takes songs"));
    let elsewhere = format!("GET /{code} HTTP/1.1\r\nHost: example.com");
    assert!(say(host, &elsewhere, b"").0.contains(" 403 "));
    let mut half = TcpStream::connect(host).unwrap();
    write!(
        half,
        "POST /{code}/song?name=a.mp3 HTTP/1.1\r\nHost: {host}\r\nContent-Length: 900\r\n\r\nhalf"
    )
    .unwrap();
    drop(half);
    let begun = Instant::now();
    while fs::read_dir(&folder).unwrap().count() > 1 && begun.elapsed() < Duration::from_secs(5) {
        thread::sleep(Duration::from_millis(20));
    }
    assert_eq!(fs::read_dir(&folder).unwrap().count(), 1);
    assert!(door.take().is_empty());

    // Browsers look for a picture by themselves, which isn't guessing.
    for _ in 0..30 {
        assert!(
            say(
                host,
                &format!("GET /favicon.ico HTTP/1.1\r\nHost: {host}"),
                b""
            )
            .0
            .contains(" 404 ")
        );
    }
    assert!(door.is_open());
    for _ in 0..25 {
        say(host, &format!("GET /aaaaaa HTTP/1.1\r\nHost: {host}"), b"");
    }
    assert!(!door.is_open(), "somebody tries out codes");
    let _ = fs::remove_dir_all(folder);
}

#[test]
fn names_of_songs_are_made_safe() {
    assert_eq!(
        tidy_name("C:\\Music\\a|b?.FLAC").as_deref(),
        Some("ab.flac")
    );
    assert_eq!(tidy_name("....mp3").as_deref(), Some("Song.mp3"));
    assert_eq!(tidy_name("Über 夜.ogg").as_deref(), Some("Über 夜.ogg"));
    assert_eq!(
        tidy_name(&format!("{}.mp3", "x".repeat(500)))
            .unwrap()
            .len(),
        124
    );
    for bad in ["song", "song.exe", "song.mp3.apk", ""] {
        assert_eq!(tidy_name(bad), None, "{bad}");
    }
}

#[test]
fn songs_that_came_last_are_there_after_the_page_was_closed() {
    let folder = folder("last");
    let ask = |what: &str, with: Value| -> Value {
        serde_json::from_str::<Value>(&kelp_phone::ask(what, &with.to_string())).unwrap()["ok"]
            .take()
    };
    let address = ask("door", json!({ "ip": "127.0.0.1", "folder": folder }));
    let address = address.as_str().unwrap().to_owned();
    let (host, code) = address
        .strip_prefix("http://")
        .unwrap()
        .split_once('/')
        .unwrap();
    let to = format!("POST /{code}/song?name=Low%20Tide.flac HTTP/1.1\r\nHost: {host}");
    assert_eq!(say(host, &to, b"all of it").1, "Here");
    let left = ask("door_shut", json!({}));
    assert_eq!(left["songs"][0]["name"], "Low Tide.flac");
    let file = left["songs"][0]["file"].as_str().unwrap().to_owned();
    assert_eq!(fs::read(file).unwrap(), b"all of it");
    assert_eq!(ask("door_shut", json!({}))["songs"], json!([]));
}
