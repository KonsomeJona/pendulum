#!/usr/bin/env python3
"""Fails if a merged release manifest declares INTERNET or the Health Connect history, or carries another package than expected.

Usage: verifier-manifestes.py --package me.takohi.pendulum <merged AndroidManifest.xml>...

Why the merged manifest and not the source one: the property every public text relies on — neither
application can open a network connection of its own — is decided by what the libraries bring at
merge time, not by `src/main/AndroidManifest.xml`. A dependency update can add the permission with
no line of this repository changing; only the file Gradle merged for the release says so.

The package is checked in the same pass because the Play listing, the in-app store link and the
Data Layer pairing all name `me.takohi.pendulum`: a release merged under another package would
publish an application the phone's "install on the watch" button cannot find.

A path that does not exist fails, and so does an empty list: a glob that matched nothing must not
read as "no INTERNET found".
"""

import argparse
import pathlib
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
FORBIDDEN = (
    "android.permission.INTERNET",
    "android.permission.health.READ_HEALTH_DATA_HISTORY",
)


def check(path: pathlib.Path, package: str) -> list[str]:
    if not path.is_file():
        return [f"{path}: no such manifest"]
    root = ET.parse(path).getroot()
    errors = []
    if root.get("package") != package:
        errors.append(f"{path}: package is {root.get('package')}, expected {package}")
    for tag in ("uses-permission", "uses-permission-sdk-23"):
        for node in root.iter(tag):
            if node.get(ANDROID + "name") in FORBIDDEN:
                errors.append(f"{path}: declares {node.get(ANDROID + 'name')}")
    return errors


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--package", required=True)
    parser.add_argument("manifests", nargs="*", type=pathlib.Path)
    args = parser.parse_args()
    if not args.manifests:
        print("no manifest given", file=sys.stderr)
        return 1
    errors = [e for m in args.manifests for e in check(m, args.package)]
    for e in errors:
        print(e, file=sys.stderr)
    if errors:
        return 1
    for m in args.manifests:
        print(f"{m}: package {args.package}, no INTERNET")
    return 0


if __name__ == "__main__":
    sys.exit(main())
