//! Lets Kelpline's Android app use the parts of the Windows one that need no window:
//! search, the library, suggestions, lyrics with their times, and the colours of a song.
//!
//! There is one way in: a question by name with its details as JSON, and an answer as JSON.

use std::{
    path::PathBuf,
    sync::{
        Arc, LazyLock, Mutex, MutexGuard, OnceLock, PoisonError,
        atomic::{AtomicBool, Ordering},
    },
    time::{Duration, Instant},
};

use jni::{
    JNIEnv,
    objects::{JByteArray, JClass, JString},
    sys::{jbyteArray, jstring},
};
use kelp_spotify::{
    account,
    api::{ApiError, Card, Client, Kind, Page, Profile, Release, Results, Speaker, Start, Track},
    artwork,
    auth::{ClientId, PendingSignIn},
    lyrics::{self, Lyrics},
    open::Open,
    soloist::protocol::{Command, Entity, PlaybackState, Status},
    source::Source,
};
use kelp_update::Shop;
use serde::de::DeserializeOwned;
use serde_json::{Value, json};

mod colour;
#[doc(hidden)]
pub mod free;
#[doc(hidden)]
pub mod receive;
mod vault;
#[doc(hidden)]
pub use colour::*;

// The next ones are the same files as in the Windows app, so that a song has the same
// colours in both. What they use of GPUI and of kelp-sound is found in this crate.
extern crate self as gpui;
extern crate self as kelp_sound;
#[doc(hidden)]
pub const BANDS: [u32; 10] = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];
#[doc(hidden)]
pub const MOST_PERCENT: u16 = 400;
#[allow(dead_code)]
#[path = "../../../shared/palette.rs"]
mod palette;
#[allow(dead_code)]
#[path = "../../../shared/settings.rs"]
mod settings;
#[allow(dead_code)]
#[path = "../../../shared/songlist.rs"]
mod songlist;
#[allow(dead_code)]
#[path = "../../../shared/theme.rs"]
mod theme;

use free::{Archive, Way};
use palette::Tones;
use receive::Door;
use settings::Look;
use theme::Theme;

/// The library on this phone and the open catalogue.
static OPEN: OnceLock<Arc<Source>> = OnceLock::new();
/// The connected account, if there is one.
static ACCOUNT: Mutex<Option<Arc<Source>>> = Mutex::new(None);
/// A sign-in that waits for the browser.
static PENDING: Mutex<Option<(ClientId, PendingSignIn)>> = Mutex::new(None);
/// Ends that sign-in. Each has its own, so that ending an old one never ends a new one.
static CANCEL: LazyLock<Mutex<Arc<AtomicBool>>> = LazyLock::new(Mutex::default);
/// How long the user has for signing in.
const PATIENCE: Duration = Duration::from_secs(600);

fn lock<T>(what: &Mutex<T>) -> MutexGuard<'_, T> {
    what.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The page for songs from the PC, while it is open.
static DOOR: Mutex<Option<Door>> = Mutex::new(None);
/// The free song that is on its way.
static WAY: LazyLock<Way> = LazyLock::new(Way::default);
/// The newer version of Kelpline that was found, and how far it has come.
static NEW: Mutex<Option<kelp_update::Release>> = Mutex::new(None);
static NEW_WAY: LazyLock<kelp_update::Way> = LazyLock::new(kelp_update::Way::default);

/// The colours of the cover that was looked at last.
static TONES: Mutex<Option<Tones>> = Mutex::new(None);

type Answer = Result<Value, String>;

/// The details of a question.
struct With(Value);

impl With {
    fn text(&self, name: &str) -> &str {
        self.0[name].as_str().unwrap_or_default()
    }

    fn number(&self, name: &str) -> usize {
        self.0[name].as_u64().unwrap_or_default() as usize
    }

    fn whole<T: DeserializeOwned>(&self, name: &str) -> Result<T, String> {
        serde_json::from_value(self.0[name].clone()).map_err(|e| format!("{name}: {e}"))
    }
}

