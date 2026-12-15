"""Device path of evaluate.py: build debug + androidTest APKs from a worktree, check the cert, install, push, instrument, pull.

Only emulator-5590 and only `install -r` / `install -t -r` (never uninstall or clear). The device runner is replay-only and builds its
own engine, so the app's selected model, preferences, memory and Notes are untouched.
"""

from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path

SERIAL = "emulator-5590"
PKG = "com.galaxyrio.gracelauncher"
RUNNER = f"{PKG}.test/androidx.test.runner.AndroidJUnitRunner"
DEBUG_CERT = "f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2"
ANDROID_USER_HOME = Path.home() / ".android"
SDK = Path.home() / "Library/Android/sdk"
APK = "app/build/outputs/apk/debug/app-debug.apk"
TEST_APK = "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
REMOTE = f"/sdcard/Android/data/{PKG}/files"
INSTRUMENT_TIMEOUT_S = 6 * 3600


def adb(*a: str, timeout: int = 600, check: bool = True) -> str:
    r = subprocess.run(
        ["adb", "-s", SERIAL, *a], capture_output=True, text=True, timeout=timeout
    )
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {' '.join(a[:2])} failed: {r.stderr.strip()[:300]}")
    return r.stdout + r.stderr


def cert_sha256(apk: Path) -> str:
    apksigner = sorted((SDK / "build-tools").glob("*/apksigner"))[-1]
    out = subprocess.run(
        [str(apksigner), "verify", "--print-certs", str(apk)],
        capture_output=True,
        text=True,
        check=True,
    ).stdout
    m = re.search(r"certificate SHA-256 digest: ([0-9a-f]{64})", out)
    if not m:
        raise RuntimeError(f"no certificate in {apk.name}")
    return m.group(1)


def build(worktree: Path, env: dict) -> None:
    subprocess.run(
        [
            "bash",
            "./gradlew",
            "--console=plain",
            "-q",
            ":app:assembleDebug",
            ":app:assembleDebugAndroidTest",
        ],
        cwd=worktree,
        env={**env, "ANDROID_USER_HOME": str(ANDROID_USER_HOME)},
        check=True,
        timeout=3600,
    )


def install(worktree: Path) -> None:
    for rel in (APK, TEST_APK):
        got = cert_sha256(worktree / rel)
        if got != DEBUG_CERT:
            raise RuntimeError(
                f"{rel}: certificate {got[:8]}… is not the 5590 debug cert; refusing to install"
            )
    adb("install", "-r", str(worktree / APK))
    adb("install", "-t", "-r", str(worktree / TEST_APK))


def push_split(
    split_dir: Path, tasks: list[dict], overlay: Path | None, stage: Path
) -> None:
    """Stages tasks (already filtered), fixtures, frozen replay and the optional overlay, then pushes the tree."""
    (stage / "tasks.jsonl").write_text("".join(json.dumps(t) + "\n" for t in tasks))
    for sub in ("fixtures", "replay"):
        if (split_dir / sub).is_dir():
            shutil.copytree(split_dir / sub, stage / sub)
    if overlay and overlay.is_dir():
        shutil.copytree(overlay, stage / "overlay")
    adb(
        "shell",
        f"rm -rf {REMOTE}/harness-eval-in {REMOTE}/harness-eval-out; mkdir -p {REMOTE}",
    )
    adb("push", str(stage), f"{REMOTE}/harness-eval-in", timeout=1800)


def run_device(a, split_dir: Path, tasks: list[dict]) -> int:
    from evaluate import (
        MODELS,
        gradle_env,
    )  # local import: evaluate imports this module lazily

    if adb("get-state", check=False).strip() != "device":
        raise RuntimeError(f"{SERIAL} is not available")
    build(a.worktree, gradle_env(None))
    install(a.worktree)
    with tempfile.TemporaryDirectory() as tmp:
        stage = Path(tmp) / "stage"
        stage.mkdir()
        push_split(split_dir, tasks, a.replay_overlay, stage)
    log = adb(
        "shell",
        "am",
        "instrument",
        "-w",
        "-e",
        "harnessEval",
        "true",
        "-e",
        "model",
        MODELS[a.model][0],
        "-e",
        "evalDir",
        "harness-eval-in",
        "-e",
        "evalOut",
        "harness-eval-out",
        "-e",
        "class",
        "com.galaxyrio.gracelauncher.assistant.eval.DeviceEvalTest",
        RUNNER,
        timeout=INSTRUMENT_TIMEOUT_S,
    )
    (a.out / "runner.log").write_text(log)
    ok = "OK (1 test)" in log
    with tempfile.TemporaryDirectory() as tmp:
        adb("pull", f"{REMOTE}/harness-eval-out/.", tmp, check=False)
        if (Path(tmp) / "traces").is_dir():
            shutil.copytree(Path(tmp) / "traces", a.out / "traces", dirs_exist_ok=True)
        if (Path(tmp) / "run.json").is_file():
            shutil.copy(Path(tmp) / "run.json", a.out / "run.json")
    return 0 if ok else 1


def capture_pdfs(pdf_dir: Path, out_dir: Path, worktree: Path) -> int:
    """Capture mode: run the app's PDF preparation (worker + OCR) on every *.pdf in pdf_dir; page texts go to out_dir/*.json.

    Usage: python3 tools/harness-eval/device.py capture --worktree <path> --pdfs <dir> --out <dir>
    """
    from evaluate import gradle_env

    build(worktree, gradle_env(None))
    install(worktree)
    adb(
        "shell",
        f"rm -rf {REMOTE}/harness-capture; mkdir -p {REMOTE}/harness-capture/in",
    )
    adb("push", f"{pdf_dir}/.", f"{REMOTE}/harness-capture/in")
    log = adb(
        "shell",
        "am",
        "instrument",
        "-w",
        "-e",
        "harnessCapture",
        "true",
        "-e",
        "captureDir",
        "harness-capture",
        "-e",
        "class",
        "com.galaxyrio.gracelauncher.assistant.eval.PdfCaptureTest",
        RUNNER,
        timeout=3600,
    )
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "capture.log").write_text(log)
    adb("pull", f"{REMOTE}/harness-capture/out/.", str(out_dir), check=False)
    return 0 if "OK (1 test)" in log else 1


def main(argv=None) -> int:
    import argparse

    p = argparse.ArgumentParser(description="device helpers for harness-eval")
    sub = p.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("capture", help=capture_pdfs.__doc__.splitlines()[0])
    c.add_argument("--worktree", type=Path, required=True)
    c.add_argument("--pdfs", type=Path, required=True)
    c.add_argument("--out", type=Path, required=True)
    a = p.parse_args(argv)
    return capture_pdfs(a.pdfs.resolve(), a.out.resolve(), a.worktree.resolve())


if __name__ == "__main__":
    import sys

    sys.path.insert(0, str(Path(__file__).resolve().parent))
    sys.exit(main())
