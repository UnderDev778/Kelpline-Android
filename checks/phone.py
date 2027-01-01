"""Uses the real app on an emulated phone: starts it, plays files, takes the internet away, and keeps
pictures of it in `checks/pictures`. Nothing is made up here but the files: the songs and covers
come from the open catalogue, as for everybody who isn't signed in.

    python3 checks/phone.py Kelpline.apk

It needs one running emulator or phone that `adb` can see, and `ffmpeg`.
"""
import re, subprocess, sys, tempfile, time, xml.etree.ElementTree as tree
from pathlib import Path

APP = "io.github.underdev778.kelpline"
PICTURES = Path(__file__).parent / "pictures"
wrong = []


def adb(*what, ok=True, raw=False):
    done = subprocess.run(["adb", *what], capture_output=True, timeout=180)
    if ok and done.returncode:
        raise RuntimeError(f"adb {' '.join(what)}: {done.stderr.decode(errors='replace')}")
    return done.stdout if raw else done.stdout.decode(errors="replace")


def shell(what, ok=False):
    return adb("shell", what, ok=ok)


def check(what, right, detail=""):
    print(("ok     " if right else "WRONG  ") + what + ("" if right else f": {detail}"), flush=True)
    if not right:
        wrong.append(what)
    return right


def until(what, done, seconds=20):
    end = time.time() + seconds
    while time.time() < end:
        if done():
            return check(what, True)
        time.sleep(0.5)
    picture("wrong-" + re.sub(r"\W+", "-", what))
    return check(what, False, "it didn't happen. Seen: " + " | ".join(words()[:40]))


