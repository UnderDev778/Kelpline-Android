//! The name and cover of something on Spotify, from the service that Spotify has for
//! websites (oEmbed). It needs no account and no key. Calls here block.

use serde::Deserialize;

use crate::artwork::AGENT;

#[derive(Clone, Debug, PartialEq, Eq, Deserialize)]
pub struct About {
    #[serde(rename = "title")]
    pub name: String,
    #[serde(rename = "thumbnail_url")]
    pub image: Option<String>,
}

const KINDS: [&str; 6] = ["track", "album", "playlist", "artist", "show", "episode"];

/// Whether this is the address of something that Spotify's small player can show, and
/// nothing else.
pub fn is_playable(uri: &str) -> bool {
    let mut parts = uri.split(':');
    let (Some("spotify"), Some(kind), Some(id), None) =
        (parts.next(), parts.next(), parts.next(), parts.next())
    else {
        return false;
    };
    KINDS.contains(&kind)
        && (10..=40).contains(&id.len())
        && id.bytes().all(|b| b.is_ascii_alphanumeric())
}

/// The song, album or playlist that a link to Spotify leads to.
pub fn uri_at(link: &str) -> Option<String> {
    let path = link.trim().strip_prefix("https://open.spotify.com/")?;
    let path = path.split(['?', '#']).next()?;
    let mut parts = path
        .split('/')
        .filter(|p| !p.is_empty() && !p.starts_with("intl-") && *p != "embed");
    let uri = format!("spotify:{}:{}", parts.next()?, parts.next()?);
    is_playable(&uri).then_some(uri)
}

pub fn ask(uri: &str) -> Option<About> {
    let mut parts = uri.split(':').skip(1);
    let page = format!(
        "https://open.spotify.com/{}/{}",
        parts.next()?,
        parts.next()?
    );
    let mut service = "https://open.spotify.com/oembed".to_owned();
    #[cfg(feature = "screen-check")]
    if let Ok(stand_in) = std::env::var("KELPLINE_CHECK_ABOUT") {
        service = stand_in;
    }
    #[cfg(not(feature = "screen-check"))]
    let _ = &mut service;
    let mut answer = AGENT.get(&service).query("url", &page).call().ok()?;
    let text = answer
        .body_mut()
        .with_config()
        .limit(256 * 1024)
        .read_to_string()
        .ok()?;
    serde_json::from_str(&text).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn links_become_addresses() {
        for link in [
            "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC?si=1234",
            "https://open.spotify.com/intl-de/track/4uLU6hMCjMI75M1A2tKUQC",
            " https://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC#a\n",
        ] {
            let uri = uri_at(link);
            assert_eq!(uri.as_deref(), Some("spotify:track:4uLU6hMCjMI75M1A2tKUQC"));
        }
        for other in [
            "https://open.spotify.com/search",
            "https://open.spotify.com/user/someone1234567",
            "https://open.spotify.com.example.com/track/4uLU6hMCjMI75M1A2tKUQC",
            "http://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC",
            "https://open.spotify.com/track/'+alert(1)+'",
        ] {
            assert_eq!(uri_at(other), None, "{other}");
        }
    }

    #[test]
    fn the_answer_is_understood() {
        let text = r#"{"title":"A Song","thumbnail_url":"https://image-cdn-ak.spotifycdn.com/image/a","html":"<iframe>"}"#;
        let about: About = serde_json::from_str(text).unwrap();
        assert_eq!(about.name, "A Song");
        assert!(about.image.unwrap().ends_with("/a"));
        assert_eq!(ask("spotify"), None);
    }
}
