<p align="center"><img src="docs/logo.png" width="96" alt=""></p>
<h1 align="center">Kelpline for Android</h1>
<p align="center"><b>Your music in the colours of the song.</b><br>
An unofficial music player for Android. It works with your Spotify Premium account, without
Spotify's app, and also plays your own files.</p>

| | | |
|---|---|---|
| ![Home](docs/shots/home.png) | ![The song](docs/shots/song.png) | ![Lyrics that light up](docs/shots/lyrics.png) |
| ![Equaliser](docs/shots/equaliser.png) | ![Looks](docs/shots/settings.png) | |

![A drop of glass that is slid from page to page](docs/shots/glass.png)

The pictures are of version 0.1.0. Newer ones have more looks and other settings.

- **In the song's colours.** The whole app takes its colours from the cover of the song that
  plays, and goes over to the next one smoothly.
- **33 looks, and some are built differently.** Records and tapes that turn, stars or a horizon
  behind every page, a wave in place of the line, bars that float or lie at the edge.
  Everything in them can be changed.
- **Sing along.** The words light up letter by letter as they are sung, and glow. Press a line
  to jump there.
- **A bar of liquid glass.** Hold it, and a drop comes off that you slide to another page.
- **Plays by itself.** Spotify's app isn't needed. Playlists, liked songs, search, the queue,
  shuffle, a sleep timer, and moving the music to your television or speaker.
- **Loud.** An equaliser whose line you pull with your finger, ready-made sounds, sounds of your
  own, and extra volume.
- **Your own files** play as well, without any account.
- **Long playlists.** Pull the handle beside the list, and it says where you are: 312 of 1000.
- **One plus for everything.** It shows all your playlists and Liked songs, and where a song is
  already.
- **Without internet.** Keep your own files in Kelpline, copy songs from your PC over your Wi-Fi,
  and download music that its makers give away. When you're offline your lists are still there,
  and every song plays that you also have as a file. Songs from Spotify are protected and can't be
  saved.
- **Goes on where you stopped.** The queue and the place in the song are still there when you open
  it again. Songs in the queue can be moved, and a widget for the home screen has the buttons.
- **Updates itself.** Kelpline tells you when there is a newer version, and one press installs it.
- **Yours.** All your playlists, looks and settings go into one file, for another phone or your PC.
- **Light.** The download is 9 MB. It opens in a blink and keeps playing with the screen off.

There is also [Kelpline for Windows](https://github.com/UnderDev778/Kelpline). A look that you
copy on one can be pasted on the other.

## Get it

1. On your phone, download `Kelpline.apk` from the
   [newest release](https://github.com/UnderDev778/Kelpline-Android/releases/latest).
2. Open it. Android warns about apps that don't come from the Play Store, and asks once
   whether your browser may install them.

**If you have version 0.1.0,** remove it first, as it was signed with another key. From 0.2.0 on,
new versions go over the old one. Since 5.0.0 Kelpline finds and installs them by itself.

It needs Android 8 or newer and a 64-bit phone, which nearly all since 2017 are. The glass
bends light from Android 13 on, and blurs from Android 12 on.

## Connect Spotify

**This needs Spotify Premium.** On phones, Spotify lets only Premium accounts play in other
apps. With a Free account you can use Kelpline for Windows, and here your own files.

Press the person at the top right, and then **Log in with Spotify**. Spotify also wants every app
like this to be registered under your own name, once. Kelpline opens Spotify's page for that and
fills it in:

1. Sign in on Spotify's own page. Kelpline doesn't read what you type there.
2. The first time, read Spotify's terms, tick them and press **Save**. That part is only yours to
   do.
3. Press **Agree**, and your music is here.

On your next phone, or if you use Kelpline on your PC already, you only sign in and agree, as
Kelpline finds the entry that is there. A sign-in lasts half a year. After that Spotify wants to
see you once more.

Signing in with Google doesn't work on a page inside an app, because Google doesn't allow it.
Type the e-mail address of your Google account instead, and Spotify sends you a code. Or take
**More ways** and then your browser. There you can also enter a
Client ID that you have already, such as the one from Kelpline for Windows. The address to give
to Spotify is `http://127.0.0.1:8000/callback`.

## Good to know

- Kelpline is not made, checked or supported by Spotify, and contains none of its code. The
  music comes from Spotify's own
  [Web Playback SDK](https://developer.spotify.com/documentation/web-playback-sdk). Spotify is a
  trademark of Spotify AB.
- The words of songs come from [LRCLIB](https://lrclib.net), a free collection that anyone can
  add to. Some songs have none, or only words without times.
- While a song from Spotify plays, the equaliser changes the sound of the whole phone, as
  Spotify's player doesn't tell which sound is its own. It stops together with the music.
- Nothing is collected. [What is kept, and what goes where](docs/PRIVACY.md).

## For developers

With Java 21, Rust and Google's `sdkmanager`, on Windows:

```powershell
sdkmanager "platforms;android-37.2" "build-tools;37.0.0" "ndk;28.2.13676358"
rustup toolchain install 1.100.1 --target aarch64-linux-android
.\rust.ps1 -Sdk $env:ANDROID_HOME
.\gradlew assembleRelease
```

The screens can be tried on the PC, without a phone. This opens every page and presses every
button, and `-Ppictures=<folder>` keeps a picture of each:

```powershell
cargo build --manifest-path rust\Cargo.toml -p kelp-phone --features screen-check
.\gradlew testDebugUnitTest "-PrustHost=$PWD\rust\target\debug"
```

Your build is signed with your own debug key. Android only updates an app with one that has the
same key, so take the other one off first. `release.ps1` builds what is released, and stops if
it has another signature than the versions before. [How it is built](docs/ARCHITECTURE.md).

The code is under the [MIT licence](LICENSE). The font is Sofia Sans, under the
[SIL Open Font License](docs/font-license.txt).
