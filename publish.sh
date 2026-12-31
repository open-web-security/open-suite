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
#   https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-linux-x64.appimage
#   .../osert-suite-macos-arm64.dmg   .../osert-suite-macos-x64.dmg   .../osert-suite-windows-x64.zip
#   .../osert-suite-linux-arm64.appimage   .../SHA256SUMS
# always serve the newest release. The version is the release tag, and the app
# shows it in its title bar and about box.
#
# Usage:
#   ./publish.sh <notes-file>            draft the release and start the builds
#   ./publish.sh --publish <timestamp>   attach checksums and make the draft public
#   ./publish.sh --publish <timestamp> --without <file> [--without <file>] [--why "<text>"]
#       publish without a file whose build has not finished (GitHub had no
#       machine free, say). The notes gain a "Not here yet" section naming it.
#       Once the file is attached, run ./publish.sh --publish <timestamp> again:
#       it adds the file's checksum and removes that section.
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"
REPO="${OSERTSUITE_REPO:-osert-org/osert-suite}"
ASSETS="osert-suite-linux-x64.appimage osert-suite-macos-arm64.dmg osert-suite-macos-x64.dmg osert-suite-windows-x64.zip osert-suite-linux-arm64.appimage"

if [ "${1:-}" = "--publish" ]; then
    TS="${2:?usage: ./publish.sh --publish <timestamp> [--without <file>]... [--why <text>]}"
    shift 2
    WITHOUT=""
    WHY=""
    while [ $# -gt 0 ]; do
        case "$1" in
            --without)
                f="${2:?--without needs a file name}"
                case " $ASSETS " in *" $f "*) ;; *) echo "--without $f: not one of: $ASSETS"; exit 1 ;; esac
                WITHOUT="$WITHOUT $f"; shift 2 ;;
            --why) WHY="${2:?--why needs a text}"; shift 2 ;;
            *) echo "unknown argument $1"; exit 1 ;;
        esac
    done
    [ -z "$WHY" ] || [ -n "$WITHOUT" ] || { echo "--why goes with --without"; exit 1; }
    tmp="$(mktemp -d)"
    trap 'rm -rf "$tmp"' EXIT

    api_url="$(gh release view "$TS" --repo "$REPO" --json apiUrl --jq '.apiUrl')"
    gh api "$api_url" > "$tmp/release.json"

    ASSETS="$ASSETS" WITHOUT="$WITHOUT" WHY="$WHY" python3 - "$tmp/release.json" "$tmp/SHA256SUMS" "$tmp/notes.md" <<'PY'
import json
import os
import re
import sys

release_path, sums_path, notes_path = sys.argv[1:4]
without = os.environ.get("WITHOUT", "").split()
why = os.environ.get("WHY", "").strip()
expected = [n for n in os.environ["ASSETS"].split() if n not in without]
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