/// Answers a question. What went wrong is under `problem`, in words for people. Under
/// `keep` is what Android has to store safely, when that has changed.
pub fn ask(what: &str, with: &str) -> String {
    let with = With(serde_json::from_str(with).unwrap_or_default());
    let mut reply = match answer(what, &with) {
        Ok(value) => json!({ "ok": value }),
        Err(problem) => json!({ "problem": problem }),
    };
    if let Some(all) = vault::news() {
        reply["keep"] = json!(all);
    }
    reply.to_string()
}

fn answer(what: &str, with: &With) -> Answer {
    match what {
        "begin" => {
            vault::begin(with.whole("kept").unwrap_or_default());
            let file = PathBuf::from(with.text("folder")).join("library.json");
            OPEN.get_or_init(|| Arc::new(Source::Open(Box::new(Open::new(file)))));
            return Ok(Value::Null);
        }
        "lyrics" => return words(with),
        "colours" => return colours(with),
        "looks" => return looks(),
        "curves" => return Ok(json!(settings::CURVES)),
        "read_list" => {
            let lines = songlist::read(with.text("text"));
            let line = |w: &songlist::Wanted| json!({ "artist": w.artist, "title": w.title });
            return Ok(lines.iter().map(line).collect());
        }
        // A look as text, which the Windows app understands as well.
        "look_text" => return look_of(&with.0["look"]).map(|look| look.to_text().into()),
        "look_read" => {
            let look = Look::from_text(with.text("text"));
            return look
                .map(|l| json!(l))
                .ok_or("That isn't a look from Kelpline.".to_owned());
        }
        "account" | "remember" | "connect" | "connected" | "cancel" | "restore" | "leave" => {
            return connecting(what, with);
        }
        "free" | "free_songs" | "fetch" | "fetching" | "fetch_stop" => return given(what, with),
        "door" | "door_news" | "door_shut" => return door(what, with),
        "update" | "update_fetch" | "update_way" | "update_stop" => return update(what, with),
        _ => {}
    }
    let account = lock(&ACCOUNT).clone();
    let open = OPEN.get().ok_or("Kelpline is still starting.")?;
    if let Some(client) = account.as_ref().and_then(|a| a.account())
        && let Some(answer) = playing(client, what, with)
    {
        return answer;
    }
    // The phone's own files are only in the library here.
    let here = ["uri", "song"].iter().any(|name| {
        let uri = with.0[name].as_str().or(with.0[name]["uri"].as_str());
        uri.is_some_and(is_here)
    });
    // Suggestions grow from what was heard on this phone, with an account as well, and what
    // is kept without Spotify's help is kept here.
    let own = [
        "picks", "kept", "heard", "keep", "keeps", "drop", "library", "take_in",
    ];
    // Which playlists on this phone have a song.
    if what == "holding" {
        return holding(open, with.text("uri"));
    }
    if account.is_some() && own.contains(&what) {
        return catalogue(open, what, with);
    }
    if let Some(account) = account.as_ref().filter(|_| what == "playlists") {
        let mut all = account.playlists().map_err(said)?.items;
        all.extend(open.playlists().map_err(said)?.items);
        return Ok(json!(all));
    }
    let source = account.filter(|_| !here).unwrap_or_else(|| open.clone());
    catalogue(&source, what, with)
}

fn said(problem: ApiError) -> String {
    let words = problem.to_string();
    // Without an account there is no player here that could show them.
    match words.contains("player at the side") {
        true => "Log in with Spotify to see the songs of this playlist.".to_owned(),
        false => words,
    }
}

fn person(profile: Profile) -> Value {
    json!({ "name": profile.name, "image": profile.image })
}

/// Whether only the library on this phone knows this address. Free songs are no songs of
/// Spotify's either.
fn is_here(uri: &str) -> bool {
    ["content:", "open:", "https://archive.org/"]
        .iter()
        .any(|begin| uri.starts_with(begin))
}

/// Music that may be downloaded.
fn given(what: &str, with: &With) -> Answer {
    let archive = archive();
    match what {
        "free" => archive.search(with.text("text"), with.number("from")),
        "free_songs" => archive.songs(with.text("id")),
        // It comes back once the song is there.
        "fetch" => {
            let to = PathBuf::from(with.text("to"));
            archive
                .fetch(with.text("uri"), &to, &WAY)
                .map(|()| Value::Null)
        }
        "fetching" => {
            let [done, whole] = [&WAY.done, &WAY.whole].map(|n| n.load(Ordering::Relaxed));
            Ok(json!({ "done": done, "whole": whole }))
        }
        _ => {
            WAY.stop.store(true, Ordering::Relaxed);
            Ok(Value::Null)
        }
    }
}

