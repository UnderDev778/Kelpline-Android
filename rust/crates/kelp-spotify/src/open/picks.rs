//! What someone without a key may like: what is popular where they are, and the songs
//! that other people play together with what they heard or liked. The last answer is kept
//! in a file, so the home page is never empty while the next one is on its way.

use std::{collections::HashSet, fs, path::PathBuf};

use serde::{Deserialize, Serialize, de::DeserializeOwned};

use super::{
    ApiError, BRAINZ, Item, Named, Open, artists_in, base, guests_in, lock, names_in, offline,
    plain_name, shelf, sized,
};
use crate::api::{Card, Track};

/// The country whose charts and shop have the most.
const ELSEWHERE: &str = "us";
const CHARTS: &str = "https://rss.applemarketingtools.com";
/// How old the picks may get, in seconds. The charts change once a day.
const OLD: u64 = 6 * 60 * 60;
/// How many songs the picks are made from, and how many are picked.
const MOST_SEEDS: usize = 12;
const MOST_PICKS: usize = 30;
/// With fewer than this, other songs of the same artists are added.
const FEW: usize = 14;
/// New songs aren't always known on Spotify yet. With fewer than this, those from the
/// chart of the United States are added.
const FEW_POPULAR: usize = 12;
/// Nobody wants a whole page of one artist.
const MOST_OF_ONE: usize = 2;
/// How ListenBrainz tells which songs belong together: people played them in one go.
const TOGETHER: &str =
    "session_based_days_7500_session_300_contribution_5_threshold_15_limit_50_skip_30";

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Picks {
    /// When these were found, in seconds since 1970.
    at: u64,
    country: String,
    pub for_you: Vec<Track>,
    pub popular: Vec<Track>,
    pub albums: Vec<Card>,
    pub artists: Vec<Card>,
}

#[derive(Serialize)]
struct Wanted {
    artist_credit_name: String,
    recording_name: String,
}

#[derive(Deserialize)]
struct Recording {
    recording_mbid: Option<String>,
}

#[derive(Clone, Debug, Default, Deserialize)]
struct Alike {
    #[serde(default)]
    recording_name: Option<String>,
    #[serde(default)]
    artist_credit_name: Option<String>,
    #[serde(default)]
    release_name: Option<String>,
    #[serde(default)]
    reference_mbid: Option<String>,
}

#[derive(Deserialize)]
struct AtApple {
    #[serde(default)]
    apple_music_track_ids: Vec<String>,
}

#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct Listed {
    id: String,
    name: String,
    artist_name: String,
    release_date: String,
    artwork_url100: Option<String>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct Feed {
    results: Vec<Listed>,
}

#[derive(Deserialize)]
struct Chart {
    feed: Feed,
}

/// Two letters for a country, as the charts want them.
fn country_of(name: &str) -> String {
    let fits = name.len() == 2 && name.bytes().all(|b| b.is_ascii_alphabetic());
    if fits {
        name.to_lowercase()
    } else {
        ELSEWHERE.to_owned()
    }
}

/// The same song by the same artist, however its guests are written.
fn key_of(artist: &str, title: &str) -> String {
    let artist = names_in(artist).into_iter().next().unwrap_or_default();
    format!("{artist}\n{}", guests_in(title).0).to_lowercase()
}

fn key(song: &Track) -> String {
    let artist = song.artists.first().map_or("", |a| a.name.as_str());
    key_of(artist, &song.name)
}

