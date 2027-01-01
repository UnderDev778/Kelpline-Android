//! The bridge as the Android app uses it, without a network.

use std::sync::{Mutex, PoisonError};

use kelp_phone::{ask, cover};
use serde_json::{Value, json};

/// Signing in always uses the same address on this phone, so one test waits for the other.
static SIGNING: Mutex<()> = Mutex::new(());

fn get(what: &str, with: Value) -> Value {
    let reply: Value = serde_json::from_str(&ask(what, &with.to_string())).unwrap();
    assert!(reply.get("problem").is_none(), "{what}: {reply}");
    reply["ok"].clone()
}

#[test]
fn the_library_keeps_songs_and_playlists() {
    let early: Value = serde_json::from_str(&ask("home", "{}")).unwrap();
    assert!(early["problem"].is_string(), "before it has begun");

    let folder = std::env::temp_dir().join(format!("kelp-phone-{}", std::process::id()));
    std::fs::create_dir_all(&folder).unwrap();
    get("begin", json!({ "folder": folder }));
    let song = json!({
        "uri": "file:1", "name": "Low Tide", "artists": [{ "name": "Mara Venn", "uri": null }],
        "duration_ms": 200000, "playable": true,
    });
    get(
        "like",
        json!({ "uri": "file:1", "liked": true, "song": song }),
    );
    assert_eq!(get("is_liked", json!({ "uri": "file:1" })), true);
    let liked = get("liked", json!({ "from": 0 }));
    assert_eq!(liked["total"], 1);
    assert_eq!(liked["items"][0]["name"], "Low Tide");

    let list = get("create", json!({ "name": "Evening" }));
    get("add", json!({ "uri": list["uri"], "song": song }));
    let songs = get("playlist", json!({ "uri": list["uri"], "from": 0 }));
    assert_eq!(songs["items"][0]["artists"][0]["name"], "Mara Venn");
    assert_eq!(get("holding", json!({ "uri": "file:1" })), json!([list["uri"]]));
    assert_eq!(get("holding", json!({ "uri": "file:2" })), json!([]));
    get("remove", json!({ "uri": list["uri"], "song": "file:1" }));
    assert_eq!(
        get("playlist", json!({ "uri": list["uri"], "from": 0 }))["total"],
        0
    );
    assert_eq!(get("playlists", json!({}))[0]["name"], "Evening");
    get("drop", json!({ "uri": list["uri"] }));
    assert_eq!(get("playlists", json!({})), json!([]));

    get("heard", json!({ "song": song }));
    assert_eq!(get("home", json!({}))["heard"][0]["uri"], "file:1");
    std::fs::remove_dir_all(folder).unwrap();
}

#[test]
fn colours_come_from_the_cover_and_the_look() {
    let calm = get("colours", json!({ "look": { "skin": "kelp" } }));
    let mut red = image::RgbImage::new(64, 64);
    for pixel in red.pixels_mut() {
        *pixel = image::Rgb([200, 40, 40]);
    }
    let mut file = std::io::Cursor::new(Vec::new());
    red.write_to(&mut file, image::ImageFormat::Png).unwrap();
    cover(file.get_ref());
    let lit = get("colours", json!({ "look": { "skin": "kelp" } }));
    assert_ne!(calm["accent"], lit["accent"]);
    let accent = lit["accent"].as_u64().unwrap();
    let part = |by: u32| (accent >> by) & 0xff;
    assert!(
        part(16) > part(8) && part(16) > part(0),
        "{accent:x} is red"
    );
    assert_eq!(part(24), 0xff);

    let dim = get("colours", json!({ "look": { "skin": "kelp", "glow": 0 } }));
    assert_eq!(dim["look"]["glow"], 0);
    // Black, but for what rounding leaves.
    assert_eq!(dim["ground"].as_u64().unwrap() & 0xfe_fefe, 0);
    let paper = get("colours", json!({ "look": { "skin": "paper" } }));
    assert_eq!(paper["light"], true);
    assert_eq!(get("looks", json!({})).as_array().unwrap().len(), 33);
}

#[test]
fn signing_in_starts_with_spotifys_page() {
    let _turn = SIGNING.lock().unwrap_or_else(PoisonError::into_inner);
    let page = get(
        "connect",
        json!({ "id": "0123456789abcdef0123456789abcdef" }),
    );
    let page = page.as_str().unwrap();
    assert!(page.starts_with("https://accounts.spotify.com/authorize?"));
    for part in [
        "streaming",
        "playlist-read-private",
        "redirect_uri=http%3A%2F%2F127.0.0.1",
    ] {
        assert!(page.contains(part), "{part} in {page}");
    }
    let wrong: Value = serde_json::from_str(&ask("connect", r#"{"id":"short"}"#)).unwrap();
    assert!(wrong["problem"].as_str().unwrap().contains("client ID"));
}

#[test]
fn lists_sounds_and_looks_are_the_same_as_on_windows() {
    let lines = get(
        "read_list",
        json!({ "text": "Mara Venn - Low Tide\nGlass Tram - Neon Pharmacy" }),
    );
    assert_eq!(
        lines[1],
        json!({ "artist": "Glass Tram", "title": "Neon Pharmacy" })
    );
    let curves = get("curves", json!({}));
    assert_eq!(curves[1][0], "Bass boost");
    assert_eq!(curves[1][1].as_array().unwrap().len(), 10);

    let text = get(
        "look_text",
        json!({ "look": { "skin": "halo", "glow": 40 } }),
    );
    assert!(text.as_str().unwrap().starts_with("kelpline-look:"));
    let look = get("look_read", json!({ "text": text }));
    assert_eq!((&look["skin"], &look["glow"]), (&json!("halo"), &json!(40)));
    let wrong: Value = serde_json::from_str(&ask("look_read", r#"{"text":"hello"}"#)).unwrap();
    assert!(wrong["problem"].is_string());
}

#[test]
fn a_new_sign_in_ends_the_one_that_still_waits() {
    let _turn = SIGNING.lock().unwrap_or_else(PoisonError::into_inner);
    let id = json!({ "id": "0123456789abcdef0123456789abcdef" });
    let first = get("connect", id.clone());
    let waiting = std::thread::spawn(|| kelp_phone::ask("connected", "{}"));
    std::thread::sleep(std::time::Duration::from_millis(400));
    // It has the same address on this phone, so the first one has to let go of it.
    let second = get("connect", id);
    assert_ne!(first, second, "each has a secret of its own");
    let ended = waiting.join().unwrap();
    assert!(ended.contains("problem"), "{ended}");
    let still = std::thread::spawn(|| kelp_phone::ask("connected", "{}"));
    std::thread::sleep(std::time::Duration::from_millis(400));
    assert!(!still.is_finished(), "the new one goes on waiting");
    get("cancel", json!({}));
    assert!(still.join().unwrap().contains("problem"));
}
