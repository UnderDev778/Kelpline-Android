//! Where the sign-in is kept. Android's key store can only be used from its own side, so
//! this holds what was given at the start and tells when something has to be stored.

use std::{
    any::Any,
    collections::HashMap,
    sync::{Mutex, MutexGuard, PoisonError},
};

use keyring::{
    Credential, Error, Result,
    credential::{CredentialApi, CredentialBuilderApi},
};

#[derive(Default)]
struct Kept {
    all: Option<HashMap<String, String>>,
    changed: bool,
}

static KEPT: Mutex<Kept> = Mutex::new(Kept {
    all: None,
    changed: false,
});

fn kept() -> MutexGuard<'static, Kept> {
    KEPT.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Starts with what Android has kept.
pub fn begin(all: HashMap<String, String>) {
    kept().all = Some(all);
    keyring::set_default_credential_builder(Box::new(Vault));
}

/// Everything that is to be kept, if that is news.
pub fn news() -> Option<HashMap<String, String>> {
    let mut kept = kept();
    std::mem::take(&mut kept.changed).then(|| kept.all.clone().unwrap_or_default())
}

struct Vault;

impl CredentialBuilderApi for Vault {
    fn build(&self, _: Option<&str>, service: &str, user: &str) -> Result<Box<Credential>> {
        Ok(Box::new(Place(format!("{service}/{user}"))))
    }

    fn as_any(&self) -> &dyn Any {
        self
    }
}

struct Place(String);

impl CredentialApi for Place {
    fn set_secret(&self, secret: &[u8]) -> Result<()> {
        let text = String::from_utf8(secret.to_vec()).map_err(|_| Error::NoEntry)?;
        let mut kept = kept();
        kept.all
            .get_or_insert_default()
            .insert(self.0.clone(), text);
        kept.changed = true;
        Ok(())
    }

    fn get_secret(&self) -> Result<Vec<u8>> {
        let kept = kept();
        let found = kept.all.as_ref().and_then(|all| all.get(&self.0));
        found.map(|s| s.clone().into_bytes()).ok_or(Error::NoEntry)
    }

    fn delete_credential(&self) -> Result<()> {
        let mut kept = kept();
        let old = kept.all.as_mut().and_then(|all| all.remove(&self.0));
        kept.changed |= old.is_some();
        old.map(drop).ok_or(Error::NoEntry)
    }

    fn as_any(&self) -> &dyn Any {
        self
    }
}
