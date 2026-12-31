//! The library of people who listen without a key: liked songs, playlists and what was
//! heard, in a file on this PC.

use std::{
    collections::HashSet,
    fs,
    path::{Path, PathBuf},
    time::{SystemTime, UNIX_EPOCH},
};

use serde::{Deserialize, Serialize};

use crate::api::{Card, Link, Track, id_in};

const MOST_HEARD: usize = 300;
const MOST_TIMES: usize = 60;
const MONTH: u64 = 28 * 24 * 60 * 60;

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(default)]
struct List {
    card: Card,
    songs: Vec<Track>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(default)]
struct Heard {
    song: Track,
    /// When it was heard, in seconds since 1970, the latest first.
    times: Vec<u64>,
}

#[derive(Debug, Default, Serialize, Deserialize)]
#[serde(default)]
pub(crate) struct Shelf {
    #[serde(skip)]
    file: PathBuf,
    /// Newest first, as the lists below.
    pub liked: Vec<Track>,
    lists: Vec<List>,
    heard: Vec<Heard>,
}

pub(crate) fn now() -> u64 {
    let now = SystemTime::now().duration_since(UNIX_EPOCH);
    now.map_or(0, |d| d.as_secs())
}

/// `2026-12-26` for a time in seconds, by Howard Hinnant's method.
fn day_of(seconds: u64) -> String {
    let days = (seconds / 86_400) as i64 + 719_468;
    let (era, of_era) = (days / 146_097, days % 146_097);
    let year = (of_era - of_era / 1460 + of_era / 36_524 - of_era / 146_096) / 365;
    let of_year = of_era - (365 * year + year / 4 - year / 100);
    let part = (5 * of_year + 2) / 153;
    let (day, month) = (of_year - (153 * part + 2) / 5 + 1, (part + 2) % 12 + 1);
    let year = year + era * 400 + i64::from(month <= 2);
    format!("{year:04}-{month:02}-{day:02}")
}

impl Shelf {
    pub fn open(file: PathBuf) -> Self {
        let read = match fs::read(&file) {
            Ok(text) => serde_json::from_slice(&text).ok(),
            Err(_) => Some(Self::default()),
        };
        let shelf = read.unwrap_or_else(|| {
            // Someone may still get their songs out of a damaged file.
            let _ = fs::rename(&file, file.with_extension("damaged.json"));
            Self::default()
        });
        Self { file, ..shelf }
    }

    /// Writes a new file and then takes it in place of the old one.
    pub fn save(&self) -> Result<(), String> {
        let problem = |e: &dyn std::fmt::Display| format!("Your library couldn't be saved: {e}");
        let text = serde_json::to_vec(self).map_err(|e| problem(&e))?;
        if let Some(folder) = self.file.parent() {
            fs::create_dir_all(folder).map_err(|e| problem(&e))?;
        }
        let new = self.file.with_extension("new");
        fs::write(&new, text).map_err(|e| problem(&e))?;
        fs::rename(&new, &self.file).map_err(|e| problem(&e))
    }

    /// All of it, for a file that the user keeps.
    pub fn to_value(&self) -> serde_json::Value {
        serde_json::to_value(self).unwrap_or_default()
    }