fn archive() -> Archive {
    #[cfg(feature = "screen-check")]
    if let Some(own) = std::env::var("KELPLINE_CHECK_FREE")
        .ok()
        .and_then(|site| Archive::at(&site))
    {
        return own;
    }
    Archive::default()
}

/// Newer versions of Kelpline for Android.
fn update(what: &str, with: &With) -> Answer {
    let shop = || {
        #[cfg(feature = "screen-check")]
        if let Some(own) = std::env::var("KELPLINE_CHECK_UPDATE")
            .ok()
            .and_then(|site| Shop::pretend(&site))
        {
            return own;
        }
        Shop::of("UnderDev778/Kelpline-Android")
    };
    match what {
        // What is newer than the version that asks, or nothing.
        "update" => {
            let new = shop().newer(with.text("version"), ".apk")?;
            let told = new.as_ref().map(|new| {
                json!({ "version": new.version, "notes": new.notes, "page": new.page, "size": new.size })
            });
            *lock(&NEW) = new;
            Ok(told.unwrap_or_default())
        }
        // It comes back once the file is there and right, with where it is.
        "update_fetch" => {
            let new = lock(&NEW).clone().ok_or("There is nothing newer.")?;
            let folder = PathBuf::from(with.text("folder"));
            let file = shop().fetch(&new, &folder, &NEW_WAY)?;
            Ok(file.to_string_lossy().into())
        }
        "update_way" => Ok(NEW_WAY.done.load(Ordering::Relaxed).into()),
        _ => {
            NEW_WAY.stop.store(true, Ordering::Relaxed);
            Ok(Value::Null)
        }
    }
}

/// The page through which songs come from the PC.
fn door(what: &str, with: &With) -> Answer {
    let mut door = lock(&DOOR);
    match what {
        "door" => {
            // The old one goes first, so that the new one can have its number.
            *door = None;
            let ip = with
                .text("ip")
                .parse()
                .map_err(|_| "This phone isn't in a Wi-Fi network.")?;
            let new = Door::open(ip, &PathBuf::from(with.text("folder")))?;
            let address = new.address();
            *door = Some(new);
            Ok(address.into())
        }
        "door_news" => {
            let Some(door) = door.as_ref() else {
                return Ok(json!({ "songs": [], "open": false }));
            };
            let songs = arrived(door);
            let coming = door
                .coming()
                .map(|(name, part)| json!({ "name": name, "part": part }));
            Ok(json!({ "songs": songs, "coming": coming, "open": door.is_open() }))
        }
        // What has come since the last time isn't lost.
        _ => {
            let songs = door.take().map(|old| {
                old.shut();
                arrived(&old)
            });
            Ok(json!({ "songs": songs.unwrap_or_default() }))
        }
    }
}

fn arrived(door: &Door) -> Vec<Value> {
    let song = |s: receive::Song| json!({ "name": s.name, "file": s.file });
    door.take().into_iter().map(song).collect()
}

