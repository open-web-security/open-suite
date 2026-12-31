#!/usr/bin/env bash
# End-to-end check of a built AppImage on Linux, as the release workflow
# runs it: the app starts with a new project, the proxy carries HTTP and HTTPS,
# a scan through the REST API crawls with the browser and finds a reflected XSS
# in a small local target, and when the app is killed the engine and every
# browser it started go with it; then the same once more started with
# --headless and no display, ended with the stop signal.
#
# It turns on the REST API (loopback, no key) in this user's settings for as long
# as it runs, and puts the two settings back as they were when it ends, however
# it ends. While it runs the API is open on this machine, so it is still meant
# for a throwaway machine such as a CI runner. It needs a display: the workflow
# gives it a virtual one. Usage:
#   tools/smoke-test-linux.sh [path/to/osert-suite-linux-<x64|arm64>.appimage]
set -euo pipefail
DIR="$(cd "$(dirname "$0")/.." && pwd)"
case "$(uname -m)" in aarch64) NAME=arm64 ;; *) NAME=x64 ;; esac
APP="${1:-$DIR/dist/osert-suite-linux-$NAME.appimage}"
JAVA="$DIR/jdk/bin/java"
# A CI runner has no FUSE: the AppImage unpacks itself and runs from there.
export APPIMAGE_EXTRACT_AND_RUN=1
WORK="$(mktemp -d)"
APP_PID=""; TARGET_PID=""
REST=http://127.0.0.1:1337/v0.1
# What the two REST settings held before the test, or - for nothing; empty until the test has changed them.
REST_WAS=""
cleanup() {
    app_pids | xargs -r kill -9 2>/dev/null || true
    [ -n "$TARGET_PID" ] && kill "$TARGET_PID" 2>/dev/null || true
    # The two REST settings go back as they were: a real user's machine is not left with the API open.
    [ -n "$REST_WAS" ] && "$JAVA" "$WORK/Prefs.java" back $REST_WAS >/dev/null 2>&1 || true
    rm -rf "$WORK"
}
trap cleanup EXIT
# The app itself, not the AppImage's own small starter in front of it.
app_pids() { pgrep -f 'usr/bin/OSERTSuite' || true; }
# On a failure: what the scan said of itself, what the target was asked for, and what the engine logged about its browser.
report() {
    echo "--- the scan"; curl -s "http://127.0.0.1:1337/v0.1/scan/1" 2>/dev/null || true; echo
    [ -f "$WORK/target.log" ] && { echo "--- requests the target received"; sort -u "$WORK/target.log" | head -40; }
    for log in "$HOME"/.osertsuite/engine/work/run-*/zap.log; do
        [ -f "$log" ] || continue
        echo "--- the engine on its browser crawl ($log)"
        grep -iE 'ajax|selenium|webdriver|chrom|browser| WARN | ERROR ' "$log" | tail -60 || true
    done
}
fail() { echo "FAIL: $*" >&2; report >&2 || true; exit 1; }
ok() { echo "ok   $*"; }

# What a start with no window must still do: say it is ready, carry traffic, and scan with the engine and its browser.
headless_checks() {
    local ready="" via="" status=""
    for _ in $(seq 1 120); do
        ready="$(grep -m1 '^osertsuite-headless-ready' "$WORK/headless.log" || true)"
        [ -n "$ready" ] && break
        sleep 1
    done
    [ -n "$ready" ] || { echo "--- the headless start's own output"; cat "$WORK/headless.log" || true; fail "the headless start did not say it was ready"; }
    case "$ready" in *headless=true*) ;; *) fail "the headless start is not headless: $ready" ;; esac
    ok "headless: started with no window"
    curl -fs "$REST/" >/dev/null || fail "headless: the REST API does not answer"
    via="$(curl -s -o /dev/null -w '%{http_code}' -x http://127.0.0.1:8080 http://127.0.0.1:8765/ || true)"
    [ "$via" = 200 ] || fail "headless: HTTP through the proxy (answer: ${via:-none})"
    curl -fs "$REST/history?limit=50" | grep -q '127.0.0.1:8765' || fail "headless: history holds the request"
    ok "headless: proxy and REST API work"
    : > "$WORK/target.log"
    curl -fs -X POST "$REST/scan" -H 'Content-Type: application/json' -d '{"urls":["http://127.0.0.1:8765/"],"audit":true}' -o /dev/null
    for _ in $(seq 1 120); do
        status="$(curl -fs "$REST/scan/1" || true)"
        case "$status" in *'"succeeded"'*|*'"failed"'*) break ;; esac
        sleep 5
    done
    case "$status" in *'"succeeded"'*) ;; *) echo "--- the headless start's own output"; cat "$WORK/headless.log" || true; fail "headless: scan did not finish: ${status:0:300}" ;; esac
    curl -fs "$REST/issues" | grep -q 'Cross Site Scripting' || fail "headless: the reflected XSS was not reported"
    ok "headless: scan finished, reflected XSS found"
}

