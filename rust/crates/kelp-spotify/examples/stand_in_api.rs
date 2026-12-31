//! A stand-in for the Web API, used only for on-screen checks. Every name and
//! cover in it is made up. It logs each request and runs until it is stopped.
//!
//! Usage: `stand_in_api <work-dir>`. It writes `api.port` and `requests.log`, and
//! serves `player.zip` from that folder as Spotify serves its player.
//! Playlist 2 can't be listed, and playback can't be started inside playlist 3.

use std::{
    fs::{self, File},
    io::{BufRead, BufReader, Cursor, Read, Write},
    net::{TcpListener, TcpStream},
    path::{Path, PathBuf},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
    },
    thread,
};

use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use url::Url;

const TRACKS: usize = 120;
const LONG: usize = 900;
const ALBUM_TRACKS: usize = 24;

/// Invented cover art: a sky of two colours with a few soft shapes in front, so
/// pictures of the app look like the real thing.
fn cover(seed: usize, side: u32) -> Vec<u8> {
    const LOOKS: [[[f32; 3]; 3]; 12] = [
        [
            [18.0, 32.0, 74.0],
            [232.0, 96.0, 84.0],
            [255.0, 206.0, 128.0],
        ],
        [
            [10.0, 54.0, 58.0],
            [66.0, 170.0, 142.0],
            [238.0, 236.0, 206.0],
        ],
        [
            [58.0, 16.0, 72.0],
            [214.0, 64.0, 140.0],
            [255.0, 178.0, 196.0],
        ],
        [
            [24.0, 24.0, 30.0],
            [126.0, 128.0, 140.0],
            [240.0, 240.0, 244.0],
        ],
        [
            [120.0, 38.0, 18.0],
            [238.0, 130.0, 44.0],
            [255.0, 224.0, 150.0],
        ],
        [
            [12.0, 20.0, 52.0],
            [64.0, 98.0, 214.0],
            [170.0, 214.0, 255.0],
        ],
        [
            [36.0, 52.0, 24.0],
            [142.0, 170.0, 72.0],
            [244.0, 232.0, 168.0],
        ],
        [
            [70.0, 12.0, 24.0],
            [190.0, 34.0, 50.0],
            [250.0, 196.0, 180.0],
        ],
        [
            [20.0, 60.0, 92.0],
            [104.0, 184.0, 214.0],
            [255.0, 244.0, 224.0],
        ],
        [
            [44.0, 30.0, 90.0],
            [128.0, 104.0, 226.0],
            [222.0, 206.0, 255.0],
        ],
        [
            [92.0, 70.0, 50.0],
            [206.0, 172.0, 128.0],
            [252.0, 240.0, 220.0],
        ],
        [
            [8.0, 42.0, 36.0],
            [240.0, 188.0, 66.0],
            [250.0, 244.0, 214.0],
        ],
    ];
    let [dark, middle, light] = LOOKS[seed % LOOKS.len()];
    let style = seed / 3 % 4;
    let shift = (seed * 37 % 90) as f32;
    let scale = 300.0 / side as f32;
    let picture = image::RgbImage::from_fn(side, side, |x, y| {
        let (x, y) = (x as f32 * scale, y as f32 * scale);
        let mix = |a: [f32; 3], b: [f32; 3], part: f32| {
            let part = part.clamp(0.0, 1.0);
            [0, 1, 2].map(|i| a[i] + (b[i] - a[i]) * part)
        };
        let sky = mix(dark, middle, (y + x * 0.25) / 340.0);
        // How far inside a circle, with a soft edge.
        let round = |cx: f32, cy: f32, r: f32| (r - (x - cx).hypot(y - cy)) / 3.0;
        let color = match style {
            0 => {
                let sun = mix(sky, light, round(105.0 + shift, 128.0, 56.0));
                let hill = 212.0 + 24.0 * ((x + shift * 4.0) / 46.0).sin();
                mix(sun, dark, (y - hill) / 3.0)
            }
            1 => {
                let one = mix(sky, light, round(116.0, 150.0, 82.0) * 0.8);
                mix(one, middle, round(178.0 + shift / 4.0, 160.0, 74.0) * 0.8)
            }
            2 => {
                let ring = ((x - 150.0).hypot(y - 150.0) + shift) % 44.0;
                mix(sky, light, (ring - 32.0) / 3.0 * (1.0 - (y / 420.0)))
            }
            _ => {
                let steps = ((x + y * 0.6 + shift) / 62.0).floor() * 0.2;
                mix(mix(dark, middle, steps), light, round(214.0, 92.0, 34.0))
            }
        };
        image::Rgb(color.map(|v| v as u8))
    });
    let mut bytes = Cursor::new(Vec::new());
    picture
        .write_to(&mut bytes, image::ImageFormat::Png)
        .expect("a picture in memory can be encoded");
    bytes.into_inner()
}

