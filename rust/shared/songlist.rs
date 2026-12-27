//! Reads lists of songs that were copied from other sites, and finds out which of
//! Spotify's songs each line means. Nothing here goes online.

use kelp_spotify::api::Track;

/// More lines than this are left out.
pub const MOST_LINES: usize = 500;

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Wanted {
    pub title: String,
    /// Empty when the line didn't tell.
    pub artist: String,
}

impl Wanted {
    pub fn text(&self) -> String {
        match self.artist.is_empty() {
            true => self.title.clone(),
            false => format!("{} - {}", self.artist, self.title),
        }
    }
}

/// Words in brackets that say something about the video and not about the song.
const NOISE: [&str; 16] = [
    "official",
    "video",
    "audio",
    "lyric",
    "visualizer",
    "visualiser",
    "hd",
    "hq",
    "4k",
    "mv",
    "m/v",
    "free download",
    "free dl",
    "out now",
    "premiere",
    "explicit",
];

fn is_noise(inside: &str) -> bool {
    let inside = inside.to_lowercase();
    let edge = |c: char| !c.is_alphanumeric() && c != '/';
    let words: Vec<&str> = inside.split(edge).collect();
    NOISE.iter().any(|noise| match noise.len() {
        // Short ones have to be whole words.
        ..=3 => words.contains(noise),
        _ => inside.contains(noise),
    })
}

/// Drops `(Official Video)` and the like, but keeps `(Somebody's Remix)`.
fn without_noise(line: &str) -> String {
    let mut out = String::new();
    let mut rest = line;
    while let Some(open) = rest.find(['(', '[', '【']) {
        let close = match rest[open..].chars().next() {
            Some('(') => ')',
            Some('[') => ']',
            _ => '】',
        };
        let Some(length) = rest[open..].find(close) else {
            break;
        };
        let end = open + length + close.len_utf8();
        out.push_str(&rest[..open]);
        if !is_noise(&rest[open..end]) {
            out.push_str(&rest[open..end]);
        }
        rest = &rest[end..];
    }
    out.push_str(rest);
    let mut words: Vec<&str> = out.split_whitespace().collect();
    // The same without brackets, such as `Official Music Video` at the end.
    let official = words
        .iter()
        .rposition(|w| w.eq_ignore_ascii_case("official"));
    if let Some(at) = official.filter(|at| *at > 0 && words.len() - at <= 4) {
        let last = words.last().map(|w| w.to_lowercase());
        if matches!(last.as_deref(), Some("video" | "audio" | "visualizer")) {
            words.truncate(at);
        }
    }
    words.join(" ")
}

/// `3:45` or `1:02:33`.
fn is_length(word: &str) -> bool {
    let parts: Vec<&str> = word.split(':').collect();
    (2..=3).contains(&parts.len())
        && parts
            .iter()
            .all(|p| (1..=2).contains(&p.len()) && p.bytes().all(|b| b.is_ascii_digit()))
}

/// Lines that sites put around their songs.
fn is_filler(line: &str) -> bool {
    let low = line.to_lowercase();
    let number = |s: &str| {
        !s.is_empty()
            && s.chars().all(|c| {
                c.is_ascii_digit() || matches!(c, '.' | ',' | 'k' | 'm' | 'b' | '#' | '·' | ' ')
            })
    };
    number(&low)
        || is_length(&low)
        || !line.chars().any(char::is_alphanumeric)
        || low.ends_with(" ago")
        || low.ends_with(" views")
        || low.ends_with(" plays")
        || ["now playing", "play all", "shuffle", "verified", "explicit"].contains(&low.as_str())
}

/// `1. ` or `12) ` in front of a line. A bare number may be part of a title.
fn without_number(line: &str) -> &str {
    let digits = line.len() - line.trim_start_matches(|c: char| c.is_ascii_digit()).len();
    if (1..=3).contains(&digits) {
        for mark in [". ", ") "] {
            if let Some(rest) = line[digits..].strip_prefix(mark) {
                return rest.trim_start();
            }
        }
    }
    line
}

fn wanted_from(line: &str) -> Option<Wanted> {
    let line = without_noise(without_number(line.trim()));
    let mut words: Vec<&str> = line.split(' ').collect();
    if words.len() > 1 && words.last().is_some_and(|w| is_length(w)) {
        words.pop();
    }
    let line = words.join(" ");
    let line = line.trim_matches(|c: char| c.is_whitespace() || matches!(c, '-' | '–' | '—' | '|'));
    if line.is_empty() {
        return None;
    }
    let split = [" - ", " – ", " — ", " ~ ", " · "]
        .iter()
        .find_map(|dash| line.split_once(dash));
    let (artist, title) = split.unwrap_or(("", line));
    Some(Wanted {
        title: title.trim().to_owned(),
        artist: artist.trim().to_owned(),
    })
}