    /// Takes in what a Kelpline has kept in a file, here or on another device. What is here
    /// already stays as it is. `fits` tells whether a song can be played here. Returns how
    /// many liked songs and how many lists are new.
    pub fn take_in(&mut self, other: Self, fits: impl Fn(&str) -> bool) -> (usize, usize) {
        let new = |here: &[Track], songs: Vec<Track>| -> Vec<Track> {
            let known: HashSet<_> = here.iter().map(|s| s.uri.clone()).collect();
            let fit = songs.into_iter().filter(|s| fits(&s.uri));
            fit.filter(|s| !known.contains(&s.uri)).collect()
        };
        let liked = new(&self.liked, other.liked);
        let mut came = (liked.len(), 0);
        self.liked.extend(liked);
        for list in other.lists {
            if let Some(own) = self.lists.iter_mut().find(|l| l.card.uri == list.card.uri) {
                let songs = new(&own.songs, list.songs);
                own.songs.extend(songs);
                continue;
            }
            came.1 += 1;
            let songs = list.songs.into_iter().filter(|s| fits(&s.uri)).collect();
            self.lists.push(List { songs, ..list });
        }
        for heard in other.heard.into_iter().filter(|h| fits(&h.song.uri)) {
            match self.heard.iter_mut().find(|h| h.song.uri == heard.song.uri) {
                Some(own) => {
                    own.times.extend(heard.times);
                    own.times.sort_unstable_by(|a, b| b.cmp(a));
                    own.times.dedup();
                    own.times.truncate(MOST_TIMES);
                }
                None => self.heard.push(heard),
            }
        }
        let last = |h: &Heard| std::cmp::Reverse(h.times.first().copied());
        self.heard.sort_by_key(last);
        self.heard.truncate(MOST_HEARD);
        came
    }

    pub fn like(&mut self, song: Track, liked: bool) {
        self.liked.retain(|s| s.uri != song.uri);
        if liked {
            self.liked.insert(0, added_today(song));
        }
    }

    pub fn cards(&self) -> Vec<Card> {
        let cover = |list: &List| {
            let mut card = list.card.clone();
            if let Some(first) = list.songs.iter().find(|s| s.image.is_some()) {
                (card.image, card.small) = (first.image.clone(), first.small.clone());
            }
            card
        };
        self.lists.iter().map(cover).collect()
    }

    pub fn songs_in(&self, uri: &str) -> Option<Vec<Track>> {
        let list = self.lists.iter().find(|l| l.card.uri == uri)?;
        Some(list.songs.clone())
    }

    pub fn create(&mut self, name: &str) -> Card {
        let taken = |n: u64| {
            let uri = format!("open:playlist:{n}");
            self.lists.iter().any(|l| l.card.uri == uri)
        };
        let number = (now()..).find(|n| !taken(*n)).unwrap_or_default();
        let card = Card {
            uri: format!("open:playlist:{number}"),
            name: name.to_owned(),
            detail: "On this PC".to_owned(),
            ..Card::default()
        };
        self.keep(card.clone());
        card
    }

    /// Puts a list in the library, unless it is there.
    pub fn keep(&mut self, card: Card) {
        if !self.lists.iter().any(|l| l.card.uri == card.uri) {
            self.lists.insert(
                0,
                List {
                    card,
                    songs: Vec::new(),
                },
            );
        }
    }

    pub fn has(&self, uri: &str) -> bool {
        self.lists.iter().any(|l| l.card.uri == uri)
    }

    pub fn drop_list(&mut self, uri: &str) {
        self.lists.retain(|l| l.card.uri != uri);
    }

    /// Returns whether there is such a list that songs can go in.
    pub fn add(&mut self, uri: &str, songs: Vec<Track>) -> bool {
        let own = id_in(uri, "playlist").is_some() && uri.starts_with("open:");
        let Some(list) = self.lists.iter_mut().find(|l| own && l.card.uri == uri) else {
            return false;
        };
        list.songs.extend(songs.into_iter().map(added_today));
        true
    }

    pub fn take_out(&mut self, uri: &str, song: &str) {
        if let Some(list) = self.lists.iter_mut().find(|l| l.card.uri == uri) {
            list.songs.retain(|s| s.uri != song);
        }
    }

    pub fn hear(&mut self, song: Track, at: u64) {
        let old = self.heard.iter().position(|h| h.song.uri == song.uri);
        let mut times = old.map_or(Vec::new(), |i| self.heard.remove(i).times);
        times.insert(0, at);
        times.truncate(MOST_TIMES);
        self.heard.insert(0, Heard { song, times });
        self.heard.truncate(MOST_HEARD);
    }

    pub fn recent(&self, most: usize) -> Vec<Track> {
        let songs = self.heard.iter().take(most);
        songs.map(|h| h.song.clone()).collect()
    }

