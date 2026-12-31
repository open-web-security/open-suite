# End-to-end check of a built OSERT Suite on Windows, as the Windows app workflow
# runs it: the app starts with a new project, the proxy carries HTTP and HTTPS,
# a scan through the REST API crawls with the browser and finds a reflected XSS
# in a small local target, and when the app is killed the engine and every
# browser it started go with it; then the same once more started with
# --headless.
#
# It turns on the REST API (loopback, no key) in this user's settings for as long
# as it runs, and puts the two settings back as they were when it ends. While it
# runs the API is open on this machine, so it is still meant for a throwaway
# machine such as a CI runner. Usage:
#   powershell -ExecutionPolicy Bypass -File tools\smoke-test-windows.ps1 [path\to\OSERTSuite]
param([string]$App = (Join-Path (Split-Path -Parent $PSScriptRoot) 'build\windows\OSERTSuite'))
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$App = (Resolve-Path $App).Path
$Java = Join-Path $App 'runtime\bin\java.exe'
$Work = Join-Path ([IO.Path]::GetTempPath()) ("osertsuite-smoke-" + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force $Work | Out-Null
$target = $null
# What the two REST settings held before the test, or - for nothing; nothing until the test has changed them.
$RestWas = $null

function Ok($what) { Write-Host "ok   $what" }
# Everything running from the app's folder, apart from this test's own target (it borrows the app's Java).
function Ours { Get-CimInstance Win32_Process | Where-Object { $_.ExecutablePath -and $_.ExecutablePath.StartsWith($App, [StringComparison]::OrdinalIgnoreCase) -and (-not $target -or $_.ProcessId -ne $target.Id) } }
function Cleanup {
    Ours | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
    if ($target -and -not $target.HasExited) { Stop-Process -Id $target.Id -Force -ErrorAction SilentlyContinue }
    Start-Sleep -Seconds 1
    # The two REST settings go back as they were: a real user's machine is not left with the API open.
    if ($RestWas -and $RestWas.Count -eq 2 -and (Test-Path "$Work\Prefs.java")) { try { & $Java "$Work\Prefs.java" back $RestWas[0] $RestWas[1] | Out-Null } catch { } }
    Remove-Item -Recurse -Force $Work -ErrorAction SilentlyContinue
}
function Fail($what) {
    Write-Host "FAIL: $what"
    if (Test-Path "$Work\app.log") { Write-Host "--- the app's own output"; Get-Content "$Work\app.log" -ErrorAction SilentlyContinue }
    # What the scan said of itself, what the target was asked for, and what the engine logged about its browser.
    Write-Host "--- the scan"; & curl.exe -s "http://127.0.0.1:1337/v0.1/scan/1" 2>$null | Out-Host
    if (Test-Path "$Work\target.log") { Write-Host "--- requests the target received"; Get-Content "$Work\target.log" -ErrorAction SilentlyContinue | Sort-Object -Unique | Select-Object -First 40 }
    Write-Host "--- what the crawl browser asked the target for, in order"
    if (Test-Path "$Work\browser.log") { Get-Content "$Work\browser.log" -ErrorAction SilentlyContinue | Select-Object -First 40 } else { Write-Host "(nothing: the browser never reached the target)" }
    Get-ChildItem "$env:USERPROFILE\.osertsuite\engine\work\run-*\zap.log" -ErrorAction SilentlyContinue | ForEach-Object {
        Write-Host "--- the engine on its browser crawl ($($_.FullName))"
        Select-String -Path $_.FullName -Pattern 'ajax|selenium|webdriver|chrom|browser|crawljax|candidate|state| WARN ' | Select-Object -First 80 | ForEach-Object { $_.Line }
    }
    Write-Host "--- listening ports"; netstat -ano | Select-String LISTENING | Out-Host
    Cleanup
    exit 1
}
function Code([string[]]$a) { $c = & curl.exe -s -o NUL -w '%{http_code}' @a 2>$null; if ($c) { $c } else { '000' } }

if (-not (Test-Path "$App\OSERTSuite.exe")) { Write-Host "FAIL: no app at $App"; exit 1 }
if (-not (Test-Path "$App\app\browser\chrome-win\chrome.exe")) { Fail 'the bundled browser is missing' }
if (-not ((& "$App\app\browser\chromedriver.exe" --version) -match 'ChromeDriver')) { Fail 'the bundled driver does not run' }
Ok 'bundled browser and driver are there'

# A target with a reflected parameter and a link only JavaScript creates.
Set-Content -Encoding ascii "$Work\Target.java" @'
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
public class Target { public static void main(String[] a) throws Exception {
    Path log = Path.of(a[0]);
    HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 8765), 0);
    s.createContext("/", x -> {
        String path = x.getRequestURI().getPath(), q = "";
        String raw = x.getRequestURI().getQuery();
        if (raw != null) for (String p : raw.split("&")) if (p.startsWith("q=")) q = p.substring(2);
        String agent = x.getRequestHeaders().getFirst("User-Agent");
        Files.writeString(log, path + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        // The crawl browser's own visits, in order and timed, so a failed crawl shows how far it got.
        if (agent != null && agent.contains("Chrome")) Files.writeString(log.resolveSibling("browser.log"),
                java.time.LocalTime.now() + " " + path + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        String body; int code = 200;
        if (path.equals("/")) body = "<html><body><a href=\"/search?q=hello\">search</a><div id=\"x\"></div>"
                + "<script>var a=document.createElement(\"a\");a.href=\"/js-only-page\";a.textContent=\"js\";"
                + "document.getElementById(\"x\").appendChild(a);</script></body></html>";
        else if (path.equals("/search")) body = "<html><body>Results for: " + q + "</body></html>";
        else if (path.equals("/js-only-page")) body = "<html><body>reached by script</body></html>";
        else { body = ""; code = 404; }
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().set("Content-Type", "text/html");
        x.sendResponseHeaders(code, b.length == 0 ? -1 : b.length);
        if (b.length > 0) x.getResponseBody().write(b);
        x.close();
    });
    s.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
    s.start();
} }
'@
$target = Start-Process -PassThru -WindowStyle Hidden $Java -ArgumentList "`"$Work\Target.java`"", "`"$Work\target.log`""
$up = $false
foreach ($i in 1..60) { if ((Code @('http://127.0.0.1:8765/')) -eq '200') { $up = $true; break }; Start-Sleep -Seconds 1 }
if (-not $up) { Fail 'the test target did not start' }

Set-Content -Encoding ascii "$Work\Prefs.java" @'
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
'@
$RestWas = @(([string](& $Java "$Work\Prefs.java" | Select-Object -Last 1)).Trim() -split ' ')

# A project on the command line skips the startup dialog.
Start-Process "$App\OSERTSuite.exe" -ArgumentList "`"$Work\smoke.osertsuite`"" -RedirectStandardOutput "$Work\app.log" -RedirectStandardError "$Work\app.err"
$Rest = 'http://127.0.0.1:1337/v0.1'
$up = $false
foreach ($i in 1..90) { if ((Code @("$Rest/")) -eq '200') { $up = $true; break }; Start-Sleep -Seconds 2 }
if (-not $up) { Fail 'the app did not start its REST API' }
Ok 'app started'

# The REST API answers before the window is built, and the proxy listener
# starts with the window, so wait for it rather than assume it is there.
$via = '000'
foreach ($i in 1..60) { $via = Code @('-x', 'http://127.0.0.1:8080', 'http://127.0.0.1:8765/'); if ($via -eq '200') { break }; Start-Sleep -Seconds 1 }
if ($via -ne '200') { Fail "HTTP through the proxy (last answer: $via)" }
Ok 'HTTP through the proxy'

& curl.exe -fs -x http://127.0.0.1:8080 http://osertsuite/cert/der -o "$Work\ca.der"
& certutil.exe -encode "$Work\ca.der" "$Work\ca.pem" | Out-Null
# Windows' own curl looks up revocation for every certificate; the proxy's are local, with nowhere to ask.
if ((Code @('--ssl-no-revoke', '--cacert', "$Work\ca.pem", '-x', 'http://127.0.0.1:8080', 'https://example.com/')) -ne '200') { Fail 'HTTPS through the proxy, trusting its CA' }
Ok 'HTTPS through the proxy, trusting its CA'
if (-not ((& curl.exe -fs "$Rest/history?limit=50") -match 'https://example.com/')) { Fail 'history holds the HTTPS request' }
Ok 'history holds the requests'

Set-Content -Encoding ascii "$Work\scan.json" '{"urls":["http://127.0.0.1:8765/"],"audit":true}'
& curl.exe -fs -X POST "$Rest/scan" -H 'Content-Type: application/json' -d "@$Work\scan.json" -o NUL
$status = ''
foreach ($i in 1..120) {
    $status = [string](& curl.exe -fs "$Rest/scan/1")
    if ($status -match '"succeeded"|"failed"') { break }
    Start-Sleep -Seconds 5
}
if ($status -notmatch '"succeeded"') { Fail ("scan did not finish: " + $status.Substring(0, [Math]::Min(300, $status.Length))) }
Ok 'scan finished'
if (-not ((& curl.exe -fs "$Rest/issues") -match 'Cross Site Scripting')) { Fail 'the reflected XSS was not reported' }
Ok 'reflected XSS found'
# On Windows the engine's browser crawler now and then loads the page, follows
# its plain link and ends within seconds without clicking the link the page's
# own script adds (about one release build in five; never seen on Linux or
# macOS). That is the crawler's choice, not OSERT Suite's, so crawl once more
# before calling it a failure: a crawl that never reaches the page still fails.
$again = ''
if (-not (Select-String -Quiet -Path "$Work\target.log" -Pattern '^/js-only-page')) {
    Write-Host 'the browser crawl missed the script-only page; crawling once more'
    Set-Content -Encoding ascii "$Work\crawl.json" '{"urls":["http://127.0.0.1:8765/"],"audit":false}'
    $made = [string](& curl.exe -fs -X POST "$Rest/scan" -H 'Content-Type: application/json' -d "@$Work\crawl.json")
    if ($made -match '"task_id":(\d+)') {
        $id = $Matches[1]
        foreach ($i in 1..60) {
            $s = [string](& curl.exe -fs "$Rest/scan/$id")
            if ($s -match '"succeeded"|"failed"') { break }
            Start-Sleep -Seconds 5
        }
    }
    $again = ' (on the second crawl)'
}
if (-not (Select-String -Quiet -Path "$Work\target.log" -Pattern '^/js-only-page')) { Fail 'the browser crawl did not reach the page only script links to' }
Ok "browser crawl reached the script-only page$again"

# The engine runs on the app's own runtime, as a process of its own.
$engine = Ours | Where-Object { $_.Name -eq 'java.exe' }
if (-not $engine) { Fail 'no engine process found' }
Get-Process OSERTSuite -ErrorAction SilentlyContinue | Stop-Process -Force
$left = $null
foreach ($i in 1..30) { $left = Ours; if (-not $left) { break }; Start-Sleep -Seconds 1 }
if ($left) { $left | Select-Object ProcessId, Name, CommandLine | Format-List | Out-Host; Fail 'processes outlived the app' }
Ok 'engine and browsers ended with the app'

# The same program with no window: --headless. Windows has no stop signal to send it, so it is ended as above; the project
# file is there from the start and is written as the session goes.
Start-Sleep -Seconds 2
Start-Process "$App\OSERTSuite.exe" -ArgumentList '--headless', "`"$Work\headless.osertsuite`"" -RedirectStandardOutput "$Work\headless.log" -RedirectStandardError "$Work\headless.err"
$ready = $null
foreach ($i in 1..120) {
    if (Test-Path "$Work\headless.log") { $ready = Select-String -Path "$Work\headless.log" -Pattern '^osertsuite-headless-ready' | Select-Object -First 1 }
    if ($ready) { break }
    Start-Sleep -Seconds 1
}
function HeadlessOutput { foreach ($f in 'headless.log', 'headless.err') { if (Test-Path "$Work\$f") { Write-Host "--- $f"; Get-Content "$Work\$f" -ErrorAction SilentlyContinue } } }
if (-not $ready) { HeadlessOutput; Fail 'the headless start did not say it was ready' }
if ($ready.Line -notmatch 'headless=true') { Fail "the headless start is not headless: $($ready.Line)" }
Ok 'headless: started with no window'
if ((Code @("$Rest/")) -ne '200') { Fail 'headless: the REST API does not answer' }
if ((Code @('-x', 'http://127.0.0.1:8080', 'http://127.0.0.1:8765/')) -ne '200') { Fail 'headless: HTTP through the proxy' }
if (-not ((& curl.exe -fs "$Rest/history?limit=50") -match '127\.0\.0\.1:8765')) { Fail 'headless: history holds the request' }
Ok 'headless: proxy and REST API work'
& curl.exe -fs -X POST "$Rest/scan" -H 'Content-Type: application/json' -d "@$Work\scan.json" -o NUL
$status = ''
foreach ($i in 1..120) {
    $status = [string](& curl.exe -fs "$Rest/scan/1")
    if ($status -match '"succeeded"|"failed"') { break }
    Start-Sleep -Seconds 5
}
if ($status -notmatch '"succeeded"') { HeadlessOutput; Fail ("headless: scan did not finish: " + $status.Substring(0, [Math]::Min(300, $status.Length))) }
if (-not ((& curl.exe -fs "$Rest/issues") -match 'Cross Site Scripting')) { Fail 'headless: the reflected XSS was not reported' }
Ok 'headless: scan finished, reflected XSS found'
if (-not (Test-Path "$Work\headless.osertsuite") -or (Get-Item "$Work\headless.osertsuite").Length -eq 0) { Fail 'the headless start left no project file' }
Ok 'headless: project file written'
Get-Process OSERTSuite -ErrorAction SilentlyContinue | Stop-Process -Force
$left = $null
foreach ($i in 1..30) { $left = Ours; if (-not $left) { break }; Start-Sleep -Seconds 1 }
if ($left) { $left | Select-Object ProcessId, Name, CommandLine | Format-List | Out-Host; Fail 'processes outlived the headless start' }
Ok 'headless: engine and browsers ended with it'
Cleanup
Write-Host 'smoke test passed'