/// Connecting an account and letting go of it.
fn connecting(what: &str, with: &With) -> Answer {
    let finish = |connection: account::Connection| -> Answer {
        let person = connection.client.profile().map(person).map_err(said)?;
        *lock(&ACCOUNT) = Some(connection.client);
        Ok(person)
    };
    match what {
        "account" => Ok(json!({
            "app": account::known_app().map(|id| id.as_str().to_owned()),
            "connected": lock(&ACCOUNT).is_some(),
        })),
        // Spotify has made the user's entry. If the rest is put off, it needn't be made again.
        "remember" => {
            let id = ClientId::parse(with.text("id")).map_err(|e| e.to_string())?;
            account::remember_app(&id).map_err(|e| e.to_string())?;
            Ok(Value::Null)
        }
        // Gives the page to open, which then leads back to this phone.
        "connect" => {
            let id = ClientId::parse(with.text("id")).map_err(|e| e.to_string())?;
            // An older one goes first, and leaves its place to this one within a moment.
            std::mem::take(&mut *lock(&CANCEL)).store(true, Ordering::Relaxed);
            *lock(&PENDING) = None;
            let begun = Instant::now();
            let pending = loop {
                match PendingSignIn::start(id.clone()) {
                    Ok(pending) => break pending,
                    Err(e) if begun.elapsed() > Duration::from_secs(3) => return Err(e.to_string()),
                    Err(_) => std::thread::sleep(Duration::from_millis(100)),
                }
            };
            let pending = pending.for_playing();
            let page = pending.browser_url();
            *lock(&PENDING) = Some((id, pending));
            Ok(page.into())
        }
        "connected" => {
            let pending = lock(&PENDING).take();
            let (id, pending) = pending.ok_or("Nobody is signing in.")?;
            let cancel = lock(&CANCEL).clone();
            let connection = account::connect(id, pending, PATIENCE, &cancel);
            finish(connection.map_err(|e| e.to_string())?)
        }
        "cancel" => {
            lock(&CANCEL).store(true, Ordering::Relaxed);
            Ok(Value::Null)
        }
        "restore" => match account::restore().map_err(|e| e.to_string())? {
            Some(connection) => finish(connection),
            None => Ok(Value::Null),
        },
        _ => {
            let old = lock(&ACCOUNT).take();
            if let Some(client) = old.as_ref().and_then(|a| a.account()) {
                account::disconnect(client.id()).map_err(|e| e.to_string())?;
            }
            Ok(Value::Null)
        }
    }
}

fn speaker(speaker: &Speaker) -> Value {
    json!({ "id": speaker.id, "name": speaker.name, "kind": speaker.kind.word() })
}

/// What only a connected account can do: play on a device and steer it.
fn playing(client: &Client, what: &str, with: &With) -> Option<Answer> {
    let device = with.text("device");
    let done = |()| Value::Null;
    Some(match what {
        // It goes to Spotify's own player and nowhere else.
        "token" => client.for_player().map(|t| t.expose().into()).map_err(said),
        "start" => {
            let uris: Vec<String> = with.whole("uris").unwrap_or_default();
            let start = match with.text("context") {
                "" => Start::List(uris),
                context => Start::In {
                    context: context.to_owned(),
                    track: uris.first().cloned().unwrap_or_default(),
                },
            };
            let begun = client.start_there(device, &start, with.number("from") as u64);
            begun.map(done).map_err(said)
        }
        "devices" => client
            .speakers()
            .map(|all| all.iter().map(speaker).collect())
            .map_err(said),
        "move" => client.move_to(device, true).map(done).map_err(said),
        "elsewhere" => match client.elsewhere() {
            Ok(None) => Ok(Value::Null),
            Ok(Some((at, state))) => {
                Ok(json!({ "device": speaker(&at), "state": state_of(state) }))
            }
            Err(e) => Err(said(e)),
        },
        "steer" => {
            let ms = with.number("ms") as f64;
            let command = match with.text("command") {
                "pause" => Command::Pause,
                "next" => Command::SkipNext,
                "previous" => Command::SkipPrev,
                "seek" => Command::Seek {
                    position_ms: ms as _,
                },
                _ => Command::Play { uri: None },
            };
            client.steer(device, &command).map(done).map_err(said)
        }
        _ => return None,
    })
}