[ -x "$APP" ] || fail "no AppImage at $APP"
[ -x "$JAVA" ] || fail "no JDK at $DIR/jdk (run ./fetch-jdk.sh)"
"$APP" --appimage-version >/dev/null 2>&1 || true

# A target with a reflected parameter, a link only JavaScript creates, and a form that posts to the address of its own page.
cat > "$WORK/target.py" <<'EOF'
import http.server, sys, urllib.parse
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        q = urllib.parse.parse_qs(u.query).get('q', [''])[0]
        if u.path == '/':
            body = ('<html><body><a href="/search?q=hello">search</a> <a href="/contact?topic=hello">contact</a><div id="x"></div>'
                    '<script>var a=document.createElement("a");a.href="/js-only-page";a.textContent="js";'
                    'document.getElementById("x").appendChild(a);</script></body></html>')
        elif u.path == '/search':
            body = '<html><body>Results for: ' + q + '</body></html>'
        elif u.path == '/js-only-page':
            body = '<html><body>reached by script</body></html>'
        elif u.path == '/contact':
            topic = urllib.parse.parse_qs(u.query).get('topic', [''])[0]
            body = ('<html><body>About: ' + topic + ' <form method="post" action="/contact"><input type="text" name="msg">'
                    '<input type="submit" value="Send"></form></body></html>')
        else:
            self.send_response(404); self.end_headers(); return
        self.send_response(200); self.send_header('Content-Type', 'text/html'); self.end_headers()
        self.wfile.write(body.encode())
    def do_POST(self):
        sent = self.rfile.read(int(self.headers.get('Content-Length') or 0)).decode('latin-1')
        if urllib.parse.urlparse(self.path).path != '/contact':
            self.send_response(404); self.end_headers(); return
        body = '<html><body>You wrote: ' + urllib.parse.parse_qs(sent).get('msg', [''])[0] + '</body></html>'
        self.send_response(200); self.send_header('Content-Type', 'text/html'); self.end_headers()
        self.wfile.write(body.encode())
    def log_message(self, *a):
        # A GET is logged as its path alone; any other method goes before it.
        method = getattr(self, 'command', 'GET')
        with open(sys.argv[1], 'a') as f: f.write(('' if method == 'GET' else method + ' ') + getattr(self, 'path', '') + '\n')
http.server.ThreadingHTTPServer(('127.0.0.1', 8765), H).serve_forever()
EOF
python3 "$WORK/target.py" "$WORK/target.log" &
TARGET_PID=$!
for _ in $(seq 1 60); do curl -fs -o /dev/null http://127.0.0.1:8765/ && break; sleep 1; done
curl -fs -o /dev/null http://127.0.0.1:8765/ || fail "the test target did not start"

cat > "$WORK/Prefs.java" <<'EOF'
public class Prefs { public static void main(String[] a) throws Exception {
    var p = java.util.prefs.Preferences.userRoot().node("osertsuite.v1");
    String[] keys = { "rest.running", "rest.noKey" };
    if (a.length == 3 && a[0].equals("back")) {
        // What each held before the test, or - for nothing.
        for (int i = 0; i < 2; i++) { if (a[i + 1].equals("-")) p.remove(keys[i]); else p.put(keys[i], a[i + 1]); }
    } else {
        System.out.println(p.get(keys[0], "-") + " " + p.get(keys[1], "-"));
        for (String k : keys) p.put(k, "true");
    }
    p.flush(); } }
EOF
REST_WAS="$("$JAVA" "$WORK/Prefs.java" | tail -1)"

# A project on the command line skips the startup dialog.
"$APP" "$WORK/smoke.osertsuite" >"$WORK/app.log" 2>&1 &
APP_PID=$!
for _ in $(seq 1 90); do curl -fs "$REST/" >/dev/null 2>&1 && break; sleep 2; done
curl -fs "$REST/" >/dev/null || { cat "$WORK/app.log"; fail "the app did not start its REST API"; }
ok "app started (pid $APP_PID)"

# The REST API answers before the window is built, and the proxy listener
# starts with the window, so wait for it rather than assume it is there.
via=""
for _ in $(seq 1 60); do
    via="$(curl -s -o /dev/null -w '%{http_code}' -x http://127.0.0.1:8080 http://127.0.0.1:8765/ || true)"
    [ "$via" = 200 ] && break
    sleep 1
