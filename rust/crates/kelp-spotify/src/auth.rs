//! Sign-in with OAuth 2 and PKCE, through the user's own browser.
//!
//! Calls here block, so run them away from the interface thread. No client
//! secret is involved, and Kelpline never sees the user's password.

use std::{
    fmt,
    io::{self, Read, Write},
    net::{Ipv4Addr, TcpListener, TcpStream},
    sync::atomic::{AtomicBool, Ordering},
    time::{Duration, Instant},
};

use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use serde::Deserialize;
use sha2::{Digest, Sha256};
use url::Url;

const AUTHORIZE_URL: &str = "https://accounts.spotify.com/authorize";
const TOKEN_URL: &str = "https://accounts.spotify.com/api/token";
const CALLBACK_PATH: &str = "/callback";

/// The address to register in Spotify's dashboard. With PKCE, Spotify accepts any
/// port on the same loopback address, so the real port is chosen at sign-in.
pub const REGISTERED_REDIRECT: &str = "http://127.0.0.1:8000/callback";

const SCOPES: &[&str] = &[
    "user-library-read",
    "user-library-modify",
    "playlist-read-private",
    "playlist-read-collaborative",
    "playlist-modify-private",
    "playlist-modify-public",
    "user-read-playback-state",
    "user-modify-playback-state",
    "user-read-recently-played",
    "user-top-read",
];

/// What Spotify's web player needs besides, which plays for the Android app.
const PLAYING: &[&str] = &["streaming", "user-read-email", "user-read-private"];

/// What the browser of a phone shows in the end.
const BACK: &str = "<!doctype html><meta name=viewport content='width=device-width'>\
<meta http-equiv=refresh content='0;url=kelpline://signed-in'><title>Kelpline</title>\
<body style='background:#06141c;color:#f7f3ea;font:20px sans-serif;text-align:center;padding:30vh 24px'>\
<p>{text}<p><a style='color:#35dca2' href='kelpline://signed-in'>Back to Kelpline</a>";

#[derive(Debug, thiserror::Error)]
pub enum AuthError {
    #[error("That client ID isn't valid. It should be 32 letters and numbers.")]
    InvalidClientId,
    #[error("Spotify access was declined.")]
    Declined,
    #[error("Sign-in was cancelled.")]
    Cancelled,
    #[error("Sign-in timed out. Try again.")]
    TimedOut,
    #[error("Your Spotify session has ended. Sign in again.")]
    SessionEnded,
    #[error("Spotify refused the sign-in ({0}).")]
    Refused(String),
    #[error("Spotify sent a reply Kelpline couldn't read.")]
    BadReply,
    /// What exactly went wrong is for the log, as few people could do anything with it.
    #[error("Spotify can't be reached. Check your internet connection.")]
    Network(String),
    #[cfg_attr(windows, error("Couldn't use Windows Credential Manager: {0}"))]
    #[cfg_attr(not(windows), error("Couldn't keep the sign-in safe: {0}"))]
    Credentials(#[from] keyring::Error),
    #[error("Couldn't start sign-in: {0}")]
    Local(String),
}

impl From<io::Error> for AuthError {
    fn from(error: io::Error) -> Self {
        Self::Local(error.to_string())
    }
}

/// A Spotify app's public identifier.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ClientId(String);

impl ClientId {
    pub fn parse(text: &str) -> Result<Self, AuthError> {
        let text = text.trim();
        if text.len() == 32 && text.bytes().all(|b| b.is_ascii_alphanumeric()) {
            Ok(Self(text.to_owned()))
        } else {
            Err(AuthError::InvalidClientId)
        }
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

/// A token that never appears in logs or error messages.
#[derive(Clone, PartialEq, Eq, Deserialize)]
#[serde(transparent)]
pub struct Secret(String);

impl Secret {
    pub fn expose(&self) -> &str {
        &self.0
    }
}

impl fmt::Debug for Secret {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("[hidden]")
    }
}

#[derive(Debug, Clone)]
pub struct Session {
    pub access: Secret,
    pub refresh: Secret,
    expires_at: Instant,
}

impl Session {
    #[cfg(any(test, feature = "screen-check"))]
    pub(crate) fn screen_check() -> Self {
        Self {
            access: Secret("check".into()),
            refresh: Secret("check".into()),
            expires_at: Instant::now() + Duration::from_secs(3600),
        }
    }

