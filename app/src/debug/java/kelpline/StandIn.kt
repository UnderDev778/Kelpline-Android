package kelpline

/** A made-up player for checks, which acts like Spotify's without a sound or an account. */
object StandIn {
    /** Whether the made-up account is one without Premium. */
    var free = false

    val player: String? get() = "const free = $free;\n$SCRIPT"

    private val SCRIPT = """
        window.Spotify = { Player: class {
          constructor(o) { this.on = {}; this.songs = []; this.at = 0; this.ms = 0; this.paused = true; this.since = 0; setInterval(() => this.tick(), 200); }
          addListener(name, what) { this.on[name] = what; return true; }
          connect() { setTimeout(() => free ? this.on.account_error({ message: 'not premium' }) : this.on.ready({ device_id: 'phone' }), 300); }
          activateElement() {}
          place() { return this.paused ? this.ms : this.ms + Date.now() - this.since; }
          tell() {
            const t = s => s && ({ uri: s.uri, name: s.name, duration_ms: s.duration_ms, artists: s.artists,
              album: { name: s.album?.name, uri: s.album?.uri, images: [{ url: s.image, width: 640 }] } });
            this.on.player_state_changed({ paused: this.paused, position: this.place(), duration: this.songs[this.at].duration_ms,
              track_window: { current_track: t(this.songs[this.at]), previous_tracks: this.songs.slice(0, this.at + (this.over ? 1 : 0)).slice(-2).map(t), next_tracks: this.songs.slice(this.at + 1, this.at + 3).map(t) } });
          }
          put(songs, ms) { this.songs = songs; this.at = 0; this.go(ms); }
          go(ms) { this.over = false; this.ms = ms; this.since = Date.now(); this.paused = false; this.tell(); }
          tick() {
            if (this.paused || !this.songs.length || this.place() < this.songs[this.at].duration_ms) return;
            if (this.at + 1 < this.songs.length) { this.at++; this.go(0); } else { this.over = true; this.paused = true; this.ms = 0; this.tell(); }
          }
          pause() { if (this.paused || !this.songs.length) return; this.ms = this.place(); this.paused = true; this.tell(); }
          resume() { if (!this.paused) return; this.since = Date.now(); this.paused = false; this.tell(); }
          seek(ms) { this.ms = ms; this.since = Date.now(); this.tell(); }
          setVolume() {}
        } };
        onSpotifyWebPlaybackSDKReady();
    """.trimIndent()
}
