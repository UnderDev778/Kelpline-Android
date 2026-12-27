//! Requests to Spotify's Web API. Calls here block.

use std::{
    sync::{Mutex, PoisonError},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

use serde::{Deserialize, Serialize, de::DeserializeOwned};
use serde_json::{Value, json};
use url::Url;

use crate::{
    auth::{self, AuthError, ClientId, Secret, Session, TokenStore},
    soloist::{
        client::DEVICE_NAME,
        protocol::{
            Command, Cover, Decorations, Entity, Identity, Options, PlaybackInfo, PlaybackState,
            Position, QueueEntry, QueueSource, Related, RepeatMode, Status, VisualIdentity,
        },
    },
};

const BASE: &str = "https://api.spotify.com/v1/";
/// The most Spotify returns for each kind of search result.
pub const SEARCH_LIMIT: usize = 10;
/// Where Spotify stops listing results.
const SEARCH_END: usize = 1000;
const MOST_PLAYLIST_PAGES: usize = 20;
const SEARCH_MAX_CHARS: usize = 250;
const TRACK_LIMIT: &str = "50";
/// The most Spotify returns at once for an artist's albums.
const RELEASE_LIMIT: &str = "10";

#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error)]
pub enum ApiError {
    #[error("Your Spotify session has ended. Sign in again.")]
    Unauthorized,
    #[error("Spotify refused this request. Check that your account is added to the app.")]
    Forbidden,
    #[error("Spotify couldn't find this.")]
    NotFound,
    #[error("Spotify doesn't let apps list the tracks in this playlist.")]
    PlaylistClosed,
    #[error("Spotify refused to start playback. That needs Premium.")]
    PlayRefused,
    #[error("Spotify doesn't list Kelpline as a device yet.")]
    DeviceMissing,
    #[error("Spotify only lets you change your own playlists.")]
    NotYours,
    /// The allowance is used up, so retrying soon will not help.
    #[error("This Spotify app has used up its request allowance. Try again later.")]
    QuotaExceeded,
    #[error("Spotify asked Kelpline to slow down. Try again in {0} seconds.")]
    RateLimited(u64),
    #[error("Spotify had a problem (status {0}).")]
    Status(u16),
    #[error("Spotify sent a reply Kelpline couldn't read.")]
    BadReply,
    /// What exactly went wrong is for the log, as few people could do anything with it.
    #[error("Spotify can't be reached. Check your internet connection.")]
    Network(String),
    #[error("{0}")]
    Session(String),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Page<T> {
    pub items: Vec<T>,
    pub total: usize,
    /// How many entries Spotify sent, including any that were left out of
    /// `items`. The next page starts this much further on.
    pub taken: usize,
}

/// A name that may lead to a page of its own.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct Link {
    pub name: String,
    pub uri: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct Track {
    pub uri: String,
    pub name: String,
    pub artists: Vec<Link>,
    pub album: Option<Link>,
    pub duration_ms: u64,
    pub explicit: bool,
    pub image: Option<String>,
    /// The same picture for lists, if Spotify has it that small.
    pub small: Option<String>,
    /// False for local files and tracks Spotify can't play here.
    pub playable: bool,
    pub disc: u32,
    pub number: u32,
    /// The day it was added to the list it is in, as `2026-12-25`.
    pub added: Option<String>,
}

impl Track {
    /// The song in the form that players report it in.
    pub fn to_entity(&self) -> Entity {
        let named = |link: &Link| Related {
            entity: Entity {
                uri: link.uri.clone().unwrap_or_default(),
                decorations: Decorations {
                    identity: Some(Identity {
                        name: Some(link.name.clone()),
                    }),
                    ..Decorations::default()
                },
                ..Entity::default()
            },
        };
        let cover = self.image.clone().map(|url| Cover {
            url,
            size: String::new(),
        });
        let ratings = self.explicit.then(|| "explicit".to_owned());
        Entity {
            uri: self.uri.clone(),
            entity_type: "track".to_owned(),
            decorations: Decorations {
                identity: Some(Identity {
                    name: Some(self.name.clone()),
                }),
                visual_identity: Some(VisualIdentity {
                    cover: cover.into_iter().collect(),
                }),
                parent: self.album.as_ref().map(|a| Box::new(named(a))),
                creators: self.artists.iter().map(named).collect(),
                playback: Some(PlaybackInfo {
                    duration_ms: Some(self.duration_ms as f64),
                    content_ratings: ratings.into_iter().collect(),
                }),
            },
        }
    }

    pub fn artist_names(&self) -> String {
        join_names(&self.artists)
    }
}

/// An artist, album or playlist.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct Card {
    pub uri: String,
    pub name: String,
    pub detail: String,
    pub year: String,
    pub image: Option<String>,
    /// The same picture for lists, if Spotify has it that small.
    pub small: Option<String>,
}

/// The signed-in user. Spotify no longer tells apps like this one about the plan,
/// the country or the email address.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Profile {
    pub name: String,
    pub uri: Option<String>,
    pub image: Option<String>,
    pub small: Option<String>,
}

/// The ID inside `spotify:<kind>:<id>`, if the address is of that kind. What the open
/// catalogue has begins with `open:` instead.
pub fn id_in<'a>(uri: &'a str, kind: &str) -> Option<&'a str> {
    let id = uri
        .strip_prefix("spotify:")
        .or_else(|| uri.strip_prefix("open:"))?
        .strip_prefix(kind)?
        .strip_prefix(':')?;
    let plain = !id.is_empty() && id.bytes().all(|b| b.is_ascii_alphanumeric());
    plain.then_some(id)
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Results {
    pub tracks: Vec<Track>,
    pub artists: Vec<Card>,
    pub albums: Vec<Card>,
    pub playlists: Vec<Card>,
}

/// What a search can look for.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    Song,
    Artist,
    Album,
    Playlist,
}

impl Kind {
    fn word(self) -> &'static str {
        match self {
            Kind::Song => "track",
            Kind::Artist => "artist",
            Kind::Album => "album",
            Kind::Playlist => "playlist",
        }
    }
}

impl Results {
    /// Adds a later page. Spotify sometimes repeats what it sent before.
    pub fn add(&mut self, more: Results) {
        fn join<T>(old: &mut Vec<T>, new: Vec<T>, uri: impl Fn(&T) -> &str) {
            for item in new {
                if !old.iter().any(|o| uri(o) == uri(&item)) {
                    old.push(item);
                }
            }
        }
        join(&mut self.tracks, more.tracks, |t| &t.uri);
        join(&mut self.artists, more.artists, |c| &c.uri);
        join(&mut self.albums, more.albums, |c| &c.uri);
        join(&mut self.playlists, more.playlists, |c| &c.uri);
    }

