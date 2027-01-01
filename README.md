<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="icon/wordmark-dark.svg">
  <img src="icon/wordmark.svg" alt="OSERT Suite" height="56">
</picture>

<p>Free and open-source web security testing, built on the ZAP engine.<br>An <a href="https://osert.org">OSERT</a> project.</p>

<p>
<a href="https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-linux-x64.appimage"><img src="https://img.shields.io/badge/Download-Linux%20(x86__64)-0B2A4A?style=for-the-badge&labelColor=414143&logo=linux&logoColor=white" alt="Download the latest AppImage for 64-bit x86 Linux"></a>
&nbsp;
<a href="https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-linux-arm64.appimage"><img src="https://img.shields.io/badge/Download-Linux%20(ARM64)-0B2A4A?style=for-the-badge&labelColor=414143&logo=linux&logoColor=white" alt="Download the latest AppImage for ARM64 Linux"></a>
&nbsp;
<a href="https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-macos-arm64.dmg"><img src="https://img.shields.io/badge/Download-Mac%20(Apple%20Silicon)-0B2A4A?style=for-the-badge&labelColor=414143&logo=apple&logoColor=white" alt="Download the latest disk image for Apple Silicon Macs"></a>
&nbsp;
<a href="https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-macos-x64.dmg"><img src="https://img.shields.io/badge/Download-Mac%20(Intel)-0B2A4A?style=for-the-badge&labelColor=414143&logo=apple&logoColor=white" alt="Download the latest disk image for Intel Macs"></a>
&nbsp;
<a href="https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-windows-x64.zip"><img src="https://img.shields.io/badge/Download-Windows-0B2A4A?style=for-the-badge&labelColor=414143&logo=data%3Aimage%2Fsvg%2Bxml%3Bbase64%2CPHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAyNCAyNCIgZmlsbD0id2hpdGUiPjxwYXRoIGQ9Ik0xIDFoMTAuNXYxMC41SDF6TTEyLjUgMUgyM3YxMC41SDEyLjV6TTEgMTIuNWgxMC41VjIzSDF6TTEyLjUgMTIuNUgyM1YyM0gxMi41eiIvPjwvc3ZnPg%3D%3D" alt="Download the latest zip for 64-bit Windows"></a>
&nbsp;
<a href="https://github.com/osert-org/osert-suite/releases/latest"><img src="https://img.shields.io/badge/All%20releases-414143?style=for-the-badge&logo=github&logoColor=white" alt="All releases"></a>
&nbsp;
<a href="https://github.com/osert-org/osert-suite/stargazers"><img src="https://img.shields.io/github/stars/osert-org/osert-suite?style=for-the-badge&logo=github&logoColor=white&label=Star&labelColor=414143&color=0B2A4A" alt="Star on GitHub"></a>
&nbsp;
<a href="LICENSE"><img src="https://img.shields.io/badge/Licence-AGPL--3.0-414143?style=for-the-badge" alt="Licence: GNU AGPL v3.0"></a>
</p>

<a href="docs/images/dashboard.png"><img src="docs/images/dashboard.png" width="100%" alt="OSERT Suite dashboard with a crawl and audit finished, its card showing issues by severity, and the live table of the most serious vulnerabilities found"></a>

<p><sub>The Dashboard after a scan: the crawl's locations and requests, the audit's findings by severity, and the most serious vulnerabilities as they were confirmed.</sub></p>

</div>

## What it is

OSERT Suite is a desktop application for testing the security of web applications. It sits
between your browser and the application as an intercepting proxy, so you can capture,
inspect, change and replay every request. It then crawls and audits the application with
the ZAP engine to find real vulnerabilities.

It is made for penetration testers, bug bounty hunters, AppSec engineers and students.

## Features

