//! Music for people without a key. Songs, albums and artists are found with Apple's open
//! search, ListenBrainz knows which song on Spotify each one is, and the library is a
//! file on this PC. It answers the same questions as an account does (`source.rs`), so
//! every page works with either. Calls here block.

mod picks;

use std::{
    collections::HashMap,
    path::PathBuf,
    sync::{Mutex, MutexGuard, PoisonError},
    time::{Duration, Instant},
};

use serde::{Deserialize, Serialize};

use crate::{
    about,
    api::{Album, ApiError, Card, Kind, Link, Page, Profile, Release, Results, Track, id_in},
    shelf::{self, Shelf},
};

pub use picks::Picks;

const APPLE: &str = "https://itunes.apple.com";
const BRAINZ: &str = "https://labs.api.listenbrainz.org";
/// Answers are used again for this long. Apple allows about twenty requests a minute.
const FRESH: Duration = Duration::from_secs(15 * 60);
const MOST_ANSWERS: usize = 16;
/// The most names that are looked up at once.
const AT_ONCE: usize = 90;
const MOST_SEEN: usize = 4000;
const FOUND_SONGS: &str = "40";
const MOST_CARDS: usize = 12;
const MOST_RECENT: usize = 50;

/// What Apple says about a song, an album or an artist.
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct Item {
    wrapper_type: String,
    artist_id: u64,
    artist_name: String,
    collection_id: u64,
    collection_name: String,
    track_id: u64,
    track_name: String,
    artwork_url100: Option<String>,
    release_date: String,
    track_time_millis: u64,
    track_explicitness: String,
    track_count: u32,
    disc_number: u32,
    track_number: u32,
}

