#!/usr/bin/env bash
# A long run of the proxy soak test: many browsers sending a random mix of every kind of exchange through the proxy
# with every speed-up on, checking that no answer is wrong, none hangs, every answered exchange is in the history,
# and no thread or socket is left behind. The same test runs, briefly, with the suite (./test.sh).
#   tools/soak.sh [requests per browser, default 2000] [browsers, default 16] [seed, default 20261211]
# Needs ./test.sh to have been run once (it builds the classes this uses). Vary the seed to try another mix.
set -euo pipefail
DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$DIR"
if [ -x "$DIR/jdk/bin/javac" ]; then export JAVA_HOME="$DIR/jdk"; export PATH="$DIR/jdk/bin:$PATH"; fi
[ -d build/osertsuite ] && [ -d build-tests/osertsuite ] || { echo "Run ./test.sh first: it builds the classes."; exit 1; }
CLASSES="$(mktemp -d)"
trap 'rm -rf "$CLASSES"' EXIT
cat > "$CLASSES/SoakMain.java" <<'J'
public class SoakMain {
    public static void main(String[] a) {
        long t = System.currentTimeMillis();
        new osertsuite.proxy.ProxySoakTest().run();
        System.out.println("took " + (System.currentTimeMillis() - t) / 1000 + " s");
        System.exit(osertsuite.testkit.Harness.report());
    }
}
J
javac -nowarn -d "$CLASSES" -cp "build:build-tests:lib/*" "$CLASSES/SoakMain.java"
java -Dosertsuite.soak.requests="${1:-2000}" -Dosertsuite.soak.browsers="${2:-16}" -Dosertsuite.soak.seed="${3:-20261211}" \
     -Dosertsuite.test.inMemorySettings=true -Djava.util.prefs.PreferencesFactory=osertsuite.testkit.MemoryPreferences \
     -cp "$CLASSES:build:build-tests:lib/*" SoakMain