- **Intercept and change traffic**: hold, edit and forward live requests and responses over HTTP/1.1, HTTP/2 and WebSockets, and send anything on to another tool.
- **Scan for vulnerabilities**: crawl and audit with the ZAP engine, using a Lightweight, Fast, Balanced or Deep configuration, or a Custom one. Each finding sits beside the request and response that show it.
- **Scans that stay logged in**: use your browser's session or a login of the scan's own, and mark text that only appears while logged in. If it disappears, the scan pauses, logs in again and carries on.
- **A scan you can watch**: see the page the crawl has open, the requests it is sending, and the rules run on each address.
- **Your own checks**: write custom scan checks in Java. During a scan they can also send requests of their own.
- **DOM XSS tracing**: the built-in browser carries a tracer that shows where your input reaches code that runs it.
- **One scope for everything**: every tool and every scan follows the scope, and the proxy can stop recording what is outside it.
- **Projects that stay quick**: a project with tens of thousands of requests opens in seconds, and the audit's probe requests are kept small.

## Tools

| Tool | What it does |
|---|---|
| **Dashboard** | Live tasks, issues and the event log; start a scan from a step-by-step wizard |
| **Target** | The site map, the issues found, and the scope every tool follows |
| **Proxy** | Intercept, HTTP and WebSocket history, match and replace, and a built-in browser already set up to use the proxy |
| **Scanner** | Crawl and audit a site, or audit one request from any history; set the engine's rules |
| **Intruder** | Automated attacks, with four attack types and many kinds of payload |
| **Repeater** | Edit and resend requests in tabs; send a group of tabs in sequence or in parallel |
| **Collaborator** | Catch out-of-band interactions for blind vulnerabilities |
| **Sequencer** | Test how random a token is |
| **Decoder** | Encode, decode and hash, in chained steps |
| **Comparer** | Compare two items word by word or byte by byte |
| **Logger** | Every request OSERT Suite and the scan engine make |
| **Organizer** | Keep and annotate interesting requests |
| **Agents** | Let AI tools on this computer use OSERT Suite through MCP, each with its own token, a switch that pauses it and a record of its calls |
| **Locator** | Search the project's traffic for text, or for the comments, scripts, references and parameters in it |
| **Extensions** | Load Java extensions, or Python and Ruby ones with your own Jython or JRuby; add the engine's add-ons; keep a library of scripts and custom scan checks |
| **Discover** | A getting-started guide and the roadmap |

Right-click any request or response to send it to another tool. Every tool's settings are in
one Settings window, under the gear at the top.

## Get started

Each download is one file with the Java runtime, the scan engine and a testing browser inside
it. There is nothing to install.

### Linux

Download the AppImage for your machine:
[64-bit x86](https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-linux-x64.appimage)
or [ARM64](https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-linux-arm64.appimage).
Then right-click it, choose **Properties**, tick **Allow executing file as a program** on the
**Permissions** tab, and double-click it. Or in a terminal:

```sh
f=osert-suite-linux-x64.appimage \
  && wget https://github.com/osert-org/osert-suite/releases/latest/download/$f \
  && chmod +x $f \
  && ./$f
```

The ARM64 AppImage uses your distribution's Chromium and chromedriver, which must be the same
version, so install those first. On systems that restrict the browser's sandbox (recent
Ubuntu, for one), tick Settings > Tools > Browser > "Allow OSERT Suite's browser to run
without a sandbox".

### Mac

Download the disk image for
[Apple Silicon](https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-macos-arm64.dmg)
or [Intel](https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-macos-x64.dmg)
(macOS 12 or later), open it and drag **OSERT Suite** to Applications. The app is not
notarised, so macOS refuses the first start once: open **System Settings > Privacy &
Security** and click **Open Anyway**. On a Mac, Cmd does what Ctrl does in every shortcut.

### Windows

Download the [zip](https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-windows-x64.zip)
(Windows 10 or 11, 64-bit), unpack it anywhere and run **OSERTSuite.exe** in the **OSERTSuite**
folder. The program is not signed, so Windows asks once before the first start: click
**More info**, then **Run anyway**.

### First steps

Open or create a project when OSERT Suite starts. To test a site, go to **Proxy > Intercept**
and click **Open browser**: the browser that opens already uses the proxy and trusts OSERT
Suite's certificate, so there is nothing to set up.

