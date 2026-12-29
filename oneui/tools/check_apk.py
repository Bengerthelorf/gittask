#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Adapted from Bengerthelorf/pikpak-droid .github/check-theme.py (7f081a9).
# GitTask changes include package names, version consistency and sync permissions.
"""Check GitTask IDs, privacy settings and One UI resources in the packaged APK."""
import argparse
import re
import subprocess
import sys


def check(apk, aapt, expected_package):
    def dump(kind, *args):
        return subprocess.check_output([aapt, "dump", kind, apk, *args]).decode(
            "utf-8", errors="replace"
        )

    manifest = dump("xmltree", "--file", "AndroidManifest.xml")
    package = re.search(r'\bpackage="([^"]+)"', manifest)
    if not package or package[1] != expected_package:
        raise ValueError(f"expected package {expected_package}")
    badging = dump("badging")
    permissions = set(re.findall(r"^uses-permission[^:]*:.*?'(android[.]permission[.][^']+)'", badging, re.MULTILINE))
    if permissions != {"android.permission.INTERNET"}:
        raise ValueError(f"unexpected Android permissions: {permissions}")
    if not re.search(r'android:usesCleartextTraffic(?:\([^)]+\))?="?(?:false|0x0)\b', manifest):
        raise ValueError("cleartext sync traffic must be disabled")
    if "application-label:'GitTask'" not in badging:
        raise ValueError("application label must match GitTask")
    version = re.search(r"versionCode='(\d+)' versionName='([^']+)'", badging)
    if not version:
        raise ValueError("missing version label")
    metas = re.split(r"(?m)^\s*E: ", manifest)
    if not any(
        block.startswith("meta-data ")
        and re.search(r'android:name(?:\([^)]+\))?="theming-meta"', block)
        and re.search(r'android:value(?:\([^)]+\))?="oneui_theme_meta"', block)
        for block in metas
    ):
        raise ValueError("missing the literal theming-meta registration")
    table = dump("resources")
    # R8 and AAPT2 can shorten the filename. Resolve its actual path from the table.
    entry = re.search(
        r"(?m)^\s*resource 0x[0-9a-fA-F]+ xml/oneui_theme_meta\s*\n\s*\(\) \(file\) (\S+)",
        table,
    )
    if not entry:
        raise ValueError("xml/oneui_theme_meta is missing from the resource table")
    xml = dump("xmltree", "--file", entry[1])
    for required in ("E: ThemeMetaData ", f'TargetPackageName="{expected_package}"', 'RefName="SESL"'):
        if required not in xml:
            raise ValueError(f"missing {required} in {entry[1]}")
    for name, value in (("VersionCode", version[1]), ("VersionName", version[2])):
        # AAPT2 compiles numeric attributes as raw integers.
        if not re.search(rf'\b{name}="?{re.escape(value)}"?(?:\s|$)', xml):
            raise ValueError(f"{name} in One UI metadata differs from the manifest")
    return entry[1]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", nargs="+")
    parser.add_argument("--aapt2", default="aapt2", help="path to Android SDK aapt2")
    parser.add_argument("--qa", action="store_true", help="expect the .qa application ID")
    args = parser.parse_args()
    package = "io.gittask.app.qa" if args.qa else "io.gittask.app"
    failed = False
    for path in args.apk:
        try:
            print(f"PASS {path}  xml/oneui_theme_meta -> {check(path, args.aapt2, package)}")
        except (ValueError, OSError, subprocess.CalledProcessError) as error:
            print(f"FAIL {path}  {error}", file=sys.stderr)
            failed = True
    sys.exit(1 if failed else 0)
