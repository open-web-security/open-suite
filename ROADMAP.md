# Roadmap

Open Suite is developed in the open. Each feature below is present in the interface but not yet implemented. To implement one, open a pull request on [the main project](https://github.com/open-web-security/open-suite). Accepted work is merged with full credit. To discuss a feature or request prioritisation, [open an issue](https://github.com/open-web-security/open-suite/issues).

Reference codes are stable: quote one in an issue or pull request title. Large features are split so that each entry can be completed independently.

This file is generated from the registry in `src/opensuite/ui/Unbuilt.java`, which also drives the Roadmap tab under Discover; do not edit it by hand.

## Proxy

| Feature | Reference |
|---|---|
| Match and replace > Script mode in the rule window | `OT-PROXY-MR-SCRIPT` |
| WebSockets history filter > Script mode, and Convert to script | `OT-PROXY-WS-FILTER-SCRIPT` |

## Decoder

| Feature | Reference |
|---|---|
| Library > Attack templates: ready-made recipes for testing JSON web tokens | `OT-DECODER-ATTACK-TEMPLATES` |

## Message editor

The marks at the right of Pretty, Raw and Hex above every message. In the code they are made in `buildToolbar` of `src/opensuite/ui/MessageEditor.java`.

| Feature | Reference |
|---|---|
| Hide specified headers, in a message that is being edited | `OT-EDITOR-HIDE-EDITING` |

## Scan configuration

All of these are on one page: Dashboard > New scan > Scan configuration, with Custom chosen in the list. Each entry names the page in the list on the left, then the section. The controls are there but greyed out. In the code the page is `src/opensuite/dashboard/ScanConfigPanel.java`, and its `notYet(...)` call lists the greyed controls.

| Feature | Reference |
|---|---|
| Audit behaviour > Handling repeated timeouts during audit: skipping checks and insertion points that keep failing, and follow-up passes | `OT-SCAN-AUDIT-TIMEOUTS` |
| Login behaviour > Authenticated crawl only, and Testing login functions | `OT-SCAN-LOGIN` |
| Discovery logic > Maximum hidden links to follow | `OT-SCAN-DISCOVERY-LIMITS` |
| Audit behaviour > Audit strategy (skip checks unlikely to be effective, follow redirections when necessary, run crawl and audit in parallel) | `OT-SCAN-AUDIT-STRATEGY` |
| Insertion points strategy > Handling frequent insertion points | `OT-SCAN-POINTS-FREQUENT` |
| Browser behaviour > Out-of-scope resources, and Read timeout for site resources | `OT-SCAN-BROWSER` |
| Discovery logic > Click all pointer clickable elements, and Application uses fragments for routing | `OT-SCAN-CLICKS` |
| JavaScript analysis > Static analysis, missing site resources and the two time limits | `OT-SCAN-JAVASCRIPT` |

12 open items.
