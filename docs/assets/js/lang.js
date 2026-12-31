/* Language choice and first-visit redirect for the Simplified Chinese site (#354).
   English pages live at the site root, their Chinese copies under /zh/.
   - Clicking a language in the header switch stores that choice (localStorage,
     with a cookie fallback), and a stored choice is never overridden.
   - Without a stored choice, a visitor on an English page whose browser prefers
     Simplified Chinese is sent to the Chinese copy of the same page.
   - Chinese pages never redirect, so there are no loops.
   Traditional Chinese browsers (zh-TW, zh-HK, zh-MO, zh-Hant) are not redirected,
   because the translation is Simplified only. Crawlers are not redirected. */
(function () {
  'use strict';
  var KEY = 'osertsuite-lang';
  var script = document.currentScript;
  var base = '';
  if (script && script.src) {
    try {
      var p = new URL(script.src, window.location.href).pathname;
      base = p.replace(/\/assets\/js\/lang\.js$/, '');
    } catch (e) {}
  }

  function readCookie() {
    var m = document.cookie.match(/(?:^|;\s*)osertsuite-lang=(en|zh)(?:;|$)/);
    return m ? m[1] : null;
  }
  function stored() {
    var v = null;
    try { v = window.localStorage.getItem(KEY); } catch (e) {}
    if (v !== 'en' && v !== 'zh') { v = readCookie(); }
    return (v === 'en' || v === 'zh') ? v : null;
  }
  function store(v) {
    try { window.localStorage.setItem(KEY, v); } catch (e) {}
    try { document.cookie = KEY + '=' + v + '; path=' + (base || '') + '/; max-age=31536000; SameSite=Lax'; } catch (e) {}
  }

  document.addEventListener('click', function (event) {
    var link = event.target && event.target.closest ? event.target.closest('a[data-lang-choice]') : null;
    if (!link) { return; }
    var choice = link.getAttribute('data-lang-choice');
    if (choice === 'en' || choice === 'zh') { store(choice); }
    /* Keep a search query (?q=...) and the anchor when changing language. */
    if (window.location.search || window.location.hash) {
      var href = link.getAttribute('href').split('#')[0].split('?')[0];
      event.preventDefault();
      window.location.href = href + window.location.search + window.location.hash;
    }
  });

  function isCrawler() {
    var ua = navigator.userAgent || '';
    return /bot|crawl|spider|slurp|bingpreview|facebookexternalhit|embedly|preview|headlesschrome\/.*googlebot|yandex|baidu|sogou|duckduck|archive\.org|ia_archiver|feed/i.test(ua);
  }

  /* True when the first language in the browser's list that is either Chinese
     or another language is Simplified Chinese. */
  function prefersSimplifiedChinese() {
    var list = (navigator.languages && navigator.languages.length) ? navigator.languages : [navigator.language || ''];
    for (var i = 0; i < list.length; i++) {
      var tag = String(list[i] || '').toLowerCase();
      if (!tag) { continue; }
      if (tag === 'zh' || tag.indexOf('zh-') === 0) {
        var parts = tag.split('-');
        if (parts.indexOf('hant') >= 0) { return false; }
        if (parts.indexOf('tw') >= 0 || parts.indexOf('hk') >= 0 || parts.indexOf('mo') >= 0) { return false; }
        return true; /* zh, zh-CN, zh-Hans, zh-SG, zh-Hans-CN ... */
      }
      return false; /* another language is preferred over Chinese */
    }
    return false;
  }

  var path = window.location.pathname;
  if (base && path.indexOf(base) === 0) { path = path.slice(base.length) || '/'; }
  if (path.charAt(0) !== '/') { path = '/' + path; }
  if (path === '/zh' || path.indexOf('/zh/') === 0) { return; } /* already Chinese */
  if (stored()) { return; }
  if (isCrawler()) { return; }
  if (!prefersSimplifiedChinese()) { return; }

  /* Normalise /index.html and extensionless paths to the directory form. */
  var page = path.replace(/index\.html$/, '');
  if (page.charAt(page.length - 1) !== '/' && !/\.html$/.test(page)) { page += '/'; }
  page = page.replace(/\.html$/, '/');
  var target = base + (page === '/' ? '/zh/' : '/zh' + page) + window.location.search + window.location.hash;

  /* Only redirect when the Chinese copy exists. */
  var probe = base + (page === '/' ? '/zh/' : '/zh' + page);
  if (!window.fetch) { return; }
  fetch(probe, { method: 'HEAD', cache: 'no-store' }).then(function (response) {
    if (response.ok && !stored()) { window.location.replace(target); }
  }).catch(function () {});
})();
