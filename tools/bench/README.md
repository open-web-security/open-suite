# Proxy benchmark

Measures what the proxy adds to a real browser, and whether a change to the proxy moves it. It drives a headless
Chrome or Chromium over the DevTools protocol against a local HTTPS server with a fixed page, directly and through the
proxy, and compares the browser's own Navigation Timing and Resource Timing.

```
./build.sh
tools/bench/run.sh                                     # page, warm and listener scenarios, 30 samples each
tools/bench/run.sh --list                              # the scenarios
tools/bench/run.sh --scenarios download,posts --samples 20
tools/bench/run.sh --tuning fast=opensuite.proxy.respondFirst:true,opensuite.http.idlePerHost:8
```

Options: `--samples N` (30), `--warmup N` (3), `--scenarios a,b`, `--tuning NAME=key:value;key:value` (repeatable; a `,` separates too when no value holds a comma),
`--baseline key:value;key:value` (properties pinned for the baseline and inherited by every tuning, to compare against an older behaviour),
`--out DIR` (`bench-out`), `--chrome PATH`. Needs a Chrome or Chromium; close other heavy programs first. The report
(`report.md`) and the raw samples (`samples-<scenario>.csv`) go to the output folder.

## What every run compares

| configuration | meaning |
|---|---|
| `direct` | the browser talks to the origin: the floor |
| `proxy-baseline` | the proxy as built |
| `proxy-baseline-repeat (A/A)` | the same again: how much difference is only noise |
| `proxy-NAME` | the proxy with the system properties of a `--tuning` set; the baseline has them cleared |

A tuning is only system properties, so any change that can be switched by a property (or that a property can be
added for) can be measured against the build's own behaviour in the same run, in the same minute, on the same machine.

## Scenarios

| name | what it is for |
|---|---|
| `page` | 60 resources (1.2 MB) over HTTPS with a 10 ms think time, every sample cold: connection set-up and per-request cost |
| `warm` | the same, the proxy keeping its server connections from one sample to the next: the second page of a visit |
| `listener` | the page with a 5 ms site-map listener: what the history's consumers cost the browser |
| `download` | one 16 MB download: first byte and last byte (streaming) |
| `posts` | 30 JSON POSTs at once: requests that must not be repeated (the count of requests the origin saw is the check) |

To add one, add an entry to `Scenario.all()` in `Scenario.java`: a `Site` for the origin to serve (`Site.page(...)`
or built by hand), the JavaScript that measures it (it returns a JSON object of numbers; every number is reported),
which metrics are compared (the primary one, or a list when more than one matters, as first byte and last byte of a download), and optionally a condition on the proxy for its length. Nothing else changes.

## Why the numbers can be trusted

- **A real browser, measured by the browser.** Times are the page's own Navigation Timing and Resource Timing, as in
  Chromium's loading benchmarks and Firefox's Raptor, not an HTTP client's.
- **Cold.** Each sample is a new browser context with the cache off, torn down afterwards; the proxy's kept
  connections are closed before it unless the scenario is about keeping them.
- **A fixed world.** The same bytes every run, a fixed think time, loopback only, HTTP/1.1 on both legs, so the proxy
  is the only difference.
- **Warm-up discarded; the configurations interleaved in rotating order**, so drift in the machine falls on all of
  them and none is always first or last.
- **Medians, not means; an interval, not a single figure.** The difference of two medians comes with a 95% bootstrap
  interval and a Mann-Whitney test (no assumption that times are bell-shaped). It is called real only if the interval
  excludes zero and p < 0.05.
- **An A/A control.** If the baseline differs from itself, the harness is measuring noise. The report also gives the
  baseline's spread and says when the machine was too busy to trust a small difference.
- **Mechanism metrics beside the times** (connections the origin accepted, requests it saw), so a faster time is not
  credited to the wrong cause, and a repeated request shows at once.
- **The statistics test themselves** (`Stats.selfTest`) before every run.

## Limits

Loopback has almost no network latency, so what connection reuse saves in life is larger than here. Headless Chrome on one
machine: compare builds with each other, do not quote the numbers as the product's speed. One page shape per scenario.