/// Takes one song for each of the seeds in turn, so that no single one decides
/// everything, and leaves out what is known already.
fn mix(alike: Vec<Alike>, seeds: &[String], known: &HashSet<String>, most: usize) -> Vec<Named> {
    let mut of: Vec<Vec<Alike>> = seeds.iter().map(|_| Vec::new()).collect();
    for song in alike {
        let seed = seeds
            .iter()
            .position(|s| Some(s) == song.reference_mbid.as_ref());
        of[seed.unwrap_or(0)].push(song);
    }
    let longest = of.iter().map(Vec::len).max().unwrap_or(0);
    let (mut picked, mut taken) = (Vec::new(), known.clone());
    let mut artists: Vec<String> = Vec::new();
    for turn in 0..longest {
        for song in of.iter().filter_map(|songs| songs.get(turn)) {
            let (Some(artist), Some(title)) = (&song.artist_credit_name, &song.recording_name)
            else {
                continue;
            };
            let by = names_in(artist).into_iter().next().unwrap_or_default();
            let often = artists.iter().filter(|a| **a == by).count() >= MOST_OF_ONE;
            if picked.len() >= most || often || !taken.insert(key_of(artist, title)) {
                continue;
            }
            artists.push(by);
            picked.push(Named {
                artist_name: artist.clone(),
                release_name: song.release_name.clone().unwrap_or_default(),
                track_name: title.clone(),
            });
        }
    }
    picked
}

impl Open {
    fn picks_file(&self) -> PathBuf {
        lock(&self.shelf).file().with_file_name("picks.json")
    }

    /// The picks of last time, and whether it is time for new ones.
    pub fn kept_picks(&self) -> (Picks, bool) {
        let read = fs::read(self.picks_file()).ok();
        let picks: Picks = read
            .and_then(|text| serde_json::from_slice(&text).ok())
            .unwrap_or_default();
        self.remember(&picks.popular);
        self.remember(&picks.for_you);
        let old = picks.at + OLD < shelf::now();
        let missing = picks.for_you.is_empty() && !lock(&self.shelf).taste(1).is_empty();
        let renew = old || missing || picks.popular.is_empty();
        (picks, renew)
    }

    /// Finds new ones for someone in this country. What is popular comes first and is
    /// told to `first`, as the rest takes a little longer.
    pub fn new_picks(&self, country: &str, first: impl FnOnce(&Picks)) -> Result<Picks, ApiError> {
        let country = country_of(country);
        lock(&self.country).clone_from(&country);
        let (mut popular, mut items) = self.popular(&country)?;
        popular.retain(|s| s.playable);
        if popular.len() < FEW_POPULAR && country != ELSEWHERE {
            let (songs, more) = self.popular(ELSEWHERE)?;
            let known: Vec<String> = popular.iter().map(|s| s.uri.clone()).collect();
            let new = songs.into_iter().filter(|s| s.playable);
            popular.extend(new.filter(|s| !known.contains(&s.uri)));
            items.extend(more);
        }
        let mut picks = Picks {
            at: shelf::now(),
            popular,
            // These do without, if need be.
            albums: self.popular_albums(&country).unwrap_or_default(),
            artists: artists_in(&items),
            for_you: Vec::new(),
            country,
        };
        first(&picks);
        if let Ok((songs, items)) = self.for_you()
            && !songs.is_empty()
        {
            let known = lock(&self.shelf).artists();
            let mut artists = artists_in(&items);
            artists.retain(|a| !known.contains(&a.uri));
            if artists.len() >= 3 {
                picks.artists = artists;
            }
            picks.for_you = songs;
        }
        // Next time it is asked again if this couldn't be written.
        if let Ok(text) = serde_json::to_vec(&picks) {
            let _ = fs::write(self.picks_file(), text);
        }
        Ok(picks)
    }

    /// One of the charts of a country. Not every country has any.
    fn chart(&self, country: &str, what: &str) -> Result<Vec<Listed>, ApiError> {
        let site = base(CHARTS, "charts");
        let address = format!("{site}/api/v2/{country}/music/most-played/25/{what}.json");
        let mut reply = self.agent.get(&address).call().map_err(|e| offline(&e))?;
        let text = reply.body_mut().with_config().limit(1024 * 1024);
        let text = text.read_to_string().map_err(|e| offline(&e))?;
        let chart = serde_json::from_str::<Chart>(&text);
        Ok(chart.map(|c| c.feed.results).unwrap_or_default())
    }