    /// True shortly before expiry, so a request does not start with a dying token.
    pub fn needs_refresh(&self, now: Instant) -> bool {
        now + Duration::from_secs(60) >= self.expires_at
    }
}

fn random_token() -> Result<String, AuthError> {
    let mut bytes = [0u8; 32];
    getrandom::fill(&mut bytes).map_err(|e| AuthError::Local(e.to_string()))?;
    Ok(URL_SAFE_NO_PAD.encode(bytes))
}

fn challenge(verifier: &str) -> String {
    URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()))
}

/// A sign-in that is waiting for the browser to come back.
pub struct PendingSignIn {
    client_id: ClientId,
    listener: TcpListener,
    redirect: String,
    state: String,
    verifier: String,
    scopes: Vec<&'static str>,
}

impl PendingSignIn {
    pub fn start(client_id: ClientId) -> Result<Self, AuthError> {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0))?;
        listener.set_nonblocking(true)?;
        let port = listener.local_addr()?.port();
        Ok(Self {
            client_id,
            listener,
            redirect: format!("http://127.0.0.1:{port}{CALLBACK_PATH}"),
            state: random_token()?,
            verifier: random_token()?,
            scopes: SCOPES.to_vec(),
        })
    }

    /// Also asks for what Spotify's web player needs.
    pub fn for_playing(mut self) -> Self {
        self.scopes.extend(PLAYING);
        self
    }

    /// The page to open in the user's browser.
    pub fn browser_url(&self) -> String {
        Url::parse_with_params(
            AUTHORIZE_URL,
            [
                ("client_id", self.client_id.as_str()),
                ("response_type", "code"),
                ("redirect_uri", &self.redirect),
                ("state", &self.state),
                ("scope", &self.scopes.join(" ")),
                ("code_challenge_method", "S256"),
                ("code_challenge", &challenge(&self.verifier)),
            ],
        )
        .expect("the authorize address is a valid constant")
        .into()
    }

    /// Waits for the browser, then exchanges the code for a session.
    pub fn finish(self, timeout: Duration, cancel: &AtomicBool) -> Result<Session, AuthError> {
        self.finish_at(TOKEN_URL, timeout, cancel)
    }

    fn finish_at(
        self,
        token_url: &str,
        timeout: Duration,
        cancel: &AtomicBool,
    ) -> Result<Session, AuthError> {
        let code = self.wait_for_code(timeout, cancel)?;
        request_session(
            token_url,
            &[
                ("grant_type", "authorization_code"),
                ("code", &code),
                ("redirect_uri", &self.redirect),
                ("client_id", self.client_id.as_str()),
                ("code_verifier", &self.verifier),
            ],
            None,
        )
    }

    fn wait_for_code(&self, timeout: Duration, cancel: &AtomicBool) -> Result<String, AuthError> {
        let deadline = Instant::now() + timeout;
        loop {
            if cancel.load(Ordering::Relaxed) {
                return Err(AuthError::Cancelled);
            }
            if Instant::now() >= deadline {
                return Err(AuthError::TimedOut);
            }
            match self.listener.accept() {
                Ok((stream, _)) => {
                    // A broken or unrelated connection must not end the sign-in.
                    if let Ok(Some(outcome)) = self.answer(stream) {
                        return outcome;
                    }
                }
                Err(e) if e.kind() == io::ErrorKind::WouldBlock => {
                    std::thread::sleep(Duration::from_millis(50));
                }
                Err(e) => return Err(e.into()),
            }
        }
    }

    fn answer(&self, mut stream: TcpStream) -> io::Result<Option<Result<String, AuthError>>> {
        stream.set_nonblocking(false)?;
        stream.set_read_timeout(Some(Duration::from_secs(2)))?;
        stream.set_write_timeout(Some(Duration::from_secs(2)))?;
        let target = read_target(&mut stream)?;
        let outcome = target.and_then(|t| read_callback(&t, &self.state));
        let (status, text) = match &outcome {
            Some(Ok(_)) => ("200 OK", "Spotify is connected. You can close this tab."),
            Some(Err(_)) => ("200 OK", "Spotify was not connected. Return to Kelpline."),
            None => ("404 Not Found", "Nothing here."),
        };
        // On a phone there is a way back to the app, as its window isn't in sight.
        let (kind, text) = match cfg!(target_os = "android") {
            true => ("html", BACK.replace("{text}", text)),
            false => ("plain", text.to_owned()),
        };
        write!(
            stream,
            "HTTP/1.1 {status}\r\nContent-Type: text/{kind}; charset=utf-8\r\n\
             Content-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n{text}",
            text.len()
        )?;
        Ok(outcome)
    }
}

