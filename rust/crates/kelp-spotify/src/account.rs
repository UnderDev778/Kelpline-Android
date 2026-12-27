//! Connecting, restoring and disconnecting an account. Calls here block.

use std::{
    path::PathBuf,
    sync::{Arc, atomic::AtomicBool},
    time::Duration,
};

use crate::{
    api::{ApiError, Card, Client, Page},
    auth::{self, AuthError, ClientId, PendingSignIn, TokenStore},
    open::Open,
    source::Source,
};

#[derive(Debug, thiserror::Error)]
pub enum ConnectError {
    #[error(transparent)]
    Auth(#[from] AuthError),
    #[error(transparent)]
    Api(#[from] ApiError),
}

pub struct Connection {
    pub client: Arc<Source>,
    pub playlists: Page<Card>,
}

fn remembered_client() -> Result<keyring::Entry, AuthError> {
    Ok(keyring::Entry::new("Kelpline Spotify", "client-id")?)
}

/// Notes the user's app, so that they needn't find its client ID again.
pub fn remember_app(id: &ClientId) -> Result<(), AuthError> {
    Ok(remembered_client()?.set_password(id.as_str())?)
}

/// The app that was used last. It is no secret, and stays after disconnecting.
pub fn known_app() -> Option<ClientId> {
    // Checks leave what is really stored alone.
    if cfg!(feature = "screen-check") {
        return None;
    }
    ClientId::parse(&remembered_client().ok()?.get_password().ok()?).ok()
}

/// The open catalogue with the library in this file, which needs no account.
pub fn without(library: PathBuf) -> Connection {
    let open = Open::new(library);
    let playlists = open.playlists().unwrap_or(Page {
        items: Vec::new(),
        total: 0,
        taken: 0,
    });
    Connection {
        client: Arc::new(Source::Open(Box::new(open))),
        playlists,
    }
}

/// Waits for the browser, then stores the session and loads the library.
pub fn connect(
    client_id: ClientId,
    pending: PendingSignIn,
    timeout: Duration,
    cancel: &AtomicBool,
) -> Result<Connection, ConnectError> {
    let session = pending.finish(timeout, cancel)?;
    // Loading first means a rejected account is never remembered.
    let refresh = session.refresh.clone();
    let client = Client::new(client_id.clone(), session);
    let playlists = client.playlists()?;
    TokenStore::new(&client_id)?.save(&refresh)?;
    remember_app(&client_id)?;
    Ok(Connection {
        client: Arc::new(Source::Account(Box::new(client))),
        playlists,
    })
}

/// Reopens the last session. `None` means no account was connected.
pub fn restore() -> Result<Option<Connection>, ConnectError> {
    #[cfg(feature = "screen-check")]
    if let Ok(base) = std::env::var("KELPLINE_CHECK_API") {
        let client = Client::screen_check(ClientId::parse(&"0".repeat(32))?, base);
        let playlists = client.playlists()?;
        return Ok(Some(Connection {
            client: Arc::new(Source::Account(Box::new(client))),
            playlists,
        }));
    }

    let client_id = match remembered_client()?.get_password() {
        Ok(id) => ClientId::parse(&id)?,
        Err(keyring::Error::NoEntry) => return Ok(None),
        Err(e) => return Err(AuthError::from(e).into()),
    };
    let store = TokenStore::new(&client_id)?;
    let Some(token) = store.load()? else {
        return Ok(None);
    };
    let session = match auth::refresh(&client_id, &token) {
        Ok(session) => session,
        Err(AuthError::SessionEnded) => {
            store.clear()?;
            return Err(AuthError::SessionEnded.into());
        }
        // Offline or a Spotify fault: keep the token for the next attempt.
        Err(e) => return Err(e.into()),
    };
    if session.refresh != token {
        store.save(&session.refresh)?;
    }
    let client = Client::new(client_id, session);
    let playlists = client.playlists()?;
    Ok(Some(Connection {
        client: Arc::new(Source::Account(Box::new(client))),
        playlists,
    }))
}

/// Removes the sign-in from this PC. Only the client ID of the user's app stays.
pub fn disconnect(client_id: &ClientId) -> Result<(), AuthError> {
    TokenStore::new(client_id)?.clear()
}