fn catalogue(source: &Source, what: &str, with: &With) -> Answer {
    let uri = with.text("uri");
    let from = with.number("from");
    let done = |()| Value::Null;
    match what {
        "home" => home(source),
        "kept" => {
            let open = source.open().ok_or("There is no library.")?;
            let (picks, renew) = open.kept_picks();
            Ok(json!({ "picks": picks, "renew": renew }))
        }
        "picks" => {
            let open = source.open().ok_or("Spotify's history is used instead.")?;
            let picks = open.new_picks(with.text("country"), |_| {});
            picks.map(|p| json!(p)).map_err(said)
        }
        // The whole library, for a file that the user keeps, and such a file coming back.
        "library" => Ok(source.open().ok_or("There is no library.")?.library()),
        "take_in" => {
            let open = source.open().ok_or("There is no library.")?;
            let files: Vec<String> = with.whole("files").unwrap_or_default();
            // Files have other addresses on every device.
            let fits = |uri: &str| {
                !uri.starts_with("file:")
                    && (!uri.starts_with("content:") || files.iter().any(|f| f == uri))
            };
            let (songs, lists) = open
                .take_in(with.0["library"].clone(), fits)
                .map_err(said)?;
            Ok(json!({ "songs": songs, "lists": lists }))
        }
        "search" => source.search(with.text("text")).map(results).map_err(said),
        "search_more" => {
            let kind = match with.text("kind") {
                "artists" => Kind::Artist,
                "albums" => Kind::Album,
                "playlists" => Kind::Playlist,
                _ => Kind::Song,
            };
            let more = source.search_more(with.text("text"), kind, from);
            let (found, more) = more.map_err(said)?;
            let mut found = results(found);
            found["more"] = more.into();
            Ok(found)
        }
        "album" => {
            let album = source.album(uri).map_err(said)?;
            Ok(
                json!({ "card": album.card, "artists": album.artists, "songs": songs(album.tracks) }),
            )
        }
        "album_more" => source.album_tracks(uri, from).map(songs).map_err(said),
        "artist" => {
            let card = source.artist(uri).map_err(said)?;
            let best = source.songs_by(&card.name, uri).map_err(said)?;
            let albums = releases(source, uri, Release::Album);
            let singles = releases(source, uri, Release::Single);
            Ok(json!({ "card": card, "songs": best, "albums": albums, "singles": singles }))
        }
        "playlists" => source.playlists().map(|p| json!(p.items)).map_err(said),
        "playlist" => source.playlist_tracks(uri, from).map(songs).map_err(said),
        "liked" => source.liked(from).map(songs).map_err(said),
        "is_liked" => source.is_liked(uri).map(Value::from).map_err(said),
        "like" => {
            let liked = with.0["liked"].as_bool().unwrap_or_default();
            show(source, with);
            source.like(uri, liked).map(done).map_err(said)
        }
        "create" => {
            let card = source.create_playlist(with.text("name")).map_err(said)?;
            Ok(json!(card))
        }
        "add" => {
            let song: Track = with.whole("song")?;
            show(source, with);
            source
                .add_to_playlist(uri, &[song.uri])
                .map(done)
                .map_err(said)
        }
        "add_all" => {
            let uris: Vec<String> = with.whole("uris")?;
            source.add_to_playlist(uri, &uris).map(done).map_err(said)
        }
        "choose" => choose(source, with),
        "remove" => {
            let gone = source.remove_from_playlist(uri, with.text("song"));
            gone.map(done).map_err(said)
        }
        "match" => {
            let found = source.match_song(with.text("artist"), with.text("title"));
            found.map(|songs| json!(songs)).map_err(said)
        }
        _ => library(source, what, with),
    }
}

fn holding(open: &Source, uri: &str) -> Answer {
    let lists = open.playlists().map_err(said)?.items;
    let has = |list: &&Card| {
        let mut from = 0;
        while let Ok(page) = open.playlist_tracks(&list.uri, from) {
            if page.items.iter().any(|song| song.uri == uri) {
                return true;
            }
            if page.taken == 0 {
                break;
            }
            from += page.taken;
        }
        false
    };
    let own = lists.iter().filter(|l| l.uri.starts_with("open:playlist:"));
    Ok(own.filter(has).map(|l| l.uri.as_str()).collect())
}

/// The song that a line of a pasted list means, and whether that is certain.
fn choose(source: &Source, with: &With) -> Answer {
    let [artist, title] = ["artist", "title"].map(|name| with.text(name).to_owned());
    let wanted = songlist::Wanted { artist, title };
    let ask = |artist: &str| source.match_song(artist, &wanted.title);
    let first = ask(&wanted.artist).map(|songs| songlist::choose(&wanted, songs));
    let found = match first {
        // An uploader's name can hide a song.
        Ok(None) if !wanted.artist.is_empty() => ask("").map(|s| songlist::choose(&wanted, s)),
        other => other,
    };
    match found {
        Ok(Some((song, sure))) => Ok(json!({ "song": song, "sure": sure })),
        Ok(None) => Ok(json!({})),
        Err(ApiError::RateLimited(seconds)) => Ok(json!({ "wait": seconds + 1 })),
        Err(e) => Err(said(e)),
    }
}