done
if [ "$via" != 200 ]; then
    echo "--- the app's own output"; cat "$WORK/app.log" || true
    echo "--- listening ports"; ss -ltnp 2>/dev/null || true
    fail "HTTP through the proxy (last answer: ${via:-none})"
fi
ok "HTTP through the proxy"
# The proxy carries traffic a few seconds before the app's own pages
# (http://osertsuite/) answer through it, so wait for those as well.
for _ in $(seq 1 60); do
    curl -fs -x http://127.0.0.1:8080 http://osertsuite/cert/der -o "$WORK/ca.der" && break
    sleep 1
done
[ -s "$WORK/ca.der" ] || fail "the proxy's CA certificate at http://osertsuite/cert/der"
openssl x509 -inform der -in "$WORK/ca.der" -out "$WORK/ca.pem"
[ "$(curl -s -o /dev/null -w '%{http_code}' --cacert "$WORK/ca.pem" -x http://127.0.0.1:8080 https://example.com/)" = 200 ] \
    || fail "HTTPS through the proxy, trusting its CA"
ok "HTTPS through the proxy, trusting its CA"
curl -fs "$REST/history?limit=50" | grep -q 'https://example.com/' || fail "history holds the HTTPS request"
ok "history holds the requests"

curl -fs -X POST "$REST/scan" -H 'Content-Type: application/json' -d '{"urls":["http://127.0.0.1:8765/"],"audit":true}' -o /dev/null
status=""
for _ in $(seq 1 120); do
    status="$(curl -fs "$REST/scan/1" || true)"
    case "$status" in *'"succeeded"'*|*'"failed"'*) break ;; esac
    sleep 5
done
case "$status" in *'"succeeded"'*) ok "scan finished" ;; *) fail "scan did not finish: ${status:0:300}" ;; esac
curl -fs "$REST/issues" | grep -q 'Cross Site Scripting' || fail "the reflected XSS was not reported"
ok "reflected XSS found"
# The page of the form, asked for with a parameter, and the form's own request are two requests to one address: an audit
# attacks both, not whichever came last. An attack on the page is a request for it with something other than the link's own value.
paged="$(grep '^/contact?topic=' "$WORK/target.log" | grep -vc '^/contact?topic=hello$' || true)"
posted="$(grep -c '^POST /contact' "$WORK/target.log" || true)"
[ "$paged" -ge 20 ] || fail "the page at /contact?topic= was not audited ($paged attacking requests)"
[ "$posted" -ge 20 ] || fail "the form posted to /contact was not audited ($posted requests)"
ok "a page and the form that posts to its address were both audited"
grep -q '^/js-only-page' "$WORK/target.log" || fail "the browser crawl did not reach the page only script links to"
ok "browser crawl reached the script-only page"

ENGINE="$(pgrep -f "$HOME/.osertsuite/engine/zap-" || true)"
[ -n "$ENGINE" ] || fail "no engine process found"
[ -n "$(app_pids)" ] || fail "no app process found"
app_pids | xargs -r kill -9; APP_PID=""
for _ in $(seq 1 30); do
    left="$(pgrep -f "$HOME/.osertsuite/engine/zap-|usr/lib/browser/" || true)"
    [ -z "$left" ] && break
    sleep 1
done
[ -z "$left" ] || { ps -o pid,args -p $left; fail "processes outlived the app"; }
ok "engine and browsers ended with the app"

# The same program with no window: --headless, and no display for it to fall back on.
env -u DISPLAY -u WAYLAND_DISPLAY "$APP" --headless "$WORK/headless.osertsuite" >"$WORK/headless.log" 2>&1 &
APP_PID=$!
headless_checks
app_pids | xargs -r kill -TERM; APP_PID=""
for _ in $(seq 1 60); do [ -z "$(app_pids)" ] && break; sleep 1; done
[ -z "$(app_pids)" ] || fail "the headless start did not end on the stop signal"
[ -s "$WORK/headless.osertsuite" ] || fail "the headless start left no project file"
ok "headless: stopped on the stop signal, project saved"
for _ in $(seq 1 30); do
    left="$(pgrep -f "$HOME/.osertsuite/engine/zap-|usr/lib/browser/" || true)"
    [ -z "$left" ] && break
    sleep 1
done
[ -z "$left" ] || { ps -o pid,args -p $left; fail "processes outlived the headless start"; }
ok "headless: engine and browsers ended with it"
echo "smoke test passed"
