#!/usr/bin/env python3
"""Run video queue/HTTP and renderer-session race tests without Android or goggles."""
from pathlib import Path
import shutil
import subprocess
import tempfile

project = Path(__file__).resolve().parents[1]
source = project / "app/src/main/java/org/shramko/goggleslink/probe"
java = shutil.which("java")
if not java:
    raise SystemExit("Java 17+ with the jdk.compiler module is required.")

with tempfile.TemporaryDirectory(prefix="goggles-wireless-tests-") as directory:
    work = Path(directory)
    stub = work / "android/util/Log.java"
    stub.parent.mkdir(parents=True)
    stub.write_text(
        "package android.util; public final class Log {"
        "public static int i(String tag,String message){return 0;}"
        "public static int w(String tag,String message){return 0;}}",
        encoding="utf-8",
    )
    output = work / "classes"
    output.mkdir()
    subprocess.run(
        [
            java, "-m", "jdk.compiler/com.sun.tools.javac.Main",
            "-source", "17", "-target", "17", "-encoding", "UTF-8", "-d", str(output),
            str(stub),
            str(source / "LiveFrameQueue.java"),
            str(source / "LiveTsServer.java"),
            str(source / "RendererCommandCoordinator.java"),
            str(project / "tools/WirelessStreamingSelfTest.java"),
            str(project / "tools/RendererCommandCoordinatorSelfTest.java"),
        ],
        check=True,
        timeout=30,
    )
    subprocess.run(
        [java, "-cp", str(output), "org.shramko.goggleslink.probe.WirelessStreamingSelfTest"],
        check=True,
        timeout=20,
    )
    subprocess.run(
        [java, "-cp", str(output), "org.shramko.goggleslink.probe.RendererCommandCoordinatorSelfTest"],
        check=True,
        timeout=20,
    )