def seen():
    """Everything on the screen that says something, with its middle."""
    for _ in range(4):
        text = shell("uiautomator dump /sdcard/seen.xml >/dev/null 2>&1; cat /sdcard/seen.xml")
        try:
            nodes = tree.fromstring(text[text.index("<"):]).iter("node")
        except (ValueError, tree.ParseError):
            time.sleep(0.5)
            continue
        found = []
        for node in nodes:
            x0, y0, x1, y1 = map(int, re.findall(r"-?\d+", node.get("bounds")))
            for said in {node.get("text"), node.get("content-desc")} - {""}:
                found.append((said, (x0 + x1) // 2, (y0 + y1) // 2))
        return found
    return []


def words():
    return [said for said, _, _ in seen()]


def sees(text):
    return any(text in said for said in words())


def press(text, last=False, seconds=12):
    end = time.time() + seconds
    while time.time() < end:
        fits = [n for n in seen() if n[0] == text] or [n for n in seen() if n[0].startswith(text)]
        if fits:
            _, x, y = fits[-1 if last else 0]
            shell(f"input tap {x} {y}")
            time.sleep(1.2)
            return True
        time.sleep(0.5)
    picture("wrong-press-" + re.sub(r"\W+", "-", text))
    return check(f"press “{text}”", False, " | ".join(words()[:40]))


def picture(name):
    PICTURES.mkdir(exist_ok=True)
    (PICTURES / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", raw=True))


def music():
    """What Android knows about the music: whether it plays, and where it is."""
    text = shell("dumpsys media_session")
    part = text[text.find(APP):]
    state = re.search(r"state=PlaybackState \{state=(\w+)\(?(\d*)\)?, position=(-?\d+)", part)
    name = re.search(r"description=([^,\n]*)", part)
    plays = bool(state) and "3" in (state[1], state[2])
    return plays, int(state[3]) if state else -1, name[1] if name else ""


def swipe(x0, y0, x1, y1, ms=300):
    shell(f"input swipe {x0} {y0} {x1} {y1} {ms}")
    time.sleep(0.8)


def look_for(text):
    press("Search")
    shell(f"input tap 540 250")
    time.sleep(0.8)
    shell(f"input text '{text.replace(' ', '%s')}'")
    time.sleep(1)
    shell("input keyevent 111")


def songs():
    folder = Path(tempfile.mkdtemp())
    made = [("Slow Tide", "Mara Lind", 220, 6), ("Lanterns", "Mara Lind", 330, 6), ("Harbour", "The Night Ferry", 262, 40)]
    for name, artist, pitch, seconds in made:
        file = folder / f"{artist} - {name}.mp3"
        subprocess.run(["ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i", f"sine=frequency={pitch}:duration={seconds}",
                        "-metadata", f"title={name}", "-metadata", f"artist={artist}", "-metadata", "album=Checks", str(file)], check=True)
        adb("push", str(file), f"/sdcard/Music/{file.name}")
    shell("cmd media_scanner scan /sdcard/Music >/dev/null 2>&1; content call --uri content://media --method scan_volume --arg external_primary")
    shell(f"pm grant {APP} android.permission.READ_MEDIA_AUDIO")


def main(apk):
    shell(f"pm uninstall {APP}")
    check("it installs", "Success" in adb("install", "-r", apk))
    shell("settings put system accelerometer_rotation 0; cmd uimode night yes; logcat -c")
    shell("settings put global sysui_demo_allowed 1")
    for what in ("enter", "clock -e hhmm 0941", "battery -e level 100 -e plugged false", "network -e wifi show -e level 4", "notifications -e visible false"):
        shell(f"am broadcast -a com.android.systemui.demo -e command {what}")
    songs()
    began = time.time()
    print(shell(f"am start -W -n {APP}/kelpline.MainActivity"))
    until("the welcome is there", lambda: sees("Log in with Spotify"))
    print(f"       after {time.time() - began:.1f} s")
    picture("welcome")
    swipe(540, 1800, 540, 700)
    press("Start listening")
    until("suggestions come from the open catalogue", lambda: sees("Popular where you are") or sees("You may like"), 60)
    time.sleep(4)
    picture("home")

    # The phone's own files.
    press("Library")
    until("the library opens", lambda: sees("Downloads"))
    press("On this phone")
    until("the files are found", lambda: sees("Slow Tide") and sees("Harbour"))
    press("Lanterns")
    until("a file plays", lambda: music()[0])
    first = music()[1]
    time.sleep(2)
    check("its place goes on", music()[1] > first, f"{first} {music()}")
    until("the next one follows by itself", lambda: "Slow Tide" in music()[2] or "Harbour" in music()[2], 15)
    press("Harbour")
    until("the one that was pressed plays", lambda: music()[0] and "Harbour" in music()[2])
    press("Pause", last=True)
    until("it stops", lambda: not music()[0])
    press("Play", last=True)
    until("and goes on", lambda: music()[0])
    shell("input keyevent KEYCODE_MEDIA_PAUSE")
    until("a headset stops it", lambda: not music()[0])
    shell("input keyevent KEYCODE_MEDIA_PLAY")
    until("and lets it go on", lambda: music()[0])
    shell("input keyevent KEYCODE_HOME")
    time.sleep(3)
    check("it plays while the app isn't in sight", music()[0], music())
    shell("input keyevent KEYCODE_SLEEP")
    time.sleep(3)
    check("and with the screen off", music()[0], music())
    shell("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
    shell(f"am start -n {APP}/kelpline.MainActivity")
    until("it comes back as it was", lambda: sees("On this phone"))

    # The plus with all the places for a song.
    press("Add it to", last=True)
    until("the plus shows the places", lambda: sees("New playlist"))
    picture("plus-file")
    press("New playlist")
    shell("input text 'Road%strip'")
    press("Create")
    until("a playlist is made right there", lambda: sees("Road trip"))
    shell("input keyevent 4; input keyevent 4")
    time.sleep(1)

    # Without internet.
    shell("svc wifi disable; svc data disable; cmd connectivity airplane-mode enable")
    press("Home")
    until("it notices that there is no internet", lambda: sees("You're offline"), 30)
    picture("offline")
    press("Lanterns")
    until("the phone's own songs play offline", lambda: music()[0] and "Lanterns" in music()[2])
    press("Pause", last=True)
    shell("cmd connectivity airplane-mode disable; svc wifi enable; svc data enable")
    until("and that it is back", lambda: not sees("You're offline"), 60)

    # Every page of the settings.
    for page in ("Equaliser and volume", "Playing", "Lyrics", "Themes", "Colours", "Background", "The song and its bar", "Panels, lists and text", "Your looks", "Save everything", "About and updates"):
        press("Settings")
        for _ in range(6):
            if any(said == page for said in words()):
                break
            swipe(540, 1700, 540, 900)
        press(page)
        time.sleep(1.5)
        check(f"“{page}” opens", sees("Back"), words()[:10])
        picture("page-" + re.sub(r"\W+", "-", page.lower()))
    check("it knows its version", sees("Kelpline 5.") or swipe(540, 1700, 540, 700) or sees("Kelpline 5."), words()[:30])

    # Real songs, as they look.
    for name, text in (("stereo", "stereo love"), ("music", "dont stop the music rihanna"), ("game", "love game")):
        look_for(text)
        until(f"“{text}” is found", lambda: sees("Songs"), 30)
        time.sleep(2)
        picture("search-" + name)
        rows = [n for n in seen() if n[0].startswith("More about ")]
        if not rows:
            check("songs are in the list", False, words()[:30])
            continue
        shell(f"input tap 400 {rows[0][2]}")
        time.sleep(1)
        check("without an account it says what is missing", sees("Connect a Spotify account"), words()[:20])
        time.sleep(7)
        press("Open the song")
        time.sleep(3)
        picture("song-" + name)
        if name == "stereo":
            press("Up next")
            time.sleep(1)
            picture("next")
            press("Up next")
            press("Add it to", last=True)
            picture("plus")
            shell("input keyevent 4")
            time.sleep(1)
        press("Close the song")
        press("Home")
        time.sleep(1.5)
        picture("home-" + name)
        press("Settings")
        press("Equaliser and volume")
        time.sleep(1)
        picture("sound-" + name)

    log = adb("logcat", "-d", "-b", "crash")
    check("nothing crashed", APP not in log, log[-3000:])
    print(shell(f"dumpsys meminfo {APP} | grep -E 'TOTAL PSS|TOTAL:'"))
    print(f"{len(wrong)} wrong" + "".join(f"\n  {w}" for w in wrong))
    return bool(wrong)


sys.exit(main(sys.argv[1]))
