//! Kelpline's own copy of Soloist. The user presses one button; Kelpline gets it
//! from Spotify's download address, keeps it in its own folder, and replaces it
//! when it has expired. Soloist is never part of Kelpline's own files, because
//! Spotify doesn't let others pass it on.

use std::{
    fs::{self, File},
    io::{self, Read, Seek},
    path::{Path, PathBuf},
    time::Duration,
};

/// From Spotify's page "Downloads and updates".
const ARCHIVE: &str = "https://soloist-builds.spotifycdn.com/soloist_release_windows_x86_64.zip";
const EXE: &str = "soloist.exe";
/// Its licences have to stay with it.
const LICENCES: &str = "THIRD_PARTY_LICENSES.txt";
const MOST_BYTES: u64 = 200 * 1024 * 1024;

#[derive(Debug, thiserror::Error)]
pub enum FetchError {
    #[error("The player couldn't be downloaded from Spotify: {0}")]
    Network(String),
    #[error("Spotify's download didn't hold the player.")]
    Empty,
    #[error("The player couldn't be saved: {0}")]
    Io(#[from] io::Error),
}

/// Where Kelpline keeps it.
pub fn folder() -> Option<PathBuf> {
    std::env::var_os("LOCALAPPDATA").map(|dir| Path::new(&dir).join("Kelpline").join("player"))
}

pub fn is_own(exe: &Path) -> bool {
    folder().is_some_and(|folder| exe == folder.join(EXE))
}

/// Brings a Soloist that the user downloaded into Kelpline's folder, so that the
/// download can be deleted. Anything else is left where it is.
pub fn adopt(exe: &Path, folder: &Path) -> io::Result<PathBuf> {
    let own = folder.join(EXE);
    let is_soloist = exe
        .file_name()
        .is_some_and(|name| name.eq_ignore_ascii_case(EXE));
    if exe == own || !is_soloist || !exe.is_file() {
        return Ok(exe.to_owned());
    }
    put(File::open(exe)?, &own)?;
    if let Ok(text) = File::open(exe.with_file_name(LICENCES)) {
        put(text, &folder.join(LICENCES))?;
    }
    Ok(own)
}

/// Writes a file whole or not at all.
fn put(from: impl Read, to: &Path) -> io::Result<()> {
    if let Some(folder) = to.parent() {
        fs::create_dir_all(folder)?;
    }
    let part = to.with_extension("part");
    let mut file = File::create(&part)?;
    io::copy(&mut from.take(MOST_BYTES), &mut file)?;
    drop(file);
    fs::rename(part, to)
}

/// Downloads the current Soloist into this folder. It must not be running.
pub fn fetch(folder: &Path) -> Result<PathBuf, FetchError> {
    let network = |e: ureq::Error| FetchError::Network(e.to_string());
    let agent: ureq::Agent = ureq::Agent::config_builder()
        .timeout_connect(Some(Duration::from_secs(20)))
        .timeout_global(Some(Duration::from_secs(600)))
        .build()
        .into();
    let mut reply = agent.get(address()).call().map_err(network)?;
    let archive = folder.join("download.zip");
    put(
        reply.body_mut().with_config().limit(MOST_BYTES).reader(),
        &archive,
    )
    .map_err(|e| FetchError::Network(e.to_string()))?;
    let unpacked = unpack(File::open(&archive)?, folder);
    let _ = fs::remove_file(archive);
    unpacked
}

fn address() -> String {
    #[cfg(feature = "screen-check")]
    if let Ok(address) = std::env::var("KELPLINE_CHECK_PLAYER") {
        return address;
    }
    ARCHIVE.to_owned()
}

/// Takes out the player and its licences, wherever in the archive they are. Names
/// from the archive are only compared, never used as a place to write to.
fn unpack(archive: impl Read + Seek, folder: &Path) -> Result<PathBuf, FetchError> {
    let mut archive = zip::ZipArchive::new(archive).map_err(|_| FetchError::Empty)?;
    let mut found = None;
    for i in 0..archive.len() {
        let Ok(mut file) = archive.by_index(i) else {
            continue;
        };
        let name = file.name().rsplit(['/', '\\']).next();
        let name = name.unwrap_or_default().to_owned();
        if name.eq_ignore_ascii_case(EXE) {
            // Every Windows program starts with these two letters.
            let mut start = [0; 2];
            if file.read_exact(&mut start).is_err() || &start != b"MZ" {
                return Err(FetchError::Empty);
            }
            let own = folder.join(EXE);
            put(start.chain(&mut file), &own)?;
            found = Some(own);
        } else if name.eq_ignore_ascii_case(LICENCES) {
            put(&mut file, &folder.join(LICENCES))?;
        }
    }
    found.ok_or(FetchError::Empty)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Cursor, Write};

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(name: &str) -> Self {
            let dir = std::env::temp_dir().join(format!("kelp-own-{name}-{}", std::process::id()));
            fs::create_dir_all(&dir).unwrap();
            Self(dir)
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    fn archive(files: &[(&str, &[u8])]) -> Cursor<Vec<u8>> {
        let mut zip = zip::ZipWriter::new(Cursor::new(Vec::new()));
        for (name, bytes) in files {
            zip.start_file(*name, zip::write::SimpleFileOptions::default())
                .unwrap();
            zip.write_all(bytes).unwrap();
        }
        zip.finish().unwrap()
    }

    #[test]
    fn only_the_player_and_its_licences_are_taken_out() {
        let dir = TempDir::new("unpack");
        let own = dir.0.join("player");
        let files: &[(&str, &[u8])] = &[
            ("soloist_release/soloist.exe", b"MZ program"),
            ("soloist_release/THIRD_PARTY_LICENSES.txt", b"licences"),
            ("../../evil.exe", b"MZ other"),
        ];
        let exe = unpack(archive(files), &own).unwrap();
        assert_eq!(fs::read(&exe).unwrap(), b"MZ program");
        assert_eq!(fs::read_dir(&own).unwrap().count(), 2);
        assert_eq!(fs::read_dir(&dir.0).unwrap().count(), 1);
        // A newer one replaces it.
        unpack(archive(&[("soloist.exe", b"MZ newer")]), &own).unwrap();
        assert_eq!(fs::read(&exe).unwrap(), b"MZ newer");
    }

    #[test]
    fn a_wrong_download_changes_nothing() {
        let dir = TempDir::new("wrong");
        for bad in [
            archive(&[("readme.txt", b"hello")]),
            archive(&[("soloist.exe", b"<html>")]),
            Cursor::new(b"<html>not here</html>".to_vec()),
        ] {
            assert!(matches!(unpack(bad, &dir.0), Err(FetchError::Empty)));
        }
        assert_eq!(fs::read_dir(&dir.0).unwrap().count(), 0);
    }

    #[test]
    fn a_downloaded_player_is_brought_in_and_others_are_left_alone() {
        let dir = TempDir::new("adopt");
        let own = dir.0.join("own");
        let theirs = dir.0.join("Soloist.exe");
        fs::write(&theirs, b"MZ").unwrap();
        let exe = adopt(&theirs, &own).unwrap();
        assert_eq!(exe, own.join("soloist.exe"));
        assert!(exe.is_file() && theirs.is_file());
        assert_eq!(adopt(&exe, &own).unwrap(), exe);
        let other = dir.0.join("other.exe");
        fs::write(&other, b"MZ").unwrap();
        assert_eq!(adopt(&other, &own).unwrap(), other);
    }
}