/// Who uploaded a video, as far as that says who the artist is.
fn uploader(line: &str) -> String {
    let name = line.trim();
    let name = name.strip_suffix(" - Topic").unwrap_or(name);
    name.strip_suffix("VEVO").unwrap_or(name).trim().to_owned()
}

/// Songs in text copied from a page that writes each song on several lines, with
/// its length on a line of its own. YouTube has it before the title and the
/// channel, and others have it after them. Works in any language of the page.
fn from_lengths(lines: &[&str]) -> Option<Vec<Wanted>> {
    let marks: Vec<usize> = (0..lines.len()).filter(|i| is_length(lines[*i])).collect();
    let (first, last) = (*marks.first()?, *marks.last()?);
    if marks.len() < 2 {
        return None;
    }
    let solid = |from: usize, to: usize| -> Vec<&str> {
        let lines = lines[from..to].iter().copied();
        lines.filter(|l| !is_filler(l)).collect()
    };
    let between = marks.windows(2).map(|m| solid(m[0] + 1, m[1]));
    let blocks: Vec<Vec<&str>> = if solid(last + 1, lines.len()).len() >= 2 {
        between.chain([solid(last + 1, lines.len())]).collect()
    } else {
        let blocks: Vec<_> = between.collect();
        // The first song may have the page's own heading above it.
        let usual = blocks.iter().map(Vec::len).min().unwrap_or(1);
        let before = solid(0, first);
        let heading = before.len().saturating_sub(usual);
        [before[heading..].to_vec()]
            .into_iter()
            .chain(blocks)
            .collect()
    };
    let songs = blocks.iter().filter_map(|block| {
        let wanted = wanted_from(block.first()?)?;
        Some(by_uploader(wanted, block.get(1).copied().unwrap_or("")))
    });
    Some(songs.collect())
}

/// Songs in text copied from a SoundCloud playlist, where a line with only a
/// number comes before each `uploader · title`.
fn from_numbers(lines: &[&str]) -> Vec<Wanted> {
    let numbered = lines.windows(2).filter(|pair| {
        pair[0]
            .strip_suffix(" ·")
            .is_some_and(|n| n.bytes().all(|b| b.is_ascii_digit()))
    });
    let songs = numbered.filter_map(|pair| {
        let (uploader, title) = pair[1].split_once(" · ")?;
        Some(by_uploader(wanted_from(title)?, uploader))
    });
    songs.collect()
}

fn by_uploader(mut wanted: Wanted, name: &str) -> Wanted {
    if wanted.artist.is_empty() {
        wanted.artist = uploader(name);
    }
    wanted
}

/// Every song in a copied text, each once.
pub fn read(text: &str) -> Vec<Wanted> {
    let lines: Vec<&str> = text
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty())
        .collect();
    let numbered = from_numbers(&lines);
    let songs = if !numbered.is_empty() {
        numbered
    } else if let Some(songs) = from_lengths(&lines) {
        songs
    } else {
        let songs = lines.iter().filter(|l| !is_filler(l));
        songs.filter_map(|l| wanted_from(l)).collect()
    };
    let mut once: Vec<Wanted> = Vec::new();
    for song in songs {
        if once.len() < MOST_LINES && !once.contains(&song) {
            once.push(song);
        }
    }
    once
}

/// Plain words, without the ones that are written in many ways.
fn words(text: &str) -> Vec<String> {
    let text = text.to_lowercase().replace(['\'', '’'], "");
    text.split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .filter(|w| !["feat", "ft", "featuring", "and", "x", "the", "with"].contains(w))
        .map(str::to_owned)
        .collect()
}

/// Words that make it another version of the song.
const VERSIONS: [&str; 12] = [
    "remix",
    "live",
    "acoustic",
    "instrumental",
    "slowed",
    "sped",
    "nightcore",
    "cover",
    "edit",
    "karaoke",
    "demo",
    "mashup",
];

/// How much of what was asked for is in this song, from 0 to 1, and whether it is
/// surely the same one.
fn likeness(wanted: &Wanted, song: &Track) -> (f32, bool) {
    let asked = words(&wanted.text());
    let name = words(&song.name);
    let all = words(&format!("{} {}", song.name, song.artist_names()));
    let part = |some: &[String], of: &[String]| {
        let shared = some.iter().filter(|w| of.contains(w)).count();
        shared as f32 / some.len().max(1) as f32
    };
    let (covered, named) = (part(&asked, &all), part(&name, &asked));
    let same_version = VERSIONS.iter().all(|v| {
        let has = |list: &[String]| list.iter().any(|w| w == v);
        has(&asked) == has(&name)
    });
    // Without an artist, any song of that name would do, so that is never sure.
    let sure = covered >= 0.8 && named >= 0.6 && same_version && !wanted.artist.is_empty();
    let score = covered * 0.6 + named * 0.4 - if same_version { 0.0 } else { 0.2 };
    (score, sure)
}

