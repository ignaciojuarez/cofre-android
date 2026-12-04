#!/usr/bin/env python3
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))  # also under python3 -I
from check_repo import MANIFESTS, violations


class RepoPolicy(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = pathlib.Path(temp.name)
        source = pathlib.Path(__file__).resolve().parent.parent
        subprocess.run(["git", "init", "-q", self.root], check=True)
        for path in (".gitignore", *MANIFESTS):
            target = self.root / path
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source / path, target)

    def test_accepts_release_manifests_and_untracked_outputs(self):
        (self.root / "local.properties").touch()
        self.assertEqual(list(violations(self.root)), [])

    def test_rejects_tracked_secrets_and_build_outputs(self):
        for path in ("secrets.properties", "local.properties", "build/a", ".work/b",
                     "artifacts/c", "runtime.so", "test.apk", "signing.jks"):
            with self.subTest(path=path):
                target = self.root / path
                target.parent.mkdir(parents=True, exist_ok=True)
                target.touch()
                subprocess.run(["git", "add", "-f", "--", path], cwd=self.root, check=True)
                self.assertIn(repr(path), "\n".join(violations(self.root)))

    def test_rejects_portrait_or_missing_orientation(self):
        for manifest in MANIFESTS:
            target = self.root / manifest
            original = target.read_text()
            for replacement in ('android:screenOrientation="portrait"', ""):
                with self.subTest(manifest=manifest, replacement=replacement):
                    target.write_text(original.replace('android:screenOrientation="sensorLandscape"', replacement))
                    self.assertIn("must declare a landscape orientation", "\n".join(violations(self.root)))
            target.write_text(original)

    def test_requires_game_category(self):
        target = self.root / MANIFESTS[0]
        target.write_text(target.read_text().replace('android:appCategory="game"', ""))
        self.assertIn("appCategory must be game", "\n".join(violations(self.root)))


if __name__ == "__main__":
    unittest.main()
