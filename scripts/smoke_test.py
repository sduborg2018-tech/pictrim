"""Installs PicTrim on the emulator, opens a photo from the picker and from Share, compresses it to
50 KB, saves it, and checks the file that landed in the gallery."""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.pictrim.app"
SAVED = "/sdcard/Pictures/PicTrim"


def adb(*args, check=False):
    done = subprocess.run(["adb", *args], capture_output=True, text=True, errors="replace")
    if check and done.returncode:
        stop(f"adb {' '.join(args)}: {done.stdout} {done.stderr}")
    return done.stdout


def shell(command):
    return adb("shell", command)


def picture(name):
    shell("screencap -p /sdcard/screen.png")
    adb("pull", "/sdcard/screen.png", name)


def stop(why):
    picture("screen.png")
    log = adb("logcat", "-d")
    for line in log.splitlines():
        if re.search(r"FATAL|E AndroidRuntime|CONSOLE|PicTrim|UriGrants|MediaProvider.*(denied|access)", line):
            print(line)
    print("::error::" + why.replace("\n", " "))
    sys.exit(1)


def words():
    """Every text on the screen with the middle of its place."""
    shell("uiautomator dump /sdcard/ui.xml")
    raw = shell("cat /sdcard/ui.xml")
    found = []
    try:
        for node in ET.fromstring(raw[raw.index("<?xml"):]).iter("node"):
            text = (node.get("text") or node.get("content-desc") or "").strip()
            box = [int(n) for n in re.findall(r"\d+", node.get("bounds", ""))]
            if text and len(box) == 4:
                found.append((text, (box[0] + box[2]) // 2, (box[1] + box[3]) // 2))
    except (ValueError, ET.ParseError):
        pass
    return found


def wait_for(text, seconds=60):
    end = time.time() + seconds
    seen = []
    while time.time() < end:
        seen = words()
        for item in seen:
            if any(t in item[0] for t in ([text] if isinstance(text, str) else text)):
                return item
        # A slow emulator sometimes puts its own "not responding" window on top
        for item in seen:
            if item[0] == "Wait":
                shell(f"input tap {item[1]} {item[2]}")
        time.sleep(2)
    stop(f"Not on the screen: {text!r}. The screen shows: {' | '.join(t[0] for t in seen)}")


def tap(text):
    _, x, y = wait_for(text)
    shell(f"input tap {x} {y}")


adb("install", "-r", sys.argv[1], check=True)
adb("logcat", "-c")
shell(f"rm -rf {SAVED}")

shell(f"am start -W -n {PACKAGE}/.MainActivity")
for name in ("Single compress", "Batch compress", "Photo converter", "My presets"):
    wait_for(name)
picture("home.png")
print("::notice::Home screen is there")

# A photo to work on: a picture of the screen itself, put into the gallery
shell("mkdir -p /sdcard/Pictures; screencap -p /sdcard/Pictures/smoke.png")
shell("content call --uri content://media --method scan_file --arg /sdcard/Pictures/smoke.png")

rows = shell("content query --uri content://media/external/images/media --projection _id:_display_name")
ids = re.findall(r"_id=(\d+), _display_name=smoke\.png", rows)
if not ids:
    stop(f"The test photo is not in the gallery: {rows}")

if os.environ.get("API_LEVEL") == "34":
    tap("Single compress")
    tap("Choose from this device")
    tap("Photo taken")
    wait_for("What do you want to do?")
    print("::notice::A photo from the phone's own picker opens")
    shell("input keyevent 4")
    wait_for("Batch compress")

# Another app's Share button. Only root may hand over a photo it does not own, as the gallery does.
adb("root")
time.sleep(3)
adb("wait-for-device")
print(shell(
    f"am start -W -a android.intent.action.SEND -t image/png -n {PACKAGE}/.MainActivity "
    f"--eu android.intent.extra.STREAM content://media/external/images/media/{ids[-1]} "
    "--grant-read-uri-permission 2>&1"
))
wait_for("smoke.png")
picture("photo.png")
print("::notice::A shared photo opens")

tap("Compress photo")
wait_for("Under 50 KB")
tap("Save photo")
wait_for("Saved in your Gallery")
picture("saved.png")

files = [line.split() for line in shell(f"ls -l {SAVED}").splitlines() if ".jpg" in line]
if len(files) != 1:
    stop(f"Expected one saved photo, found: {files}")
size = int(files[0][4])
if not 0 < size <= 50000:
    stop(f"The saved photo has {size} bytes, not up to 50000")
print(f"::notice::Saved {files[0][-1]} with {size} bytes")

# Back: result, settings, home
for _ in range(2):
    shell("input keyevent 4")
    time.sleep(1)
wait_for("Batch compress")
if f"Process: {PACKAGE}" in adb("logcat", "-d"):
    stop("PicTrim crashed")
picture("screen.png")
print("::notice::Everything worked")