/// The song that fits best, and whether it is surely the right one.
pub fn choose(wanted: &Wanted, songs: Vec<Track>) -> Option<(Track, bool)> {
    let mut best: Option<(Track, f32, bool)> = None;
    for song in songs.into_iter().filter(|s| s.playable) {
        let (score, sure) = likeness(wanted, &song);
        if best.as_ref().is_none_or(|(_, top, _)| score > *top) {
            best = Some((song, score, sure));
        }
    }
    best.filter(|(_, score, _)| *score >= 0.4)
        .map(|(song, _, sure)| (song, sure))
}

#[cfg(test)]
mod tests {
    use super::*;
    use kelp_spotify::api::Link;

    fn song(artist: &str, title: &str) -> Track {
        Track {
            uri: format!("spotify:track:{}", title.len()),
            name: title.into(),
            artists: vec![Link {
                name: artist.into(),
                uri: None,
            }],
            album: None,
            duration_ms: 1000,
            explicit: false,
            image: None,
            small: None,
            playable: true,
            disc: 1,
            number: 1,
            added: None,
        }
    }

    fn wanted(artist: &str, title: &str) -> Wanted {
        Wanted {
            title: title.into(),
            artist: artist.into(),
        }
    }

    #[test]
    fn plain_lists_are_read_line_by_line() {
        let text = "1. One - First Song (Official Video)\r\n\n\
                    2) Two – Second [Lyrics] 3:45\n\
                    99 Red Kites\n\
                    3:12\n\
                    One - First Song\n\
                    One - Third (Two Remix) [HD]";
        assert_eq!(
            read(text),
            [
                wanted("One", "First Song"),
                wanted("Two", "Second"),
                wanted("", "99 Red Kites"),
                wanted("One", "Third (Two Remix)"),
            ]
        );
        assert!(read("  \n 3:12 \n • \n").is_empty());
    }

    #[test]
    fn titles_keep_what_belongs_to_them() {
        assert_eq!(without_noise("Shd (Shades)"), "Shd (Shades)");
        assert_eq!(without_noise("Song (HD) (Live)"), "Song (Live)");
        assert_eq!(without_noise("Open (bracket"), "Open (bracket");
        assert_eq!(without_noise("【MV】 Song"), "Song");
        assert_eq!(without_noise("Song Official Lyric Video"), "Song");
        assert_eq!(without_noise("Official Girl"), "Official Girl");
    }

    // These have the lines that the real pages gave in December 2026.
    #[test]
    fn a_copied_youtube_playlist_gives_titles_and_channels() {
        let text = "Play all\nMy mix\n\nby Me\n•\n3 videos\n•\n1,045,686 views\nPlay all\n\n\n\
                    3:55\nOne - First (Official Video)\nSome Uploads\n792M\n3y ago\n\n\n\
                    10:50\nNow playing\nSecond Official Music Video\nTwo - Topic\n32M\n3y ago\n\n\
                    3:01\nThird Song\nThreeVEVO\n9.1M\nacum 3 ani";
        let expected = [
            wanted("One", "First"),
            wanted("Two", "Second"),
            wanted("Three", "Third Song"),
        ];
        assert_eq!(read(text), expected);
    }

    #[test]
    fn a_copied_soundcloud_playlist_gives_the_named_artist_or_the_uploader() {
        let text = "Buzzing\n50\nTRACKS\n3:31:46\n37.3K\n\n1 ·\nOne · First\n 16.3K\n\
                    2 ·\nTwo, Three · Four - Second ( TWO x THREE REMIX ) [FREE DL EXTENDED]\n 1,228\n";
        let expected = [
            wanted("One", "First"),
            wanted("Four", "Second ( TWO x THREE REMIX )"),
        ];
        assert_eq!(read(text), expected);
    }

    #[test]
    fn lists_with_the_length_at_the_end_are_read_too() {
        let text = "My list\n1\nFirst\nOne\nAlbum A\n3:20\n2\nSecond\nTwo\nAlbum B\n4:01\n";
        let expected = [wanted("One", "First"), wanted("Two", "Second")];
        assert_eq!(read(text), expected);
    }

    #[test]
    fn the_best_match_wins_and_doubts_are_kept() {
        let asked = wanted("One", "First Song");
        let songs = vec![
            song("Other", "Something"),
            song("One", "First Song - Live"),
            song("One", "First Song"),
        ];
        let (found, sure) = choose(&asked, songs).unwrap();
        assert!(sure && found.name == "First Song");
        // Only another version exists.
        let (_, sure) = choose(&asked, vec![song("One", "First Song (Two Remix)")]).unwrap();
        assert!(!sure);
        assert!(choose(&asked, vec![song("Other", "Something")]).is_none());
        // Many songs can have the same name.
        let (_, sure) = choose(&wanted("", "First Song"), vec![song("One", "First Song")]).unwrap();
        assert!(!sure);
    }
}