/// What the library on this phone can do and an account can't. Spotify notes itself what
/// was heard.
fn library(source: &Source, what: &str, with: &With) -> Answer {
    let uri = with.text("uri");
    let done = |()| Value::Null;
    let Some(open) = source.open() else {
        return match what {
            "heard" => Ok(Value::Null),
            "keeps" => Ok(false.into()),
            _ => Err("Do this in Spotify, as it doesn't let other apps.".to_owned()),
        };
    };
    match what {
        "drop" => open.drop_playlist(uri).map(done).map_err(said),
        "keep" => open.keep(with.whole("card")?).map(done).map_err(said),
        "keeps" => Ok(open.keeps(uri).into()),
        "heard" => open.heard(with.whole("song")?).map(done).map_err(said),
        other => Err(format!("Kelpline doesn't know \"{other}\".")),
    }
}

/// The library keeps whole songs, which it only has of those that it has seen.
fn show(source: &Source, with: &With) {
    if let (Some(open), Ok(song)) = (source.open(), with.whole::<Track>("song")) {
        open.show(song);
    }
}

fn home(source: &Source) -> Answer {
    let (heard, songs, artists) = (
        source.recent(),
        source.top_songs(20),
        source.top_artists(14),
    );
    // The page can do without some of it, and then asks again in a while.
    let missing = heard.is_err() || songs.is_err() || artists.is_err();
    let heard = match heard {
        Err(problem) if songs.is_err() => return Err(said(problem)),
        heard => heard.unwrap_or_default(),
    };
    Ok(json!({
        "heard": heard, "often": songs.unwrap_or_default(), "artists": artists.unwrap_or_default(),
        "missing": missing,
    }))
}

fn results(r: Results) -> Value {
    json!({ "songs": r.tracks, "artists": r.artists, "albums": r.albums, "playlists": r.playlists })
}

/// What plays on another device, in the form that songs have here.
fn state_of(state: PlaybackState) -> Value {
    let item = state.item.unwrap_or_default();
    let link =
        |e: &Entity| json!({ "name": e.name(), "uri": Some(&e.uri).filter(|u| !u.is_empty()) });
    let looks = item.decorations.visual_identity.as_ref();
    let image = looks.and_then(|v| v.cover.first()).map(|c| &c.url);
    let album = item.decorations.parent.as_ref().map(|p| link(&p.entity));
    json!({
        "song": {
            "uri": item.uri, "name": item.name(), "album": album, "image": image,
            "artists": item.creators().map(link).collect::<Vec<_>>(),
            "duration_ms": item.duration_ms().unwrap_or_default() as u64, "playable": true,
        },
        "position": state.position.map_or(0.0, |p| p.position_ms) as u64,
        "playing": state.status == Status::Playing,
    })
}

fn songs(page: Page<Track>) -> Value {
    json!({ "items": page.items, "total": page.total, "taken": page.taken })
}

/// An artist's page can do without these.
fn releases(source: &Source, uri: &str, kind: Release) -> Vec<Card> {
    source
        .releases(uri, kind, 0)
        .map(|page| page.items)
        .unwrap_or_default()
}

/// The words of a song. Each line has its parts with the times they are sung at.
fn words(with: &With) -> Answer {
    let length = Duration::from_millis(with.number("ms") as u64);
    let [artist, title, album] = ["artist", "title", "album"].map(|name| with.text(name));
    Ok(match lyrics::find(artist, title, album, length)? {
        None => json!({ "kind": "none" }),
        Some(Lyrics::Instrumental) => json!({ "kind": "instrumental" }),
        Some(Lyrics::Plain(lines)) => json!({ "kind": "plain", "lines": lines }),
        Some(Lyrics::Timed(lines)) => {
            let lines: Vec<Value> = lines
                .iter()
                .map(|line| {
                    let part =
                        |w: &lyrics::Word| json!([&line.text[w.at.clone()], w.from_ms, w.to_ms]);
                    let parts: Vec<Value> = line.words.iter().map(part).collect();
                    json!({ "at": line.at_ms, "text": line.text, "words": parts })
                })
                .collect();
            json!({ "kind": "timed", "lines": lines })
        }
    })
}

