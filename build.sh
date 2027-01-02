#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"
# Prefer the pinned portable JDK (fetch-jdk.sh) when present, so the dev build
# matches the toolchain the release and AppImage use. Falls back to the system
# JDK if jdk/ is absent.
if [ -x "$DIR/jdk/bin/javac" ]; then
    export JAVA_HOME="$DIR/jdk"
    export PATH="$DIR/jdk/bin:$PATH"
fi
# Start from an empty build/ so nothing left by an earlier build or by the
# AppImage packaging (its runtime and staging directories live under build/)
# is packed into the jar.
rm -rf build && mkdir -p build dist
# The engine's gate add-on is built from engine-addon/ whenever an engine is here to build it against.
if ls engine/zap-*.jar >/dev/null 2>&1; then tools/build-gate.sh engine; fi
# Java's class path is joined with ";" on Windows (Git Bash there) and ":" elsewhere.
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=';' ;; *) S=':' ;; esac
echo "Compiling..."
SRCS=(); while IFS= read -r f; do SRCS+=("$f"); done < <(find src -name '*.java')
javac -d build -cp "lib/*${S}build" "${SRCS[@]}"
echo "Copying resources..."
mkdir -p build/osertsuite/ui/icons
cp src/osertsuite/ui/icons/*.png build/osertsuite/ui/icons/ 2>/dev/null || true
mkdir -p build/osertsuite/intruder/sqli
cp src/osertsuite/intruder/sqli/*.txt build/osertsuite/intruder/sqli/
mkdir -p build/osertsuite/intruder/lists
cp src/osertsuite/intruder/lists/*.txt build/osertsuite/intruder/lists/
mkdir -p build/osertsuite/proxy/addons
cp -r src/osertsuite/proxy/addons/. build/osertsuite/proxy/addons/
mkdir -p build/osertsuite/i18n
cp src/osertsuite/i18n/*.properties build/osertsuite/i18n/ 2>/dev/null || true
# The extensions that come with the suite: bundled/ holds each jar and index.txt (id, version, SHA-256, file name).
if [ -f bundled/index.txt ]; then mkdir -p build/osertsuite/extensions/bundled && cp bundled/* build/osertsuite/extensions/bundled/; fi
echo "Unpacking BouncyCastle into the jar..."
cd build
for j in ../lib/*.jar; do jar xf "$j"; done
rm -rf META-INF/*.SF META-INF/*.DSA META-INF/*.RSA 2>/dev/null || true
cd ..
MANIFEST="$(mktemp)"
trap 'rm -f "$MANIFEST"' EXIT
# Add-Opens: DesktopMove asks a Linux desktop to move the window through Java's own X11 code.
printf 'Main-Class: osertsuite.ui.Main\nAdd-Opens: java.desktop/sun.awt java.desktop/sun.awt.X11\n' > "$MANIFEST"
jar cfm dist/osertsuite.jar "$MANIFEST" -C build .
echo "Built dist/osertsuite.jar ($(du -h dist/osertsuite.jar | cut -f1))"
