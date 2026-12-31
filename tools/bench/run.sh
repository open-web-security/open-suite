#!/usr/bin/env bash
# Measure what the proxy adds to a real browser's page load. See tools/bench/README.md.
#   tools/bench/run.sh [--samples 30] [--warmup 3] [--scenarios page,warm,listener] [--tuning NAME=key:value,key:value] [--out DIR] [--chrome PATH]
# Needs a Chrome or Chromium, and the build (./build.sh). Close other heavy programs first: the report says how noisy the run was.
set -euo pipefail
DIR="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$DIR"
if [ -x "$DIR/jdk/bin/javac" ]; then export JAVA_HOME="$DIR/jdk"; export PATH="$DIR/jdk/bin:$PATH"; fi
CLASSES="$(mktemp -d)"
trap 'rm -rf "$CLASSES"' EXIT
[ -d build/osertsuite ] || { echo "Build first: ./build.sh"; exit 1; }
javac -nowarn -d "$CLASSES" -cp "build:lib/*" tools/bench/*.java
java ${BENCH_JAVA_OPTS:-} -Dosertsuite.test.inMemorySettings=true -Djava.util.prefs.PreferencesFactory=osertsuite.testkit.MemoryPreferences \
     -cp "$CLASSES:build:build-tests:lib/*" Bench "$@"
