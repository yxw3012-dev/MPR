"""Offline UI smoke on an empty, disposable Android emulator."""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile

pkg = os.environ["PKG"]
activity = "app.infinity.mpvz.integration.MediaSpaceActivity"
evidence = Path("evidence")


def inspect():
    tmp = Path(os.environ["RUNNER_TEMP"])
    libs = {}
    with ZipFile(tmp / "test.apk") as apk:
        for entry in apk.namelist():
            if not entry.startswith("lib/") or not entry.endswith(".so"):
                continue
            assert entry.startswith("lib/x86_64/"), entry
            name = Path(entry).name
            path = tmp / name
            path.write_bytes(apk.read(entry))
            with path.open("rb") as stream:
                h = stream.read(20)
            assert h[:6] == b"\x7fELF\x02\x01" and h[18:20] == b"\x3e\x00", name
            info = subprocess.check_output(["readelf", "-d", path], text=True)
            libs[name] = set(re.findall(r"NEEDED.*?\[(.*?)\]", info))
    report = "\n".join(k + " -> " + ", ".join(sorted(v)) for k, v in sorted(libs.items()))
    (evidence / "native.txt").write_text(report)
    print(report)
    helpers = {"libffmpeg_exec.so", "libffprobe_exec.so", "libpython.so"}
    print("Optional media tools absent (not exercised):", sorted(helpers.difference(libs)))
    required = set("libmpv.so libplayer.so libquickjs.so libqjs.so libytdl.so libmedia3_subtitle_libass.so".split())
    for name in ("mpvlib.aar", "quickjs-kt-android-1.0.5-nuvio.aar"):
        with ZipFile(Path(os.environ["PROJECT"]) / "app/libs" / name) as aar:
            required.update(Path(n).name for n in aar.namelist() if n.startswith("jni/x86_64/") and n.endswith(".so"))
    assert not required.difference(libs), required.difference(libs)
    sysroot = Path(os.environ["ANDROID_HOME"]) / "ndk/27.3.13750724/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/x86_64-linux-android/35"
    system = {p.name for p in sysroot.glob("*.so")}
    missing = set().union(*libs.values()).difference(libs, system)
    assert not missing, missing


def adb(*args):
    return subprocess.check_output(["adb", *map(str, args)], timeout=25, text=True).strip()


def shell(*args):
    return adb("shell", *args)


def screen(label):
    from PIL import Image
    path = evidence / (label + ".png")
    path.write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=10))
    with Image.open(path) as im:
        gray = im.convert("L")
        assert max(gray.histogram()) < im.width * im.height * 0.995, "blank screen"
        return im.size


def view(label, pattern, target):
    time.sleep(1.4)
    for _ in range(4):
        focus = next((s for s in shell("dumpsys", "window", "windows").splitlines() if "mCurrentFocus=" in s), "")
        xml = "/data/local/tmp/mpr.xml"
        shell("rm", "-f", xml)
        shell("uiautomator", "dump", xml)
        if shell("test -s " + xml + " && echo OK || echo missing") == "OK":
            tree = ET.fromstring(shell("cat", xml))
            for n in tree.iter("node"):
                text = n.get("text", "") + " " + n.get("content-desc", "")
                if n.get("package") != pkg or not re.search(pattern, text, re.I):
                    continue
                x, y, r, b = map(int, re.findall(r"-?\d+", n.get("bounds")))
                if pkg in focus and target in focus and x < r and y < b:
                    w, h = screen(label)
                    assert 0 <= x < r <= w and 0 <= y < b <= h
                    assert shell("pidof", pkg) == pid
                    with (evidence / "steps.txt").open("a") as log:
                        print(label, focus.strip(), pid, file=log)
                    print(label, "OK", flush=True)
                    return (x+r)//2, (y+b)//2, w, h
        time.sleep(1)
    screen("failed-" + label)
    raise AssertionError(label + " not visible in " + focus)


def navigate():
    global pid
    component = pkg + "/" + activity
    resolved = shell("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                     "-c", "android.intent.category.LAUNCHER", pkg)
    assert component in resolved, resolved
    shell("am", "force-stop", pkg)
    adb("logcat", "-c")
    try:
        result = shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                       "-c", "android.intent.category.LAUNCHER", "-n", component)
        (evidence / "launch.txt").write_text(result)
        assert "Status: ok" in result, result
        pid = shell("pidof", pkg)
        assert pid.isdigit(), pid
        _, _, w, h = view("01-music", r"\bMUSIC\b|SOUND SPACE", activity)
        for label, heading in [("02-gallery", r"\bFRAMES\b|VISUAL SPACE"), ("03-reading", r"\bREAD\b|READING SPACE")]:
            shell("input", "swipe", w//2, h*3//4, w//2, h//5, 340)
            view(label, heading, activity)
        for label, pattern in [("04-menu", "菜单"), ("05-choice", "设置")]:
            x, y, _, _ = view(label, pattern, activity)
            shell("input", "tap", x, y)
        view("06-settings", r"\bSETTINGS\b", "MainActivity")
        time.sleep(2)
        assert shell("pidof", pkg) == pid
    finally:
        logs = adb("logcat", "-b", "main", "-b", "system", "-b", "crash", "-b", "events", "-d", "-v", "brief")
        issues = [line for line in logs.splitlines() if
                  (pkg in line and re.search(r"am_crash|am_anr|ANR in|Process: |Fatal signal|has died", line))
                  or (globals().get("pid") and re.search(r"\(\s*" + pid + r"\)", line)
                      and re.search(r"FATAL EXCEPTION|UnsatisfiedLinkError|dlopen failed|Fatal signal", line))]
        (evidence / "health.txt").write_text("Crash/ANR/native error matches: " + str(len(issues)))
        assert not issues, "Crash, ANR or native load error detected"


if __name__ == "__main__":
    {"inspect": inspect, "navigate": navigate}[sys.argv[1]]()