    /// How often each song was heard in the last four weeks, the most first.
    fn often(&self, now: u64) -> Vec<(usize, &Track)> {
        let count = |h: &Heard| h.times.iter().filter(|t| *t + MONTH > now).count();
        let mut songs: Vec<_> = self.heard.iter().map(|h| (count(h), &h.song)).collect();
        songs.retain(|(n, _)| *n > 0);
        songs.sort_by_key(|(n, _)| std::cmp::Reverse(*n));
        songs
    }

    pub fn top_songs(&self, now: u64, most: usize) -> Vec<Track> {
        // Something heard once isn't a favourite.
        let songs = self.often(now).into_iter().filter(|(n, _)| *n > 1);
        songs.take(most).map(|(_, s)| s.clone()).collect()
    }

    pub fn top_artists(&self, now: u64, most: usize) -> Vec<Card> {
        let mut artists: Vec<(usize, &Link, &Track)> = Vec::new();
        for (n, song) in self.often(now) {
            let Some(artist) = song.artists.first().filter(|a| a.uri.is_some()) else {
                continue;
            };
            match artists.iter_mut().find(|(_, a, _)| a.uri == artist.uri) {
                Some(known) => known.0 += n,
                None => artists.push((n, artist, song)),
            }
        }
        artists.retain(|(n, ..)| *n > 1);
        artists.sort_by_key(|(n, ..)| std::cmp::Reverse(*n));
        let card = |(_, artist, song): (usize, &Link, &Track)| Card {
            uri: artist.uri.clone().unwrap_or_default(),
            name: artist.name.clone(),
            image: song.image.clone(),
            small: song.small.clone(),
            ..Card::default()
        };
        artists.into_iter().take(most).map(card).collect()
    }

    /// Every song in here, some of them more than once.
    pub fn everything(&self) -> impl Iterator<Item = &Track> {
        let lists = self.lists.iter().flat_map(|l| &l.songs);
        let heard = self.heard.iter().map(|h| &h.song);
        self.liked.iter().chain(lists).chain(heard)
    }

    pub fn find(&self, uri: &str) -> Option<&Track> {
        self.everything().find(|s| s.uri == uri)
    }

    /// The artists of these songs.
    pub fn artists(&self) -> HashSet<String> {
        let artists = self.everything().flat_map(|s| &s.artists);
        artists.filter_map(|a| a.uri.clone()).collect()
    }

    /// Songs that say the most about what someone likes: in turn one that was heard
    /// often, one that was liked and one of the latest.
    pub fn taste(&self, most: usize) -> Vec<Track> {
        let often = self.often(now()).into_iter().map(|(_, s)| s);
        let mut turns: [Box<dyn Iterator<Item = &Track>>; 3] = [
            Box::new(often),
            Box::new(self.liked.iter()),
            Box::new(self.heard.iter().map(|h| &h.song)),
        ];
        let mut picked: Vec<&Track> = Vec::new();
        for _ in 0..most {
            for turn in &mut turns {
                let new =
                    turn.find(|s| !s.artists.is_empty() && !picked.iter().any(|p| p.uri == s.uri));
                picked.extend(new);
            }
        }
        picked.into_iter().take(most).cloned().collect()
    }

    pub fn file(&self) -> &Path {
        &self.file
    }
}