/// Reads the request's path and query, up to a fixed limit.
fn read_target(stream: &mut impl Read) -> io::Result<Option<String>> {
    let mut data = Vec::new();
    let mut chunk = [0u8; 1024];
    while !data.windows(4).any(|w| w == b"\r\n\r\n") {
        let n = stream.read(&mut chunk)?;
        if n == 0 || data.len() + n > 16 * 1024 {
            return Ok(None);
        }
        data.extend_from_slice(&chunk[..n]);
    }
    let head = String::from_utf8_lossy(&data);
    let mut parts = head.lines().next().unwrap_or_default().split(' ');
    Ok(match (parts.next(), parts.next()) {
        (Some("GET"), Some(target)) => Some(target.to_owned()),
        _ => None,
    })
}

/// Returns `None` for anything that is not the answer to this sign-in, including
/// a reply whose `state` does not match.
fn read_callback(target: &str, expected_state: &str) -> Option<Result<String, AuthError>> {
    let url = Url::parse("http://127.0.0.1").ok()?.join(target).ok()?;
    if url.path() != CALLBACK_PATH {
        return None;
    }
    let get = |name: &str| {
        url.query_pairs()
            .find(|(key, _)| key == name)
            .map(|(_, value)| value.into_owned())
    };
    if get("state")? != expected_state {
        return None;
    }
    if let Some(error) = get("error") {
        return Some(Err(match error.as_str() {
            "access_denied" => AuthError::Declined,
            _ => AuthError::Refused(error),
        }));
    }
    get("code").map(Ok)
}

/// Gets a new access token. `SessionEnded` means the user must sign in again.
pub fn refresh(client_id: &ClientId, refresh: &Secret) -> Result<Session, AuthError> {
    refresh_at(TOKEN_URL, client_id, refresh)
}

fn refresh_at(url: &str, client_id: &ClientId, refresh: &Secret) -> Result<Session, AuthError> {
    request_session(
        url,
        &[
            ("grant_type", "refresh_token"),
            ("refresh_token", refresh.expose()),
            ("client_id", client_id.as_str()),
        ],
        Some(refresh),
    )
}

fn request_session(
    url: &str,
    form: &[(&str, &str)],
    previous: Option<&Secret>,
) -> Result<Session, AuthError> {
    let network = |e: ureq::Error| AuthError::Network(e.to_string());
    let agent: ureq::Agent = ureq::Agent::config_builder()
        .timeout_global(Some(Duration::from_secs(20)))
        .http_status_as_error(false)
        .build()
        .into();
    let started = Instant::now();
    let mut response = agent
        .post(url)
        .send_form(form.iter().copied())
        .map_err(network)?;
    let status = response.status().as_u16();
    let body = response.body_mut().read_to_string().map_err(network)?;
    read_session(status, &body, previous, started)
}