const SONGS: [&str; 24] = [
    "Harbour Lights Off",
    "Second Bus Home",
    "Paper Lanterns",
    "Cold Tile Floor",
    "Borrowed Coat",
    "Static Garden",
    "Nine Floors Up",
    "Salt on the Window",
    "Last Tram to Obor",
    "Quiet Engine",
    "Half a Umbrella",
    "Copper Wire",
    "Slow Elevator",
    "Rooftop Radio",
    "Kitchen at 3",
    "Loose Change",
    "Blue Receipt",
    "Neon Pharmacy",
    "Two Keys",
    "Wrong Platform",
    "Winter Jacket Summer",
    "Parking Lot Moon",
    "Dial Tone",
    "Tin Roof Rain",
];
const ARTISTS: [&str; 12] = [
    "Mara Venn",
    "Low Balcony",
    "Ilinca Dor",
    "The Night Clerks",
    "Osei & Rue",
    "Glass Tram",
    "Petra Lund",
    "Otto Basalt",
    "Soft Machinery",
    "Radu Nor",
    "Kite District",
    "June Okafor",
];
const ALBUMS: [&str; 12] = [
    "Rooms We Rented",
    "Tidal Clock",
    "Everything Upstairs",
    "Grey Weather",
    "Orange Hours",
    "Long Distance",
    "Field Notes",
    "Red Thread",
    "Open Water",
    "Violet Season",
    "Dust & Paper",
    "Lanternfish",
];
const PLAYLISTS: [&str; 8] = [
    "Late drive",
    "Focus, please",
    "Kitchen dancing",
    "Rain on purpose",
    "Gym but tired",
    "Old favourites",
    "Remixes",
    "Sunday, slowly",
];

fn pick(names: &'static [&'static str], n: usize) -> &'static str {
    names[n % names.len()]
}
/// Three sizes, as Spotify has them. Every `owner` has addresses of its own, so
/// that as many pictures are in use as with a real library.
fn images(port: u16, seed: usize, owner: &str) -> Value {
    let sizes = [640, 300, 64].map(|side| {
        let url = format!("http://127.0.0.1:{port}/cover/{seed}?side={side}&of={owner}");
        json!({"url": url, "width": side, "height": side})
    });
    json!(sizes)
}

fn artist(n: usize) -> Value {
    json!({"name": pick(&ARTISTS, n), "uri": format!("spotify:artist:made{n}")})
}

fn track(port: u16, n: usize) -> Value {
    let album = n % 11;
    json!({
        "uri": format!("spotify:track:made{n}"),
        "name": if n == 2 {
            "A Title That Is Much Too Long to Fit in One Row of the List, So It Must Be Cut (Extended Mix)"
        } else {
            pick(&SONGS, n)
        },
        "artists": if n == 5 { json!([artist(5), artist(6)]) } else { json!([artist(n % 7)]) },
        "album": {
            "name": pick(&ALBUMS, album),
            "uri": format!("spotify:album:made{album}"),
            "images": images(port, album, &format!("track{n}"))
        },
        "duration_ms": 95_000 + n * 7_300,
        "explicit": n % 5 == 1,
        "is_playable": n % 9 != 4
    })
}