    fn popular(&self, country: &str) -> Result<(Vec<Track>, Vec<Item>), ApiError> {
        let listed = self.chart(country, "songs")?;
        if listed.is_empty() {
            return Ok(Default::default());
        }
        let ids: Vec<&str> = listed.iter().map(|l| l.id.as_str()).collect();
        let found = self.apple("lookup", &[("id", &ids.join(",")), ("country", country)])?;
        // In the order of the chart.
        let place = |item: &Item| ids.iter().position(|id| *id == item.track_id.to_string());
        let mut items = found;
        items.retain(|i| i.wrapper_type == "track");
        items.sort_by_key(|i| place(i).unwrap_or(usize::MAX));
        Ok((self.songs(&items)?, items))
    }

    fn popular_albums(&self, country: &str) -> Result<Vec<Card>, ApiError> {
        let mut listed = self.chart(country, "albums")?;
        if listed.is_empty() {
            listed = self.chart(ELSEWHERE, "albums")?;
        }
        let card = |album: Listed| {
            let art = album.artwork_url100.as_deref();
            Card {
                uri: format!("open:album:{}", album.id),
                name: plain_name(&album.name).to_owned(),
                detail: album.artist_name.clone(),
                year: album.release_date.chars().take(4).collect(),
                image: art.map(|a| sized(a, 300)),
                small: art.map(|a| sized(a, 60)),
            }
        };
        Ok(listed.into_iter().map(card).take(16).collect())
    }

    /// Songs that go with what was liked and heard. None at all for someone new.
    fn for_you(&self) -> Result<(Vec<Track>, Vec<Item>), ApiError> {
        let (seeds, known) = {
            let shelf = lock(&self.shelf);
            let known = shelf.everything().map(key).collect::<HashSet<_>>();
            (shelf.taste(MOST_SEEDS), known)
        };
        if seeds.is_empty() {
            return Ok(Default::default());
        }
        // Without the others, a fault here still leaves the artists' own songs.
        let named = self.together(&seeds, &known).unwrap_or_default();
        let mut items = match named.is_empty() {
            true => Vec::new(),
            false => self.at_apple(&named).unwrap_or_default(),
        };
        if items.len() < FEW {
            items.extend(self.more_of(&seeds, &known));
        }
        let mut seen = known;
        items.retain(|i| seen.insert(key_of(&i.artist_name, &i.track_name)));
        let mut songs = self.songs(&items)?;
        let playable: Vec<bool> = songs.iter().map(|s| s.playable).collect();
        let mut at = playable.iter();
        items.retain(|_| at.next().copied().unwrap_or(false));
        songs.retain(|s| s.playable);
        Ok((songs, items))
    }

    fn brainz<T: DeserializeOwned>(
        &self,
        what: &str,
        ask: &impl Serialize,
    ) -> Result<Vec<T>, ApiError> {
        let address = format!("{}/{what}/json", base(BRAINZ, "brainz"));
        let asked = serde_json::to_string(ask).unwrap_or_default();
        let request = self.agent.post(&address);
        let request = request.header("Content-Type", "application/json");
        let mut reply = request.send(asked).map_err(|e| offline(&e))?;
        let text = reply.body_mut().with_config().limit(4 * 1024 * 1024);
        let text = text.read_to_string().map_err(|e| offline(&e))?;
        serde_json::from_str(&text).map_err(|_| ApiError::Session(super::NO_MATCHES.to_owned()))
    }

