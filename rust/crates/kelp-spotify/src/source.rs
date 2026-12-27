//! Where the pages get their music from: a connected account, or the open catalogue and
//! the library on this PC. Both answer the same questions. Calls here block.

use crate::{
    api::{Album, ApiError, Card, Client, Kind, Page, Profile, Release, Results, Start, Track},
    open::Open,
};

pub enum Source {
    Account(Box<Client>),
    Open(Box<Open>),
}

macro_rules! both {
    ($($name:ident($($given:ident: $kind:ty),*) -> $answer:ty;)*) => {
        impl Source {
            $(pub fn $name(&self, $($given: $kind),*) -> $answer {
                match self {
                    Source::Account(account) => account.$name($($given),*),
                    Source::Open(open) => open.$name($($given),*),
                }
            })*
        }
    };
}

both! {
    profile() -> Result<Profile, ApiError>;
    search(text: &str) -> Result<Results, ApiError>;
    search_more(text: &str, kind: Kind, from: usize) -> Result<(Results, bool), ApiError>;
    playlists() -> Result<Page<Card>, ApiError>;
    playlist_tracks(uri: &str, offset: usize) -> Result<Page<Track>, ApiError>;
    album(uri: &str) -> Result<Album, ApiError>;
    album_tracks(uri: &str, offset: usize) -> Result<Page<Track>, ApiError>;
    artist(uri: &str) -> Result<Card, ApiError>;
    songs_by(name: &str, uri: &str) -> Result<Vec<Track>, ApiError>;
    releases(artist: &str, kind: Release, offset: usize) -> Result<Page<Card>, ApiError>;
    liked(offset: usize) -> Result<Page<Track>, ApiError>;
    recent() -> Result<Vec<Track>, ApiError>;
    top_songs(most: usize) -> Result<Vec<Track>, ApiError>;
    top_artists(most: usize) -> Result<Vec<Card>, ApiError>;
    is_liked(uri: &str) -> Result<bool, ApiError>;
    like(uri: &str, liked: bool) -> Result<(), ApiError>;
    add_to_playlist(playlist: &str, songs: &[String]) -> Result<(), ApiError>;
    remove_from_playlist(playlist: &str, song: &str) -> Result<(), ApiError>;
    create_playlist(name: &str) -> Result<Card, ApiError>;
    match_song(artist: &str, title: &str) -> Result<Vec<Track>, ApiError>;
}

impl Source {
    pub fn account(&self) -> Option<&Client> {
        match self {
            Source::Account(account) => Some(account),
            Source::Open(_) => None,
        }
    }

    pub fn open(&self) -> Option<&Open> {
        match self {
            Source::Account(_) => None,
            Source::Open(open) => Some(open),
        }
    }

    /// Starts playback on the device with this name, which only accounts can.
    pub fn start(&self, device: &str, start: &Start, from_ms: u64) -> Result<(), ApiError> {
        let account = self.account().ok_or(ApiError::PlayRefused)?;
        account.start(device, start, from_ms)
    }

    pub fn last_refusal(&self) -> Option<String> {
        self.account().and_then(Client::last_refusal)
    }
}
