#!/usr/bin/env bash
# Publish a release, built on GitHub.
#
# Nothing large is uploaded from this machine. The script makes a draft
# release targeting the pushed commit on main, and GitHub builds the Linux
# AppImages (x86_64 and ARM64), the macOS disk images and the Windows zip from
# that exact commit, tests each end to end and attaches it to the draft (the
# Linux app, macOS app and Windows app workflows). On --publish, once all five
# files are there,
# the script reads their SHA-256 digests from GitHub, attaches SHA256SUMS,
# fills in Checksums (SHA-256) in the release notes and publishes the release.
#
# The assets keep fixed names, so the permanent links
#   https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-x86_64.appimage
#   .../opensuite-macos-arm64.dmg   .../opensuite-macos-x64.dmg   .../opensuite-windows-x64.zip
#   .../opensuite-aarch64.appimage   .../SHA256SUMS
# always serve the newest release. The version is the release tag, and the app
# shows it in its title bar and about box.
#
# Usage:
#   ./publish.sh <notes-file>            draft the release and start the builds
#   ./publish.sh --publish <timestamp>   attach checksums and make the draft public
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"
REPO="${OPENSUITE_REPO:-open-web-security/open-suite}"
ASSETS="opensuite-x86_64.appimage opensuite-macos-arm64.dmg opensuite-macos-x64.dmg opensuite-windows-x64.zip opensuite-aarch64.appimage"

if [ "${1:-}" = "--publish" ]; then
    TS="${2:?usage: ./publish.sh --publish <timestamp>}"
    tmp="$(mktemp -d)"
    trap 'rm -rf "$tmp"' EXIT

    api_url="$(gh release view "$TS" --repo "$REPO" --json apiUrl --jq '.apiUrl')"
    gh api "$api_url" > "$tmp/release.json"

    ASSETS="$ASSETS" python3 - "$tmp/release.json" "$tmp/SHA256SUMS" "$tmp/notes.md" <<'PY'
import json
import os
import re
import sys

release_path, sums_path, notes_path = sys.argv[1:4]
expected = os.environ["ASSETS"].split()
with open(release_path, encoding="utf-8") as f:
    release = json.load(f)

assets = {a["name"]: a.get("digest") or "" for a in release.get("assets", [])}
hashes = []
for name in expected:
    if name not in assets:
        sys.exit(f"the draft has no {name} yet: a build is still running, or failed its test")
    digest = assets[name]
    if not re.fullmatch(r"sha256:[0-9a-f]{64}", digest):
        sys.exit(f"missing or unexpected SHA-256 digest for {name}: {digest!r}")
    hashes.append((name, digest.split(":", 1)[1]))

with open(sums_path, "w", encoding="utf-8", newline="\n") as f:
    for name, hex_digest in hashes:
        f.write(f"{hex_digest}  {name}\n")

section = "## Checksums (SHA-256)\n\n" + "\n".join(
    f"- `{name}`: `{hex_digest}`" for name, hex_digest in hashes
)
body = (release.get("body") or "").replace("\r\n", "\n").rstrip()
pattern = re.compile(r"^## Checksums \(SHA-256\)[ \t]*(?:\n.*?)?(?=^## |\Z)", re.M | re.S)
if pattern.search(body):
    new_body = pattern.sub(lambda _: section + "\n\n", body, count=1).rstrip()
elif body:
    new_body = body + "\n\n" + section
else:
    new_body = section

with open(notes_path, "w", encoding="utf-8", newline="\n") as f:
    f.write(new_body + "\n")
PY

    gh release upload "$TS" "$tmp/SHA256SUMS" --repo "$REPO" --clobber
    gh release edit "$TS" --repo "$REPO" --notes-file "$tmp/notes.md" --draft=false --latest >/dev/null
    echo ">> verifying"
    for name in $ASSETS SHA256SUMS; do
        target="$(curl -sI "https://github.com/$REPO/releases/latest/download/$name" \
            | grep -i '^location' | grep -o 'releases/download/[^/]*' || true)"
        if [ "$target" = "releases/download/$TS" ]; then echo "   ok  $name  (latest link -> $TS)"
        else echo "   FAIL $name  latest->$target"; exit 1; fi
    done
    echo "Published https://github.com/$REPO/releases/tag/$TS"
    exit 0
fi

NOTES="${1:?usage: ./publish.sh <notes-file>   or   ./publish.sh --publish <timestamp>}"
[ -f "$NOTES" ] || { echo "missing notes file $NOTES"; exit 1; }

# GitHub builds what is on GitHub: everything has to be committed and pushed.
[ -z "$(git status --porcelain)" ] || { echo "there are uncommitted changes"; exit 1; }
git fetch -q origin main
[ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] || { echo "HEAD is not what origin/main holds: push first"; exit 1; }

SHA="$(git rev-parse HEAD)"
TS="$(date -u +%Y%m%d-%H%M%S)"
echo ">> drafting $TS for $SHA"
gh release create "$TS" --repo "$REPO" --draft --target "$SHA" --title "Open Suite $TS" --notes-file "$NOTES" >/dev/null
for wf in linux-app.yml macos-app.yml windows-app.yml; do
    gh workflow run "$wf" --repo "$REPO" --ref main -f release="$TS" -f commit="$SHA"
done
echo
echo "Draft $TS made for $SHA and the builds started (five files from three workflows). Watch them with:  gh run list --repo $REPO -L 5"
echo "A build that fails its test attaches nothing: look at the failure, then run it again with -f commit=$SHA."
echo "Once all five files are attached, publish with:  ./publish.sh --publish $TS"