fn read_session(
    status: u16,
    body: &str,
    previous: Option<&Secret>,
    started: Instant,
) -> Result<Session, AuthError> {
    #[derive(Deserialize)]
    struct Reply {
        access_token: Secret,
        expires_in: u32,
        refresh_token: Option<Secret>,
    }
    #[derive(Deserialize)]
    struct Failure {
        error: String,
    }

    if !(200..300).contains(&status) {
        return Err(match serde_json::from_str::<Failure>(body) {
            Ok(f) if f.error == "invalid_grant" => AuthError::SessionEnded,
            Ok(f) => AuthError::Refused(f.error),
            Err(_) => AuthError::Refused(format!("status {status}")),
        });
    }
    let reply: Reply = serde_json::from_str(body).map_err(|_| AuthError::BadReply)?;
    Ok(Session {
        access: reply.access_token,
        // Spotify may leave this out of a refresh, meaning the old one still works.
        refresh: reply
            .refresh_token
            .or_else(|| previous.cloned())
            .ok_or(AuthError::BadReply)?,
        expires_at: started + Duration::from_secs(reply.expires_in.into()),
    })
}

/// The long-lived token in Windows Credential Manager. Access tokens are only
/// ever held in memory.
pub struct TokenStore(keyring::Entry);

impl TokenStore {
    pub fn new(client_id: &ClientId) -> Result<Self, AuthError> {
        Self::named("Kelpline Spotify", client_id.as_str())
    }

    fn named(service: &str, user: &str) -> Result<Self, AuthError> {
        Ok(Self(keyring::Entry::new(service, user)?))
    }

    pub fn load(&self) -> Result<Option<Secret>, AuthError> {
        match self.0.get_password() {
            Ok(token) => Ok(Some(Secret(token))),
            Err(keyring::Error::NoEntry) => Ok(None),
            Err(e) => Err(e.into()),
        }
    }

    pub fn save(&self, token: &Secret) -> Result<(), AuthError> {
        Ok(self.0.set_password(token.expose())?)
    }