fn album_track(album: usize, n: usize) -> Value {
    json!({
        "uri": format!("spotify:track:alb{album}x{n}"),
        "name": pick(&SONGS, n + 7),
        "artists": [artist(album)],
        "disc_number": 1 + (n - 1) / 12,
        "track_number": 1 + (n - 1) % 12,
        "duration_ms": 120_000 + n * 5_000,
        "explicit": n == 3
    })
}

fn card(port: u16, kind: &str, n: usize) -> Value {
    let mut card = json!({
        "uri": format!("spotify:{kind}:made{n}"),
        "name": pick(&PLAYLISTS, n - 1),
        "images": images(port, n + 3, &format!("{kind}{n}"))
    });
    match kind {
        "album" => {
            card["name"] = json!(pick(&ALBUMS, n));
            card["images"] = images(port, n, &format!("album{n}"));
            card["artists"] = json!([artist(n)]);
            card["release_date"] = json!(format!("{}-03-01", 2000 + n));
        }
        "artist" => card["name"] = json!(pick(&ARTISTS, n)),
        "playlist" => card["owner"] = json!({"display_name": "Alex"}),
        _ => {}
    }
    card
}

/// A song as Apple's open search describes it.
fn open_song(port: u16, n: usize) -> Value {
    let album = n % 4;
    json!({
        "wrapperType": "track", "kind": "song",
        "artistId": 100 + n % 3, "artistName": pick(&ARTISTS, n % 3),
        "collectionId": 200 + album, "collectionName": pick(&ALBUMS, album),
        "trackId": 300 + n, "trackName": pick(&SONGS, n), "trackCount": 9,
        "artworkUrl100": format!("http://127.0.0.1:{port}/cover/{album}?side=300&of=open"),
        "releaseDate": format!("{}-05-01T07:00:00Z", 2010 + album),
        "trackTimeMillis": 200_000, "trackExplicitness": "notExplicit",
        "discNumber": 1, "trackNumber": 1 + n
    })
}

/// What Apple's service answers to a search or a look at an artist or album.
fn open_answer(port: u16, url: &Url) -> Value {
    let text = |name: &str| {
        let mut pairs = url.query_pairs();
        pairs.find(|(n, _)| n == name).map(|(_, v)| v.into_owned())
    };
    let id: usize = text("id").and_then(|id| id.parse().ok()).unwrap_or(0);
    let record = |album: usize, single: bool| {
        let mut record = open_song(port, album);
        record["wrapperType"] = json!("collection");
        if single {
            record["collectionId"] = json!(250 + album);
            record["collectionName"] = json!(format!("{} - Single", pick(&SONGS, album)));
        }
        record
    };
    let results: Vec<Value> = match (id, text("entity").as_deref()) {
        (0, Some("album")) => (0..4).map(|n| record(n, false)).collect(),
        (0, _) => (0..12).map(|n| open_song(port, n)).collect(),
        (200.., _) => [record(id % 4, false)]
            .into_iter()
            .chain((0..9).map(|n| open_song(port, id % 4 + 4 * n)))
            .collect(),
        (_, Some("album")) => {
            let artist = json!({"wrapperType": "artist", "artistId": id, "artistName": pick(&ARTISTS, id - 100)});
            let records = (0..4).map(|n| record(n, n == 3));
            [artist].into_iter().chain(records).collect()
        }
        _ => (0..8).map(|n| open_song(port, id - 100 + 3 * n)).collect(),
    };
    json!({"resultCount": results.len(), "results": results})
}

