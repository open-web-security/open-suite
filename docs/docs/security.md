---
layout: default
title: Security
description: How to report a vulnerability in OSERT Suite privately, and how to use the suite safely given its trust boundaries.
nav_order: 7
lead: OSERT Suite holds a position of trust on the machine it runs on, so security reports and safe usage matter.
---

# Security

OSERT Suite is a security testing tool and holds a position of trust on the machines it runs on: it installs a per-user certificate authority for TLS interception, records the full traffic that passes through it and drives an embedded scan engine. Bugs in that surface are taken seriously.

This page summarises the project's policy. The authoritative text is [SECURITY.md in the repository](https://github.com/osert-org/osert-suite/blob/main/SECURITY.md); if the two ever disagree, follow SECURITY.md.

## Report a vulnerability privately

Use GitHub's private vulnerability reporting on the repository: **Security > Report a vulnerability**. That reaches the maintainers directly and keeps your report private until a fix is out.

If you cannot use that channel, open a regular issue containing no details and say how we can reach you; the maintainers will follow up privately. Include, as far as you can:

- the commit or release you tested;
- steps to reproduce, or a proof of concept;
- what an attacker could gain and any conditions required;
- whether the issue is in OSERT Suite itself, in the pinned ZAP engine or in the bundled Chromium build.

**Scope.** OSERT Suite's own code and the build and packaging scripts are in scope, including CA and keystore handling, the proxy and its parsers, project file handling and the scripts that fetch the engine, browser and JDK. Out of scope are vulnerabilities in the applications you test, in the ZAP engine itself (report those to the ZAP team), in Chromium builds (report those upstream), and issues that require an attacker to already control the machine OSERT Suite runs on.

**Handling.** Reports are acknowledged, normally within a few days. Fixes for confirmed issues ship in the next release when that is soon, or in a dedicated release when it is not. Credit in the release notes is given by default; tell the maintainers if you prefer to remain anonymous.

**Safe research.** Testing OSERT Suite against software you own or are authorised to test is fine. Do not test it against third-party systems, and do not run a live intercepting proxy against traffic you are not authorised to intercept.

## Trust boundaries and safe usage

- **The proxy CA is a credential.** OSERT Suite's CA lives in `~/.osertsuite/ca/` and is generated locally on first use; it is never transmitted anywhere. Anyone who can read that file can intercept the machine's proxied TLS traffic, so treat a copy of it as a credential and do not share it.
- **Local CA certificates.** From the single local CA generated in `~/.osertsuite/ca/`, the proxy signs a leaf certificate automatically for each host as it is visited rather than maintaining a manual allowlist of hosts. Only send traffic you are authorised to intercept through the proxy.
- **The proxy sees everything.** Traffic through OSERT Suite is recorded in full, including request and response bodies, and is kept in the project you save. Be mindful of secrets and personal data in that traffic and in the project file you share.
- **The proxy keeps working under a flood of silent connections.** It serves at most 4,096 connections at once. Once that many are open, a new connection takes the place of the one that has waited longest for its client to send something (the start of a request, the rest of one, or the TLS hello after a CONNECT), so a process that opens thousands of sockets and sends nothing cannot keep a real client out. A connection that is being served, such as a request in progress, a tunnel in use, a WebSocket or an HTTP/2 session, is never the one to give way. A browser whose idle keep-alive connection is closed this way opens another.
- **A check for a newer release.** When it starts, OSERT Suite fetches one small signed file from the project's release page to learn whether a newer release is out, and tells you if so. It sends nothing about you or your work, goes by your network settings like any other request, and installs nothing: the notice offers the download page. It believes the file only if the project's signature on it holds. Untick Settings > Suite > Updates > "Check for updates when OSERT Suite starts" to switch it off; Help > Check for updates asks on request.
- **An embedded scan engine.** The ZAP engine runs headless as its own process, driven over a local API, and a small OSERT Suite add-on extends it where its API falls short. All detection comes from ZAP. Everything the engine sends goes out through OSERT Suite, by a relay on the same machine that answers only the engine and asks it for a password it is given at each start, so your network settings (DNS overrides, upstream proxy servers, the SOCKS proxy, TLS settings and platform authentication) hold for scans as for the rest.
- **An embedded browser profile.** The testing browser uses an isolated profile under `~/.osertsuite/browser`, already routed through the proxy and trusting the CA. That profile contains the session state used for browsing and scans; protect it as you would any logged-in browser profile.
- **Authorised targets only.** Run scans and intercept traffic only against applications you own or are authorised to test. The engine is bound to the suite scope: a scan that cannot be bound to the scope fails rather than running unbounded. Set your scope before you scan.
- **Local by design.** State is kept on your machine and is not sent to third-party services. There is no telemetry and no AI features, because sending traffic to a third-party model is not acceptable in the environments this tool is used in.

## Verify your download

Download only from the project's official GitHub releases, and check the checksum against both the release notes and GitHub's asset digest before running it. Each release also carries `release.txt`, which names the release and lists the same checksums, and `release.txt.sig`, the project's Ed25519 signature of that file; the key that signs is not kept on GitHub. The macOS disk image is ad hoc signed and not notarised, and the Windows ZIP is not signed. See [Verify a download]({{ site.baseurl }}/docs/verify/) for the commands and for what checksums do and do not prove.
