#!/usr/bin/env python3
"""Check source-control and app manifest invariants before building."""
import os
from pathlib import Path
import subprocess
import sys
from xml.etree import ElementTree

ANDROID = "{http://schemas.android.com/apk/res/android}"
MANIFESTS = ("app/src/main/AndroidManifest.xml", "runtime/src/main/AndroidManifest.xml")
LANDSCAPE = {"landscape", "sensorLandscape", "reverseLandscape", "userLandscape"}


def violations(root):
    tracked_ignored = subprocess.check_output(
        ["git", "ls-files", "-zci", "--exclude-per-directory=.gitignore"], cwd=root
    )
    for path in tracked_ignored.split(b"\0"):
        if path:
            yield f"Tracked path matches repository ignore rules: {os.fsdecode(path)!r}"

    for manifest in MANIFESTS:
        app = ElementTree.parse(root / manifest).find("application")
        if manifest == MANIFESTS[0] and app.get(ANDROID + "appCategory") != "game":
            yield f"{manifest}: appCategory must be game to honor landscape on large screens"
        for activity in app.findall("activity"):
            name = activity.get(ANDROID + "name")
            if manifest == MANIFESTS[0] and name == ".accounts.AuthRedirectActivity":
                continue  # Translucent redirect, no launcher screen.
            if activity.get(ANDROID + "screenOrientation") not in LANDSCAPE:
                yield f"{manifest}: {name} must declare a landscape orientation"


if __name__ == "__main__":
    errors = list(violations(Path(__file__).resolve().parent.parent))
    if errors:
        sys.exit("\n".join(errors))
