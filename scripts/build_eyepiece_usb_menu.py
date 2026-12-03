"""Build the opt-in USB menu package for an already active natartos session."""

import argparse
import hashlib
import io
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PINNED_NATARTOS = "f51ba1de3c288e4bd931928750f281b464577c9e"


def build(source, ndk_bin, output, phone_serial=None):
    source_zip = subprocess.check_output(["git", "-C", str(source), "archive", "--format=zip", PINNED_NATARTOS])
    clang = ndk_bin / ("clang.exe" if os.name == "nt" else "clang")
    target = [str(clang), "--target=aarch64-linux-android28", "-O2"]
    native = target + ["-Wall", "-Wextra", "-Werror", "-std=gnu11"]

    with tempfile.TemporaryDirectory(prefix="eyepiece-usb-build-") as directory:
        temp = Path(directory)
        upstream = temp / "natartos"
        with zipfile.ZipFile(io.BytesIO(source_zip)) as archive:
            archive.extractall(upstream)
        subprocess.run(["git", "apply", "--recount", str(
            ROOT / "goggles-mods/patches/android_usb_session_lock.patch")], cwd=upstream, check=True)
        bridge = upstream / "mods/eyepiece/bridge"
        products = temp / "menu"
        apps = products / "apps/eyepiece-usb"
        mods = products / "mods"
        apps.mkdir(parents=True)
        mods.mkdir()

        def compile_file(args, output_path, files):
            subprocess.run([*args, "-o", str(output_path), *map(str, files)], check=True)

        compile_file(native, apps / "eyepiece_usb_session", [ROOT / "goggles-mods/eyepiece_usb_session.c"])
        compile_file(native + ["-DEYEPIECE_PORT=42421"], apps / "eyepiece_usb_host",
                     [ROOT / "goggles-mods/eyepiece_usb_host.c"])
        compile_file(target + ["-shared", "-fPIC", "-fno-builtin", "-nostdlib",
                               "-Wl,-soname,mod_eyepiece_usb_menu.so", "-I", str(upstream / "include")],
                     mods / "mod_eyepiece_usb_menu.so", [ROOT / "goggles-mods/eyepiece_usb_menu.c"])
        decoder_sources = [bridge / f"{stem}.c" for stem in
                           ("eyepiece_bridge", "swdec", "hwdec", "dispout", "yuv2fb", "fbout", "fbtext", "headtrack")]
        compile_file(target + ["-Wall", "-Wextra", "-Wno-unused-parameter",
                               "-std=gnu11", "-ffunction-sections", "-fdata-sections", "-Wl,--gc-sections"],
                     apps / "eyepiece_bridge", [*decoder_sources, "-ldl", "-lm"])
        shutil.copyfile(ROOT / "goggles-mods/USB_MENU_NL.md", products / "README.md")
        for name in ("LICENSE", "NOTICE", "THIRD_PARTY.md"):
            shutil.copyfile(ROOT / name, products / name)
        (apps / "phone-serial.example").write_text("VULHETHARDWARESERIENUMMERIN\n", encoding="ascii")
        if phone_serial:
            (apps / "phone-serial").write_text(phone_serial + "\n", encoding="ascii")
        files = sorted(path for path in products.rglob("*") if path.is_file())
        sums = "\n".join(f"{hashlib.sha256(path.read_bytes()).hexdigest()} *{path.relative_to(products).as_posix()}"
                         for path in files)
        (products / "SHA256SUMS.txt").write_text(sums + "\n", encoding="ascii")
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.make_archive(str(output), "zip", products)
        with zipfile.ZipFile(output.with_suffix(".zip")) as package:
            if package.testzip() is not None:
                raise ValueError("Het USB-menupakket is beschadigd.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, default=ROOT / "_upstream/natartos")
    parser.add_argument("--ndk-bin", type=Path, required=True, help="LLVM-binmap van Android NDK r26+")
    parser.add_argument("--output", type=Path, default=ROOT / "work/Goggles3-Eyepiece-USB-menu")
    parser.add_argument("--phone-serial", help="Vooraf ingestelde Fold voor een lokaal menupakket")
    args = parser.parse_args()
    if args.output.suffix:
        parser.error("--output is het pad zonder .zip")
    if args.phone_serial and (not args.phone_serial.isascii() or not args.phone_serial.isalnum()
                              or len(args.phone_serial) > 48):
        parser.error("--phone-serial moet bestaan uit maximaal 48 letters of cijfers")
    build(args.source.resolve(), args.ndk_bin.resolve(), args.output.resolve(), args.phone_serial)
    print(args.output.with_suffix(".zip").resolve())


if __name__ == "__main__":
    main()
