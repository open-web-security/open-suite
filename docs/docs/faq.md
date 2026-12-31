---
layout: default
title: FAQ
description: Answers to common questions about OSERT Suite, its tools, platforms, extensions, updates and local data.
nav_order: 9
lead: Short answers, with links to the pages that go into detail.
---

# FAQ

## What is OSERT Suite for?

Testing the security of web applications, by hand and with automated scans. OSERT Suite gives you Proxy, HTTP history, Repeater, Intruder, Collaborator, Sequencer, Decoder, Comparer, Logger and a crawl-and-audit scanner in one desktop application, under the GNU AGPL v3.0 with no paid tier and no feature gate. Start with [Getting started]({{ site.baseurl }}/docs/getting-started/).

OSERT Suite is an independent, community-built project.

## How does OSERT Suite relate to ZAP?

OSERT Suite is its own application, with its own interface and its own tools: Proxy, Repeater, Intruder, Collaborator, Sequencer, Decoder, Comparer, Logger, Organizer, AI agents over MCP and more. For crawling and automated scanning it bundles the ZAP engine, which runs headless as its own process; its findings appear in OSERT Suite's own Dashboard and issue views. A small add-on of our own runs inside the engine for things its API does not offer. See [Tools and reference]({{ site.baseurl }}/docs/tools/).

## Which tools and platforms does it support?

The toolset includes Dashboard, Target, Proxy, Logger, Intruder, Repeater, Collaborator, Sequencer, Decoder, Comparer, Organizer, Extensions and Discover (with Scanner checks under Settings). It runs on Linux x86-64 (glibc 2.25 or newer), macOS 12 or later on Apple Silicon or Intel, and 64-bit Windows 10 or 11. There are no Linux ARM64 or 32-bit builds. See [Tools]({{ site.baseurl }}/docs/tools/) and [Install]({{ site.baseurl }}/docs/install/).

## What is bundled with a download?

Each release is one self-contained file or folder holding its own Java 25 runtime, the ZAP scan engine and a Chromium testing browser. The engine is extracted once to `~/.osertsuite/engine` on first use, and the browser runs with an isolated profile under `~/.osertsuite/browser`, already routed through the proxy and trusting the CA. Nothing is downloaded later when you use a release package. See [Getting started]({{ site.baseurl }}/docs/getting-started/).

## Why does the browser need a first-run setting, or refuse to start?

The bundled browser is already configured for the proxy. On systems that restrict unprivileged user namespaces, such as recent Ubuntu releases, it starts only once you tick **Settings > Tools > Browser > "Allow OSERT Suite's browser to run without a sandbox"**. On macOS the *app* is refused on first launch for a different reason: it is ad hoc signed and not notarised, so you need **System Settings > Privacy & Security > Open Anyway**. On Windows, click **More info**, then **Run anyway** in SmartScreen. See [Install]({{ site.baseurl }}/docs/install/).

## Is the Mac app notarised, and is the Windows ZIP signed?

No. The macOS app is signed ad hoc so a Mac will run it, but it is not notarised by Apple. The Windows ZIP is not signed. Download only from the official GitHub releases and check the published digest. The details are in [Verify a download]({{ site.baseurl }}/docs/verify/).

## What does the figure at the bottom right of the window mean?

It is the memory total for everything OSERT Suite runs: the application, the scan engine, the browsers it starts and scan data held in memory, shown against the computer's memory. Hover over it for a breakdown. On Linux it reads proportional set size from `/proc`; on macOS and Windows it reads process resident size, falling back to the JVM heap only if process readings are unavailable.

## How big do project files get?

Small for what they hold. A project keeps every page the crawl fetched, everything you did by hand and every finding with its full request and response. An audit sends thousands of probe requests per endpoint, and those probe responses are saved as headers only by default, so a scan-heavy project is roughly a tenth of the size it would otherwise be. The Logger still lists every probe while the session is open. **Settings > Project > Logging** can keep the probe response bodies and cap large response bodies, and **Settings > Project > Scope** can stop recording out-of-scope traffic. **Project > Project size** shows where the bytes go, and **Project > Save copy** writes a smaller copy with in-scope items only.

## Is it really free?

Yes. OSERT Suite is released under the GNU AGPL v3.0, with every capability open and nothing reserved for a paid edition. You may use, study, modify and share it; if you distribute a modified version or run one as a network service, you release your changes under the same licence.

## Can I write an extension?

Yes. An extension is a jar added under **Extensions > Installed**, with one class implementing `osertsuite.core.ToolModule` as its entry point. It runs on a thread of its own, its tab joins the strip, and a sink it declares appears in the "send to" menus. It can add a tab to the message editors, items to the right-click menus, and a handler that sees and may change every request and response. A saved state may contain only JDK value and collection types and the suite's own classes. The list is kept in `~/.osertsuite/extensions.tsv`, and extensions reload at startup when both the global auto-reload option and the row's Auto-reload box are ticked. See [Tools]({{ site.baseurl }}/docs/tools/) and the project's `CONTRACT.md` and `CONTRIBUTING.md`.

## How do I update or remove OSERT Suite?

There is no installer or uninstaller. Replace the AppImage, the app in Applications, or the extracted Windows folder with the new release; to remove it, delete that file or folder. Your projects are wherever you saved them, and `~/.osertsuite/` (settings, CA, engine, browser profile and extensions list) is left alone. Back up both before upgrading if you want a safety copy. See [Update and uninstall]({{ site.baseurl }}/docs/update-uninstall/).

## Where do settings and other data live?

Every tool's settings are in the one Settings dialog opened with the gear in the top bar: project-scoped settings are written into the project file, while suite-wide preferences live in Java user preferences (`osertsuite.v1`). Local state lives in `~/.osertsuite/`: the extracted engine, browser profile, CA in `ca/`, extension list at `extensions.tsv` and logs under `logs/`. The CA is generated locally on first use and never transmitted; treat it as a credential. There is no telemetry. See [Tools]({{ site.baseurl }}/docs/tools/).

## How do I contribute, and what is still to build?

Contributions of any size are welcome, from a one-line fix to a whole tool, and every change is reviewed, merged and credited. The [roadmap](https://github.com/osert-org/osert-suite/blob/main/ROADMAP.md) lists features laid out in the interface but not yet implemented, each with a reference code; the Discover > Roadmap tab shows the same list in the app. See [CONTRIBUTING.md](https://github.com/osert-org/osert-suite/blob/main/CONTRIBUTING.md) to get started. Found a security problem in OSERT Suite itself? Use the private channel described on the [security page]({{ site.baseurl }}/docs/security/).