    pub fn clear(&self) -> Result<(), AuthError> {
        match self.0.delete_credential() {
            Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
            Err(e) => Err(e.into()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{collections::HashMap, thread};

    const ID: &str = "0123456789abcdef0123456789abcdef";
    const WAIT: Duration = Duration::from_secs(10);

    fn client() -> ClientId {
        ClientId::parse(ID).unwrap()
    }

    fn query(url: &str) -> HashMap<String, String> {
        Url::parse(url)
            .unwrap()
            .query_pairs()
            .into_owned()
            .collect()
    }

    fn visit(redirect: &str, query: &str) -> String {
        let url = Url::parse(redirect).unwrap();
        let mut stream = TcpStream::connect(("127.0.0.1", url.port().unwrap())).unwrap();
        write!(
            stream,
            "GET {}{query} HTTP/1.1\r\nHost: x\r\n\r\n",
            url.path()
        )
        .unwrap();
        let mut reply = String::new();
        stream.read_to_string(&mut reply).unwrap();
        reply
    }

    /// A stand-in token endpoint that answers once and returns the form it got.
    fn token_server(
        status: &str,
        body: &str,
    ) -> (String, thread::JoinHandle<HashMap<String, String>>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/token", listener.local_addr().unwrap());
        let reply = format!(
            "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
            body.len()
        );
        let handle = thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            stream.set_read_timeout(Some(WAIT)).unwrap();
            let mut data = Vec::new();
            let mut chunk = [0u8; 4096];
            loop {
                let n = stream.read(&mut chunk).unwrap();
                assert!(n > 0, "request ended early");
                data.extend_from_slice(&chunk[..n]);
                let text = String::from_utf8_lossy(&data);
                if let Some((head, form)) = text.split_once("\r\n\r\n") {
                    let length: usize = head
                        .lines()
                        .filter_map(|l| l.split_once(':'))
                        .find(|(k, _)| k.eq_ignore_ascii_case("content-length"))
                        .map(|(_, v)| v.trim().parse().unwrap())
                        .expect("form has a length");
                    if form.len() >= length {
                        let form = url::form_urlencoded::parse(form.as_bytes())
                            .into_owned()
                            .collect();
                        stream.write_all(reply.as_bytes()).unwrap();
                        return form;
                    }
                }
            }
        });
        (url, handle)
    }

    #[test]
    fn challenge_matches_the_rfc_7636_example() {
        assert_eq!(
            challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        );
    }

    #[test]
    fn client_id_is_checked() {
        assert!(ClientId::parse(&format!("  {ID}\n")).is_ok());
        assert!(ClientId::parse("short").is_err());
        assert!(ClientId::parse("0123456789abcdef0123456789abcde/").is_err());
    }

    #[test]
    fn full_sign_in_exchanges_the_code_with_its_verifier() {
        let (url, server) = token_server(
            "200 OK",
            r#"{"access_token":"a","token_type":"Bearer","expires_in":3600,"refresh_token":"r"}"#,
        );
        let pending = PendingSignIn::start(client()).unwrap();
        let asked = query(&pending.browser_url());
        assert_eq!(asked["code_challenge_method"], "S256");

        let browser = thread::spawn({
            let (redirect, state) = (asked["redirect_uri"].clone(), asked["state"].clone());
            move || {
                assert!(visit(&redirect, "?code=forged&state=wrong").contains("404"));
                visit(&redirect, &format!("?code=good&state={state}"))
            }
        });
        let session = pending
            .finish_at(&url, WAIT, &AtomicBool::new(false))
            .unwrap();
        assert!(browser.join().unwrap().contains("Spotify is connected"));

        let sent = server.join().unwrap();
        assert_eq!(sent["code"], "good");
        assert_eq!(sent["redirect_uri"], asked["redirect_uri"]);
        assert_eq!(challenge(&sent["code_verifier"]), asked["code_challenge"]);
        assert_eq!(session.refresh.expose(), "r");
        assert!(!session.needs_refresh(Instant::now()));
        assert!(session.needs_refresh(Instant::now() + Duration::from_secs(3550)));
    }

    #[test]
    fn declining_cancelling_and_waiting_too_long_are_distinct() {
        assert!(matches!(
            read_callback("/callback?error=access_denied&state=s", "s"),
            Some(Err(AuthError::Declined))
        ));
        let start = || PendingSignIn::start(client()).unwrap();
        assert!(matches!(
            start().finish(WAIT, &AtomicBool::new(true)),
            Err(AuthError::Cancelled)
        ));
        assert!(matches!(
            start().finish(Duration::ZERO, &AtomicBool::new(false)),
            Err(AuthError::TimedOut)
        ));
    }

    #[test]
    fn refresh_keeps_the_old_token_when_none_is_sent() {
        let (url, server) = token_server("200 OK", r#"{"access_token":"a2","expires_in":3600}"#);
        let session = refresh_at(&url, &client(), &Secret("old".into())).unwrap();
        assert_eq!(session.refresh.expose(), "old");
        assert_eq!(server.join().unwrap()["grant_type"], "refresh_token");
    }

    #[test]
    fn an_expired_session_asks_for_a_new_sign_in() {
        let (url, server) = token_server("400 Bad Request", r#"{"error":"invalid_grant"}"#);
        let result = refresh_at(&url, &client(), &Secret("old".into()));
        assert!(matches!(result, Err(AuthError::SessionEnded)));
        server.join().unwrap();
    }

    #[test]
    fn secrets_are_hidden_from_debug_output() {
        assert_eq!(format!("{:?}", Secret("token".into())), "[hidden]");
    }

    #[test]
    fn credential_manager_round_trip() {
        let user = format!("test-{}", random_token().unwrap());
        let store = TokenStore::named("Kelpline Test", &user).unwrap();
        assert_eq!(store.load().unwrap(), None);
        store.save(&Secret("value".into())).unwrap();
        let loaded = store.load();
        store.clear().unwrap();
        assert_eq!(loaded.unwrap(), Some(Secret("value".into())));
        assert_eq!(store.load().unwrap(), None);
        store.clear().unwrap();
    }
}
