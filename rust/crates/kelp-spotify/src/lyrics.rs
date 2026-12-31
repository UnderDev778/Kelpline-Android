//! Lyrics with the time of every line, and mostly of every word, from LRCLIB, an open
//! collection that needs no key. Spotify has none for apps. Calls here block.

use std::{ops::Range, sync::LazyLock, thread, time::Duration};

use serde::Deserialize;

const LRCLIB: &str = "https://lrclib.net";
/// How much longer or shorter another recording may be to fit this one, in seconds.
const CLOSE: f64 = 4.0;
/// Two entries mean the same moment if they are this close, in milliseconds.
const SAME: u64 = 450;
/// How much of their times two entries have to share to agree.
const AGREE: f64 = 0.6;
/// Lines are timed by hand, which is mostly a little late.
const LATE: u64 = 200;
/// How far the measured time of a line may be from the one by hand.
const APART: u64 = 1800;
/// The part of the lines that has to be found among the measured words.
const ENOUGH: f64 = 0.6;
/// How long a word takes at least, and how long a line can be sung at most.
const SHORTEST: u64 = 90;
const LONGEST: u64 = 9000;

/// One word, with the space after it.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Word {
    /// Where it is in the text of its line.
    pub at: Range<usize>,
    pub from_ms: u64,
    pub to_ms: u64,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Line {
    pub at_ms: u64,
    /// Empty while nobody sings.
    pub text: String,
    /// Together they are the whole text.
    pub words: Vec<Word>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Lyrics {
    Timed(Vec<Line>),
    /// Nobody has added the times yet.
    Plain(Vec<String>),
    Instrumental,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct Entry {
    id: u64,
    duration: f64,
    instrumental: bool,
    has_word_sync: bool,
    plain_lyrics: Option<String>,
    synced_lyrics: Option<String>,
    /// The same with the times of the words, in YAML.
    lyricsfile: Option<String>,
}

static AGENT: LazyLock<ureq::Agent> = LazyLock::new(|| {
    ureq::Agent::config_builder()
        .timeout_global(Some(Duration::from_secs(15)))
        .http_status_as_error(false)
        .user_agent("Kelpline")
        .build()
        .into()
});

fn base() -> String {
    #[cfg(feature = "screen-check")]
    if let Ok(site) = std::env::var("KELPLINE_CHECK_LYRICS") {
        return site;
    }
    LRCLIB.to_owned()
}

/// The words that came with a song of the user's own: with times, as in `.lrc` files, or
/// without. Some have a time before each word as well, like `<00:12.30>word`.
pub fn from_text(text: &str) -> Option<Lyrics> {
    let mut lines = read(text);
    if lines.iter().any(|line| !line.text.is_empty()) {
        let next: Vec<u64> = lines.iter().skip(1).map(|line| line.at_ms).collect();
        for (i, line) in lines.iter_mut().enumerate() {
            split_words(line, next.get(i).copied());
        }
        lines.sort_by_key(|line| line.at_ms);
        guess_words(&mut lines);
        return Some(Lyrics::Timed(lines));
    }
    let lines: Vec<String> = text.lines().map(|line| line.trim().to_owned()).collect();
    let any = lines.iter().any(|line| !line.is_empty());
    any.then_some(Lyrics::Plain(lines))
}

/// Takes the times of the words out of a line that has some.
fn split_words(line: &mut Line, next: Option<u64>) {
    if !line.text.contains('<') {
        return;
    }
    let (mut text, mut words) = (String::new(), Vec::<Word>::new());
    for (i, part) in line.text.split('<').enumerate() {
        let timed = part.split_once('>');
        let timed = timed.and_then(|(time, rest)| Some((time_of(time)?, rest)));
        let Some((from_ms, rest)) = timed else {
            // A sign that is only a part of the words.
            if i > 0 {
                text.push('<');
            }
            text.push_str(part);
            continue;
        };
        if let Some(before) = words.last_mut() {
            (before.at.end, before.to_ms) = (text.len(), from_ms.max(before.from_ms));
        }
        words.push(Word {
            at: text.len()..text.len(),
            from_ms,
            to_ms: from_ms,
        });
        text.push_str(rest);
    }
    let whole = text.trim_end().len();
    text.truncate(whole);
    if let Some(last) = words.last_mut() {
        last.at.end = whole;
        last.to_ms = next
            .unwrap_or(last.from_ms + 600)
            .clamp(last.from_ms, last.from_ms + LONGEST);
    }
    // The time after the last word only says when that ends.
    words.retain(|word| word.at.start < whole);
    if let Some(first) = words.first_mut() {
        first.at.start = 0;
        // A chorus that is written once with several times has the words of the first one.
        if first.from_ms.abs_diff(line.at_ms) > APART {
            words.clear();
        } else {
            line.at_ms = line.at_ms.min(first.from_ms);
        }
    }
    if let Some(last) = words.last_mut() {
        last.at.end = whole;
    }
    (line.text, line.words) = (text, words);
}

/// `Ok(None)` when nobody has written them down.
pub fn find(
    artist: &str,
    title: &str,
    album: &str,
    length: Duration,
) -> Result<Option<Lyrics>, String> {
    let seconds = length.as_secs_f64();
    let whole = seconds.round().to_string();
    let first = artist.split([',', '&']).next().unwrap_or(artist).trim();
    let exact = [
        ("artist_name", artist),
        ("track_name", title),
        ("album_name", album),
        ("duration", &whole),
    ];
    let wide = [("artist_name", first), ("track_name", title)];
    // Anyone can add lyrics, so the entry with the right name can still have the times of
    // another version. All of them are looked at.
    let (one, many) = thread::scope(|scope| {
        let one = scope.spawn(|| ask("get", &exact));
        let many = ask("search", &wide);
        (one.join().unwrap_or(Ok(None)), many)
    });
    let one = one?.and_then(|text| serde_json::from_str::<Entry>(&text).ok());
    let mut found: Vec<Entry> = many?
        .and_then(|text| serde_json::from_str(&text).ok())
        .unwrap_or_default();
    if let Some(one) = one.filter(|one| !found.iter().any(|entry| entry.id == one.id)) {
        found.push(one);
    }
    let best = best(found, seconds);
    if matches!(best, Some(Lyrics::Timed(_) | Lyrics::Instrumental)) {
        return Ok(best);
    }
    // Perhaps without the guests in the title.
    let bare = title.split(['(', '[']).next().unwrap_or(title).trim();
    if bare == title || bare.is_empty() {
        return Ok(best);
    }
    let Some(text) = ask("search", &[("artist_name", first), ("track_name", bare)])? else {
        return Ok(best);
    };
    let found: Vec<Entry> = serde_json::from_str(&text).unwrap_or_default();
    Ok(self::best(found, seconds).or(best))
}

/// The one that fits this recording. Of those with times it is one that most others agree
/// with, if possible with the times of the words.
fn best(found: Vec<Entry>, seconds: f64) -> Option<Lyrics> {
    let off = |entry: &Entry| (entry.duration - seconds).abs();
    let mut fits: Vec<Entry> = found.into_iter().filter(|e| off(e) <= CLOSE).collect();
    fits.sort_by(|a, b| off(a).total_cmp(&off(b)));
    let timed: Vec<(&Entry, Vec<u64>)> = fits
        .iter()
        .filter(|e| !e.instrumental)
        .map(|e| (e, starts(e)))
        .filter(|(_, times)| !times.is_empty())
        .collect();
    let agrees = |a: usize, b: usize| agreement(&timed[a].1, &timed[b].1) >= AGREE;
    let votes = |a: usize| (0..timed.len()).filter(|b| agrees(a, *b)).count();
    // The first of several is the closest in length.
    let leader = (0..timed.len()).rev().max_by_key(|a| votes(*a));
    if let Some(leader) = leader {
        let mut with_words: Vec<usize> = (0..timed.len())
            .filter(|a| timed[*a].0.has_word_sync && agrees(leader, *a))
            .collect();
        with_words.sort_by_key(|a| std::cmp::Reverse(votes(*a)));
        let measured = with_words
            .into_iter()
            .find_map(|a| measured_lines(timed[a].0));
        return Some(Lyrics::Timed(
            measured.unwrap_or_else(|| lines_by_hand(timed[leader].0)),
        ));
    }
    fits.into_iter().find_map(|entry| {
        if entry.instrumental {
            return Some(Lyrics::Instrumental);
        }
        let plain = entry.plain_lyrics?;
        let lines: Vec<String> = plain.lines().map(|l| l.trim().to_owned()).collect();
        let any = lines.iter().any(|l| !l.is_empty());
        any.then_some(Lyrics::Plain(lines))
    })
}

/// When something is sung.
fn starts(entry: &Entry) -> Vec<u64> {
    let lines = entry.synced_lyrics.as_deref().map(read).unwrap_or_default();
    let sung = lines.into_iter().filter(|line| !line.text.is_empty());
    sung.map(|line| line.at_ms).collect()
}

/// How much of the times two entries share, from 0 to 1.
fn agreement(a: &[u64], b: &[u64]) -> f64 {
    let in_other = |a: &[u64], b: &[u64]| {
        let near = |time: &u64| {
            let after = b.partition_point(|other| other < time);
            let around = b[after.saturating_sub(1)..].iter().take(2);
            around
                .into_iter()
                .any(|other| other.abs_diff(*time) <= SAME)
        };
        a.iter().filter(|time| near(time)).count() as f64 / a.len().max(1) as f64
    };
    in_other(a, b).min(in_other(b, a))
}

fn ask(what: &str, query: &[(&str, &str)]) -> Result<Option<String>, String> {
    let offline =
        |_: ureq::Error| "The words can't be loaded. Check your internet connection.".to_owned();
    let mut request = AGENT.get(format!("{}/api/{what}", base()));
    for (name, value) in query {
        request = request.query(name, value);
    }
    let mut reply = request.call().map_err(offline)?;
    match reply.status().as_u16() {
        200 => {}
        404 => return Ok(None),
        other => return Err(format!("The lyrics can't be loaded just now ({other}).")),
    }
    let text = reply.body_mut().with_config().limit(8 * 1024 * 1024);
    text.read_to_string().map(Some).map_err(offline)
}

/// The lines as someone has timed them.
fn lines_by_hand(entry: &Entry) -> Vec<Line> {
    let mut lines = entry.synced_lyrics.as_deref().map(read).unwrap_or_default();
    for line in &mut lines {
        line.at_ms = line.at_ms.saturating_sub(LATE);
    }
    guess_words(&mut lines);
    lines
}

/// The letters of a text that count when two are compared, with their places in it.
fn letters_of(text: &str) -> impl Iterator<Item = (usize, char)> {
    let letters = text.char_indices().filter(|(_, c)| c.is_alphanumeric());
    letters.flat_map(|(at, c)| c.to_lowercase().map(move |c| (at, c)))
}

/// The lines with the measured times of their words. The measured text can have its breaks
/// in other places, so each line is looked for by its letters, near its time by hand.
/// `None` when too few are there, as when the times are those of another version.
fn measured_lines(entry: &Entry) -> Option<Vec<Line>> {
    let mut lines = entry.synced_lyrics.as_deref().map(read).unwrap_or_default();
    let words = read_words(entry.lyricsfile.as_deref()?);
    let all: Vec<(char, usize)> = words
        .iter()
        .enumerate()
        .flat_map(|(i, word)| letters_of(&word.text).map(move |(_, c)| (c, i)))
        .collect();
    let (mut from, mut sung) = (0, 0);
    let mut late: Vec<i64> = Vec::new();
    for line in lines.iter_mut().filter(|line| !line.text.is_empty()) {
        let letters: Vec<(usize, char)> = letters_of(&line.text).collect();
        if letters.is_empty() {
            continue;
        }
        sung += 1;
        let found = (from..all.len().saturating_sub(letters.len() - 1))
            .take_while(|start| words[all[*start].1].from_ms <= line.at_ms + APART)
            .find(|start| {
                let here = all[*start..].iter().map(|(c, _)| c);
                let near = words[all[*start].1].from_ms + APART >= line.at_ms;
                near && letters
                    .iter()
                    .map(|(_, c)| c)
                    .zip(here)
                    .all(|(a, b)| a == b)
            });
        let Some(start) = found else { continue };
        from = start + letters.len();
        let mut parts: Vec<Word> = Vec::new();
        let mut last = None;
        for ((at, _), (_, word)) in letters.iter().zip(&all[start..]) {
            if last.replace(word) == Some(word) {
                continue;
            }
            // What is in between, such as a space, belongs to the word before.
            let at = if parts.is_empty() { 0 } else { *at };
            if let Some(before) = parts.last_mut() {
                before.at.end = at;
            }
            parts.push(Word {
                at: at..line.text.len(),
                from_ms: words[*word].from_ms,
                to_ms: words[*word].to_ms,
            });
        }
        late.push(line.at_ms as i64 - parts[0].from_ms as i64);
        line.at_ms = parts[0].from_ms;
        line.words = parts;
    }
    if (late.len() as f64) < ENOUGH * f64::from(sung) || late.is_empty() {
        return None;
    }
    // The others were timed by the same hand.
    late.sort_unstable();
    let usual = late[late.len() / 2];
    let mut earliest = 0;
    for line in &mut lines {
        if line.words.is_empty() {
            line.at_ms = line.at_ms.saturating_add_signed(-usual).max(earliest);
        }
        earliest = line.words.last().map_or(line.at_ms, |word| word.to_ms);
    }
    lines.sort_by_key(|line| line.at_ms);
    guess_words(&mut lines);
    Some(lines)
}

/// Lines such as `[01:02.34] Words`. One can have several times, for a chorus.
fn read(text: &str) -> Vec<Line> {
    let mut lines = Vec::new();
    for line in text.lines() {
        let (mut rest, mut times) = (line.trim(), Vec::new());
        while let Some((time, after)) = rest.strip_prefix('[').and_then(|l| l.split_once(']')) {
            // Others hold the artist or who wrote it down.
            let Some(at) = time_of(time) else { break };
            times.push(at);
            rest = after.trim();
        }
        lines.extend(times.into_iter().map(|at_ms| Line {
            at_ms,
            text: rest.to_owned(),
            words: Vec::new(),
        }));
    }
    lines.sort_by_key(|line| line.at_ms);
    lines
}

fn time_of(text: &str) -> Option<u64> {
    let (minutes, seconds) = text.split_once(':')?;
    let seconds: f64 = seconds.parse().ok().filter(|s| (0.0..60.0).contains(s))?;
    let minutes: u64 = minutes.parse().ok()?;
    Some(minutes * 60_000 + (seconds * 1000.0).round() as u64)
}

/// A word whose time was measured.
#[derive(Debug, Default, PartialEq)]
struct Measured {
    text: String,
    from_ms: u64,
    to_ms: u64,
}

/// The words of a "lyricsfile" that have times. It is YAML, but always written in the same
/// way, so only that is understood. Whatever isn't is left out.
fn read_words(file: &str) -> Vec<Measured> {
    #[derive(Default)]
    struct Raw {
        text: String,
        from: Option<u64>,
        to: Option<u64>,
        /// When the line ends that it is in.
        line_to: Option<u64>,
    }
    let mut raws: Vec<Raw> = Vec::new();
    let (mut in_lines, mut depth, mut line_to) = (false, None, None);
    for row in file.lines() {
        let bare = row.trim_start();
        let indent = row.len() - bare.len();
        if indent == 0 && !bare.starts_with('-') {
            in_lines = bare.trim_end() == "lines:";
            continue;
        }
        let (item, pair) = match bare.strip_prefix("- ") {
            Some(pair) => (true, pair),
            None => (false, bare),
        };
        let Some((name, value)) = pair.split_once(':').filter(|_| in_lines) else {
            continue;
        };
        // Where the names of a line stand, which its words are further in than.
        let place = if item { indent + 2 } else { indent };
        let value = value.strip_prefix(' ').unwrap_or(value);
        let number = || value.trim().parse().ok();
        if place == *depth.get_or_insert(place) {
            match (item, name) {
                (true, _) => line_to = None,
                (false, "end_ms") => line_to = number(),
                _ => {}
            }
            continue;
        }
        if item {
            raws.push(Raw {
                line_to,
                ..Raw::default()
            });
        }
        let Some(word) = raws.last_mut() else {
            continue;
        };
        match name {
            "text" => word.text = scalar(value),
            "start_ms" => word.from = number(),
            "end_ms" => word.to = number(),
            _ => {}
        }
    }
    raws.retain(|raw| raw.from.is_some());
    raws.sort_by_key(|raw| raw.from);
    let nexts: Vec<Option<u64>> = raws
        .iter()
        .skip(1)
        .map(|raw| raw.from)
        .chain([None])
        .collect();
    let words = raws.into_iter().zip(nexts).filter_map(|(raw, next)| {
        let from_ms = raw.from?;
        // Until the next word, but not over a pause between two lines.
        let ends = [raw.to, raw.line_to.filter(|to| *to > from_ms), next];
        let to = ends.into_iter().flatten().min().unwrap_or(from_ms + 400);
        Some(Measured {
            text: raw.text,
            from_ms,
            to_ms: to.max(from_ms + SHORTEST),
        })
    });
    words.collect()
}

/// A text as YAML writes it: as it is, or in one of two kinds of quotes.
fn scalar(value: &str) -> String {
    let value = value.trim_end_matches('\r');
    let trimmed = value.trim();
    let within = |quote: char| trimmed.strip_prefix(quote)?.strip_suffix(quote);
    if let Some(inner) = within('\'') {
        return inner.replace("''", "'");
    }
    let Some(inner) = within('"') else {
        return trimmed.to_owned();
    };
    // JSON has the same escapes, but for a few that nobody sings.
    serde_json::from_str(&format!("\"{inner}\"")).unwrap_or_else(|_| inner.to_owned())
}

/// Gives the lines without times for their words some that are likely: longer words take
/// longer, and a line is sung about as fast as the others, however long the pause after it.
fn guess_words(lines: &mut [Line]) {
    let ends: Vec<Option<u64>> = (0..lines.len())
        .map(|i| lines.get(i + 1).map(|next| next.at_ms))
        .collect();
    let letters = |line: &Line| line.text.chars().filter(|c| c.is_alphanumeric()).count() as f64;
    let mut paces: Vec<f64> = lines
        .iter()
        .zip(&ends)
        .filter(|(line, _)| letters(line) >= 8.0)
        .filter_map(|(line, end)| {
            Some(end.as_ref()?.saturating_sub(line.at_ms) as f64 / letters(line))
        })
        .collect();
    paces.sort_by(f64::total_cmp);
    // Without a pause in them, most lines are as fast as the faster ones.
    let pace = paces.get(paces.len() * 2 / 5).copied().unwrap_or(75.0);
    for (line, end) in lines.iter_mut().zip(ends) {
        if line.text.is_empty() || !line.words.is_empty() {
            continue;
        }
        let room = end.map_or(LONGEST, |end| end.saturating_sub(line.at_ms)) as f64;
        let likely = letters(line) * pace * 1.05;
        let sung = likely.min(room * 0.96).clamp(200.0, LONGEST as f64);
        let mut words = Vec::new();
        let mut from = 0;
        for piece in line.text.split_inclusive(' ') {
            words.push(from..from + piece.len());
            from += piece.len();
        }
        // Even a short word takes a moment.
        let weight = |at: &Range<usize>| line.text[at.clone()].trim().chars().count() as f64 + 1.5;
        let total: f64 = words.iter().map(weight).sum();
        let mut passed = 0.0;
        let timed = words.iter().map(|at| {
            let start = line.at_ms + (passed / total * sung) as u64;
            passed += weight(at);
            let end = line.at_ms + (passed / total * sung) as u64;
            Word {
                at: at.clone(),
                from_ms: start,
                to_ms: end.max(start + SHORTEST),
            }
        });
        line.words = timed.collect();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_words_of_a_file_are_read_with_and_without_times() {
        let Some(Lyrics::Timed(lines)) = from_text(
            "[ar:Someone]\n[00:01.00]One two\n[00:03.00]\n[00:04.00]<00:04.00>Three <00:04.50>four<00:05.20>\n",
        ) else {
            panic!("no times")
        };
        assert_eq!(lines.len(), 3);
        assert_eq!(
            (lines[0].text.as_str(), lines[0].words.len()),
            ("One two", 2)
        );
        assert_eq!(lines[1].text, "");
        let last = &lines[2];
        assert_eq!(last.text, "Three four");
        let words: Vec<_> = last
            .words
            .iter()
            .map(|w| (&last.text[w.at.clone()], w.from_ms, w.to_ms))
            .collect();
        assert_eq!(words, [("Three ", 4000, 4500), ("four", 4500, 5200)]);
        assert_eq!(
            from_text("I <3 you\n\nYes"),
            Some(Lyrics::Plain(vec![
                "I <3 you".into(),
                String::new(),
                "Yes".into()
            ]))
        );
        let Some(Lyrics::Timed(lines)) = from_text("[00:01.00]I <3 you") else {
            panic!("no times")
        };
        assert_eq!(lines[0].text, "I <3 you");
        assert_eq!(from_text(" \n "), None);
        // Times that don't fit together, and a chorus that is sung twice.
        let odd = "[00:10.00]<00:12.00>Late <00:11.00>words\n[00:11.00]Next\n[00:20.00][01:00.00]<00:20.00>Again";
        let Some(Lyrics::Timed(lines)) = from_text(odd) else {
            panic!("no times")
        };
        assert_eq!(
            lines.iter().map(|l| l.at_ms).collect::<Vec<_>>(),
            [10_000, 11_000, 20_000, 60_000]
        );
        assert!(
            lines
                .iter()
                .all(|l| l.words.first().is_none_or(|w| w.from_ms >= l.at_ms))
        );
        assert_eq!(lines[3].text, "Again");
    }

    #[test]
    fn times_and_words_are_read() {
        let text = "[ar:Someone]\n[00:12.50] Made up words\n[00:20.00]\n[01:02.3][00:30.10] Again\nno time";
        let lines = read(text);
        let times: Vec<_> = lines.iter().map(|l| l.at_ms).collect();
        assert_eq!(times, [12_500, 20_000, 30_100, 62_300]);
        assert_eq!(
            (lines[0].text.as_str(), lines[1].text.as_str()),
            ("Made up words", "")
        );
        assert_eq!(lines[2].text, lines[3].text);
        assert!(read("[99:99.99] no such time").is_empty());
    }

    fn entry(duration: f64, synced: Option<&str>) -> Entry {
        Entry {
            duration,
            synced_lyrics: synced.map(str::to_owned),
            plain_lyrics: Some("plain".to_owned()),
            ..Entry::default()
        }
    }

    #[test]
    fn the_recording_that_fits_is_taken() {
        let live = || entry(260.0, Some("[00:01.00] live"));
        let ours = entry(203.0, Some("[00:01.00] ours"));
        let found = best(vec![live(), entry(200.0, None), ours], 200.0);
        assert!(matches!(found, Some(Lyrics::Timed(lines)) if lines[0].text == "ours"));
        assert_eq!(best(vec![live()], 200.0), None);
        let plain = best(vec![entry(200.0, None)], 200.0);
        assert_eq!(plain, Some(Lyrics::Plain(vec!["plain".to_owned()])));
        let silent = Entry {
            duration: 200.0,
            instrumental: true,
            ..Entry::default()
        };
        assert_eq!(best(vec![silent], 200.0), Some(Lyrics::Instrumental));
    }

    #[test]
    fn times_that_nobody_else_has_are_not_believed() {
        // As with a sped-up remix, whose closest entry had the times of the slow one.
        let slow = "[00:07.34] slow\n[00:14.13] b\n[00:21.05] c\n[00:28.45] d";
        let right = "[00:05.95] right\n[00:11.63] b\n[00:17.35] c\n[00:23.40] d";
        let nearly = "[00:05.90] nearly\n[00:11.67] b\n[00:17.33] c\n[00:23.46] d";
        let all = vec![
            entry(179.0, Some(slow)),
            entry(178.0, Some(right)),
            entry(180.0, Some(nearly)),
        ];
        let found = best(all, 179.0);
        assert!(matches!(found, Some(Lyrics::Timed(lines)) if lines[0].text == "right"));
        assert_eq!(agreement(&[1000, 5000], &[1200, 9000]), 0.5);
        assert_eq!(agreement(&[], &[1]), 0.0);
    }

    const FILE: &str = "version: '1.0'\nmetadata:\n  title: Made up\nlines:\n- text: It's made up, all of it\n  start_ms: 1000\n  end_ms: 4600\n  words:\n  - text: 'It''s '\n    start_ms: 1040\n  - text: \"made \"\n    start_ms: 1500\n    end_ms: 1700\n  - text: 'up, '\n    start_ms: 2100\n  - text: 'all '\n    start_ms: 3000\n  - text: 'of '\n    start_ms: 3300\n  - text: it\n    start_ms: 3500\n- text: No words here\n  start_ms: 6000\n  end_ms: 7000\nplain: x\n";

    fn measured(synced: &str) -> Option<Vec<Line>> {
        measured_lines(&Entry {
            has_word_sync: true,
            lyricsfile: Some(FILE.to_owned()),
            ..entry(100.0, Some(synced))
        })
    }

    #[test]
    fn the_times_of_words_are_read() {
        let words = read_words(FILE);
        let times: Vec<_> = words
            .iter()
            .map(|w| (w.text.as_str(), w.from_ms, w.to_ms))
            .collect();
        assert_eq!(
            times[..3],
            [
                ("It's ", 1040, 1500),
                ("made ", 1500, 1700),
                ("up, ", 2100, 3000)
            ]
        );
        assert_eq!(times[5], ("it", 3500, 4600));
        assert!(read_words("nonsense: [").is_empty());
    }

    #[test]
    fn measured_words_are_put_into_lines_that_break_elsewhere() {
        // Timed by hand 300 and 400 ms late, with a third line that nobody has measured.
        let lines = measured(
            "[00:01.34] It\u{2019}s made up,\n[00:03.40] (All of it)\n[00:05.00]\n[00:06.40] No words here",
        )
        .unwrap();
        assert_eq!((lines[0].at_ms, lines[1].at_ms), (1040, 3000));
        let words = |line: &Line| -> Vec<(String, u64)> {
            let words = line.words.iter();
            words
                .map(|w| (line.text[w.at.clone()].to_owned(), w.from_ms))
                .collect()
        };
        let own = |all: &[(&str, u64)]| -> Vec<(String, u64)> {
            all.iter()
                .map(|(text, at)| ((*text).to_owned(), *at))
                .collect()
        };
        assert_eq!(
            words(&lines[0]),
            own(&[("It\u{2019}s ", 1040), ("made ", 1500), ("up,", 2100)])
        );
        assert_eq!(
            words(&lines[1]),
            own(&[("(All ", 3000), ("of ", 3300), ("it)", 3500)])
        );
        // It was as late as the others.
        assert_eq!((lines[3].at_ms, lines[3].words.len()), (6000, 3));
        // The times of a slower version don't belong to these words.
        let slow = "[00:09.00] It's made up,\n[00:14.00] all of it\n[00:20.00] No words here";
        assert_eq!(measured(slow), None);
    }

    #[test]
    fn guessed_words_fill_the_line_but_not_the_pause_after_it() {
        let mut lines = read(
            "[00:00.00] one two three four\n[00:02.00] five six seven eight\n[00:04.00] nine ten eleven more\n[00:20.00] end",
        );
        guess_words(&mut lines);
        for line in &lines {
            assert_eq!(line.words.first().unwrap().at.start, 0);
            assert_eq!(line.words.last().unwrap().at.end, line.text.len());
            assert!(line.words.windows(2).all(|w| w[0].at.end == w[1].at.start));
            assert!(line.words.windows(2).all(|w| w[0].from_ms <= w[1].from_ms));
        }
        // Sixteen seconds pass until the next line, but nobody sings that slowly.
        let last = lines[2].words.last().unwrap().to_ms;
        assert!((5000..7000).contains(&last), "{last}");
    }
}
