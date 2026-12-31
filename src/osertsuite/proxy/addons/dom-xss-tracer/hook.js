// DOM XSS tracer: runs in every page and frame, before the page's own scripts, while the tracer is switched on.
// It watches where text goes into the page (the places a DOM XSS ends up) and says so when that text holds the marker.
// It changes nothing about what the page does: every wrapper calls the original with the same arguments and returns what it returned.
(function () {
  'use strict';
  if (window.__domXssTracer) return;
  try { Object.defineProperty(window, '__domXssTracer', { value: true }); } catch (e) { return; }
  var MARKER = 'xsstrace';

  // The functions used below are taken now, before any script of the page has run, so a page that changes them later cannot change this.
  var indexOf = String.prototype.indexOf, slice = String.prototype.slice, split = String.prototype.split, join = Array.prototype.join, arraySlice = Array.prototype.slice,
      toStr = String, objectToString = Object.prototype.toString, now = Date.now, stringify = JSON.stringify,
      Event = CustomEvent, dispatch = window.dispatchEvent.bind(window);

  var sent = 0, seen = Object.create(null), since = now();
  // At most MAX_REPORTS in WINDOW_MS, so a page that stays open for hours goes on being watched.
  var MAX_REPORTS = 100, WINDOW_MS = 10000, MAX_VALUE = 500, STACK_LINES = 8;

  // The text of a value that is text, or a Trusted Types object, which is what a page with that policy puts into these places.
  function textOf(v) {
    try {
      if (typeof v === 'string') return v;
      if (v && typeof v === 'object') {
        var kind = objectToString.call(v);
        if (kind === '[object TrustedHTML]' || kind === '[object TrustedScript]' || kind === '[object TrustedScriptURL]') return toStr(v);
      }
    } catch (e) { }
    return null;
  }

  function holds(v) {
    try { var t = textOf(v); return t !== null && indexOf.call(t, MARKER) >= 0; } catch (e) { return false; }
  }

  function say(sink, value) {
    try {
      var t = now();
      if (t - since > WINDOW_MS) { since = t; sent = 0; seen = Object.create(null); }
      if (sent >= MAX_REPORTS) return;
      var text = textOf(value);
      if (text === null) return;
      var key = sink + '\n' + slice.call(text, 0, 200);
      if (seen[key]) return;
      seen[key] = true;
      sent++;
      var stack = '';   // from the page's own call: not the Error line, nor this function, nor the wrapper that called it
      try { stack = join.call(arraySlice.call(split.call(toStr(new Error().stack), '\n'), 3, 3 + STACK_LINES), '\n'); } catch (e) { }
      // An event of its own, which only a page that listens for this name sees: a message to the window would reach every message handler of the page.
      dispatch(new Event('dom-xss-tracer', { detail: stringify({ sink: sink, value: slice.call(text, 0, MAX_VALUE), stack: stack }) }));
    } catch (e) { /* a page can break the things used above; the page is not to be broken in turn */ }
  }

  /** @param only when given, a test of the element the property is set on: the property is on a base type, and only some elements make it a sink */
  function setter(proto, prop, sink, only) {
    try {
      var d = Object.getOwnPropertyDescriptor(proto, prop);
      if (!d || !d.set || !d.configurable) return;
      var original = d.set;
      // Said after the page's own assignment has gone through: one that a policy refuses is not a sink the text reached.
      d.set = function (v) { var result = original.call(this, v); if (holds(v) && (!only || only(this))) say(sink, v); return result; };
      Object.defineProperty(proto, prop, d);
    } catch (e) { }
  }

  function method(obj, name, sink, pick) {
    try {
      var original = obj && obj[name];
      if (typeof original !== 'function') return;
      var wrapper = function () {
        var v;
        try { v = pick(arguments); } catch (e) { v = undefined; }
        var result = original.apply(this, arguments);
        if (holds(v)) say(sink, v);
        return result;
      };
      try { Object.defineProperty(wrapper, 'name', { value: name }); } catch (e) { }
      obj[name] = wrapper;
    } catch (e) { }
  }

  // The text of the arguments that are text. An object is left out rather than turned into text here: that would run its own toString a second time.
  function joined(args) {
    var parts = [];
    for (var i = 0; i < args.length; i++) if (typeof args[i] === 'string') parts.push(args[i]);
    return join.call(parts, '');
  }

  setter(Element.prototype, 'innerHTML', 'innerHTML');
  setter(Element.prototype, 'outerHTML', 'outerHTML');
  setter(HTMLIFrameElement.prototype, 'srcdoc', 'iframe.srcdoc');
  setter(HTMLIFrameElement.prototype, 'src', 'iframe.src');
  setter(HTMLScriptElement.prototype, 'src', 'script.src');
  setter(HTMLScriptElement.prototype, 'text', 'script.text');
  // Chromium gives a script element accessors of its own for these (for Trusted Types); another engine has textContent on Node only, and there it is a sink only on a script.
  setter(HTMLScriptElement.prototype, 'textContent', 'script.textContent');
  setter(HTMLScriptElement.prototype, 'innerText', 'script.innerText');
  setter(Node.prototype, 'textContent', 'script.textContent', function (node) { return node instanceof HTMLScriptElement; });
  if (window.ShadowRoot) setter(ShadowRoot.prototype, 'innerHTML', 'shadowRoot.innerHTML');
  setter(HTMLAnchorElement.prototype, 'href', 'a.href');
  setter(HTMLFormElement.prototype, 'action', 'form.action');
  method(Element.prototype, 'setHTMLUnsafe', 'setHTMLUnsafe', function (a) { return a[0]; });
  if (window.ShadowRoot) method(ShadowRoot.prototype, 'setHTMLUnsafe', 'setHTMLUnsafe', function (a) { return a[0]; });
  method(Document, 'parseHTMLUnsafe', 'Document.parseHTMLUnsafe', function (a) { return a[0]; });
  method(Element.prototype, 'insertAdjacentHTML', 'insertAdjacentHTML', function (a) { return a[1]; });
  method(Element.prototype, 'setAttribute', 'setAttribute', function (a) { return typeof a[0] === 'string' && /^(on|src$|href$|srcdoc$|action$|formaction$|data$)/i.test(a[0]) ? a[1] : ''; });
  method(Document.prototype, 'write', 'document.write', joined);
  method(Document.prototype, 'writeln', 'document.writeln', joined);
  method(Range.prototype, 'createContextualFragment', 'createContextualFragment', function (a) { return a[0]; });
  method(DOMParser.prototype, 'parseFromString', 'DOMParser.parseFromString', function (a) { return a[0]; });
  method(window, 'setTimeout', 'setTimeout (string)', function (a) { return typeof a[0] === 'string' ? a[0] : ''; });
  method(window, 'setInterval', 'setInterval (string)', function (a) { return typeof a[0] === 'string' ? a[0] : ''; });
  method(window, 'open', 'window.open', function (a) { return a[0]; });
  // eval and the Function constructor are left alone: replacing them changes what a direct eval can see, which would break pages.
})();