/// A ready-made look with what the user changed in it.
fn look_of(with: &Value) -> Result<Look, String> {
    let skin = serde_json::from_value(with["skin"].clone()).unwrap_or_default();
    let mut look = serde_json::to_value(Look::of(skin)).map_err(|e| e.to_string())?;
    if let (Some(all), Some(own)) = (look.as_object_mut(), with.as_object()) {
        all.extend(own.iter().map(|(k, v)| (k.clone(), v.clone())));
    }
    serde_json::from_value(look).map_err(|e| format!("The look can't be read: {e}"))
}

fn number(color: gpui::Hsla) -> u32 {
    let c = gpui::Rgba::from(color);
    [c.a, c.r, c.g, c.b]
        .iter()
        .fold(0, |all, part| all << 8 | (part * 255.0).round() as u32)
}

fn painted(tones: &Tones, look: &Look) -> Value {
    let p = tones.palette(look);
    let t = Theme::from(p);
    json!({
        "ground": number(p.ground), "lights": p.lights.map(number),
        "accent": number(t.signal), "second": number(t.second), "text": number(t.text),
        "muted": number(t.muted), "sheet": number(t.sheet), "raised": number(t.raised),
        "rule": number(t.rule), "on_accent": number(t.on_signal), "fault": number(t.fault),
        "light": t.light, "look": look,
    })
}

/// The colours for a look, from the cover that `cover` gave last.
fn colours(with: &With) -> Answer {
    let look = look_of(&with.0["look"])?;
    let tones = lock(&TONES);
    Ok(painted(tones.as_ref().unwrap_or(&Tones::default()), &look))
}

/// All ready-made looks in the colours that show them best.
fn looks() -> Answer {
    let all = settings::Skin::ALL.iter().map(|skin| {
        let look = Look::of(*skin);
        json!({ "skin": skin, "colours": painted(&Tones::sample(), &look) })
    });
    Ok(all.collect())
}

/// Finds the colours of this cover, which `colours` then uses. Nothing means none.
pub fn cover(bytes: &[u8]) {
    let found = image::load_from_memory(bytes)
        .ok()
        .map(|picture| gpui::RenderImage::new(&picture.to_rgba8()))
        .and_then(|picture| Tones::from_cover(&picture));
    *lock(&TONES) = found;
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_kelpline_Core_ask<'a>(
    mut env: JNIEnv<'a>,
    _: JClass<'a>,
    what: JString<'a>,
    with: JString<'a>,
) -> jstring {
    let what: String = env.get_string(&what).map(Into::into).unwrap_or_default();
    let with: String = env.get_string(&with).map(Into::into).unwrap_or_default();
    // A mistake in here must not end the whole app.
    let reply = std::panic::catch_unwind(|| ask(&what, &with))
        .unwrap_or_else(|_| json!({ "problem": "Something went wrong in Kelpline." }).to_string());
    env.new_string(reply)
        .map_or(std::ptr::null_mut(), JString::into_raw)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_kelpline_Core_download<'a>(
    mut env: JNIEnv<'a>,
    _: JClass<'a>,
    address: JString<'a>,
) -> jbyteArray {
    let address: String = env.get_string(&address).map(Into::into).unwrap_or_default();
    archive()
        .picture(&address)
        .or_else(|| artwork::download(&address))
        .and_then(|bytes| env.byte_array_from_slice(&bytes).ok())
        .map_or(std::ptr::null_mut(), JByteArray::into_raw)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_kelpline_Core_cover<'a>(
    env: JNIEnv<'a>,
    _: JClass<'a>,
    bytes: JByteArray<'a>,
) {
    let bytes = env.convert_byte_array(&bytes).unwrap_or_default();
    let _ = std::panic::catch_unwind(|| cover(&bytes));
}
