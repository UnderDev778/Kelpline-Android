# Privacy

Kelpline has no server, no account of its own, no ads and no statistics. Nothing is collected.

**What it keeps on your phone.**

| What | Where |
|---|---|
| The client ID and the sign-in from Spotify | Locked with a key in Android's key store. It is never part of a backup |
| Look, equaliser and other settings, what was heard here, the queue, what you looked for lately, and what you keep without Spotify | The app's own folder, and your backup if Android makes one |
| Covers, up to 60 MB | The app's cache |
| The names in your playlists and liked songs, for the times without internet | The app's own folder, never in a backup. They go when you log out, or after 60 days |
| Songs that you download or copy from your PC | The phone's Music folder, in one of their own. They stay when Kelpline is removed |
| What Spotify's player keeps for itself | The app's own folder, never in a backup |

**What goes where.**

- To Spotify: signing in on its own page, in Kelpline or in your browser, and what you search,
  open, like and play with your account. Its player learns what you play, as its
  [privacy policy](https://www.spotify.com/privacy) says.
- To LRCLIB (`lrclib.net`), while the lyrics are open: the name, artist, album and length of the
  song.
- For the suggestions, at most every six hours: the names of up to twelve songs that you heard
  or liked here go to ListenBrainz (`labs.api.listenbrainz.org`), and the country to Apple
  (`rss.applemarketingtools.com`), for what is popular there.
- Without an account, what you search goes to Apple's open song search (`itunes.apple.com`), which
  also has the covers, and the songs that are found to ListenBrainz. A Spotify link that you
  paste is looked up at `open.spotify.com`.
- To the Internet Archive (`archive.org`), only while you look for free music there: what you
  search, and which songs you download.
- To GitHub (`api.github.com`), once a day when you open Kelpline: the question what the newest
  version is. If you press **Update**, it is downloaded from there. You can switch the question
  off under **Settings > About and updates**.
- Songs from your PC come straight from it, through your own Wi-Fi. That page is only open while
  you look at it in Kelpline, and has a code of six letters. It isn't encrypted, so don't use it
  in a Wi-Fi that strangers share.

None of them is told who you are by Kelpline, but as with every website they see your internet
address.

**What it may do.** Android asks before Kelpline looks for music files on the phone, and before
Android 10 also before it saves any. It uses the internet, plays in the background, and changes
the sound for the equaliser. The first time you update it, Android asks whether Kelpline may
install apps. It only ever installs newer versions of itself. It asks for nothing else.

**The file with everything.** **Settings > Save everything** writes your playlists, looks and
settings into a file where you want it. Your sign-in is never in it.

**Ending it.** **Log out**, on the page of your account, removes the sign-in and the cookies of
Spotify's page. To take the permission back at Spotify, remove your app at
[spotify.com/account/apps](https://www.spotify.com/account/apps). Removing Kelpline removes
everything else, apart from the songs in the Music folder.