/// Which songs on Spotify these are. One isn't there.
fn open_matches(path: &str, asked: &str) -> Value {
    let asked: Vec<Value> = serde_json::from_str(asked).unwrap_or_default();
    match path.split('/').nth(2) {
        Some("acr-lookup") => {
            let known = asked.iter().enumerate();
            return known
                .map(|(i, _)| json!({"recording_mbid": format!("heard{i}")}))
                .collect();
        }
        Some("similar-recordings") => {
            let alike = |n: usize| {
                json!({"recording_name": pick(&SONGS, n), "artist_credit_name": pick(&ARTISTS, n),
                    "release_name": "", "reference_mbid": "heard0"})
            };
            return (0..12).rev().map(alike).collect();
        }
        Some("apple-music-id-from-metadata") => {
            let id = |(i, _)| json!({"apple_music_track_ids": [format!("{}", 9000 + i)]});
            return asked.iter().enumerate().map(id).collect();
        }
        _ => {}
    }
    let matched = asked.iter().map(|ask| {
        let title = ask["track_name"].as_str().unwrap_or_default();
        let ids = match SONGS.iter().position(|name| *name == title) {
            None | Some(4) => Vec::new(),
            Some(2) => vec!["madeShySong2".to_owned()],
            Some(n) => vec![format!("madeOpenSong{n}")],
        };
        json!({"spotify_track_ids": ids})
    });
    matched.collect()
}

/// Splits `made12/tracks` into 12 and `tracks`.
fn made(rest: &str) -> Option<(usize, &str)> {
    let (name, more) = rest.split_once('/').unwrap_or((rest, ""));
    Some((name.strip_prefix("made")?.parse().ok()?, more))
}

/// A line every four seconds, with a pause after every fifth, and the same with the times
/// of the words: each takes a quarter of a second, and the last one is held.
fn made_up_words() -> (String, String) {
    let words = [
        "The kettle hums a tune about the tide",
        "Your umbrella dries in the hall",
        "We counted all the lighthouses twice and argued over which of them was tall",
        "Somebody painted the ferry green",
        "And nobody asked them why",
        "",
    ];
    let mut lines = String::new();
    let mut file = "version: '1.0'\nlines:\n".to_owned();
    for (i, text) in words.iter().cycle().take(46).enumerate() {
        let at = 6 + i * 4;
        lines += &format!("[{:02}:{:02}.40] {text}\n", at / 60, at % 60);
        if text.is_empty() {
            continue;
        }
        let start = at * 1000 + 400;
        file += &format!(
            "- text: {text}\n  start_ms: {start}\n  end_ms: {}\n  words:\n",
            start + 3600
        );
        for (n, word) in text.split_inclusive(' ').enumerate() {
            file += &format!("  - text: '{word}'\n    start_ms: {}\n", start + n * 250);
        }
    }
    (lines, file)
}

/// The device that the music was moved to, unless it is Kelpline's own.
static PLACE: Mutex<Option<String>> = Mutex::new(None);
static PAUSED: AtomicBool = AtomicBool::new(false);

