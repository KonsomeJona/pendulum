#!/usr/bin/env python3
"""Tests for `verifier-manifestes.py`, the check that no release manifest asks for INTERNET.

The listings, the privacy policy and the Data safety answer all rest on one property of the
merged release manifests: neither application declares `android.permission.INTERNET`. A library
update can add it without a line of this repository changing, so the check reads the manifests
Gradle actually merged. Exercised through a subprocess, as CI uses it: its contract is its exit
code and its stderr.

Run with `python3 tools/ci/test_verifier_manifestes.py`; standard library only.
"""

import pathlib
import subprocess
import sys
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().with_name("verifier-manifestes.py")

CLEAN = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="me.takohi.pendulum">
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.WAKE_LOCK" />
</manifest>
"""


def run(*paths: pathlib.Path, package: str = "me.takohi.pendulum") -> subprocess.CompletedProcess:
    return subprocess.run(
        [sys.executable, str(SCRIPT), "--package", package, *map(str, paths)],
        capture_output=True, text=True,
    )


class VerifierManifestesTest(unittest.TestCase):

    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name)

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def write(self, name: str, text: str) -> pathlib.Path:
        path = self.root / name / "AndroidManifest.xml"
        path.parent.mkdir(parents=True)
        path.write_text(text, encoding="utf-8")
        return path

    def test_clean_manifests_pass(self) -> None:
        result = run(self.write("phone", CLEAN), self.write("wear", CLEAN))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("phone", result.stdout)
        self.assertIn("wear", result.stdout)

    def test_health_history_fails(self) -> None:
        history = "android.permission.health.READ_HEALTH_DATA_HISTORY"
        result = run(self.write("phone", CLEAN.replace("android.permission.WAKE_LOCK", history)))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(history, result.stderr)

    def test_internet_fails(self) -> None:
        with_internet = CLEAN.replace(
            "<uses-permission android:name=\"android.permission.WAKE_LOCK\" />",
            "<uses-permission android:name=\"android.permission.INTERNET\" />",
        )
        result = run(self.write("phone", CLEAN), self.write("wear", with_internet))
        self.assertEqual(result.returncode, 1)
        self.assertIn("android.permission.INTERNET", result.stderr)
        self.assertIn("wear", result.stderr)

    def test_other_package_fails(self) -> None:
        result = run(self.write("phone", CLEAN.replace("me.takohi.pendulum", "com.pendulum")))
        self.assertEqual(result.returncode, 1)
        self.assertIn("com.pendulum", result.stderr)

    def test_missing_manifest_fails(self) -> None:
        # A path that matched nothing must not read as "no INTERNET found".
        result = run(self.root / "absent" / "AndroidManifest.xml")
        self.assertEqual(result.returncode, 1)
        self.assertIn("absent", result.stderr)

    def test_no_argument_fails(self) -> None:
        result = run()
        self.assertEqual(result.returncode, 1)


if __name__ == "__main__":
    unittest.main()
