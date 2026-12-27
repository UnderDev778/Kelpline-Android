//! Everything about music on Spotify that needs no window: an account through its
//! official interfaces, and a catalogue and library for people without a key.

#[cfg(all(feature = "screen-check", not(debug_assertions)))]
compile_error!("screen-check is for debug builds only");

pub mod about;
pub mod account;
pub mod api;
pub mod artwork;
pub mod auth;
pub mod line_up;
pub mod lyrics;
pub mod open;
mod shelf;
pub mod soloist;
pub mod source;