# A file published without is named in its own section before Downloads; a
# later run with every file attached takes the section out again.
missing = re.compile(r"^## Not here yet[ \t]*(?:\n.*?)?(?=^## |\Z)", re.M | re.S)
body = missing.sub("", body).rstrip()
if without:
    names = " and ".join(f"`{n}`" for n in without)
    verb = "is" if len(without) == 1 else "are"
    note = (f"## Not here yet\n\n{names} {verb} not attached yet."
            + (f" {why}" if why else "")
            + (" It will be added to this release once it is built and tested,"
               if len(without) == 1 else
               " They will be added to this release once they are built and tested,")
            + " and this note will go. Until then "
            + ("its download link does not work." if len(without) == 1 else "their download links do not work."))
    at = re.search(r"^## Downloads", body, re.M)
    if at:
        body = (body[:at.start()] + note + "\n\n" + body[at.start():]).rstrip()
    else:
        body = body + "\n\n" + note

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

    # A release published earlier (adding a file that came late) is made
    # latest again only if it still is: a newer release keeps that place.
    draft="$(python3 -c 'import json,sys; print(str(json.load(open(sys.argv[1])).get("draft")).lower())' "$tmp/release.json")"
    latest="$(gh release view --repo "$REPO" --json tagName --jq '.tagName' 2>/dev/null || true)"
    if [ "$draft" = true ] || [ "$latest" = "$TS" ]; then make_latest=true; else make_latest=false; fi
    # The release is signed: release.txt names it and lists its files' checksums, and release.txt.sig is the project's
    # Ed25519 signature of it, which the application checks before it believes a word of the file. The key is not kept
    # on GitHub: OSERTSUITE_SIGN_KEY names its file on the machine that publishes. A release is never first published
    # unsigned; where the key is not at hand (the build that adds a late file), the two files are left as they are and
    # are made again by the next run that has it.
    SIGNED=""
    if [ -n "${OSERTSUITE_SIGN_KEY:-}" ]; then
        [ -r "$OSERTSUITE_SIGN_KEY" ] || { echo "OSERTSUITE_SIGN_KEY names no readable file"; exit 1; }
        { printf 'osert-suite %s\n' "$TS"; cat "$tmp/SHA256SUMS"; } > "$tmp/release.txt"
        openssl pkeyutl -sign -rawin -inkey "$OSERTSUITE_SIGN_KEY" -in "$tmp/release.txt" | openssl base64 -A > "$tmp/release.txt.sig"
        [ "$(wc -c < "$tmp/release.txt.sig")" -eq 88 ] || { echo "the signature was not made"; exit 1; }
        SIGNED="release.txt release.txt.sig"
    elif [ "$draft" = true ]; then
        echo "A release is published signed: set OSERTSUITE_SIGN_KEY to the release key's file."; exit 1
    else
        echo ">> no release key here: release.txt is left as it is"
    fi
    gh release upload "$TS" "$tmp/SHA256SUMS" --repo "$REPO" --clobber
    [ -z "$SIGNED" ] || gh release upload "$TS" "$tmp/release.txt" "$tmp/release.txt.sig" --repo "$REPO" --clobber
    gh release edit "$TS" --repo "$REPO" --notes-file "$tmp/notes.md" --draft=false --latest="$make_latest" >/dev/null
    if [ "$make_latest" = false ]; then
        echo "Updated https://github.com/$REPO/releases/tag/$TS (not the latest release, so its permanent links are not checked)"
        exit 0
    fi
    echo ">> verifying"
    for name in $ASSETS SHA256SUMS $SIGNED; do
        case " $WITHOUT " in *" $name "*) echo "   --  $name  (not attached yet)"; continue ;; esac
        target="$(curl -sI "https://github.com/$REPO/releases/latest/download/$name" \
            | grep -i '^location' | grep -o 'releases/download/[^/]*' || true)"
        if [ "$target" = "releases/download/$TS" ]; then echo "   ok  $name  (latest link -> $TS)"
        else echo "   FAIL $name  latest->$target"; exit 1; fi
    done
    echo "Published https://github.com/$REPO/releases/tag/$TS"
    [ -z "$WITHOUT" ] || echo "Not attached yet:$WITHOUT. When it is, run: ./publish.sh --publish $TS"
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
gh release create "$TS" --repo "$REPO" --draft --target "$SHA" --title "OSERT Suite $TS" --notes-file "$NOTES" >/dev/null
for wf in linux-app.yml macos-app.yml windows-app.yml; do
    gh workflow run "$wf" --repo "$REPO" --ref main -f release="$TS" -f commit="$SHA"
done
echo
echo "Draft $TS made for $SHA and the builds started (five files from three workflows). Watch them with:  gh run list --repo $REPO -L 5"
echo "A build that fails its test attaches nothing: look at the failure, then run it again with -f commit=$SHA."
echo "Once all five files are attached, publish with:  ./publish.sh --publish $TS"
echo "If one cannot be built for now (no machine free), publish the rest with:  ./publish.sh --publish $TS --without <file> --why \"<text>\""
