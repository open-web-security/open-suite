# Roadmap

Open Suite is developed in the open. Each feature below is present in the interface but not yet implemented. To implement one, open a pull request on [the main project](https://github.com/open-web-security/open-suite). Accepted work is merged with full credit. To discuss a feature or request prioritisation, [open an issue](https://github.com/open-web-security/open-suite/issues).

Reference codes are stable: quote one in an issue or pull request title. Large features are split so that each entry can be completed independently.

This file is generated from the registry in `src/opensuite/ui/Unbuilt.java`, which also drives the Roadmap tab under Discover; do not edit it by hand.

## Extensions

| Feature | Reference |
|---|---|
| Script library > Running saved scripts from the tools | `OT-EXT-SCRIPTS` |

## Settings

These save their value and nothing reads it, so the control is disabled on its page by `SettingsPage.notYet` with this reference as its tooltip. The pages are `src/opensuite/ui/settings/InterfacePages.java` and `ProjectPages.java`.

| Feature | Reference |
|---|---|
| Interface > Character sets | `OT-SETTINGS-CHARSET` |
| Interface > Hide request headers, and Hide response headers | `OT-SETTINGS-HIDE-HEADERS` |
| Interface > Message editor font | `OT-SETTINGS-EDITOR-FONT` |
| Project > New task auto-start | `OT-SETTINGS-AUTOSTART` |

## Scan configuration

All of these are on one page: Dashboard > New scan > Scan configuration, with Custom chosen in the list. Each entry names the page in the list on the left, then the section. The controls are there but greyed out. In the code the page is `src/opensuite/dashboard/ScanConfigPanel.java`, and its `notYet(...)` call lists the greyed controls.

| Feature | Reference |
|---|---|
| Crawl behaviour > Handling repeated timeouts during crawl: follow-up passes to retry requests that got no answer | `OT-SCAN-CRAWL-TIMEOUTS` |
| Crawl behaviour > Crawl strategy, and Crawl speed under View advanced settings | `OT-SCAN-CRAWL-STRATEGY` |
| Insertion points strategy > Array insertion points | `OT-SCAN-POINTS-ARRAY` |
| Insertion points strategy > Insertion point limits | `OT-SCAN-POINTS-LIMIT` |
| Scan checks > Applying the ticked checks to this scan only | `OT-SCAN-CHECKS` |
| Audit behaviour > Handling repeated timeouts during audit: skipping checks and insertion points that keep failing, and follow-up passes | `OT-SCAN-AUDIT-TIMEOUTS` |
| Insertion points strategy > Nested insertion points | `OT-SCAN-POINTS-NESTED` |
| Login behaviour > Authenticated crawl only, and Testing login functions | `OT-SCAN-LOGIN` |
| Discovery logic > Maximum hidden links to follow | `OT-SCAN-DISCOVERY-LIMITS` |
| Insertion points strategy > Set insertion point types > Parameter name | `OT-SCAN-POINTS-NAME` |
| Audit behaviour > Audit strategy (skip checks unlikely to be effective, follow redirections when necessary, run crawl and audit in parallel), and Issue noise reduction | `OT-SCAN-AUDIT-STRATEGY` |
| Insertion points strategy > Handling frequent insertion points | `OT-SCAN-POINTS-FREQUENT` |
| Insertion points strategy > Payload relocation rules | `OT-SCAN-POINTS-RELOCATE` |
| Browser behaviour > Out-of-scope resources, and Read timeout for site resources | `OT-SCAN-BROWSER` |
| Discovery logic > Click all pointer clickable elements, and Application uses fragments for routing | `OT-SCAN-CLICKS` |
| JavaScript analysis > Static analysis, missing site resources and the two time limits | `OT-SCAN-JAVASCRIPT` |

21 open items.
