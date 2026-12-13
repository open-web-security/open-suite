// DOM XSS tracer: runs in the add-on's own world in every page and frame. It takes what the page-side hook reports, checks it is the
// shape of a finding, cuts every text to its limit, adds the page's address and whether it is the top page (from here, not from the
// report), and hands it to the add-on. A page can raise the same event, so a report is data to be checked, never trusted: nothing in it
// is run, and the panel shows it as plain text.
(function () {
  'use strict';
  var LIMITS = { sink: 60, value: 500, stack: 1000, url: 500 };
  // At most this many reports a frame in a window of time (the hook's own limit): a page can raise the event as fast as it likes.
  var MAX_REPORTS = 100, WINDOW_MS = 10000, MAX_EVENT = 8192;
  var sent = 0, since = Date.now();

  function clean(v, limit) {
    if (typeof v !== 'string') return '';
    var s = v.length > limit ? v.slice(0, limit) : v;
    // Control characters, and the ones that reorder text on screen (a page could make its value read as another address).
    return s.replace(/[\u0000-\u0008\u000b-\u001f\u007f\u202a-\u202e\u2066-\u2069]/g, '\ufffd');
  }

  window.addEventListener('dom-xss-tracer', function (event) {
    var f;
    try {
      if (typeof event.detail !== 'string' || event.detail.length > MAX_EVENT) return;
      f = JSON.parse(event.detail);
    } catch (e) { return; }
    if (!f || typeof f !== 'object') return;
    var finding = { sink: clean(f.sink, LIMITS.sink), value: clean(f.value, LIMITS.value), stack: clean(f.stack, LIMITS.stack),
                    url: clean(location.href, LIMITS.url), top: window === window.top };
    if (!finding.sink || finding.value.indexOf('xsstrace') < 0) return;      // a report of something that is not the marker is not one of ours
    // Only reports that pass count against the limit, so a page cannot use it up with others.
    var t = Date.now();
    if (t - since > WINDOW_MS) { since = t; sent = 0; }
    if (sent >= MAX_REPORTS) return;
    sent++;
    try { chrome.runtime.sendMessage({ type: 'finding', finding: finding }).catch(function () { }); } catch (e) { /* the add-on was reloaded */ }
  });
})();
