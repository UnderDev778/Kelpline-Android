//! Downloads cover art. Calls here block, and nothing is written to disk.

use std::{sync::LazyLock, time::Duration};

use url::Url;

const MAX_BYTES: u64 = 4 * 1024 * 1024;

pub(crate) static AGENT: LazyLock<ureq::Agent> = LazyLock::new(|| {
    ureq::Agent::config_builder()
        .timeout_global(Some(Duration::from_secs(15)))
        .build()
        .into()
});

/// Picture addresses come from replies, so only the hosts of Spotify and of the open
/// catalogue (Apple's) are used.
fn is_known_host(address: &str) -> bool {
    let Ok(url) = Url::parse(address) else {
        return false;
    };
    let host = url.host_str().unwrap_or_default();
    #[cfg(feature = "screen-check")]
    if host == "127.0.0.1" {
        return true;
    }
    url.scheme() == "https"
        && ["scdn.co", "spotifycdn.com", "mzstatic.com"]
            .iter()
            .any(|d| host == *d || host.strip_suffix(d).is_some_and(|h| h.ends_with('.')))
}

pub fn download(address: &str) -> Option<Vec<u8>> {
    if !is_known_host(address) {
        return None;
    }
    let mut response = AGENT.get(address).call().ok()?;
    response
        .body_mut()
        .with_config()
        .limit(MAX_BYTES)
        .read_to_vec()
        .ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_spotify_picture_hosts_are_contacted() {
        assert!(is_known_host("https://i.scdn.co/image/abc"));
        assert!(is_known_host(
            "https://image-cdn-ak.spotifycdn.com/image/abc"
        ));
        for bad in [
            "http://i.scdn.co/image/abc",
            "https://evilscdn.co/x",
            "https://scdn.co.example.com/x",
            "file:///c:/x",
            "",
        ] {
            assert!(!is_known_host(bad), "{bad}");
        }
    }
}
