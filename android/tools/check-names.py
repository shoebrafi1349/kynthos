#!/usr/bin/env python3
"""Kynthos names only: fails when an old or borrowed app name is in a tracked file or file name."""
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

FORBIDDEN = re.compile(
    r"(?i:limelight|artemis|moonlight|noir)"
    r"|\bFit[A-Z]\w*"   # old class prefix
    r"|\bfit_\w*"       # old resource and preference prefix
)

# Removed from a line before it is checked. Keep it short and say why.
ALLOWED = [
    r"https?://[^\s\"')<]+",        # links to the base projects' own documents and issues
    r"(?i:moonlight-common-c)",     # third-party engine, its own folder and name
    r"(?i:moonlight-core)",         # the folder that wraps it (holds the submodule path)
    r"moonlight-mobile-deps",       # third-party source of the prebuilt libraries
    r"Limelight\.h",                # header of moonlight-common-c
    r"Moonlight (Qt|Internet Hosting Tool)",  # other programs, named in comments
]

# Whole files: the licence, the credits, and this check.
ALLOWED_FILES = {
    "LICENSE.txt",
    "README.md",
    "THIRD-PARTY-NOTICES.md",
    "app/src/main/java/app/kynthos/home/CreditsSheet.java",
    "tools/check-names.py",
    ".gitmodules",
}

SKIP_EXT = (".png", ".jpg", ".webp", ".ttf", ".otf", ".a", ".so", ".jar", ".zip", ".gif")


def main():
    files = subprocess.run(["git", "ls-files", "-z"], cwd=ROOT, check=True,
                           capture_output=True).stdout.decode("utf-8").split("\0")
    allowed = re.compile("|".join(ALLOWED))
    bad = []
    for name in filter(None, files):
        if name in ALLOWED_FILES:
            continue
        hit = FORBIDDEN.search(allowed.sub("", name))
        if hit:
            bad.append("%s: file name has '%s'" % (name, hit.group(0)))
        path = os.path.join(ROOT, name)
        if name.lower().endswith(SKIP_EXT) or "/openssl/" in name or not os.path.isfile(path):
            continue
        with open(path, encoding="utf-8", errors="replace") as handle:
            for number, line in enumerate(handle, 1):
                if "Copyright" in line:     # copyright lines stay as their authors wrote them
                    continue
                hit = FORBIDDEN.search(allowed.sub("", line))
                if hit:
                    bad.append("%s:%d: '%s'" % (name, number, hit.group(0)))
    for entry in bad[:40]:
        print(entry)
    if bad:
        print("%d old or borrowed names. See the allow list in tools/check-names.py." % len(bad))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
