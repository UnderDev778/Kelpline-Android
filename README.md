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

- **In the song's colours.** The whole app takes its colours from the cover of the song that
  plays, and goes over to the next one smoothly. 25 looks, and everything in them can be
  changed.
- **Sing along.** The words light up letter by letter as they are sung, and glow. Press a line
  to jump there.
- **A bar of liquid glass.** Hold it, and a drop comes off that you slide to another page.
- **Plays by itself.** Spotify's app isn't needed. Playlists, liked songs, search, the queue,
  shuffle, a sleep timer, and moving the music to your television or speaker.
- **Loud.** An equaliser with ready-made sounds, and extra volume.
- **Your own files** play as well, without any account.
- **Light.** The download is 8 MB. It opens in a blink and keeps playing with the screen off.

There is also [Kelpline for Windows](https://github.com/UnderDev778/Kelpline). A look that you
copy on one can be pasted on the other.

## Get it

1. On your phone, download `Kelpline.apk` from the
   [newest release](https://github.com/UnderDev778/Kelpline-Android/releases/latest).
2. Open it. Android warns about apps that don't come from the Play Store, and asks once
   whether your browser may install them.

It needs Android 8 or newer and a 64-bit phone, which nearly all since 2017 are. The glass
bends light from Android 13 on, and blurs from Android 12 on.

## Connect Spotify

**This needs Spotify Premium.** On phones, Spotify lets only Premium accounts play in other
apps. With a Free account you can use Kelpline for Windows, and here your own files.

Spotify also wants every app like this to have a code of your own. It takes about five minutes,
once, and Kelpline shows each step under the person at the top right:

1. Open [Spotify's page for developers](https://developer.spotify.com/dashboard), sign in and
   press **Create app**. Choose any name, tick **Web API** and **Web Playback SDK**, and enter
   this address: `http://127.0.0.1:8000/callback`
2. Copy the **Client ID** and paste it in Kelpline.
3. Press **Sign in to Spotify**. You type your password on Spotify's own page, and Kelpline
   never sees it.

If you use Kelpline for Windows with a code of your own, take the same one.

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

Your build is signed with your own debug key. Android only updates an app with one that has the
same key, so take the other one off first. [How it is built](docs/ARCHITECTURE.md).

The code is under the [MIT licence](LICENSE). The font is Sofia Sans, under the
[SIL Open Font License](docs/font-license.txt).