    pub fn is_empty(&self) -> bool {
        self.tracks.is_empty()
            && self.artists.is_empty()
            && self.albums.is_empty()
            && self.playlists.is_empty()
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Album {
    pub card: Card,
    pub artists: Vec<Link>,
    pub tracks: Page<Track>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Release {
    Album,
    Single,
}

/// What to play, and what follows it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Start {
    /// One song of an album or playlist, then the rest of it.
    In { context: String, track: String },
    /// These songs in this order.
    List(Vec<String>),
}

impl Start {
    /// The song that should be heard first.
    pub fn first(&self) -> Option<&str> {
        match self {
            Start::In { track, .. } => Some(track),
            Start::List(uris) => uris.first().map(String::as_str),
        }
    }

    fn body(&self, from_ms: u64) -> Value {
        let mut body = match self {
            Start::In { context, track } => {
                json!({"context_uri": context, "offset": {"uri": track}})
            }
            Start::List(uris) => json!({"uris": uris}),
        };
        if from_ms > 0 {
            body["position_ms"] = json!(from_ms);
        }
        body
    }
}

/// A device that Spotify can play on.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Speaker {
    pub id: String,
    pub name: String,
    pub kind: SpeakerKind,
    /// Whether it is Kelpline on this PC.
    pub own: bool,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum SpeakerKind {
    Computer,
    Phone,
    Television,
    Speaker,
    #[default]
    Other,
}

impl SpeakerKind {
    /// Spotify's own words for them.
    fn of(name: &str) -> Self {
        match name.to_ascii_lowercase().as_str() {
            "computer" => Self::Computer,
            "smartphone" | "tablet" => Self::Phone,
            "tv" | "stb" | "castvideo" | "gameconsole" => Self::Television,
            "speaker" | "avr" | "audiodongle" | "castaudio" => Self::Speaker,
            _ => Self::Other,
        }
    }

    pub fn word(self) -> &'static str {
        match self {
            Self::Computer => "Computer",
            Self::Phone => "Phone or tablet",
            Self::Television => "Television",
            Self::Speaker => "Speaker",
            Self::Other => "Device",
        }
    }
}

/// What plays on another device, in the words of Kelpline's own player.
pub type Elsewhere = (Speaker, PlaybackState);

/// What a request does. Only `Get` leaves everything as it was.
#[derive(Clone, Copy)]
enum Ask<'a> {
    Get,
    Put(Option<&'a Value>),
    Post(&'a Value),
    Delete(Option<&'a Value>),
}

/// One signed-in account. Safe to share between threads.
pub struct Client {
    id: ClientId,
    base: String,
    session: Mutex<Session>,
    /// Spotify's ID for this PC's player, once it has been looked up.
    device: Mutex<Option<String>>,
    /// What Spotify wrote when it last refused something.
    refusal: Mutex<Option<String>>,
    agent: ureq::Agent,
}

impl Client {
    pub fn new(id: ClientId, session: Session) -> Self {
        let agent = ureq::Agent::config_builder()
            .timeout_global(Some(Duration::from_secs(20)))
            .http_status_as_error(false)
            .build()
            .into();
        Self {
            id,
            base: BASE.to_owned(),
            session: Mutex::new(session),
            device: Mutex::new(None),
            refusal: Mutex::new(None),
            agent,
        }
    }

    #[cfg(any(test, feature = "screen-check"))]
    pub(crate) fn screen_check(id: ClientId, base: String) -> Self {
        Self {
            base,
            ..Self::new(id, Session::screen_check())
        }
    }

    /// Spotify's own words about the last request it refused, for the log.
    pub fn last_refusal(&self) -> Option<String> {
        self.refusal
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .take()
    }

    pub fn id(&self) -> &ClientId {
        &self.id
    }

    /// The current access token, for Spotify's own web player.
    pub fn for_player(&self) -> Result<Secret, ApiError> {
        self.access(None)
    }

    pub fn profile(&self) -> Result<Profile, ApiError> {
        self.get::<RawProfile>("me", &[]).map(Profile::from)
    }

    /// Every playlist in the user's library, up to a number nobody scrolls past.
    pub fn playlists(&self) -> Result<Page<Card>, ApiError> {
        let mut all = Page {
            items: Vec::new(),
            total: 0,
            taken: 0,
        };
        for _ in 0..MOST_PLAYLIST_PAGES {
            let from = all.taken.to_string();
            let reply: Paged<RawCard> =
                self.get("me/playlists", &[("limit", "50"), ("offset", &from)])?;
            let page = reply.map(RawCard::into_card);
            all.items.extend(page.items);
            all.taken += page.taken;
            all.total = page.total;
            if page.taken == 0 || all.taken >= all.total {
                break;
            }
        }
        Ok(all)
    }

    pub fn search(&self, text: &str) -> Result<Results, ApiError> {
        self.find(text, "track,artist,album,playlist")
    }

    fn find(&self, text: &str, kinds: &str) -> Result<Results, ApiError> {
        Ok(self.ask_search(text, kinds, 0)?.into())
    }

    fn ask_search(&self, text: &str, kinds: &str, from: usize) -> Result<SearchReply, ApiError> {
        let query: String = text.trim().chars().take(SEARCH_MAX_CHARS).collect();
        self.get(
            "search",
            &[
                ("q", &query),
                ("type", kinds),
                ("limit", &SEARCH_LIMIT.to_string()),
                ("offset", &from.to_string()),
            ],
        )
    }

    /// Further results of one kind, and whether there are more after them.
    pub fn search_more(
        &self,
        text: &str,
        kind: Kind,
        from: usize,
    ) -> Result<(Results, bool), ApiError> {
        let reply = self.ask_search(text, kind.word(), from)?;
        let (taken, total) = reply.reach(kind);
        let next = from + SEARCH_LIMIT;
        let more = taken > 0 && next < total && next < SEARCH_END;
        Ok((reply.into(), more))
    }

    pub fn playlist_tracks(&self, uri: &str, offset: usize) -> Result<Page<Track>, ApiError> {
        let id = id_in(uri, "playlist").ok_or(ApiError::PlaylistClosed)?;
        let reply: Paged<Entry> = self
            .get(
                &format!("playlists/{id}/items"),
                &[("limit", TRACK_LIMIT), ("offset", &offset.to_string())],
            )
            .map_err(|e| match e {
                ApiError::Forbidden | ApiError::NotFound => ApiError::PlaylistClosed,
                other => other,
            })?;
        Ok(reply.map(Entry::into_track))
    }

    /// An album with its first tracks.
    pub fn album(&self, uri: &str) -> Result<Album, ApiError> {
        let id = id_in(uri, "album").ok_or(ApiError::NotFound)?;
        let reply: AlbumReply = self.get(&format!("albums/{id}"), &[])?;
        let artists = links(reply.artists);
        Ok(Album {
            card: Card {
                uri: uri.to_owned(),
                name: reply.name,
                detail: join_names(&artists),
                year: year_of(reply.release_date),
                small: small_image(&reply.images),
                image: pick_image(reply.images),
            },
            artists,
            tracks: reply.tracks.map(RawTrack::into_track),
        })
    }

    pub fn album_tracks(&self, uri: &str, offset: usize) -> Result<Page<Track>, ApiError> {
        let id = id_in(uri, "album").ok_or(ApiError::NotFound)?;
        let reply: Paged<RawTrack> = self.get(
            &format!("albums/{id}/tracks"),
            &[("limit", TRACK_LIMIT), ("offset", &offset.to_string())],
        )?;
        Ok(reply.map(RawTrack::into_track))
    }

    pub fn artist(&self, uri: &str) -> Result<Card, ApiError> {
        let id = id_in(uri, "artist").ok_or(ApiError::NotFound)?;
        let reply: RawCard = self.get(&format!("artists/{id}"), &[])?;
        reply.into_card().ok_or(ApiError::BadReply)
    }

    /// Songs found by searching for the artist. Spotify no longer tells apps like
    /// this one which songs are the most played.
    pub fn songs_by(&self, name: &str, uri: &str) -> Result<Vec<Track>, ApiError> {
        let query = format!("artist:\"{}\"", name.replace('"', " "));
        let mut songs = self.find(&query, "track")?.tracks;
        // A search can also return other artists with a similar name.
        songs.retain(|t| t.artists.iter().any(|a| a.uri.as_deref() == Some(uri)));
        Ok(songs)
    }

    pub fn releases(
        &self,
        artist: &str,
        kind: Release,
        offset: usize,
    ) -> Result<Page<Card>, ApiError> {
        let id = id_in(artist, "artist").ok_or(ApiError::NotFound)?;
        let group = match kind {
            Release::Album => "album",
            Release::Single => "single",
        };
        let reply: Paged<RawCard> = self.get(
            &format!("artists/{id}/albums"),
            &[
                ("include_groups", group),
                ("limit", RELEASE_LIMIT),
                ("offset", &offset.to_string()),
            ],
        )?;
        Ok(reply.map(RawCard::into_card))
    }

    /// The user's liked songs, newest first.
    pub fn liked(&self, offset: usize) -> Result<Page<Track>, ApiError> {
        let reply: Paged<Kept> = self.get(
            "me/tracks",
            &[("limit", TRACK_LIMIT), ("offset", &offset.to_string())],
        )?;
        Ok(reply.map(Kept::into_track))
    }

    /// Songs heard lately, each one once.
    pub fn recent(&self) -> Result<Vec<Track>, ApiError> {
        let reply: Paged<Kept> =
            self.get("me/player/recently-played", &[("limit", TRACK_LIMIT)])?;
        let mut songs: Vec<Track> = Vec::new();
        for song in reply.map(Kept::into_track).items {
            if !songs.iter().any(|s| s.uri == song.uri) {
                songs.push(song);
            }
        }
        Ok(songs)
    }

    /// The songs the user played most in about the last four weeks.
    pub fn top_songs(&self, most: usize) -> Result<Vec<Track>, ApiError> {
        let query = [("time_range", "short_term"), ("limit", &most.to_string())];
        let reply: Paged<RawTrack> = self.get("me/top/tracks", &query)?;
        Ok(reply.map(RawTrack::into_track).items)
    }

    pub fn top_artists(&self, most: usize) -> Result<Vec<Card>, ApiError> {
        let query = [("time_range", "short_term"), ("limit", &most.to_string())];
        let reply: Paged<RawCard> = self.get("me/top/artists", &query)?;
        Ok(reply.map(RawCard::into_card).items)
    }

    /// Whether this song is among the user's liked songs.
    pub fn is_liked(&self, uri: &str) -> Result<bool, ApiError> {
        let found: Vec<bool> = self.get("me/library/contains", &[("uris", uri)])?;
        found.first().copied().ok_or(ApiError::BadReply)
    }

    /// Changes the user's library, so only call this when they ask for it.
    pub fn like(&self, uri: &str, liked: bool) -> Result<(), ApiError> {
        let ask = if liked {
            Ask::Put(None)
        } else {
            Ask::Delete(None)
        };
        self.request("me/library", &[("uris", uri)], ask).map(drop)
    }

    /// Changes the user's playlist, so only call this when they ask for it.
    pub fn add_to_playlist(&self, playlist: &str, songs: &[String]) -> Result<(), ApiError> {
        let id = id_in(playlist, "playlist").ok_or(ApiError::NotFound)?;
        // Spotify takes a hundred at a time.
        for some in songs.chunks(100) {
            let body = json!({"uris": some});
            self.request(&format!("playlists/{id}/items"), &[], Ask::Post(&body))
                .map_err(not_yours)?;
        }
        Ok(())
    }

    /// Takes a song out of the user's playlist, every time it is in there.
    pub fn remove_from_playlist(&self, playlist: &str, song: &str) -> Result<(), ApiError> {
        let id = id_in(playlist, "playlist").ok_or(ApiError::NotFound)?;
        let body = json!({"items": [{"uri": song}]});
        self.request(
            &format!("playlists/{id}/items"),
            &[],
            Ask::Delete(Some(&body)),
        )
        .map(drop)
        .map_err(not_yours)
    }

    /// Makes a playlist that only the user can see.
    pub fn create_playlist(&self, name: &str) -> Result<Card, ApiError> {
        let body = json!({"name": name, "public": false});
        let reply = self.request("me/playlists", &[], Ask::Post(&body))?;
        let made: RawCard = serde_json::from_str(&reply).map_err(|_| ApiError::BadReply)?;
        made.into_card().ok_or(ApiError::BadReply)
    }

    /// The best match for a song that is only known by its name.
    pub fn match_song(&self, artist: &str, title: &str) -> Result<Vec<Track>, ApiError> {
        let query = format!("{artist} {title}");
        Ok(self.find(&query, "track")?.tracks)
    }

    /// Starts playback on the device with this name, `from_ms` into the song.
    pub fn start(&self, device: &str, start: &Start, from_ms: u64) -> Result<(), ApiError> {
        let known = self.device().clone();
        if let Some(id) = known {
            match self.start_on(&id, start, from_ms) {
                // Spotify can give a device a new ID, so look it up again.
                Err(ApiError::NotFound) => {}
                other => return other,
            }
        }
        let id = self.find_device(device)?;
        *self.device() = Some(id.clone());
        self.start_on(&id, start, from_ms).map_err(|e| match e {
            ApiError::NotFound => ApiError::DeviceMissing,
            other => other,
        })
    }

    fn device(&self) -> std::sync::MutexGuard<'_, Option<String>> {
        self.device.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn start_on(&self, device: &str, start: &Start, from_ms: u64) -> Result<(), ApiError> {
        self.request(
            "me/player/play",
            &[("device_id", device)],
            Ask::Put(Some(&start.body(from_ms))),
        )
        .map(drop)
        .map_err(|e| match e {
            ApiError::Forbidden => ApiError::PlayRefused,
            other => other,
        })
    }

    /// The same on a device whose ID is known.
    pub fn start_there(&self, id: &str, start: &Start, from_ms: u64) -> Result<(), ApiError> {
        self.start_on(id, start, from_ms)
    }

    /// Everything that Spotify can play on now.
    pub fn speakers(&self) -> Result<Vec<Speaker>, ApiError> {
        let reply: Devices = self.get("me/player/devices", &[])?;
        let usable = reply.devices.into_iter().filter(|d| !d.is_restricted);
        Ok(usable.filter_map(Device::into_speaker).collect())
    }

    /// Goes on with the music on this device.
    pub fn move_to(&self, id: &str, play: bool) -> Result<(), ApiError> {
        let body = json!({"device_ids": [id], "play": play});
        self.request("me/player", &[], Ask::Put(Some(&body)))
            .map(drop)
            .map_err(play_refused)
    }

    /// What plays, and on which device. `None` when nothing does.
    pub fn elsewhere(&self) -> Result<Option<Elsewhere>, ApiError> {
        let reply = self.request("me/player", &[], Ask::Get)?;
        if reply.trim().is_empty() {
            return Ok(None);
        }
        let reply: Playing = serde_json::from_str(&reply).map_err(|_| ApiError::BadReply)?;
        Ok(reply.into_elsewhere())
    }

    /// What comes after the song that plays there.
    pub fn coming(&self) -> Result<Vec<QueueEntry>, ApiError> {
        let reply: Coming = self.get("me/player/queue", &[])?;
        let songs = reply.queue.into_iter().filter_map(RawTrack::into_track);
        let entries = songs.enumerate().map(|(i, song)| QueueEntry {
            uid: format!("there {i}"),
            source: QueueSource::Context,
            item: song.to_entity(),
        });
        Ok(entries.collect())
    }

    /// Gives another device one of the commands of Kelpline's own player.
    pub fn steer(&self, id: &str, command: &Command) -> Result<(), ApiError> {
        let nothing = json!({});
        let (post, put) = (Ask::Post(&nothing), Ask::Put(None));
        let on = |state: bool| if state { "true" } else { "false" }.to_owned();
        let (path, more, ask) = match command {
            Command::Play { uri: None } => ("play", None, put),
            Command::Pause => ("pause", None, put),
            Command::SkipNext => ("next", None, post),
            Command::SkipPrev => ("previous", None, post),
            Command::Seek { position_ms } => {
                ("seek", Some(("position_ms", position_ms.to_string())), put)
            }
            Command::SetVolume { volume } => {
                let volume = volume.percent().to_string();
                ("volume", Some(("volume_percent", volume)), put)
            }
            Command::SetShuffle { enabled } => ("shuffle", Some(("state", on(*enabled))), put),
            Command::SetRepeatTrack { enabled: true } => {
                ("repeat", Some(("state", "track".to_owned())), put)
            }
            Command::SetRepeatContext { enabled: true } => {
                ("repeat", Some(("state", "context".to_owned())), put)
            }
            Command::SetRepeatTrack { .. } | Command::SetRepeatContext { .. } => {
                ("repeat", Some(("state", "off".to_owned())), put)
            }
            Command::AddToQueue { uri } => ("queue", Some(("uri", uri.clone())), post),
            Command::Play { uri: Some(uri) } => {
                let start = match id_in(uri, "track") {
                    Some(_) => json!({"uris": [uri]}),
                    None => json!({"context_uri": uri}),
                };
                let query = [("device_id", id)];
                let ask = Ask::Put(Some(&start));
                return self.request("me/player/play", &query, ask).map(drop);
            }
            _ => return Ok(()),
        };
        let mut query = vec![("device_id", id)];
        if let Some((name, value)) = &more {
            query.push((name, value));
        }
        self.request(&format!("me/player/{path}"), &query, ask)
            .map(drop)
            .map_err(play_refused)
    }

    fn find_device(&self, name: &str) -> Result<String, ApiError> {
        let reply: Devices = self.get("me/player/devices", &[])?;
        reply
            .devices
            .into_iter()
            .filter(|d| d.name == name && !d.is_restricted)
            .max_by_key(|d| d.is_active)
            .and_then(|d| d.id)
            .ok_or(ApiError::DeviceMissing)
    }

    fn get<T: DeserializeOwned>(&self, path: &str, query: &[(&str, &str)]) -> Result<T, ApiError> {
        let body = self.request(path, query, Ask::Get)?;
        serde_json::from_str(&body).map_err(|_| ApiError::BadReply)
    }

    fn request(
        &self,
        path: &str,
        query: &[(&str, &str)],
        ask: Ask<'_>,
    ) -> Result<String, ApiError> {
        let mut url =
            Url::parse(&format!("{}{path}", self.base)).map_err(|_| ApiError::BadReply)?;
        if !query.is_empty() {
            url.query_pairs_mut().extend_pairs(query);
        }
        let access = self.access(None)?;
        match self.send(&url, ask, &access) {
            // The token can be withdrawn early, so renew it once and try again.
            Err(ApiError::Unauthorized) => {
                let renewed = self.access(Some(&access))?;
                self.send(&url, ask, &renewed)
            }
            other => other,
        }
    }

    /// The current token, renewed when it is old or was just `rejected`. The lock
    /// is held during renewal so that parallel requests renew it only once.
    fn access(&self, rejected: Option<&Secret>) -> Result<Secret, ApiError> {
        let mut session = self.session.lock().unwrap_or_else(PoisonError::into_inner);
        if session.needs_refresh(Instant::now()) || rejected == Some(&session.access) {
            let renewed = auth::refresh(&self.id, &session.refresh).map_err(|e| match e {
                AuthError::SessionEnded => ApiError::Unauthorized,
                AuthError::Network(reason) => ApiError::Network(reason),
                other => ApiError::Session(other.to_string()),
            })?;
            if renewed.refresh != session.refresh {
                TokenStore::new(&self.id)
                    .and_then(|store| store.save(&renewed.refresh))
                    .map_err(|e| ApiError::Session(e.to_string()))?;
            }
            *session = renewed;
        }
        Ok(session.access.clone())
    }

    fn send(&self, url: &Url, ask: Ask<'_>, access: &Secret) -> Result<String, ApiError> {
        let network = |e: ureq::Error| ApiError::Network(e.to_string());
        let token = format!("Bearer {}", access.expose());
        let (agent, url) = (&self.agent, url.as_str());
        let mut response = match ask {
            Ask::Get => agent.get(url).header("Authorization", token).call(),
            Ask::Delete(None) => agent.delete(url).header("Authorization", token).call(),
            Ask::Delete(Some(body)) => agent
                .delete(url)
                .header("Authorization", token)
                .header("Content-Type", "application/json")
                .force_send_body()
                .send(body.to_string().as_str()),
            Ask::Put(None) => agent.put(url).header("Authorization", token).send_empty(),
            Ask::Put(Some(body)) => agent
                .put(url)
                .header("Authorization", token)
                .header("Content-Type", "application/json")
                .send(body.to_string().as_str()),
            Ask::Post(body) => agent
                .post(url)
                .header("Authorization", token)
                .header("Content-Type", "application/json")
                .send(body.to_string().as_str()),
        }
        .map_err(network)?;
        let status = response.status().as_u16();
        let retry_after = response
            .headers()
            .get("retry-after")
            .and_then(|v| v.to_str().ok()?.parse().ok());
        let body = response.body_mut().read_to_string().map_err(network)?;
        if let Err(problem) = check(status, retry_after, &body) {
            *self.refusal.lock().unwrap_or_else(PoisonError::into_inner) =
                Some(format!("status {status}, {}", words_of(&body)));
            return Err(problem);
        }
        Ok(body)
    }
}

fn play_refused(problem: ApiError) -> ApiError {
    match problem {
        ApiError::Forbidden => ApiError::PlayRefused,
        ApiError::NotFound => ApiError::DeviceMissing,
        other => other,
    }
}

fn not_yours(problem: ApiError) -> ApiError {
    match problem {
        ApiError::Forbidden => ApiError::NotYours,
        other => other,
    }
}

fn check(status: u16, retry_after: Option<u64>, body: &str) -> Result<(), ApiError> {
    match status {
        200..=299 => Ok(()),
        401 => Err(ApiError::Unauthorized),
        403 => Err(ApiError::Forbidden),
        404 => Err(ApiError::NotFound),
        429 if body.contains("QUOTA_EXCEEDED") => Err(ApiError::QuotaExceeded),
        429 => Err(ApiError::RateLimited(retry_after.unwrap_or(30))),
        other => Err(ApiError::Status(other)),
    }
}

/// `message (reason)` from Spotify's description of an error.
fn words_of(body: &str) -> String {
    let error = serde_json::from_str::<Value>(body).unwrap_or_default()["error"].take();
    let text = |name: &str| error[name].as_str().unwrap_or_default().to_owned();
    format!("{} ({})", text("message"), text("reason"))
}

// Spotify's own shapes. Any list entry can be null.

#[derive(Deserialize)]
struct Paged<T> {
    items: Vec<Option<T>>,
    #[serde(default)]
    total: usize,
}

impl<T> Paged<T> {
    fn map<U>(self, convert: impl Fn(T) -> Option<U>) -> Page<U> {
        Page {
            taken: self.items.len(),
            items: self
                .items
                .into_iter()
                .flatten()
                .filter_map(convert)
                .collect(),
            total: self.total,
        }
    }
}

#[derive(Deserialize)]
struct RawImage {
    url: String,
    width: Option<u32>,
}

/// The width of the pictures Spotify has for lists. Those of playlists are 60.
const SMALL_IMAGE: u32 = 60;

/// The smallest picture that is still sharp at 80 px on a 200% display.
fn pick_image(images: Option<Vec<RawImage>>) -> Option<String> {
    let images = images?;
    let sharp = images
        .iter()
        .filter(|i| i.width.is_some_and(|w| w >= 160))
        .min_by_key(|i| i.width);
    sharp.or(images.first()).map(|i| i.url.clone())
}

/// The one for lists, where it is 40 px wide. A full one takes over twenty times
/// the memory.
fn small_image(images: &Option<Vec<RawImage>>) -> Option<String> {
    let small = images
        .as_ref()?
        .iter()
        .filter(|i| i.width.is_some_and(|w| (SMALL_IMAGE..160).contains(&w)));
    small.min_by_key(|i| i.width).map(|i| i.url.clone())
}

#[derive(Deserialize)]
struct Named {
    #[serde(default)]
    name: String,
    uri: Option<String>,
}

impl Named {
    fn into_link(self) -> Option<Link> {
        (!self.name.is_empty()).then_some(Link {
            name: self.name,
            uri: self.uri,
        })
    }
}

fn links(names: Option<Vec<Named>>) -> Vec<Link> {
    names
        .unwrap_or_default()
        .into_iter()
        .filter_map(Named::into_link)
        .collect()
}

fn join_names(links: &[Link]) -> String {
    let names: Vec<&str> = links.iter().map(|l| l.name.as_str()).collect();
    names.join(", ")
}

/// The year from `2019`, `2019-04` or `2019-04-26`.
fn year_of(date: Option<String>) -> String {
    let year: String = date.unwrap_or_default().chars().take(4).collect();
    // Spotify uses 0000 when it doesn't know.
    if year == "0000" { String::new() } else { year }
}

#[derive(Deserialize)]
struct Owner {
    display_name: Option<String>,
}

#[derive(Deserialize)]
struct RawCard {
    uri: Option<String>,
    name: Option<String>,
    images: Option<Vec<RawImage>>,
    artists: Option<Vec<Named>>,
    owner: Option<Owner>,
    release_date: Option<String>,
}

impl RawCard {
    fn into_card(self) -> Option<Card> {
        Some(Card {
            uri: self.uri?,
            name: self.name.filter(|n| !n.is_empty())?,
            detail: match self.owner {
                Some(owner) => owner.display_name.unwrap_or_default(),
                None => join_names(&links(self.artists)),
            },
            year: year_of(self.release_date),
            small: small_image(&self.images),
            image: pick_image(self.images),
        })
    }
}

#[derive(Deserialize)]
struct RawProfile {
    id: Option<String>,
    display_name: Option<String>,
    uri: Option<String>,
    images: Option<Vec<RawImage>>,
}

impl From<RawProfile> for Profile {
    fn from(raw: RawProfile) -> Self {
        // Those who never chose a name are known by their ID, as on Spotify.
        let name = raw.display_name.filter(|n| !n.trim().is_empty());
        Self {
            name: name.or(raw.id).unwrap_or_default(),
            uri: raw.uri,
            small: small_image(&raw.images),
            image: pick_image(raw.images),
        }
    }
}

#[derive(Deserialize)]
struct RawTrack {
    uri: Option<String>,
    name: Option<String>,
    artists: Option<Vec<Named>>,
    album: Option<RawAlbum>,
    /// Podcast episodes have a show and their own pictures instead.
    show: Option<Named>,
    images: Option<Vec<RawImage>>,
    #[serde(default)]
    duration_ms: u64,
    #[serde(default)]
    explicit: bool,
    #[serde(default)]
    is_local: bool,
    is_playable: Option<bool>,
    #[serde(default)]
    disc_number: u32,
    #[serde(default)]
    track_number: u32,
}

#[derive(Deserialize)]
struct RawAlbum {
    #[serde(default)]
    name: String,
    uri: Option<String>,
    images: Option<Vec<RawImage>>,
}

impl RawTrack {
    fn into_track(self) -> Option<Track> {
        let uri = self.uri.unwrap_or_default();
        let (album, images) = match self.album {
            Some(RawAlbum { name, uri, images }) => (Named { name, uri }.into_link(), images),
            None => (None, self.images),
        };
        Some(Track {
            playable: !self.is_local && self.is_playable != Some(false) && !uri.is_empty(),
            uri,
            name: self.name.filter(|n| !n.is_empty())?,
            artists: match self.show {
                // Kelpline has no page for a show, so its name leads nowhere.
                Some(show) => vec![Link {
                    name: show.name,
                    uri: None,
                }],
                None => links(self.artists),
            },
            album,
            duration_ms: self.duration_ms,
            explicit: self.explicit,
            small: small_image(&images),
            image: pick_image(images),
            disc: self.disc_number,
            number: self.track_number,
            added: None,
        })
    }
}

#[derive(Deserialize)]
struct Entry {
    /// Null when the track is no longer available.
    item: Option<RawTrack>,
    added_at: Option<String>,
}

impl Entry {
    fn into_track(self) -> Option<Track> {
        added_on(self.item?.into_track()?, self.added_at)
    }
}

fn added_on(track: Track, at: Option<String>) -> Option<Track> {
    Some(Track {
        added: at
            .filter(|a| a.len() >= 10)
            .map(|a| a.chars().take(10).collect()),
        ..track
    })
}

/// A liked or recently played song.
#[derive(Deserialize)]
struct Kept {
    track: Option<RawTrack>,
    added_at: Option<String>,
}

impl Kept {
    fn into_track(self) -> Option<Track> {
        added_on(self.track?.into_track()?, self.added_at)
    }
}

#[derive(Deserialize)]
struct AlbumReply {
    #[serde(default)]
    name: String,
    images: Option<Vec<RawImage>>,
    artists: Option<Vec<Named>>,
    release_date: Option<String>,
    tracks: Paged<RawTrack>,
}

#[derive(Deserialize)]
struct Devices {
    devices: Vec<Device>,
}

#[derive(Deserialize)]
struct Device {
    id: Option<String>,
    #[serde(default)]
    name: String,
    #[serde(default)]
    is_active: bool,
    #[serde(default)]
    is_restricted: bool,
    #[serde(default, rename = "type")]
    kind: String,
    volume_percent: Option<f64>,
}

impl Device {
    fn into_speaker(self) -> Option<Speaker> {
        Some(Speaker {
            id: self.id?,
            kind: SpeakerKind::of(&self.kind),
            own: self.name == DEVICE_NAME,
            name: self.name,
        })
    }
}

#[derive(Deserialize)]
struct Coming {
    #[serde(default)]
    queue: Vec<RawTrack>,
}

/// What Spotify says about whatever plays.
#[derive(Deserialize)]
struct Playing {
    device: Option<Device>,
    #[serde(default)]
    is_playing: bool,
    #[serde(default)]
    shuffle_state: bool,
    #[serde(default)]
    repeat_state: String,
    progress_ms: Option<f64>,
    context: Option<Named>,
    item: Option<RawTrack>,
}

impl Playing {
    fn into_elsewhere(self) -> Option<Elsewhere> {
        let device = self.device?;
        let volume = device.volume_percent;
        let can = [
            ("pause", self.is_playing),
            ("play", !self.is_playing),
            ("set_volume", volume.is_some()),
        ];
        let always = ["skip_next", "skip_prev", "seek", "shuffle", "set_repeat"];
        let can = can.into_iter().chain(always.map(|name| (name, true)));
        let now = SystemTime::now().duration_since(UNIX_EPOCH);
        let state = PlaybackState {
            status: match self.is_playing {
                true => Status::Playing,
                false => Status::Paused,
            },
            audio_quality: None,
            item: self
                .item
                .and_then(RawTrack::into_track)
                .map(|t| t.to_entity()),
            context: self.context.and_then(|c| c.uri).map(|uri| Entity {
                uri,
                ..Entity::default()
            }),
            position: Some(Position {
                position_ms: self.progress_ms.unwrap_or(0.0),
                timestamp_ms: now.map_or(0.0, |d| d.as_millis() as f64),
                speed: f64::from(u8::from(self.is_playing)),
            }),
            volume,
            is_active: true,
            options: Some(Options {
                shuffle: self.shuffle_state,
                repeat: match self.repeat_state.as_str() {
                    "track" => RepeatMode::Track,
                    "context" => RepeatMode::Context,
                    _ => RepeatMode::Off,
                },
            }),
            available_actions: can
                .filter(|(_, can)| *can)
                .map(|(name, _)| (name.to_owned(), Value::Null))
                .collect(),
        };
        Some((device.into_speaker()?, state))
    }
}

#[derive(Deserialize)]
struct SearchReply {
    tracks: Option<Paged<RawTrack>>,
    artists: Option<Paged<RawCard>>,
    albums: Option<Paged<RawCard>>,
    playlists: Option<Paged<RawCard>>,
}

impl SearchReply {
    /// How many entries of a kind came, and how many there are.
    fn reach(&self, kind: Kind) -> (usize, usize) {
        fn of<T>(page: &Option<Paged<T>>) -> (usize, usize) {
            page.as_ref().map_or((0, 0), |p| (p.items.len(), p.total))
        }
        match kind {
            Kind::Song => of(&self.tracks),
            Kind::Artist => of(&self.artists),
            Kind::Album => of(&self.albums),
            Kind::Playlist => of(&self.playlists),
        }
    }
}

impl From<SearchReply> for Results {
    fn from(reply: SearchReply) -> Self {
        let cards = |page: Option<Paged<RawCard>>| {
            page.map(|p| p.map(RawCard::into_card).items)
                .unwrap_or_default()
        };
        Self {
            tracks: reply
                .tracks
                .map(|p| p.map(RawTrack::into_track).items)
                .unwrap_or_default(),
            artists: cards(reply.artists),
            albums: cards(reply.albums),
            playlists: cards(reply.playlists),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_plays_on_a_phone_is_understood() {
        let text = r#"{"device":{"id":"p","name":"My Phone","type":"Smartphone","is_active":true,
            "is_restricted":false,"volume_percent":40},"shuffle_state":true,"repeat_state":"context",
            "progress_ms":61000,"is_playing":true,"context":{"uri":"spotify:playlist:a"},
            "item":{"uri":"spotify:track:b","name":"Low","duration_ms":200000,"artists":[{"name":"One"}]}}"#;
        let (there, state) = serde_json::from_str::<Playing>(text)
            .unwrap()
            .into_elsewhere()
            .unwrap();
        assert_eq!((there.kind, there.own), (SpeakerKind::Phone, false));
        assert_eq!(state.item.as_ref().and_then(|i| i.name()), Some("Low"));
        assert_eq!((state.volume, state.status), (Some(40.0), Status::Playing));
        assert!(state.allows("pause") && !state.allows("play") && state.allows("seek"));
        assert_eq!(state.options.unwrap().repeat, RepeatMode::Context);
        // Nothing is loaded there, and the device has no volume of its own.
        let text = r#"{"device":{"id":"t","name":"Kelpline","type":"Computer"},"is_playing":false,"item":null}"#;
        let (there, state) = serde_json::from_str::<Playing>(text)
            .unwrap()
            .into_elsewhere()
            .unwrap();
        assert!(there.own && state.item.is_none() && !state.allows("set_volume"));
    }
    use std::{
        io::{BufRead, BufReader, Read, Write},
        net::TcpListener,
        thread::{self, JoinHandle},
    };

    /// Answers one request per reply and returns what was asked, in order.
    fn site(replies: Vec<(u16, &'static str)>) -> (Client, JoinHandle<Vec<String>>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let base = format!("http://{}/v1/", listener.local_addr().unwrap());
        let handle = thread::spawn(move || {
            let mut asked = Vec::new();
            for (status, body) in replies {
                let (mut stream, _) = listener.accept().unwrap();
                let mut reader = BufReader::new(stream.try_clone().unwrap());
                let (mut first, mut length) = (String::new(), 0);
                reader.read_line(&mut first).unwrap();
                loop {
                    let mut line = String::new();
                    if reader.read_line(&mut line).unwrap() <= 2 {
                        break;
                    }
                    if let Some(v) = line.to_ascii_lowercase().strip_prefix("content-length:") {
                        length = v.trim().parse().unwrap();
                    }
                }
                let mut sent = vec![0; length];
                reader.read_exact(&mut sent).unwrap();
                let target = first.trim_end().trim_end_matches(" HTTP/1.1");
                asked.push(format!("{target} {}", String::from_utf8(sent).unwrap()));
                write!(
                    stream,
                    "HTTP/1.1 {status} X\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                    body.len()
                )
                .unwrap();
            }
            asked
        });
        let id = ClientId::parse(&"0".repeat(32)).unwrap();
        (Client::screen_check(id, base), handle)
    }

    const DEVICES: &str = r#"{"devices": [
        {"id": "phone", "name": "Phone", "is_active": true, "is_restricted": false},
        {"id": null, "name": "Kelpline"},
        {"id": "here", "name": "Kelpline", "is_active": true}]}"#;

    fn in_album() -> Start {
        Start::In {
            context: "spotify:album:a".into(),
            track: "spotify:track:t".into(),
        }
    }

    #[test]
    fn a_song_starts_inside_its_album_on_this_device() {
        let (client, asked) = site(vec![(200, DEVICES), (204, ""), (204, "")]);
        client.start("Kelpline", &in_album(), 0).unwrap();
        // The second time, the device is already known.
        let list = Start::List(vec!["x".into(), "y".into()]);
        client.start("Kelpline", &list, 41_000).unwrap();
        assert_eq!(list.first(), Some("x"));

        let asked = asked.join().unwrap();
        assert!(asked[0].starts_with("GET /v1/me/player/devices"));
        assert!(asked[1].starts_with("PUT /v1/me/player/play?device_id=here "));
        // Which part of it comes first depends on how serde_json was built.
        let body = |n: usize| -> Value {
            serde_json::from_str(asked[n].splitn(3, ' ').nth(2).unwrap()).unwrap()
        };
        assert_eq!(
            body(1),
            json!({"context_uri": "spotify:album:a", "offset": {"uri": "spotify:track:t"}})
        );
        assert_eq!(body(2), json!({"uris": ["x", "y"], "position_ms": 41_000}));
    }

    #[test]
    fn a_device_that_moved_is_looked_up_again_once() {
        let (client, asked) = site(vec![(404, ""), (200, DEVICES), (204, "")]);
        *client.device() = Some("old".into());
        client.start("Kelpline", &in_album(), 0).unwrap();
        let asked = asked.join().unwrap();
        assert!(asked[0].contains("device_id=old") && asked[2].contains("device_id=here"));
    }

    #[test]
    fn liking_and_adding_change_only_what_was_asked() {
        let (client, asked) = site(vec![
            (200, ""),
            (200, ""),
            (200, "[true]"),
            (201, r#"{"snapshot_id": "s"}"#),
            (403, ""),
        ]);
        client.like("spotify:track:t", true).unwrap();
        client.like("spotify:track:t", false).unwrap();
        assert_eq!(client.is_liked("spotify:track:t"), Ok(true));
        let songs = ["spotify:track:t".to_owned()];
        let add = |list: &str| client.add_to_playlist(list, &songs);
        add("spotify:playlist:p1").unwrap();
        assert_eq!(add("spotify:playlist:p2"), Err(ApiError::NotYours));
        assert_eq!(add("spotify:album:a"), Err(ApiError::NotFound));

        let asked = asked.join().unwrap();
        let uris = "uris=spotify%3Atrack%3At";
        assert_eq!(asked[0].trim(), format!("PUT /v1/me/library?{uris}"));
        assert_eq!(asked[1].trim(), format!("DELETE /v1/me/library?{uris}"));
        assert!(asked[2].starts_with("GET /v1/me/library/contains?"));
        assert_eq!(
            asked[3],
            r#"POST /v1/playlists/p1/items {"uris":["spotify:track:t"]}"#
        );
    }

    #[test]
    fn playlists_are_made_private_and_songs_leave_them() {
        let made = r#"{"uri": "spotify:playlist:new1", "name": "Mix"}"#;
        let (client, asked) = site(vec![(201, made), (200, "{}")]);
        let card = client.create_playlist("Mix").unwrap();
        client
            .remove_from_playlist(&card.uri, "spotify:track:t")
            .unwrap();
        let asked = asked.join().unwrap();
        assert_eq!(
            asked[0],
            r#"POST /v1/me/playlists {"name":"Mix","public":false}"#
        );
        assert_eq!(
            asked[1],
            r#"DELETE /v1/playlists/new1/items {"items":[{"uri":"spotify:track:t"}]}"#
        );
    }

    #[test]
    fn a_search_goes_on_until_spotify_has_no_more() {
        let page = r#"{"tracks": {"total": 25, "items": [
            {"uri": "spotify:track:a", "name": "A"}, {"uri": "spotify:track:b", "name": "B"}]}}"#;
        let (client, asked) = site(vec![(200, page), (200, page)]);
        let (mut found, more) = client.search_more("x", Kind::Song, 10).unwrap();
        assert!(more);
        let (again, more) = client.search_more("x", Kind::Song, 20).unwrap();
        assert!(!more);
        found.add(again);
        assert_eq!(found.tracks.len(), 2);
        let first = &asked.join().unwrap()[0];
        assert!(first.contains("type=track&limit=10&offset=10"), "{first}");
    }