fn answer(port: u16, url: &Url) -> Option<Value> {
    let text = |name: &str| {
        url.query_pairs()
            .find(|(k, _)| k == name)
            .map(|(_, v)| v.into_owned())
            .unwrap_or_default()
    };
    let number = |name: &str, default: usize| text(name).parse().unwrap_or(default);
    let (offset, limit) = (number("offset", 0), number("limit", 20));
    let slice = |total: usize| offset + 1..=(offset + limit).min(total);
    let path = url.path().strip_prefix("/v1/")?;

    if let Some((_, more)) = path.strip_prefix("playlists/").and_then(made) {
        let closed = path.starts_with("playlists/made2/");
        // One is long enough to need the handle beside it.
        let total = if path.starts_with("playlists/made4/") {
            LONG
        } else {
            TRACKS
        };
        return (more == "items" && !closed).then(|| {
            let items: Vec<Value> = slice(total)
                .map(|n| {
                    let day = format!("2026-{:02}-{:02}T10:00:00Z", 1 + n % 12, 1 + n * 7 % 28);
                    json!({"added_at": day, "item": if n == 3 { Value::Null } else { track(port, n) }})
                })
                .collect();
            json!({"total": total, "items": items})
        });
    }
    if let Some((n, more)) = path.strip_prefix("albums/").and_then(made) {
        let items: Vec<Value> = slice(ALBUM_TRACKS).map(|t| album_track(n, t)).collect();
        let tracks = json!({"total": ALBUM_TRACKS, "items": items});
        if more == "tracks" {
            return Some(tracks);
        }
        let mut album = card(port, "album", n);
        album["tracks"] = tracks;
        return Some(album);
    }
    if let Some((n, more)) = path.strip_prefix("artists/").and_then(made) {
        if more != "albums" {
            return Some(card(port, "artist", n));
        }
        let single = text("include_groups") == "single";
        let total = if single { 3 } else { 14 };
        let items: Vec<Value> = slice(total)
            .map(|i| {
                let mut release = card(port, "album", if single { 50 + i } else { i });
                if single {
                    release["name"] = json!(pick(&SONGS, i + 12));
                }
                release
            })
            .collect();
        return Some(json!({"total": total, "items": items}));
    }
    Some(match path {
        "me/playlists" => {
            let items: Vec<Value> = slice(24).map(|n| card(port, "playlist", n)).collect();
            json!({"total": 24, "items": items})
        }
        "me" => json!({
            "id": "alex", "display_name": "Alex", "uri": "spotify:user:alex",
            "images": images(port, 9, "me")
        }),
        "me/tracks" => {
            let items: Vec<Value> = slice(TRACKS)
                .map(|n| json!({"added_at": "2026-01-01T00:00:00Z", "track": track(port, n)}))
                .collect();
            json!({"total": TRACKS, "items": items})
        }
        "me/player/recently-played" => {
            let items: Vec<Value> = (1..=40)
                .map(|n| json!({"track": track(port, n), "played_at": "2026-01-01T00:00:00Z"}))
                .collect();
            json!({"items": items})
        }
        "me/top/tracks" => {
            let items: Vec<Value> = slice(50).map(|n| track(port, n + 20)).collect();
            json!({"total": 50, "items": items})
        }
        "me/top/artists" => {
            let items: Vec<Value> = slice(50).map(|n| card(port, "artist", n)).collect();
            json!({"total": 50, "items": items})
        }
        // Every third made-up song is liked.
        "me/library/contains" => {
            let number = text("uris").rsplit("made").next()?.parse::<usize>();
            json!([number.is_ok_and(|n| n % 3 == 0)])
        }
        "me/player/devices" => json!({"devices": [
            {"id": "elsewhere", "name": "Alex's phone", "type": "Smartphone", "is_active": true},
            {"id": "television", "name": "Living room", "type": "TV", "is_active": false},
            {"id": "standin", "name": "Kelpline", "type": "Computer", "is_active": false}
        ]}),
        "me/player/queue" => {
            json!({"currently_playing": track(port, 8), "queue": (9..14).map(|n| track(port, n)).collect::<Vec<_>>()})
        }
        "me/player" => {
            let there = PLACE.lock().expect("the place is usable").clone()?;
            let name = if there == "television" {
                "Living room"
            } else {
                "Alex's phone"
            };
            let kind = if there == "television" {
                "TV"
            } else {
                "Smartphone"
            };
            json!({
                "device": {"id": there, "name": name, "type": kind, "volume_percent": 35},
                "is_playing": !PAUSED.load(Ordering::Relaxed), "progress_ms": 42_000, "shuffle_state": false,
                "repeat_state": "off", "context": {"uri": "spotify:playlist:made2"}, "item": track(port, 8)
            })
        }
        "search" if text("q").starts_with("artist:") => json!({
            "tracks": {"total": 10, "items": (1..=10).map(|n| track(port, n)).collect::<Vec<_>>()}
        }),
        "search" => {
            // One of the first playlists is null, which Spotify does as well.
            let found = |kind: &str| -> Value {
                let items: Vec<Value> = slice(25)
                    .map(|n| match (kind, n) {
                        ("track", _) => track(port, n),
                        ("playlist", 2) => Value::Null,
                        _ => card(port, kind, n),
                    })
                    .collect();
                json!({"total": 25, "items": items})
            };
            let kinds = text("type");
            let mut reply = json!({});
            for kind in kinds.split(',') {
                reply[format!("{kind}s")] = found(kind);
            }
            reply
        }
        _ => return None,
    })
}