fn added_today(song: Track) -> Track {
    Track {
        added: Some(day_of(now())),
        ..song
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn song(id: &str, artist: &str) -> Track {
        Track {
            uri: format!("spotify:track:{id}"),
            name: id.into(),
            artists: vec![Link {
                name: artist.into(),
                uri: Some(format!("open:artist:{}", artist.len())),
            }],
            playable: true,
            ..Track::default()
        }
    }

    #[test]
    fn what_is_put_on_the_shelf_is_there_the_next_time() {
        let file = std::env::temp_dir().join(format!("kelp-shelf-{}.json", std::process::id()));
        let _ = fs::remove_file(&file);
        let mut shelf = Shelf::open(file.clone());
        shelf.like(song("a", "One"), true);
        shelf.like(song("b", "One"), true);
        shelf.like(song("a", "One"), false);
        let (first, second) = (shelf.create("Mine"), shelf.create("Mine"));
        assert_ne!(first.uri, second.uri);
        assert!(shelf.add(&first.uri, vec![song("c", "Two"), song("d", "Two")]));
        shelf.take_out(&first.uri, "spotify:track:c");
        assert!(!shelf.add("spotify:playlist:x", vec![song("c", "Two")]));
        shelf.save().unwrap();

        let shelf = Shelf::open(file.clone());
        assert_eq!(shelf.liked.len(), 1);
        assert!(
            shelf.liked[0]
                .added
                .as_ref()
                .is_some_and(|d| d.starts_with("20"))
        );
        assert_eq!(shelf.songs_in(&first.uri).unwrap()[0].name, "d");
        assert!(shelf.find("spotify:track:d").is_some());

        fs::write(&file, "{ damaged").unwrap();
        assert!(Shelf::open(file.clone()).liked.is_empty());
        let aside = file.with_extension("damaged.json");
        assert_eq!(fs::read_to_string(&aside).unwrap(), "{ damaged");
        fs::remove_file(aside).unwrap();
    }

    #[test]
    fn what_was_kept_in_a_file_comes_back_beside_what_is_here() {
        let mut old = Shelf::default();
        old.like(song("a", "One"), true);
        old.like(song("b", "One"), true);
        let list = old.create("Mine");
        let mut file = song("c", "Two");
        file.uri = "content://media/7".into();
        old.add(&list.uri, vec![song("a", "One"), file]);
        old.hear(song("a", "One"), 5);
        let kept = || serde_json::from_value::<Shelf>(old.to_value()).unwrap();
        let fits = |uri: &str| !uri.starts_with("content:");

        let mut new = Shelf::default();
        new.like(song("b", "One"), true);
        new.hear(song("b", "One"), 9);
        new.hear(song("a", "One"), 7);
        assert_eq!(new.take_in(kept(), fits), (1, 1));
        let names = |songs: &[Track]| songs.iter().map(|s| s.name.clone()).collect::<Vec<_>>();
        assert_eq!(names(&new.liked), ["b", "a"]);
        assert_eq!(names(&new.songs_in(&list.uri).unwrap()), ["a"]);
        assert_eq!(names(&new.recent(9)), ["b", "a"]);
        assert_eq!(new.heard[1].times, [7, 5]);
        // The same file once more changes nothing.
        assert_eq!(new.take_in(kept(), fits), (0, 0));
        assert_eq!((new.liked.len(), new.heard[1].times.len()), (2, 2));
        // Songs that were taken out here since come back into their list, and no others.
        new.take_out(&list.uri, "spotify:track:a");
        assert_eq!(new.take_in(kept(), |_| true), (0, 0));
        assert_eq!(new.songs_in(&list.uri).unwrap().len(), 2);
    }

    #[test]
    fn favourites_are_what_was_really_heard_often() {
        let mut shelf = Shelf::default();
        let now = 100 * MONTH;
        for (id, artist, at) in [
            ("old", "One", 1),
            ("old", "One", 2),
            ("twice", "Three", now - 50),
            ("once", "Three", now - 40),
            ("twice", "Three", now - 30),
        ] {
            shelf.hear(song(id, artist), at);
        }
        let names = |songs: Vec<Track>| songs.into_iter().map(|s| s.name).collect::<Vec<_>>();
        assert_eq!(names(shelf.recent(9)), ["twice", "once", "old"]);
        assert_eq!(names(shelf.top_songs(now, 9)), ["twice"]);
        let artists = shelf.top_artists(now, 9);
        assert_eq!((artists.len(), artists[0].name.as_str()), (1, "Three"));
    }

    #[test]
    fn days_are_written_as_spotify_writes_them() {
        assert_eq!(day_of(0), "1970-01-01");
        assert_eq!(day_of(1_798_243_200), "2026-12-26");
        assert_eq!(day_of(1_709_164_800), "2024-02-29");
    }
}
