//! Says whether there are lyrics with times for a song, without showing them:
//! `find_lyrics <artist> <song> <seconds> ...`

use std::time::{Duration, Instant};

use kelp_spotify::lyrics::{Lyrics, find};

fn main() {
    let given: Vec<String> = std::env::args().skip(1).collect();
    for song in given.as_chunks::<3>().0 {
        let (start, length) = (Instant::now(), song[2].parse().expect("seconds"));
        let found = match find(&song[0], &song[1], "", Duration::from_secs(length)) {
            Ok(Some(Lyrics::Timed(lines))) => {
                let first: Vec<_> = lines.iter().take(4).map(|line| line.at_ms).collect();
                format!("{} lines, the first at {first:?} ms", lines.len())
            }
            Ok(Some(Lyrics::Plain(lines))) => format!("{} lines without times", lines.len()),
            Ok(Some(Lyrics::Instrumental)) => "nobody sings".to_owned(),
            Ok(None) => "none".to_owned(),
            Err(problem) => problem,
        };
        println!(
            "{} - {}: {found}, {:.1?}",
            song[0],
            song[1],
            start.elapsed()
        );
    }
}
