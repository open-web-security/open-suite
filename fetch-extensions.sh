#!/usr/bin/env bash
# Download the extensions that come with OSERT Suite, from the project's own
# extension store (github.com/osert-org/osert-extensions).
#
# Each is built by the project from source it has reviewed, and is fetched at the
# version and SHA-256 pinned in tools/versions: a file that does not match is
# refused. They go into bundled/, with index.txt naming each; build.sh and
# release.sh put that folder into the jar, and on first start OSERT Suite installs
# them as though they had been installed from the Store.
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
DEST="$DIR/bundled"
source "$DIR/tools/versions"

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
: > "$tmp/index.txt"
for entry in $BUNDLED_EXTENSIONS; do   # id:version:sha256
    id="${entry%%:*}"; rest="${entry#*:}"; version="${rest%%:*}"; sha="${rest#*:}"
    file="$id-$version.jar"
    url="https://github.com/osert-org/osert-extensions/releases/download/$id-$version/$file"
    echo "Downloading $url ..."
    curl -L --fail -o "$tmp/$file" "$url"
    got="$( { sha256sum "$tmp/$file" 2>/dev/null || shasum -a 256 "$tmp/$file"; } | cut -d' ' -f1)"
    if [ "$got" != "$sha" ]; then
        echo "sha256 mismatch for $file:" >&2
        echo "  expected $sha (update the pin in tools/versions?)" >&2
        echo "  got      $got" >&2
        exit 1
    fi
    echo "$id $version $sha $file" >> "$tmp/index.txt"
done
rm -rf "$DEST"
mkdir -p "$DEST"
cp "$tmp"/* "$DEST/"
echo "Bundled extensions are in $DEST:"
cat "$DEST/index.txt"
