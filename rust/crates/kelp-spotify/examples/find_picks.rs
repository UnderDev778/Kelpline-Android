//! Shows what would be suggested to someone who heard these songs, with the real
//! services: `find_picks <folder> <country> "Artist - Song" ...`

use std::time::Instant;

use kelp_spotify::open::{Open, Picks};

fn main() {
    let mut given = std::env::args().skip(1);
    let folder = std::path::PathBuf::from(given.next().expect("a folder for the library"));
    let country = given.next().expect("a country");
    let open = Open::new(folder.join("library.json"));
    for name in given {
        let (artist, title) = name.split_once(" - ").expect("Artist - Song");
        let found = open.search(&format!("{artist} {title}"));
        match found.map(|f| f.tracks.into_iter().next()) {
            Ok(Some(song)) => {
                println!("heard: {} by {}", song.name, song.artist_names());
                open.heard(song).expect("the library is written");
            }
            other => println!("not found: {name} {:?}", other.err()),
        }
    }
    let start = Instant::now();
    let (_, renew) = open.kept_picks();
    println!("time for new ones: {renew}");
    let first = |picks: &Picks| {
        let count = picks.popular.len();
        println!("{count} popular songs after {:.1?}", start.elapsed());
    };
    let picks = open.new_picks(&country, first).expect("picks");
    println!("everything after {:.1?}", start.elapsed());
    for song in &picks.for_you {
        println!("  for you: {} by {}", song.name, song.artist_names());
    }
    let names = |cards: &[kelp_spotify::api::Card]| {
        let names = cards.iter().map(|c| c.name.clone());
        names.collect::<Vec<_>>().join(" | ")
    };
    println!("artists: {}", names(&picks.artists));
    println!("albums: {}", names(&picks.albums));
    let first = picks.albums.first().and_then(|a| open.album(&a.uri).ok());
    println!(
        "songs on the first album: {:?}",
        first.map(|a| a.tracks.items.len())
    );
    println!("time for new ones: {}", open.kept_picks().1);
}
