//! Searches the open catalogue as Kelpline does without a key, and says how much of it
//! is on Spotify. `find_open <words>...`

use kelp_spotify::open::Open;

fn main() {
    let library = std::env::temp_dir().join("kelp-find-open.json");
    let open = Open::new(library);
    for words in std::env::args().skip(1) {
        let start = std::time::Instant::now();
        match open.search(&words) {
            Ok(found) => {
                let first = found.tracks.iter().take(4);
                let first = first.map(|t| format!("{} - {}", t.artist_names(), t.name));
                println!(
                    "{words}: {} songs, {} artists, {} albums in {} ms\n    {}",
                    found.tracks.len(),
                    found.artists.len(),
                    found.albums.len(),
                    start.elapsed().as_millis(),
                    first.collect::<Vec<_>>().join("\n    ")
                );
                if let Some(album) = found.albums.first()
                    && let Ok(album) = open.album(&album.uri)
                {
                    let songs = album.tracks.items;
                    let there = songs.iter().filter(|s| s.playable).count();
                    println!("    album {}: {there} of {}", album.card.name, songs.len());
                }
            }
            Err(problem) => println!("{words}: {problem}"),
        }
    }
}