    #[test]
    fn every_page_of_playlists_is_read() {
        let one = r#"{"total": 2, "items": [{"uri": "spotify:playlist:a", "name": "A"}]}"#;
        let two = r#"{"total": 2, "items": [{"uri": "spotify:playlist:b", "name": "B"}]}"#;
        let (client, asked) = site(vec![(200, one), (200, two)]);
        assert_eq!(client.playlists().unwrap().items.len(), 2);
        assert!(asked.join().unwrap()[1].contains("offset=1"));
    }

    #[test]
    fn songs_heard_twice_are_listed_once() {
        let entry = |id| format!(r#"{{"track": {{"uri": "{id}", "name": "{id}"}}}}"#);
        let body = format!(
            r#"{{"items": [{}, {}, {}, {{"track": null}}]}}"#,
            entry("a"),
            entry("b"),
            entry("a")
        );
        let (client, _asked) = site(vec![(200, Box::leak(body.into_boxed_str()))]);
        let names: Vec<_> = client
            .recent()
            .unwrap()
            .into_iter()
            .map(|t| t.name)
            .collect();
        assert_eq!(names, ["a", "b"]);
    }

    #[test]
    fn playback_problems_are_told_apart() {
        let (client, _asked) = site(vec![(200, r#"{"devices": []}"#)]);
        assert_eq!(
            client.start("Kelpline", &in_album(), 0),
            Err(ApiError::DeviceMissing)
        );
        let (client, _asked) = site(vec![(200, DEVICES), (403, "")]);
        assert_eq!(
            client.start("Kelpline", &in_album(), 0),
            Err(ApiError::PlayRefused)
        );
    }

    #[test]
    fn an_album_brings_its_artists_year_and_first_tracks() {
        let (client, asked) = site(vec![(
            200,
            r#"{"name": "Test Album", "release_date": "2019-04-26", "images": [],
                "artists": [{"name": "One", "uri": "spotify:artist:a1"}, {"name": "Two"}],
                "tracks": {"total": 24, "items": [null,
                  {"uri": "spotify:track:t", "name": "Opener", "disc_number": 1, "track_number": 2,
                   "duration_ms": 1000, "artists": [{"name": "One", "uri": "spotify:artist:a1"}]}]}}"#,
        )]);
        let album = client.album("spotify:album:abc").unwrap();
        assert_eq!(asked.join().unwrap()[0].trim(), "GET /v1/albums/abc");
        assert_eq!(album.card.detail, "One, Two");
        assert_eq!(album.card.year, "2019");
        assert_eq!(album.artists[0].uri.as_deref(), Some("spotify:artist:a1"));
        assert_eq!((album.tracks.taken, album.tracks.total), (2, 24));
        assert_eq!(album.tracks.items[0].number, 2);
        assert_eq!(album.tracks.items[0].album, None);
    }

    #[test]
    fn songs_by_an_artist_leave_out_similar_names() {
        let (client, asked) = site(vec![(
            200,
            r#"{"tracks": {"total": 2, "items": [
                {"uri": "1", "name": "Right", "artists": [{"name": "One", "uri": "spotify:artist:a1"}]},
                {"uri": "2", "name": "Wrong", "artists": [{"name": "One!", "uri": "spotify:artist:zz"}]}]}}"#,
        )]);
        let songs = client.songs_by("O\"ne", "spotify:artist:a1").unwrap();
        assert_eq!(songs.len(), 1);
        assert_eq!(songs[0].name, "Right");
        assert!(asked.join().unwrap()[0].contains("q=artist%3A%22O+ne%22&type=track&"));
    }

