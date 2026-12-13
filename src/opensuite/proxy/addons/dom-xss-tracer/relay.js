// DOM XSS tracer: runs in the add-on's own world in every page and frame. It takes what the page-side hook posts, checks it is the
// shape of a finding, cuts every text to its limit, and hands it to the add-on. The page can post this message too, so a report is
// data to be checked, never trusted: nothing in it is run, and the panel shows it as plain text.
(function () {
  'use strict';
  var LIMITS = { sink: 60, value: 1000, stack: 2000, url: 1000 };
  // At most this many reports a frame in a window of time: a page can post to itself as fast as it likes.
  var MAX_REPORTS = 50, WINDOW_MS = 10000;
  var sent = 0, since = Date.now();

  function clean(v, limit) {
    if (typeof v !== 'string') return '';
    var s = v.length > limit ? v.slice(0, limit) : v;
    // Control characters, and the ones that reorder text on screen (a page could make its value read as another address).
    return s.replace(/[\u0000-\u0008\u000b-\u001f\u007f‪-‮⁦-⁩]/g, '�');
  }

  window.addEventListener('message', function (event) {
    if (event.source !== window) return;
    var t = Date.now();
    if (t - since > WINDOW_MS) { since = t; sent = 0; }
    if (sent >= MAX_REPORTS) return;
    sent++;
    var d = event.data;
    if (!d || typeof d !== 'object' || d.channel !== 'dom-xss-tracer' || !d.finding || typeof d.finding !== 'object') return;
    var f = d.finding;
    var finding = { sink: clean(f.sink, LIMITS.sink), value: clean(f.value, LIMITS.value), stack: clean(f.stack, LIMITS.stack), url: clean(f.url, LIMITS.url), top: f.top === true };
    if (!finding.sink || finding.value.indexOf('xsstrace') < 0) return;      // a report of something that is not the marker is not one of ours
    try { chrome.runtime.sendMessage({ type: 'finding', finding: finding }).catch(function () { }); } catch (e) { /* the add-on was reloaded */ }
  });
})();
