// Stands in for Spotify's small player as a page of its own, and speaks as it does. Songs
// with "Shy" in their address are previews until someone has signed in at /login. After
// the first song there is an advertisement, as with a Free account.
const log = what => fetch('/pressed/' + what);
const uri = 'spotify:' + location.pathname.split('/').slice(2).join(':');
const signedIn = document.cookie.includes('someone');
const whole = signedIn || !uri.includes('Shy');
let [at, paused, long, now, wait] = [0, true, whole ? 200000 : 30000, uri, 0];
const box = document.createElement('div');
box.style.cssText = 'position:fixed;inset:0;border-radius:12px;background:#1fa34a;color:#fff;font:600 14px sans-serif;padding:16px;box-sizing:border-box;word-break:break-all';
document.body.append(box);
const tell = (type, payload) => window.parent.postMessage({ type, payload }, '*');
const show = () => { box.textContent = `Stand-in player: ${now} ${paused ? 'paused' : 'playing'} ${Math.round(at / 1000)} of ${long / 1000}`; };
const update = () => { show(); tell('playback_update', { playingURI: now, position: at, duration: long, isPaused: paused, isBuffering: false }); };
// Sound that nobody can hear, so that Windows' mixer knows about it.
const sound = new AudioContext(), silence = sound.createGain(), tone = sound.createOscillator();
silence.gain.value = 0;
tone.connect(silence).connect(sound.destination);
tone.start();
const song = () => { [now, at, paused, long] = [uri, 0, false, whole ? 200000 : 30000]; log('starts-' + (whole ? 'whole' : 'preview')); update(); };
const begin = () => {
  if (!uri.endsWith('Song1') || sessionStorage.ad) return song();
  sessionStorage.ad = 'heard';
  [now, at, paused, long] = ['spotify:ad:made', 0, false, 15000];
  log('starts-ad'); update();
  setTimeout(song, 1500);
};
setInterval(() => {
  if (paused) return;
  at += 500;
  if (at >= long) [at, paused] = [0, true];
  update();
}, 500);
const obey = {
  play: begin,
  resume() { paused = false; log('resume'); update(); },
  pause() { paused = true; log('pause'); update(); },
  seek({ timestamp }) { at = timestamp * 1000; log('seek-' + timestamp); update(); },
};
addEventListener('message', e => obey[e.data?.command]?.(e.data));
log('load-' + uri.replaceAll(':', '-'));
show();
setTimeout(() => tell('ready'), 150);
