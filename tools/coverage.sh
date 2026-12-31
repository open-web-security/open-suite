#!/usr/bin/env bash
# Run the test suite and report which lines of src/ it runs.
#
#   tools/coverage.sh                 the whole suite, reported in coverage/html/index.html
#   tools/coverage.sh origin/main     also marks what has changed since that commit
#
# The measuring is JaCoCo's, fetched once at the version and hash pinned in
# tools/versions. It is a tool for the tests only: nothing of it is shipped.
# The programs some tests start of their own are not measured.
#
# It reports and judges nothing: the exit code is that of the test suite, or 2
# when there was nothing to run it with (no such commit, a download that failed).
set -euo pipefail
DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$DIR"
# shellcheck disable=SC1091
. tools/versions
if [ -x "$DIR/jdk/bin/java" ]; then export JAVA_HOME="$DIR/jdk"; export PATH="$DIR/jdk/bin:$PATH"; fi

# Where the change began. Asked before the tests run, not ten minutes later.
SINCE=""
if [ -n "${1:-}" ]; then
    SINCE="$(git merge-base "$1" HEAD)" || { echo "$1 is not a commit this branch grew from" >&2; exit 2; }
fi

OUT="$DIR/coverage"
TOOL="$OUT/jacoco-$JACOCO_VERSION"
mkdir -p "$TOOL"
fetch() { # <artifact> <classifier> <expected sha256> <file>
    local got
    if [ ! -f "$TOOL/$4" ]; then
        curl -fsSL -o "$TOOL/$4.tmp" "https://repo1.maven.org/maven2/org/jacoco/$1/$JACOCO_VERSION/$1-$JACOCO_VERSION-$2.jar" || exit 2
        mv "$TOOL/$4.tmp" "$TOOL/$4"
    fi
    got="$( { sha256sum "$TOOL/$4" 2>/dev/null || shasum -a 256 "$TOOL/$4"; } | cut -d' ' -f1)"
    if [ "$got" != "$3" ]; then
        rm -f "$TOOL/$4"
        echo "sha256 mismatch for $1: expected $3, got $got (update the pin in tools/versions?)" >&2
        exit 2
    fi
}
fetch org.jacoco.agent runtime "$JACOCO_AGENT_SHA256" agent.jar
fetch org.jacoco.cli nodeps "$JACOCO_CLI_SHA256" cli.jar

rm -rf "$OUT/run.exec" "$OUT/report.xml" "$OUT/html" "$OUT/summary.md" "$OUT/marks.txt"
TESTS=0
# Paths are relative, so that they read the same to Git Bash and to Java on Windows.
TEST_JAVA_OPTS="-javaagent:coverage/jacoco-$JACOCO_VERSION/agent.jar=destfile=coverage/run.exec,includes=osertsuite.*" ./test.sh || TESTS=$?
[ -s "$OUT/run.exec" ] || { echo "the tests did not run, so there is nothing to report" >&2; exit 1; }

java -jar "coverage/jacoco-$JACOCO_VERSION/cli.jar" report coverage/run.exec --classfiles build --sourcefiles src \
    --name "OSERT Suite" --html coverage/html --xml coverage/report.xml --quiet
REPORT=(java -cp build-tests osertsuite.coverage.CoverageReport coverage/report.xml coverage/summary.md)
if [ -n "$SINCE" ]; then
    # The lines as they are in the files just tested, committed or not. The options keep a person's own git settings out of it.
    changes() { git -c core.quotePath=false diff --no-color --no-ext-diff --src-prefix=a/ --dst-prefix=b/ --unified=0 --inter-hunk-context=0 "$@"; }
    changes "$SINCE" -- src > coverage/change.diff
    # A new file git has not been told of is part of the change too. (Compared with nothing, it differs, which is git's exit code 1.)
    git -c core.quotePath=false ls-files --others --exclude-standard -- src | while IFS= read -r f; do
        changes --no-index -- /dev/null "$f" >> coverage/change.diff || true
    done
    REPORT+=(coverage/change.diff build)
fi
"${REPORT[@]}" > coverage/marks.txt
echo
cat coverage/summary.md
echo
cat coverage/marks.txt
echo "The report, line by line: coverage/html/index.html"
exit "$TESTS"
