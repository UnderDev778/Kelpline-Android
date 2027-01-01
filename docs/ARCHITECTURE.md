# How it is built

- `rust/` has everything that needs no window: the account, search, the library, suggestions,
  lyrics with their times, and the colours of a cover. Most of it is the same as in
  [Kelpline for Windows](https://github.com/UnderDev778/Kelpline), so a song has the same
  colours on both.
  - `crates/kelp-spotify` and `crates/kelp-update` are taken over as they are.
  - `shared/` are single files of the Windows app: `palette.rs`, `theme.rs`, `settings.rs` and
    `songlist.rs`.
  - `crates/kelp-phone` is the bridge. There is one way in: a question by name with JSON, and an
    answer in JSON. The few things that the shared files take from GPUI are in `colour.rs`.
    `free.rs` finds and downloads music from the Internet Archive, only with a licence that allows
    it. `receive.rs` is the small page that takes songs from a PC in the same Wi-Fi.
- `app/` is the app, in Kotlin with Compose and without Material.

| File | Has |
|---|---|
| `App.kt` | Everything that lives as long as the app: account, library, look |
| `Core.kt`, `Safe.kt` | The way to the Rust part, and where the sign-in is kept |
| `Player.kt` | The order of the songs, whoever makes the sound |
| `Voice.kt` | Spotify's web player, on a page that nobody sees |
| `MusicService.kt` | Files, and what Android shows on the lock screen |
| `Fade.kt` | Quiet for a moment around a skip, so that nothing ticks |
| `Sound.kt` | Equaliser and extra volume, through Android's own sound effects |
| `Downloads.kt` | Songs that are saved on the phone |
| `Shelf.kt` | What was read from the account, for the times without internet |
| `Keep.kt`, `Grip.kt` | The plus with all the places for a song, and the handle beside long lists |
| `Updates.kt` | Newer versions: finding, downloading and installing them |
| `Backup.kt` | Everything in one file, the same as in the Windows app |
| `Widget.kt` | The song on the home screen |
| `Paint.kt`, `Parts.kt` | Colours that move from song to song, buttons, rows |
| `Glass.kt`, `Scene.kt` | Panels of glass, and what is drawn behind the pages |
| `Tabs.kt` | The bar at the bottom with its drop of glass |
| `Login.kt` | Logging in, on Spotify's own page inside Kelpline |
| `Now.kt`, `Lyrics.kt`, `Pages.kt`, `Files.kt`, `Paste.kt` | The pages |
| `Settings.kt`, `Looks.kt`, `Equaliser.kt` | The settings |

Colours are only read while drawing, so a new song needs no new layout. The drop of glass is a
small shader that sees the page and the bar behind it.

## Why only Premium

The Web Playback SDK plays only for Premium accounts. On Windows, Free accounts use Spotify's
small web player. On phones that one gives only previews, also to people who are signed in, and
Kelpline doesn't pretend to be a PC to get around that.

## Updates

`kelp-update` asks GitHub for the newest release and takes its `Kelpline.apk`, if GitHub also says
which SHA-256 it has. `Updates.kt` compares the file's signature with its own and gives it to
Android's `PackageInstaller`. The first time Android wants to be asked, and from Android 12 on not
again after that. Android ends the app for it, so the place in the song is kept before. All
versions since 0.2.0 have the same key; `release.ps1` stops if a new one hasn't.

## Checks

`app/src/test` runs the real screens on a PC with Robolectric: it opens every page, presses every
button, moves the queue, and tries other sizes of a screen. The Rust part is built for the PC for
that. With `-Psite=http://127.0.0.1:PORT` it uses the made-up services from below. What it can't
show is Spotify's pages and players, and what Android does with an update.

`.\gradlew assembleSwift` makes a copy for checks beside the real app. It has no icon, plays
without a sound, and uses made-up services if a file tells it to:

```powershell
cargo run --manifest-path rust\Cargo.toml -p kelp-spotify --example stand_in_api -- C:\some\folder
adb reverse tcp:PORT tcp:PORT   # the port is in C:\some\folder\api.port
# /sdcard/Android/data/io.github.underdev778.kelpline.check/files/site
#   http://127.0.0.1:PORT
#   account                     # or "free" for one without Premium, or "none"
```

For that, `rust.ps1` has to be run in a debug build with the feature `kelp-phone/screen-check`,
and Gradle told where it is with `-PrustCheck=<folder>`. Every name and cover in the pictures of
the README comes from these services.