#[derive(Deserialize)]
struct Reply {
    results: Vec<Item>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
struct Named {
    artist_name: String,
    release_name: String,
    track_name: String,
}

#[derive(Deserialize)]
struct Match {
    #[serde(default)]
    spotify_track_ids: Vec<String>,
}

struct Answer {
    asked: String,
    at: Instant,
    items: Vec<Item>,
}

pub struct Open {
    shelf: Mutex<Shelf>,
    /// Songs that were shown, for when only their address is known later.
    seen: Mutex<HashMap<String, Track>>,
    /// Held while Apple is asked, so that the same thing isn't asked twice at once.
    answers: Mutex<Vec<Answer>>,
    /// Spotify's address for a song of Apple's, or that there is none.
    matches: Mutex<HashMap<u64, Option<String>>>,
    /// Where the user is, once that is known.
    country: Mutex<String>,
    agent: ureq::Agent,
}

fn lock<T>(what: &Mutex<T>) -> MutexGuard<'_, T> {
    what.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Checks have services of their own.
fn base(real: &str, _name: &str) -> String {
    #[cfg(feature = "screen-check")]
    if let Ok(site) = std::env::var("KELPLINE_CHECK_OPEN") {
        return format!("{site}/{_name}");
    }
    real.to_owned()
}

/// A picture of Apple's in this size.
fn sized(address: &str, side: u32) -> String {
    match address.rsplit_once('/') {
        Some((rest, name)) if name.starts_with("100x100") => {
            format!(
                "{rest}/{}",
                name.replacen("100x100", &format!("{side}x{side}"), 1)
            )
        }
        _ => address.to_owned(),
    }
}

/// The names in `A, B & C`.
fn names_in(text: &str) -> Vec<String> {
    let parts = text.split([',', '&']).flat_map(|p| p.split(" and "));
    let parts = parts.map(|p| p.trim().to_owned());
    parts.filter(|p| !p.is_empty()).collect()
}

/// The title without its guests, and those guests.
fn guests_in(title: &str) -> (String, Vec<String>) {
    let lower = title.to_lowercase();
    for word in ["feat. ", "feat ", "ft. ", "with "] {
        for (open, close) in [('(', ')'), ('[', ']')] {
            let Some(from) = lower.find(&format!("{open}{word}")) else {
                continue;
            };
            // Letters can change their length when they are made small.
            let Some(rest) = title.get(from + 1 + word.len()..) else {
                continue;
            };
            let Some(to) = rest.find(close) else { continue };
            let bare = format!("{}{}", &title[..from], &rest[to + 1..]);
            let bare = bare.split_whitespace().collect::<Vec<_>>().join(" ");
            return (bare, names_in(&rest[..to]));
        }
    }
    (title.to_owned(), Vec::new())
}

/// The ways in which Spotify may write this song, the likeliest first. It names every
/// artist, and the guests are often in the title as well.
fn ways_to_write(artist: &str, album: &str, title: &str) -> Vec<Named> {
    let (bare, guests) = guests_in(title);
    let mut all = names_in(artist);
    for guest in &guests {
        if !all.iter().any(|a| a.eq_ignore_ascii_case(guest)) {
            all.push(guest.clone());
        }
    }
    let everyone = all.join(", ");
    let mut ways = vec![(everyone.clone(), title.to_owned())];
    if title.contains(" & ") {
        ways.push((everyone.clone(), title.replace(" & ", " and ")));
    }
    if guests.is_empty() && all.len() > 1 {
        let rest = all[1..].join(" & ");
        for with in ["feat.", "with"] {
            ways.push((everyone.clone(), format!("{title} ({with} {rest})")));
            if rest.contains(" & ") {
                let rest = rest.replace(" & ", " and ");
                ways.push((everyone.clone(), format!("{title} ({with} {rest})")));
            }
        }
    }
    if bare != title {
        ways.push((everyone, bare));
    }
    // A band can have an "&" in its name.
    ways.push((artist.to_owned(), title.to_owned()));
    if let Some(first) = all.first() {
        ways.push((first.clone(), title.to_owned()));
    }
    let mut named: Vec<Named> = Vec::new();
    for (artist_name, track_name) in ways {
        let way = Named {
            artist_name,
            release_name: album.to_owned(),
            track_name,
        };
        if !named.contains(&way) {
            named.push(way);
        }
    }
    named
}

fn album_card(item: &Item) -> Card {
    let art = item.artwork_url100.as_deref();
    Card {
        uri: format!("open:album:{}", item.collection_id),
        name: plain_name(&item.collection_name).to_owned(),
        detail: item.artist_name.clone(),
        year: item.release_date.chars().take(4).collect(),
        image: art.map(|a| sized(a, 300)),
        small: art.map(|a| sized(a, 60)),
    }
}

/// Some names have double spaces in them, or ones that don't let a line break.
fn tidy(name: &str) -> String {
    name.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Apple writes in the name what kind of record it is.
fn plain_name(name: &str) -> &str {
    let name = name.strip_suffix(" - Single").unwrap_or(name);
    name.strip_suffix(" - EP").unwrap_or(name)
}

fn is_single(item: &Item) -> bool {
    plain_name(&item.collection_name) != item.collection_name
}

fn track_of(item: &Item, address: Option<String>) -> Track {
    let art = item.artwork_url100.as_deref();
    Track {
        playable: address.is_some(),
        uri: address.unwrap_or_else(|| format!("open:missing:{}", item.track_id)),
        name: tidy(&item.track_name),
        artists: vec![Link {
            name: item.artist_name.clone(),
            uri: (item.artist_id > 0).then(|| format!("open:artist:{}", item.artist_id)),
        }],
        album: Some(Link {
            name: plain_name(&item.collection_name).to_owned(),
            uri: (item.collection_id > 0).then(|| format!("open:album:{}", item.collection_id)),
        }),
        duration_ms: item.track_time_millis,
        explicit: item.track_explicitness == "explicit",
        image: art.map(|a| sized(a, 300)),
        small: art.map(|a| sized(a, 60)),
        disc: item.disc_number,
        number: item.track_number,
        added: None,
    }
}

/// The artists of these songs, those with the most songs first.
fn artists_in(items: &[Item]) -> Vec<Card> {
    let mut found: Vec<(usize, Card)> = Vec::new();
    for item in items.iter().filter(|i| i.artist_id > 0) {
        let uri = format!("open:artist:{}", item.artist_id);
        if let Some((n, card)) = found.iter_mut().find(|(_, c)| c.uri == uri) {
            *n += 1;
            // Together with others, the name has all of them in it.
            if item.artist_name.len() < card.name.len() {
                card.name.clone_from(&item.artist_name);
            }
            continue;
        }
        let art = item.artwork_url100.as_deref();
        let card = Card {
            uri,
            name: item.artist_name.clone(),
            image: art.map(|a| sized(a, 300)),
            small: art.map(|a| sized(a, 60)),
            ..Card::default()
        };
        found.push((1, card));
    }
    found.sort_by_key(|(n, _)| std::cmp::Reverse(*n));
    found.into_iter().take(MOST_CARDS).map(|(_, c)| c).collect()
}

fn albums_in(items: &[Item]) -> Vec<Card> {
    let mut albums: Vec<Card> = Vec::new();
    let whole = items
        .iter()
        .filter(|i| i.collection_id > 0 && !is_single(i));
    for card in whole.map(album_card) {
        if !albums.iter().any(|a| a.uri == card.uri) {
            albums.push(card);
        }
    }
    albums.truncate(MOST_CARDS);
    albums
}

fn whole<T>(items: Vec<T>) -> Page<T> {
    Page {
        total: items.len(),
        taken: items.len(),
        items,
    }
}

impl Open {
    /// `file` is where the library is kept.
    pub fn new(file: PathBuf) -> Self {
        let agent = ureq::Agent::config_builder()
            .timeout_global(Some(Duration::from_secs(20)))
            .http_status_as_error(false)
            .user_agent("Kelpline")
            .build()
            .into();
        Self {
            shelf: Mutex::new(Shelf::open(file)),
            seen: Mutex::default(),
            answers: Mutex::default(),
            matches: Mutex::default(),
            country: Mutex::default(),
            agent,
        }
    }

    fn change(&self, change: impl FnOnce(&mut Shelf)) -> Result<(), ApiError> {
        let mut shelf = lock(&self.shelf);
        change(&mut shelf);
        shelf.save().map_err(ApiError::Session)
    }

    fn apple(&self, what: &str, query: &[(&str, &str)]) -> Result<Vec<Item>, ApiError> {
        let asked = format!("{what} {query:?}");
        let mut answers = lock(&self.answers);
        answers.retain(|a| a.at.elapsed() < FRESH);
        if let Some(known) = answers.iter().find(|a| a.asked == asked) {
            return Ok(known.items.clone());
        }
        let address = format!("{}/{what}", base(APPLE, "apple"));
        let mut request = self.agent.get(&address);
        for (name, value) in query {
            request = request.query(name, value);
        }
        let mut reply = request.call().map_err(|e| offline(&e))?;
        match reply.status().as_u16() {
            200 => {}
            // It says so in either way when there were too many.
            403 | 429 => return Err(ApiError::Session(TOO_MANY.to_owned())),
            other => {
                return Err(ApiError::Session(format!(
                    "The search had a problem ({other})."
                )));
            }
        }
        let text = reply.body_mut().with_config().limit(4 * 1024 * 1024);
        let text = text.read_to_string().map_err(|e| offline(&e))?;
        let reply: Reply = serde_json::from_str(&text)
            .map_err(|_| ApiError::Session("The search sent something unreadable.".to_owned()))?;
        if answers.len() >= MOST_ANSWERS {
            answers.remove(0);
        }
        answers.push(Answer {
            asked,
            at: Instant::now(),
            items: reply.results.clone(),
        });
        Ok(reply.results)
    }

    /// Asks which songs on Spotify these are, all in one go.
    fn ask_brainz(&self, named: &[Named]) -> Result<Vec<Option<String>>, ApiError> {
        let address = format!("{}/spotify-id-from-metadata/json", base(BRAINZ, "brainz"));
        let mut found = Vec::new();
        for some in named.chunks(AT_ONCE) {
            let asked = serde_json::to_string(some).unwrap_or_default();
            let request = self.agent.post(&address);
            let request = request.header("Content-Type", "application/json");
            let mut reply = request.send(asked).map_err(|e| offline(&e))?;
            if reply.status().as_u16() != 200 {
                return Err(ApiError::Session(NO_MATCHES.to_owned()));
            }
            let text = reply.body_mut().with_config().limit(4 * 1024 * 1024);
            let text = text.read_to_string().map_err(|e| offline(&e))?;
            let answers: Vec<Match> = serde_json::from_str(&text)
                .map_err(|_| ApiError::Session(NO_MATCHES.to_owned()))?;
            if answers.len() != some.len() {
                return Err(ApiError::Session(NO_MATCHES.to_owned()));
            }
            found.extend(answers.into_iter().map(|m| {
                let id = m.spotify_track_ids.into_iter().next()?;
                let uri = format!("spotify:track:{id}");
                about::is_playable(&uri).then_some(uri)
            }));
        }
        Ok(found)
    }

    /// These songs with their address on Spotify. Those without one can't be played.
    fn songs(&self, items: &[Item]) -> Result<Vec<Track>, ApiError> {
        let (mut asks, mut of) = (Vec::new(), Vec::new());
        {
            let known = lock(&self.matches);
            for item in items.iter().filter(|i| !known.contains_key(&i.track_id)) {
                let ways =
                    ways_to_write(&item.artist_name, &item.collection_name, &item.track_name);
                of.extend(ways.iter().map(|_| item.track_id));
                asks.extend(ways);
            }
        }
        let answers = self.ask_brainz(&asks)?;
        let mut matches = lock(&self.matches);
        for (id, answer) in of.into_iter().zip(answers) {
            let known = matches.entry(id).or_default();
            if known.is_none() {
                *known = answer;
            }
        }
        let songs = items.iter();
        let songs = songs.map(|i| track_of(i, matches.get(&i.track_id).cloned().flatten()));
        let songs: Vec<Track> = songs.collect();
        drop(matches);
        self.remember(&songs);
        Ok(songs)
    }

    fn remember(&self, songs: &[Track]) {
        let mut seen = lock(&self.seen);
        if seen.len() > MOST_SEEN {
            seen.clear();
        }
        let playable = songs.iter().filter(|s| s.playable);
        seen.extend(playable.map(|s| (s.uri.clone(), s.clone())));
    }

    /// Lets songs that came from elsewhere, such as files, go into the library.
    pub fn show(&self, song: Track) {
        lock(&self.seen).insert(song.uri.clone(), song);
    }

    /// What is known about this song here, without asking anyone.
    pub fn known(&self, uri: &str) -> Option<Track> {
        let seen = lock(&self.seen).get(uri).cloned();
        seen.or_else(|| lock(&self.shelf).find(uri).cloned())
    }

    /// The same, asking Spotify for its name if need be.
    fn song(&self, uri: &str) -> Track {
        self.known(uri).unwrap_or_else(|| {
            let about = about::ask(uri);
            named_song(uri, about)
        })
    }

    pub fn profile(&self) -> Result<Profile, ApiError> {
        Ok(Profile::default())
    }

    pub fn playlists(&self) -> Result<Page<Card>, ApiError> {
        Ok(whole(lock(&self.shelf).cards()))
    }

    pub fn search(&self, text: &str) -> Result<Results, ApiError> {
        if let Some(uri) = about::uri_at(text) {
            return Ok(self.linked(&uri));
        }
        let mut items = self.apple(
            "search",
            &[
                ("term", text.trim()),
                ("media", "music"),
                ("entity", "song"),
                ("limit", FOUND_SONGS),
            ],
        )?;
        // The same song is on several records.
        let mut names = Vec::new();
        items.retain(|i| {
            let name = format!("{}\n{}", i.artist_name, i.track_name).to_lowercase();
            let new = !names.contains(&name);
            names.push(name);
            new
        });
        let mut tracks = self.songs(&items)?;
        tracks.retain(|t| t.playable);
        let lower = text.trim().to_lowercase();
        let mut playlists = lock(&self.shelf).cards();
        playlists.retain(|c| c.name.to_lowercase().contains(&lower));
        Ok(Results {
            tracks,
            artists: artists_in(&items),
            albums: albums_in(&items),
            playlists,
        })
    }

    /// What a link to Spotify leads to.
    fn linked(&self, uri: &str) -> Results {
        let about = about::ask(uri);
        if id_in(uri, "track").is_some() {
            let song = self.known(uri).unwrap_or_else(|| named_song(uri, about));
            self.remember(std::slice::from_ref(&song));
            return Results {
                tracks: vec![song],
                ..Results::default()
            };
        }
        let card = Card {
            uri: uri.to_owned(),
            detail: "On Spotify".to_owned(),
            name: about
                .as_ref()
                .map_or("From your link", |a| &a.name)
                .to_owned(),
            image: about.as_ref().and_then(|a| a.image.clone()),
            ..Card::default()
        };
        Results {
            playlists: vec![card],
            ..Results::default()
        }
    }

    pub fn search_more(
        &self,
        text: &str,
        kind: Kind,
        _from: usize,
    ) -> Result<(Results, bool), ApiError> {
        let ask = |entity| {
            let term = ("term", text.trim());
            self.apple(
                "search",
                &[
                    term,
                    ("media", "music"),
                    ("entity", entity),
                    ("limit", "30"),
                ],
            )
        };
        let mut more = Results::default();
        match kind {
            Kind::Album => more.albums = ask("album")?.iter().map(album_card).collect(),
            Kind::Artist => more.artists = artists_in(&ask("musicArtist")?),
            // All of them came at once.
            Kind::Song | Kind::Playlist => {}
        }
        Ok((more, false))
    }

    fn lookup(&self, id: &str, entity: &str, limit: &str) -> Result<Vec<Item>, ApiError> {
        let query = [("id", id), ("entity", entity), ("limit", limit)];
        let found = self.apple("lookup", &query)?;
        let country = lock(&self.country).clone();
        if !found.is_empty() || country.is_empty() || country == "us" {
            return Ok(found);
        }
        // Some music is only known where it is from.
        let [id, entity, limit] = query;
        self.apple("lookup", &[id, entity, limit, ("country", &country)])
    }

    pub fn album(&self, uri: &str) -> Result<Album, ApiError> {
        let id = id_in(uri, "album").ok_or(ApiError::NotFound)?;
        let mut items = self.lookup(id, "song", "200")?;
        let at = items.iter().position(|i| i.wrapper_type == "collection");
        let album = items.remove(at.ok_or(ApiError::NotFound)?);
        items.retain(|i| i.wrapper_type == "track");
        let artist = Link {
            name: album.artist_name.clone(),
            uri: (album.artist_id > 0).then(|| format!("open:artist:{}", album.artist_id)),
        };
        Ok(Album {
            card: album_card(&album),
            artists: vec![artist],
            tracks: whole(self.songs(&items)?),
        })
    }

    pub fn album_tracks(&self, uri: &str, offset: usize) -> Result<Page<Track>, ApiError> {
        rest_of(self.album(uri)?.tracks.items, offset)
    }

    fn records_of(&self, artist: &str) -> Result<Vec<Item>, ApiError> {
        let id = id_in(artist, "artist").ok_or(ApiError::NotFound)?;
        self.lookup(id, "album", "200")
    }

    pub fn artist(&self, uri: &str) -> Result<Card, ApiError> {
        let items = self.records_of(uri)?;
        let artist = items.iter().find(|i| i.wrapper_type == "artist");
        let name = artist.or(items.first()).ok_or(ApiError::NotFound)?;
        // Apple has no pictures of artists here, so it is one of their records.
        let art = items.iter().find_map(|i| i.artwork_url100.as_deref());
        Ok(Card {
            uri: uri.to_owned(),
            name: name.artist_name.clone(),
            image: art.map(|a| sized(a, 300)),
            small: art.map(|a| sized(a, 60)),
            ..Card::default()
        })
    }

    pub fn songs_by(&self, _name: &str, uri: &str) -> Result<Vec<Track>, ApiError> {
        let id = id_in(uri, "artist").ok_or(ApiError::NotFound)?;
        let mut items = self.lookup(id, "song", "30")?;
        items.retain(|i| i.wrapper_type == "track");
        let mut songs = self.songs(&items)?;
        songs.retain(|s| s.playable);
        Ok(songs)
    }

    pub fn releases(
        &self,
        artist: &str,
        kind: Release,
        offset: usize,
    ) -> Result<Page<Card>, ApiError> {
        let mut items = self.records_of(artist)?;
        items.retain(|i| i.wrapper_type == "collection");
        items.retain(|i| is_single(i) == (kind == Release::Single));
        items.sort_by(|a, b| b.release_date.cmp(&a.release_date));
        rest_of(items.iter().map(album_card).collect(), offset)
    }

    pub fn playlist_tracks(&self, uri: &str, offset: usize) -> Result<Page<Track>, ApiError> {
        let songs = lock(&self.shelf).songs_in(uri);
        match songs.filter(|_| uri.starts_with("open:")) {
            Some(songs) => rest_of(songs, offset),
            None => Err(ApiError::Session(IN_THE_PLAYER.to_owned())),
        }
    }

    pub fn liked(&self, offset: usize) -> Result<Page<Track>, ApiError> {
        rest_of(lock(&self.shelf).liked.clone(), offset)
    }

    pub fn recent(&self) -> Result<Vec<Track>, ApiError> {
        Ok(lock(&self.shelf).recent(MOST_RECENT))
    }

    pub fn top_songs(&self, most: usize) -> Result<Vec<Track>, ApiError> {
        Ok(lock(&self.shelf).top_songs(shelf::now(), most))
    }

    pub fn top_artists(&self, most: usize) -> Result<Vec<Card>, ApiError> {
        Ok(lock(&self.shelf).top_artists(shelf::now(), most))
    }

    pub fn is_liked(&self, uri: &str) -> Result<bool, ApiError> {
        Ok(lock(&self.shelf).liked.iter().any(|s| s.uri == uri))
    }

    pub fn like(&self, uri: &str, liked: bool) -> Result<(), ApiError> {
        let song = self.song(uri);
        self.change(|shelf| shelf.like(song, liked))
    }

    pub fn add_to_playlist(&self, playlist: &str, songs: &[String]) -> Result<(), ApiError> {
        let songs = songs.iter().map(|uri| self.song(uri)).collect();
        let mut added = false;
        self.change(|shelf| added = shelf.add(playlist, songs))?;
        added.then_some(()).ok_or(ApiError::NotYours)
    }

    pub fn remove_from_playlist(&self, playlist: &str, song: &str) -> Result<(), ApiError> {
        self.change(|shelf| shelf.take_out(playlist, song))
    }

    pub fn create_playlist(&self, name: &str) -> Result<Card, ApiError> {
        let mut made = Card::default();
        self.change(|shelf| made = shelf.create(name))?;
        Ok(made)
    }

    /// Keeps a playlist or album of Spotify's in the library.
    pub fn keep(&self, card: Card) -> Result<(), ApiError> {
        self.change(|shelf| shelf.keep(card))
    }

    pub fn keeps(&self, uri: &str) -> bool {
        lock(&self.shelf).has(uri)
    }

    pub fn drop_playlist(&self, uri: &str) -> Result<(), ApiError> {
        self.change(|shelf| shelf.drop_list(uri))
    }

    /// Notes that this song was played.
    /// The whole library, for a file that the user keeps.
    pub fn library(&self) -> serde_json::Value {
        lock(&self.shelf).to_value()
    }

    /// Takes in a library from such a file, beside what is here. Returns how many liked songs
    /// and lists are new.
    pub fn take_in(
        &self,
        library: serde_json::Value,
        fits: impl Fn(&str) -> bool,
    ) -> Result<(usize, usize), ApiError> {
        let other: Shelf = serde_json::from_value(library)
            .map_err(|_| ApiError::Session("This file has no library of Kelpline's.".to_owned()))?;
        let mut came = (0, 0);
        self.change(|shelf| came = shelf.take_in(other, fits))?;
        Ok(came)
    }

    pub fn heard(&self, song: Track) -> Result<(), ApiError> {
        self.change(|shelf| shelf.hear(song, shelf::now()))
    }

    /// A song that is only known by its name.
    pub fn match_song(&self, artist: &str, title: &str) -> Result<Vec<Track>, ApiError> {
        if artist.trim().is_empty() {
            return Ok(self.search(title)?.tracks);
        }
        let answers = self.ask_brainz(&ways_to_write(artist, "", title))?;
        let Some(uri) = answers.into_iter().flatten().next() else {
            return Ok(self.search(&format!("{artist} {title}"))?.tracks);
        };
        let song = self.known(&uri).unwrap_or_else(|| {
            let mut song = named_song(&uri, about::ask(&uri));
            song.name = title.to_owned();
            song.artists = vec![Link {
                name: artist.to_owned(),
                uri: None,
            }];
            song
        });
        self.remember(std::slice::from_ref(&song));
        Ok(vec![song])
    }
}

const TOO_MANY: &str = "That was a lot of searching. Wait a moment and try again.";
const NO_MATCHES: &str = "The songs couldn't be looked up on Spotify just now. Try again later.";
const IN_THE_PLAYER: &str = "Press Play. Spotify's player at the side shows the songs.";

fn offline(_problem: &ureq::Error) -> ApiError {
    ApiError::Session("The search can't be reached. Check your internet connection.".to_owned())
}

fn rest_of<T>(mut items: Vec<T>, offset: usize) -> Result<Page<T>, ApiError> {
    let total = items.len();
    items.drain(..offset.min(total));
    Ok(Page {
        total,
        taken: items.len(),
        items,
    })
}

/// A song of which only the address is known, and perhaps its name.
fn named_song(uri: &str, about: Option<about::About>) -> Track {
    let (name, image) = match about {
        Some(about) => (about.name, about.image),
        None => ("A song on Spotify".to_owned(), None),
    };
    Track {
        uri: uri.to_owned(),
        name,
        image,
        playable: true,
        ..Track::default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn written(artist: &str, title: &str) -> Vec<(String, String)> {
        let ways = ways_to_write(artist, "", title).into_iter();
        ways.map(|w| (w.artist_name, w.track_name)).collect()
    }

    fn has(ways: &[(String, String)], artist: &str, title: &str) -> bool {
        ways.iter().any(|(a, t)| a == artist && t == title)
    }

    #[test]
    fn guests_are_written_as_spotify_does() {
        let ways = written("Travis Scott", "FE!N (feat. Playboi Carti)");
        assert_eq!(ways[0].0, "Travis Scott, Playboi Carti");
        assert_eq!(ways[0].1, "FE!N (feat. Playboi Carti)");
        assert!(has(&ways, "Travis Scott, Playboi Carti", "FE!N"));

        let ways = written("Daft Punk, Pharrell Williams & Nile Rodgers", "Get Lucky");
        let all = "Daft Punk, Pharrell Williams, Nile Rodgers";
        assert!(has(
            &ways,
            all,
            "Get Lucky (feat. Pharrell Williams and Nile Rodgers)"
        ));
        assert!(has(&ways, "Daft Punk", "Get Lucky"));

        assert!(has(
            &written("Simon & Garfunkel", "The Boxer"),
            "Simon & Garfunkel",
            "The Boxer"
        ));
        assert_eq!(written("Queen", "Innuendo").len(), 1);
    }

    #[test]
    fn guests_are_found_in_any_brackets() {
        let guests = |title| guests_in(title).1;
        assert_eq!(guests("A [feat. B & C] (Live)"), ["B", "C"]);
        assert_eq!(guests_in("A [feat. B] (Live)").0, "A (Live)");
        assert_eq!(
            guests("30 For 30 (with Kendrick Lamar)"),
            ["Kendrick Lamar"]
        );
        assert!(guests("Dancing With Myself").is_empty());
        // The small form of this letter is longer than the letter.
        let _ = guests("İİİİ (feat. B)");
        assert!(guests("A (feat. B").is_empty());
    }

    #[test]
    fn apples_answers_become_songs_albums_and_artists() {
        let text = r#"{"resultCount":3,"results":[
            {"wrapperType":"track","kind":"song","artistId":5,"collectionId":7,"trackId":9,
             "artistName":"One & Two","collectionName":"Tides (Deluxe)","trackName":"Low",
             "artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/a/100x100bb.jpg",
             "releaseDate":"2024-05-01T07:00:00Z","trackExplicitness":"explicit",
             "trackTimeMillis":1000,"discNumber":1,"trackNumber":3,"trackCount":12},
            {"wrapperType":"track","artistId":5,"collectionId":8,"trackId":10,
             "artistName":"One","collectionName":"High - Single","trackName":"High"},
            {"wrapperType":"track","artistId":6,"collectionId":7,"trackId":11,
             "artistName":"Three","collectionName":"Tides (Deluxe)","trackName":"Mid"}]}"#;
        let items = serde_json::from_str::<Reply>(text).unwrap().results;
        let artists = artists_in(&items);
        assert_eq!((artists.len(), artists[0].name.as_str()), (2, "One"));
        let albums = albums_in(&items);
        assert_eq!((albums.len(), albums[0].uri.as_str()), (1, "open:album:7"));
        assert_eq!(albums[0].year, "2024");
        let song = track_of(&items[0], Some("spotify:track:x".into()));
        assert!(song.playable && song.explicit && song.number == 3);
        let image = "https://is1-ssl.mzstatic.com/image/thumb/a/300x300bb.jpg";
        assert_eq!(song.image.as_deref(), Some(image));
        assert!(!track_of(&items[1], None).playable);
        assert_eq!(album_card(&items[1]).name, "High");
        assert_eq!(tidy("Hai\u{a0} (feat. B) "), "Hai (feat. B)");
    }

    #[test]
    fn a_list_goes_on_where_it_was_left() {
        let page = rest_of(vec![1, 2, 3], 2).unwrap();
        assert_eq!((page.items, page.total, page.taken), (vec![3], 3, 1));
        assert_eq!(rest_of(vec![1], 5).unwrap().taken, 0);
    }
}