    fn together(&self, seeds: &[Track], known: &HashSet<String>) -> Result<Vec<Named>, ApiError> {
        let wanted = seeds.iter().map(|song| Wanted {
            artist_credit_name: song.artists.first().map_or(String::new(), |a| {
                names_in(&a.name).into_iter().next().unwrap_or_default()
            }),
            recording_name: guests_in(&song.name).0,
        });
        let wanted: Vec<Wanted> = wanted.collect();
        let found: Vec<Recording> = self.brainz("acr-lookup", &wanted)?;
        let ids: Vec<String> = found.into_iter().filter_map(|r| r.recording_mbid).collect();
        if ids.is_empty() {
            return Ok(Vec::new());
        }
        let ask = serde_json::json!([{"recording_mbids": ids, "algorithm": TOGETHER}]);
        let alike: Vec<Alike> = self.brainz("similar-recordings", &ask)?;
        Ok(mix(alike, &ids, known, MOST_PICKS))
    }

    /// The same songs with their covers.
    fn at_apple(&self, named: &[Named]) -> Result<Vec<Item>, ApiError> {
        let found: Vec<AtApple> = self.brainz("apple-music-id-from-metadata", &named)?;
        let ids = found.into_iter();
        let ids = ids.filter_map(|a| a.apple_music_track_ids.into_iter().next());
        let ids = ids.collect::<Vec<_>>().join(",");
        if ids.is_empty() {
            return Ok(Vec::new());
        }
        let mut items = self.apple("lookup", &[("id", &ids)])?;
        items.retain(|i| i.wrapper_type == "track");
        Ok(items)
    }

    /// Other songs of the artists, for music that few people elsewhere listen to.
    fn more_of(&self, seeds: &[Track], known: &HashSet<String>) -> Vec<Item> {
        let mut artists: Vec<&str> = Vec::new();
        for uri in seeds
            .iter()
            .filter_map(|s| s.artists.first()?.uri.as_deref())
        {
            if !artists.contains(&uri) {
                artists.push(uri);
            }
        }
        let mut of: Vec<_> = artists
            .into_iter()
            .take(3)
            .filter_map(|uri| {
                let id = crate::api::id_in(uri, "artist")?;
                let mut items = self.lookup(id, "song", "30").ok()?;
                items.retain(|i| {
                    let new = !known.contains(&key_of(&i.artist_name, &i.track_name));
                    i.wrapper_type == "track" && new
                });
                Some(items.into_iter())
            })
            .collect();
        let turns =
            (0..8).flat_map(|_| of.iter_mut().filter_map(Iterator::next).collect::<Vec<_>>());
        turns.collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn alike(seed: &str, artist: &str, title: &str) -> Alike {
        Alike {
            recording_name: Some(title.to_owned()),
            artist_credit_name: Some(artist.to_owned()),
            release_name: None,
            reference_mbid: Some(seed.to_owned()),
        }
    }

    #[test]
    fn every_seed_gets_its_turn_and_nothing_known_comes_back() {
        let seeds = ["a".to_owned(), "b".to_owned()];
        let songs = vec![
            alike("a", "One", "1"),
            alike("a", "One", "2"),
            alike("a", "One", "3"),
            alike("a", "Two", "4"),
            alike("b", "Three & Four", "Known (feat. Five)"),
            alike("b", "Six", "5"),
        ];
        let known = HashSet::from([key_of("Three", "KNOWN")]);
        let names = |most| {
            let picked = mix(songs.clone(), &seeds, &known, most).into_iter();
            picked.map(|n| n.track_name).collect::<Vec<_>>()
        };
        assert_eq!(names(9), ["1", "2", "5", "4"]);
        assert_eq!(names(2), ["1", "2"]);
        assert!(mix(Vec::new(), &[], &known, 9).is_empty());
    }

    #[test]
    fn countries_are_two_letters() {
        assert_eq!(country_of("RO"), "ro");
        assert_eq!(country_of("../x"), "us");
        assert_eq!(country_of(""), "us");
    }

    #[test]
    fn picks_survive_a_restart() {
        let picks = Picks {
            at: 5,
            popular: vec![Track::default()],
            ..Picks::default()
        };
        let text = serde_json::to_vec(&picks).unwrap();
        assert_eq!(serde_json::from_slice::<Picks>(&text).unwrap(), picks);
    }
}
