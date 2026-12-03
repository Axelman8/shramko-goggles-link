"""Build a clearly labelled microSD staging archive for the Android prototype.

This does not install or activate anything on the goggles.
"""

import argparse
import hashlib
import json
import zipfile
from pathlib import Path


ROOT = Path(__file__).resolve().parent.parent
DIST = ROOT / "goggles-mods" / "dist"
APK = ROOT / "android-prototype" / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
PAYLOAD = (
    "eyepiece_bridge",
    "hook_menu.so",
    "hook_overlay.so",
    "inject.sh",
    "mod_zuim_eyepiece.so",
    "natartos_loader.so",
    "natartos_watchdog.sh",
)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def read_payload():
    expected = {}
    for line in (DIST / "SHA256SUMS.txt").read_text(encoding="utf-8").splitlines():
        digest, filename = line.split(maxsplit=1)
        expected[filename.lstrip(" *")] = digest.lower()
    result = {}
    for filename in PAYLOAD:
        data = (DIST / filename).read_bytes()
        if sha256(data) != expected.get(filename):
            raise ValueError(f"Goggles-bestand heeft niet de verwachte SHA-256: {filename}")
        result[f"Goggles/{filename}"] = data
    return result


def create(output):
    files = read_payload()
    files.update({
        "Android/Goggles-WiFi-proef.apk": APK.read_bytes(),
        "Bron/android_lan_heartbeat.patch": (
            ROOT / "goggles-mods" / "patches" / "android_lan_heartbeat.patch"
        ).read_bytes(),
        "README_NL.txt": (ROOT / "sd-card" / "README_NL.txt").read_bytes(),
        "Licenties/LICENSE": (ROOT / "LICENSE").read_bytes(),
        "Licenties/NOTICE": (ROOT / "NOTICE").read_bytes(),
        "Licenties/THIRD_PARTY.md": (ROOT / "THIRD_PARTY.md").read_bytes(),
    })
    manifest = {
        "purpose": "microSD staging only; no automatic startup or installation",
        "files": {name: sha256(data) for name, data in sorted(files.items())},
    }
    files["SHA256.json"] = (json.dumps(manifest, indent=2, ensure_ascii=False) + "\n").encode("utf-8")
    output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, data in sorted(files.items()):
            info = zipfile.ZipInfo("Goggles3-Eyepiece/" + name, date_time=(2026, 12, 3, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, data)
    with zipfile.ZipFile(output) as archive:
        if archive.testzip() is not None:
            raise ValueError("SD-archief is beschadigd")
        for name, digest in manifest["files"].items():
            if sha256(archive.read("Goggles3-Eyepiece/" + name)) != digest:
                raise ValueError(f"SD-archief heeft een SHA-256-fout: {name}")
    return len(files)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path,
                        default=ROOT / "work" / "Goggles3-Eyepiece-SD-v0.4.zip")
    args = parser.parse_args()
    count = create(args.output)
    print(f"{args.output.resolve()} ({count} bestanden, SHA-256 gecontroleerd)")


if __name__ == "__main__":
    main()