## Build from source

You need Java 25 or newer. `./fetch-jdk.sh` puts a portable JDK in `jdk/`, which the scripts
use when it is there.

```
./build.sh      # compile
./test.sh       # run the tests
./run.sh        # start the development build
```

`./fetch-zap.sh` and `./fetch-browser.sh` fetch the scan engine and the testing browser. Every
pinned version and checksum is in `tools/versions`, and [MAINTAINING.md](MAINTAINING.md)
describes how releases are built.

## Contributing

Pull requests are welcome: start with [CONTRIBUTING.md](CONTRIBUTING.md). Features that are
laid out in the application but not built yet are listed in [ROADMAP.md](ROADMAP.md). To
report a security problem in OSERT Suite itself, follow [SECURITY.md](SECURITY.md).

## Free and open source

OSERT Suite is free and open source software under the GNU AGPL v3.0, with nothing held back
for a paid edition. We stand with the organisations that make free and open source software
possible; if OSERT Suite is useful to you, consider supporting them.

<p align="center">
<a href="https://www.fsf.org/"><img src="docs/images/orgs/fsf.png" height="32" alt="Free Software Foundation"></a>
&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;
<a href="https://opensource.org/"><img src="docs/images/orgs/osi.svg" height="44" alt="Open Source Initiative"></a>
&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;
<a href="https://sfconservancy.org/"><img src="docs/images/orgs/sfc.svg" height="40" alt="Software Freedom Conservancy"></a>
&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;
<a href="https://fsfe.org/"><img src="docs/images/orgs/fsfe.svg" height="44" alt="Free Software Foundation Europe"></a>
&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;
<a href="https://www.eff.org/"><img src="docs/images/orgs/eff.svg" height="32" alt="Electronic Frontier Foundation"></a>
</p>

## FAQ

**What is OSERT Suite for?**
Testing the security of web applications, by hand and with automated scans: Proxy,
Repeater, Intruder, Collaborator, Sequencer, Decoder, Comparer, Logger and a scanner in
one desktop application, under the AGPL-3.0 with no paid tier and no feature gate. OSERT Suite is an independent, community-built project.

**What is the difference between OSERT Suite and ZAP?**
OSERT Suite is its own application, with its own interface and tools such as Repeater,
Intruder, Collaborator and AI agents over MCP. It bundles the ZAP engine for crawling
and automated scanning, and shows the findings in its own Dashboard and issue views.

**Which platforms does it run on?**
Linux on 64-bit x86 and ARM64 (an AppImage each), Apple Silicon and Intel Macs (a disk image
each) and 64-bit Windows (a zip).

**How much memory does it use?**
The figure at the bottom right of the window is the total for everything OSERT Suite
runs: the application, the scan engine, the browsers it starts and any scan data held
in memory, shown against the memory of the computer. Hover over it for each part.

**How big do project files get?**
A project keeps every page the crawl fetched, everything you did by hand and every finding
with its full request and response. The audit's probe requests are kept as headers only, so a
scan-heavy project is roughly a tenth of the size it would otherwise be. Project > Project size
shows where the bytes go, and Project > Save copy writes a smaller copy.

## Licence

OSERT Suite is released under the **GNU Affero General Public License v3.0**. You are
free to use, study, modify and share it; if you distribute a modified version or
run one as a network service, you release your changes under the same licence, so
improvements stay open for everyone. The full text is in [LICENSE](LICENSE).

---

<sub>OSERT Suite is independent open-source software. It bundles third-party
open-source components under their respective licences; see
[CREDITS.md](CREDITS.md).</sub>

---

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="icon/ring-dark.svg">
    <img src="icon/ring-light.svg" alt="" width="44">
  </picture>
</p>
<p align="center">
  <b>OSERT</b><br>
  Open Security Engineering, Research and Training<br>
  Zürcherstrasse 84, 8852 Altendorf SZ, Switzerland<br>
  <a href="https://osert.org">osert.org</a>
</p>
