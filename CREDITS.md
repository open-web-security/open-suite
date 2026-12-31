# Icon credits

The OSERT Suite application icon (`icon/osertsuite.svg`, the wordmark and the
rasterised copies under `src/osertsuite/ui/icons/`) is the project's own drawing:
a blue cloud with a command prompt cut into it. It is
released under the same licence as the rest of the project.

# Bundled tools

OSERT Suite drives these external tools, fetched on demand into the product rather
than packed into the jar:

- **ZAP** (Zed Attack Proxy), by the ZAP dev team / Checkmarx, licensed
  Apache 2.0. Source: https://github.com/zaproxy/zaproxy. OSERT Suite runs ZAP with
  no user interface, as a headless scan engine on the loopback: its crawler
  (spider) and active-scan rules power OSERT Suite's crawl and audit, and its
  findings are mapped into OSERT Suite's own issue model and shown in OSERT Suite's UI.
  Nothing of ZAP's interface is shown to the user. The engine is fetched by
  `fetch-zap.sh`. Apache 2.0 is compatible with OSERT Suite's AGPL-3.0 licence.
- **Chromium**, the embedded testing browser, BSD-licensed open-source build,
  fetched by `fetch-browser.sh`, or by the application itself the first time
  the browser is opened on a machine that has none.

# Payload lists

Most of the payload lists of Intruder's "Add from list" are written for OSERT Suite. Four are taken from
**SecLists** (https://github.com/danielmiessler/SecLists), by Daniel Miessler and contributors, licensed MIT, which is
compatible with OSERT Suite's AGPL-3.0 licence: Directories - long, Filenames - long, Extensions - long and Form field
names - long, from its `Discovery/Web-Content` lists. The licence text is kept with the lists, in
`src/osertsuite/intruder/lists/LICENSE-SecLists.txt`, and goes into the product with them.

# Organisation logos

The logos in the "Supporting software freedom" section are each organisation's
own mark, shown to credit and link to them. Trademarks remain the property of
their respective owners.

- **Electronic Frontier Foundation**, **Software Freedom Conservancy** and the
  **Free Software Foundation** logos are each organisation's own, from their
  websites.
- The **Open Source Initiative** keyhole is from Wikimedia Commons, licensed
  CC BY 2.5.
- The **Free Software Foundation Europe** logo is from Wikimedia Commons, by
  FSFE, licensed CC BY-SA 3.0.