    #[test]
    fn only_addresses_of_the_right_kind_give_an_id() {
        assert_eq!(id_in("spotify:album:abc1", "album"), Some("abc1"));
        for bad in [
            "",
            "spotify:album:",
            "spotify:artist:a",
            "spotify:album:a/../b",
        ] {
            assert_eq!(id_in(bad, "album"), None, "{bad}");
        }
    }

    #[test]
    fn a_profile_does_without_a_name_or_a_picture() {
        let read = |json: &str| Profile::from(serde_json::from_str::<RawProfile>(json).unwrap());
        let full = read(
            r#"{"id": "x1", "display_name": "Alex", "uri": "spotify:user:x1", "images": [
                {"url": "big", "width": 300}, {"url": "tiny", "width": 64}]}"#,
        );
        assert_eq!(
            (full.name.as_str(), full.small.as_deref()),
            ("Alex", Some("tiny"))
        );
        assert_eq!(full.image.as_deref(), Some("big"));
        let bare = read(r#"{"id": "x1", "display_name": null, "images": []}"#);
        assert_eq!((bare.name.as_str(), bare.image), ("x1", None));
    }

    #[test]
    fn search_results_survive_nulls_and_missing_parts() {
        let reply: SearchReply = serde_json::from_str(
            r#"{
              "tracks": {"total": 2, "items": [null, {
                "uri": "spotify:track:t1", "name": "Test Track", "duration_ms": 1000, "explicit": true,
                "artists": [{"name": "One"}, {"name": "Two"}],
                "album": {"name": "Test Album", "uri": "spotify:album:b", "images": [
                  {"url": "big", "width": 640}, {"url": "mid", "width": 300}, {"url": "small", "width": 64}]}
              }]},
              "artists": {"total": 1, "items": [{"uri": "spotify:artist:a1", "name": "One", "images": []}]},
              "albums": {"total": 1, "items": [
                {"uri": "spotify:album:b", "name": "Old", "release_date": "0000"}]},
              "playlists": {"total": 2, "items": [null, {
                "uri": "spotify:playlist:p1", "name": "Mix", "images": null, "owner": {"display_name": null}}]}
            }"#,
        )
        .unwrap();
        let results = Results::from(reply);
        assert_eq!(results.tracks.len(), 1);
        assert_eq!(results.tracks[0].artist_names(), "One, Two");
        let album = results.tracks[0].album.as_ref().unwrap();
        assert_eq!(album.uri.as_deref(), Some("spotify:album:b"));
        assert_eq!(results.tracks[0].image.as_deref(), Some("mid"));
        assert!(results.tracks[0].playable && results.tracks[0].explicit);
        assert_eq!(results.artists[0].image, None);
        assert_eq!(results.albums[0].year, "");
        assert_eq!(results.playlists[0].name, "Mix");
        assert!(!results.is_empty() && Results::default().is_empty());
    }

    #[test]
    fn playlist_entries_cover_local_removed_and_episode_items() {
        let reply: Paged<Entry> = serde_json::from_str(
            r#"{"total": 4, "items": [
              {"item": null},
              {"item": {"uri": "spotify:local:x", "name": "My File", "is_local": true, "album": {"name": ""}}},
              {"item": {"uri": "spotify:episode:e", "name": "Episode", "show": {"name": "Show", "uri": "s"},
                        "images": [{"url": "cover", "width": null}]}},
              {"item": {"uri": "spotify:track:t", "name": "Blocked", "is_playable": false}}
            ]}"#,
        )
        .unwrap();
        let page = reply.map(Entry::into_track);
        assert_eq!((page.total, page.taken, page.items.len()), (4, 4, 3));
        assert!(!page.items[0].playable && page.items[0].album.is_none());
        assert_eq!(page.items[1].artist_names(), "Show");
        assert_eq!(page.items[1].artists[0].uri, None);
        assert_eq!(page.items[1].image.as_deref(), Some("cover"));
        assert!(page.items[1].playable && !page.items[2].playable);
    }

    #[test]
    fn failures_are_told_apart() {
        assert_eq!(check(204, None, ""), Ok(()));
        assert_eq!(check(401, None, ""), Err(ApiError::Unauthorized));
        assert_eq!(check(404, None, ""), Err(ApiError::NotFound));
        assert_eq!(
            check(429, Some(7), r#"{"reason":"QUOTA_EXCEEDED"}"#),
            Err(ApiError::QuotaExceeded)
        );
        assert_eq!(check(429, Some(7), ""), Err(ApiError::RateLimited(7)));
        assert_eq!(check(503, None, ""), Err(ApiError::Status(503)));
    }
}