fn serve(mut stream: TcpStream, port: u16, dir: &Path, log: &Mutex<File>) -> std::io::Result<()> {
    let mut reader = BufReader::new(stream.try_clone()?);
    let mut first = String::new();
    reader.read_line(&mut first)?;
    let mut length = 0;
    loop {
        let mut line = String::new();
        if reader.read_line(&mut line)? <= 2 {
            break;
        }
        if let Some(v) = line.to_ascii_lowercase().strip_prefix("content-length:") {
            length = v.trim().parse().unwrap_or(0);
        }
    }
    let mut sent = vec![0; length];
    reader.read_exact(&mut sent)?;
    let sent = String::from_utf8_lossy(&sent);

    let mut words = first.split(' ');
    let (method, target) = (words.next().unwrap_or(""), words.next().unwrap_or("/"));
    writeln!(
        log.lock().expect("log is usable"),
        "{method} {target} {sent}"
    )?;
    let url = Url::parse("http://127.0.0.1")
        .and_then(|base| base.join(target))
        .expect("request has a valid path");
    let (status, kind, body) = if let Some(seed) = url.path().strip_prefix("/cover/") {
        let side = url.query_pairs().find(|(name, _)| name == "side");
        let side = side.and_then(|(_, side)| side.parse().ok()).unwrap_or(300);
        let seed = seed.parse().unwrap_or(0);
        ("200 OK", "image/png", cover(seed, side))
    } else if url.path() == "/player.zip" {
        match fs::read(dir.join("player.zip")) {
            Ok(zip) => ("200 OK", "application/zip", zip),
            Err(_) => ("404 Not Found", "text/plain", Vec::new()),
        }
    } else if let Some(name) = url.path().strip_prefix("/release") {
        // A made-up GitHub, whose newest release has the files that a check has put there.
        let folder = dir.join("release");
        match name.trim_start_matches('/') {
            "" => {
                let files = fs::read_dir(&folder).into_iter().flatten().flatten();
                let asset = |file: fs::DirEntry| {
                    let name = file.file_name().to_string_lossy().into_owned();
                    let whole = fs::read(file.path()).unwrap_or_default();
                    let hash: String = Sha256::digest(&whole)
                        .iter()
                        .map(|b| format!("{b:02x}"))
                        .collect();
                    json!({"name": name, "size": whole.len(), "digest": format!("sha256:{hash}"),
                        "browser_download_url": format!("http://127.0.0.1:{port}/release/{name}")})
                };
                let told = json!({"tag_name": "v9.1.0", "html_url": "https://example.org/release",
                    "body": "One **press** for all of it.\n\n### New\n- The first new thing\n- The second one, with `Tab`\n- A third one\n- And a fourth",
                    "assets": files.map(asset).collect::<Vec<_>>()});
                ("200 OK", "application/json", told.to_string().into_bytes())
            }
            name => match fs::read(folder.join(name)) {
                Ok(file) => ("200 OK", "application/octet-stream", file),
                Err(_) => ("404 Not Found", "text/plain", Vec::new()),
            },
        }
    } else if url.path().starts_with("/embed/") {
        let script = include_str!("stand_in_embed.js");
        let page = format!("<!doctype html><title>Stand-in</title><body><script>{script}</script>");
        ("200 OK", "text/html", page.into_bytes())
    } else if url.path() == "/oembed" {
        let about = json!({"title": "Second Bus Home", "thumbnail_url": format!("http://127.0.0.1:{port}/cover/4?side=300&of=embed")});
        ("200 OK", "application/json", about.to_string().into_bytes())
    } else if url.path().starts_with("/apple/") {
        let found = open_answer(port, &url).to_string();
        ("200 OK", "text/javascript", found.into_bytes())
    } else if url.path().starts_with("/brainz/") {
        let found = open_matches(url.path(), &sent).to_string();
        ("200 OK", "application/json", found.into_bytes())
    } else if url.path().starts_with("/charts/") {
        let listed = |n: usize| {
            json!({"id": format!("{}", 200 + n), "name": pick(&ALBUMS, n), "artistName": pick(&ARTISTS, n),
                "releaseDate": "2026-11-20", "artworkUrl100": format!("http://127.0.0.1:{port}/cover/{}?size=100x100bb.jpg", n + 30)})
        };
        let feed = json!({"feed": {"results": (0..10).map(listed).collect::<Vec<_>>()}});
        ("200 OK", "application/json", feed.to_string().into_bytes())
    } else if url.path().starts_with("/lyrics/") {
        // Made-up words for a made-up song. The entry with the exact name has the times of
        // another version, as happens.
        let (words, file) = made_up_words();
        let entry = |id: u32, words: &str| {
            json!({"id": id, "duration": 200.0, "instrumental": false, "hasWordSync": true,
                "syncedLyrics": words, "lyricsfile": file})
        };
        let slow = words.replace(".40]", ".40] slow");
        let slow = slow.replace("[00:1", "[00:5").replace("[01:", "[03:");
        let found = match url.path().ends_with("search") {
            true => json!([entry(1, &slow), entry(2, &words), entry(3, &words)]),
            false => entry(1, &slow),
        };
        ("200 OK", "application/json", found.to_string().into_bytes())
    } else if url.path() == "/login" {
        // A page where someone signs in after a moment.
        let page = "<!doctype html><title>Stand-in</title><body style='background:#234;color:#fff;font:20px sans-serif'>Stand-in for signing in<script>setTimeout(() => { document.cookie = 'someone=here;path=/'; location.href = '/'; }, 2500)</script>";
        ("200 OK", "text/html", page.as_bytes().to_vec())
    } else if method != "GET" {
        let refused = sent.contains("spotify:playlist:made3");
        match (url.path(), serde_json::from_str::<Value>(&sent)) {
            ("/v1/me/player", Ok(moved)) => {
                let to = moved["device_ids"][0]
                    .as_str()
                    .filter(|id| *id != "standin");
                *PLACE.lock().expect("the place is usable") = to.map(str::to_owned);
                PAUSED.store(false, Ordering::Relaxed);
            }
            ("/v1/me/player/pause", _) => PAUSED.store(true, Ordering::Relaxed),
            _ => {}
        }
        if url.path() == "/v1/me/playlists" {
            let mut made = card(port, "playlist", 1);
            made["uri"] = json!("spotify:playlist:made90");
            made["name"] = json!("Brand New");
            (
                "201 Created",
                "application/json",
                made.to_string().into_bytes(),
            )
        } else {
            let status = if refused {
                "404 Not Found"
            } else {
                "204 No Content"
            };
            (status, "application/json", Vec::new())
        }
    } else {
        match answer(port, &url) {
            Some(reply) => ("200 OK", "application/json", reply.to_string().into_bytes()),
            None => ("403 Forbidden", "application/json", b"{}".to_vec()),
        }
    };
    write!(
        stream,
        "HTTP/1.1 {status}\r\nContent-Type: {kind}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    )?;
    stream.write_all(&body)
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let dir = PathBuf::from(std::env::args_os().nth(1).ok_or("give a work folder")?);
    fs::create_dir_all(&dir)?;
    let log = Arc::new(Mutex::new(File::create(dir.join("requests.log"))?));
    let listener = TcpListener::bind("127.0.0.1:0")?;
    let port = listener.local_addr()?.port();
    fs::write(dir.join("api.port"), port.to_string())?;
    for stream in listener.incoming().flatten() {
        let (log, dir) = (log.clone(), dir.clone());
        thread::spawn(move || serve(stream, port, &dir, &log));
    }
    Ok(())
}
