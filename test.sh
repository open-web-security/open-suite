#!/usr/bin/env bash
# Compile and run the test suite.
#
# Tests live under tests/ rather than src/ so they are never packed into the
# shipped jar. They compile against the compiled application classes in build/.
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"

# Prefer the pinned portable JDK (fetch-jdk.sh) when present, so the tests run
# against the same toolchain the release and AppImage use. Falls back to a
# system JDK if jdk/ is absent. Without this, test.sh fails with
# "javac: command not found" on a machine with no system Java even though
# fetch-jdk.sh installed one (build.sh already does this).
if [ -x "$DIR/jdk/bin/javac" ]; then
    export JAVA_HOME="$DIR/jdk"
    export PATH="$DIR/jdk/bin:$PATH"
fi

# Java's class path is joined with ";" on Windows (Git Bash there) and ":" elsewhere.
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=';' ;; *) S=':' ;; esac
echo "Compiling application..."
# Start from an empty build/ like build.sh does, so classes left by a deleted
# source or by the AppImage packaging cannot leak onto the test classpath.
rm -rf build && mkdir -p build
APP_SRCS=(); while IFS= read -r f; do APP_SRCS+=("$f"); done < <(find src -name '*.java')
javac -nowarn -d build -cp "lib/*${S}build" "${APP_SRCS[@]}"
# The SQL injection lists are data files beside their classes.
mkdir -p build/osertsuite/intruder/sqli
cp src/osertsuite/intruder/sqli/*.txt build/osertsuite/intruder/sqli/
mkdir -p build/osertsuite/intruder/lists
cp src/osertsuite/intruder/lists/*.txt build/osertsuite/intruder/lists/
mkdir -p build/osertsuite/proxy/addons
cp -r src/osertsuite/proxy/addons/. build/osertsuite/proxy/addons/
mkdir -p build/osertsuite/i18n
cp src/osertsuite/i18n/*.properties build/osertsuite/i18n/ 2>/dev/null || true

echo "Compiling tests..."
rm -rf build-tests && mkdir -p build-tests
TEST_SRCS=(); while IFS= read -r f; do TEST_SRCS+=("$f"); done < <(find tests -name '*.java')
# The engine add-on's own rules have no engine in them, so they are tested here against what OSERT Suite writes for them.
TEST_SRCS+=("engine-addon/osertsuite/gate/GateRules.java" "engine-addon/osertsuite/gate/RuleSteps.java" "engine-addon/osertsuite/gate/Outcomes.java" "engine-addon/osertsuite/gate/PointPolicy.java" "engine-addon/osertsuite/gate/PointFailures.java" "engine-addon/osertsuite/gate/ArrayPoints.java" "engine-addon/osertsuite/gate/NestedJson.java" "engine-addon/osertsuite/gate/Relocation.java" "engine-addon/osertsuite/gate/RecordWalk.java")
javac -nowarn -d build-tests -cp "lib/*${S}build" "${TEST_SRCS[@]}"
mkdir -p build-tests/osertsuite/i18n
cp tests/osertsuite/i18n/*.properties build-tests/osertsuite/i18n/ 2>/dev/null || true

echo "Running tests..."
echo
# Settings persist to java.util.prefs. The tests get a preferences root of
# their own, thrown away afterwards, so nothing a test sets can reach the
# preferences of the person running them. They are held in memory
# (testkit/MemoryPreferences): macOS keeps preferences in a plist of its own,
# which a preferences root folder would not move.
PREFS="$(mktemp -d)"
trap 'rm -rf "$PREFS"' EXIT
# Git Bash on Windows: Java is handed the folder's Windows name.
if command -v cygpath >/dev/null 2>&1; then PREFS="$(cygpath -m "$PREFS")"; fi
# Sizes follow the desktop font. The tests pin the smallest size, so that a
# measured width means the same on every machine. The theme follows the desktop
# too, and is pinned to the light one for the same reason.
# Temporary files the tests make go under the same folder, so a run leaves
# nothing behind in the system's temporary folder.
mkdir -p "$PREFS/tmp"
# TEST_JAVA_OPTS: options of a tool that watches the run (tools/coverage.sh).
# shellcheck disable=SC2086
# As the jar's own manifest allows it: DesktopMove takes a window to the desktop through Java's X11 code, which only Linux has.
OPENS=""
[ "$(uname -s)" = "Linux" ] && OPENS="--add-opens=java.desktop/sun.awt=ALL-UNNAMED --add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED"
java ${TEST_JAVA_OPTS:-} $OPENS -Djava.io.tmpdir="$PREFS/tmp" -Dosertsuite.fontSize=11 -Dosertsuite.theme=light -Dosertsuite.test.inMemorySettings=true -Djava.util.prefs.PreferencesFactory=osertsuite.testkit.MemoryPreferences -cp "lib/*${S}build${S}build-tests" RunTests
