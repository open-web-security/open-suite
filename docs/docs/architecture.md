---
layout: default
title: Architecture
description: "How OSERT Suite is put together - the shared context, tool modules, the ZAP engine and browser, project storage, extensions and the release pipeline."
nav_order: 8
lead: OSERT Suite is a shell that hosts independent tools around one shared context. The diagrams below describe what is actually in the repository today.
---

# Architecture

<p>The application is a Java Swing desktop program. A small shell builds the window, every tool contributes tabs to it, and all shared state lives in one object. Detection is delegated to the bundled ZAP engine; OSERT Suite does not implement its own scanning rules.</p>

<h2>Major components</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/components.svg" alt="Diagram of the Swing shell holding a tab strip of tools around a central SuiteContext, with a shared Settings dialog" loading="lazy">
  <figcaption>The shell, the tool modules and the shared context. Tools do not talk to one another directly.</figcaption>
</figure>

<p><code>SuiteContext</code> is the hub. It holds the message store with all captured traffic, the target scope, settings, the issue list, scan tasks and the collaborator. A tool receives it once in <code>init(ctx)</code>, then contributes components through <code>tabs()</code>. Built-in tools are registered in <code>Bootstrap.registerTools</code>; a Java extension contributes its tab after the window is built, through <code>ToolHost</code>.</p>

<h2>Shared context and data flow</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/context-data-flow.svg" alt="Diagram of traffic flowing from the proxy into the message store, then to listeners that update the site map, logger and dashboard, with the scanner writing findings back to the shared context" loading="lazy">
  <figcaption>Traffic flows one way into the store; listeners update views; the scanner maps engine findings into issues.</figcaption>
</figure>

<p>The proxy captures an exchange into <code>ctx.store()</code>. The store notifies listeners, and the site map, logger and dashboard update from those events. Scanning is delegated to <code>osertsuite.engine</code>, which crawls and audits and maps ZAP's findings into the shared issue list and its traffic into the logger.</p>

<h2>Java application, browser and ZAP</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/runtime-integration.svg" alt="Diagram of the bundled Java runtime running OSERT Suite, a separate headless ZAP JVM with an OSERT Suite add-on, Chromium with an isolated profile routed through the proxy, and a loopback REST API" loading="lazy">
  <figcaption>The application, the embedded browser and the scan engine run as separate processes started by the bundled Java runtime.</figcaption>
</figure>

<p>The scan engine runs headless in its own JVM from <code>~/.osertsuite/engine</code>, extracted once from the release jar. A small add-on of OSERT Suite's own, built by <code>tools/build-gate.sh</code>, runs inside the engine for what its API does not offer, such as holding a paused scan's requests and taking in the copies of the proxy's traffic that the live audit checks. The engine sends everything through a relay in OSERT Suite, on the same machine, so the network settings hold for its crawls and audits as they do for the proxy. The testing browser is a pinned Chromium build in an isolated profile, already routed through the proxy and already trusting OSERT Suite's single local certificate authority (which signs a certificate per host as it is visited). The UI drives the engine over ZAP's internal HTTP API (<code>osertsuite.engine.ZapApi</code>), while OSERT Suite also exposes its own loopback REST API (<code>osertsuite.core.RestApi</code> on <code>127.0.0.1:1337/v0.1</code> when enabled in settings) that the end-to-end smoke tests use against local fixtures.</p>

<h2>Project storage and extensions</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/project-storage.svg" alt="Diagram of a saved project file containing the message store, scope, issues, settings and tasks, alongside the ~/.osertsuite directory holding the engine, CA, browser profile and extensions list, and a jar extension joining the tab strip" loading="lazy">
  <figcaption>A project file holds the session; <code>~/.osertsuite/</code> holds machine-local state; an extension is a jar implementing the same tool contract.</figcaption>
</figure>

<p>A project keeps the crawl, the requests made by hand and every finding with its full request and response. Audit probe responses are stored as headers only by default, which keeps scan-heavy projects small. Local state under <code>~/.osertsuite/</code> includes the extracted engine, the locally generated certificate authority, the browser profile, recent projects and the extension list, while suite-wide preferences live in Java user preferences. An extension loaded from a jar runs on a thread of its own, and its saved state may contain only JDK value types and the suite's own classes.</p>

<h2>Build and release pipeline</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/build-pipeline.svg" alt="Diagram of pinned versions feeding the fetch scripts, release.sh building the self-contained jar, per-platform package scripts, smoke tests and a draft release, with the maintainer publishing permanent download links" loading="lazy">
  <figcaption>One source revision, pinned inputs, per-platform packages and a maintainer-controlled release.</figcaption>
</figure>

<p><code>tools/versions</code> pins the exact Java, ZAP, Chromium, appimagetool and vendored library bytes; the fetch scripts verify their hashes before use. <code>release.sh</code> builds a self-contained jar with the engine embedded, and the platform scripts pack it into the AppImage, the macOS disk image or the Windows zip. Continuous integration compiles and tests on Linux, macOS and Windows; the macOS and Windows workflows also run an end-to-end smoke test, and the AppImage workflow does the same on Linux.</p>

<h2>Release integrity</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/release-integrity.svg" alt="Diagram of built artifacts passing smoke tests, a published release showing a Checksums (SHA-256) section in its release notes alongside each GitHub asset digest, and users checking a local SHA-256 hash against both" loading="lazy">
  <figcaption>Each release publishes a Checksums (SHA-256) list in its notes beside the digest GitHub displays on each asset.</figcaption>
</figure>

<p>See <a href="{{ site.baseurl }}/docs/verify/">verify a download</a> for the exact commands and what checksums prove. Only artifacts that have passed their end-to-end smoke tests are attached to a draft release, and the maintainer decides when to publish.</p>
