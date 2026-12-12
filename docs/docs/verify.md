---
layout: default
title: Verify a download
description: How to verify Open Suite downloads against the release notes checksums and GitHub asset digests, and what checksums prove.
nav_order: 6
lead: Check a download's SHA-256 digest against the release notes and GitHub's asset digest before you run it.
---

# Verify a download

## Use the official source only

Download Open Suite from the [GitHub releases of open-web-security/open-suite](https://github.com/open-web-security/open-suite/releases/latest) or from the links on the [download page]({{ site.baseurl }}/download/). Do not use third-party mirrors or copies shared elsewhere. The permanent links use `/releases/latest/download/<asset>`:

- `opensuite-linux-x64.appimage`
- `opensuite-macos-arm64.dmg`
- `opensuite-macos-x64.dmg`
- `opensuite-windows-x64.zip`
- `opensuite-linux-arm64.appimage`

`latest/download` always serves the newest release, so check which tag it resolves to before assuming you have a particular version. On GitHub, open the releases page and look at the tag the latest link points at, or follow the link and check the tag in the resulting URL. The build identifier in the app's title bar and About box is a UTC timestamp such as `20261203-190612`, which is also the release tag.

## Check the SHA-256 digest

Every release publishes two places to check the bytes of your download:

1. A **Checksums (SHA-256)** section in the release notes, with one SHA-256 line per file.
2. The **SHA-256 digest** GitHub computes and displays directly beside each asset on the release page.

Compute the SHA-256 digest of the file on your machine and check that all 64 hexadecimal characters match both values on the release page.

On Linux:

```sh
sha256sum opensuite-linux-x64.appimage
```

On macOS:

```sh
shasum -a 256 opensuite-macos-arm64.dmg   # or opensuite-macos-x64.dmg
```

On Windows with Command Prompt:

```bat
certutil -hashfile opensuite-windows-x64.zip SHA256
```

or with PowerShell:

```powershell
Get-FileHash -Algorithm SHA256 .\opensuite-windows-x64.zip
```

Compare the printed digest character for character with the line for that file in **Checksums (SHA-256)** and with the asset's digest shown by GitHub.

## What checksums do and do not prove

- **Checksums** prove **integrity**: the file you downloaded contains the exact bytes listed on the release page, with no corruption or truncation in transit. Because the release notes live alongside the release assets on the same GitHub page, a checksum verifies against a bad download or mirror substitution, not a compromised account.
- **Digital signatures** prove **authenticity**: a signature made with a trusted signing key identifies the publisher. These packages are **not digitally signed for authenticity**: the macOS app is signed ad hoc by the build so Apple Silicon will run it, but it is not notarised, and the Windows ZIP is not signed at all. Do not treat ad hoc signing as a developer identity check.
- **Reproducible builds** would let anyone rebuild from the tagged source commit and compare bytes directly. The build pins its bundled tools and their hashes in `tools/versions`, though byte-for-byte reproduction of a release is not claimed.

If a check does not match, do not run the file. Delete it, download again from the official release, and if the problem continues, [open an issue](https://github.com/open-web-security/open-suite/issues) naming the asset and release tag you checked. For reporting a security problem in Open Suite itself, use the private channel described on the [security page]({{ site.baseurl }}/docs/security/).
