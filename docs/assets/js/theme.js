(function () {
  'use strict';

  var STORAGE_KEY = 'osertsuite-theme';
  var root = document.documentElement;
  var buttons = document.querySelectorAll('.theme-switch [data-theme-option]');
  var mediaQuery = null;

  try {
    if (window.matchMedia) {
      mediaQuery = window.matchMedia('(prefers-color-scheme: dark)');
    }
  } catch (e) {
    mediaQuery = null;
  }

  function normalizeMode(value) {
    if (value === 'light' || value === 'dark' || value === 'system') {
      return value;
    }
    return 'system';
  }

  function readStoredMode() {
    try {
      var saved = window.localStorage.getItem(STORAGE_KEY);
      if (saved === 'light' || saved === 'dark' || saved === 'system') {
        return saved;
      }
      return 'system';
    } catch (e) {
      return normalizeMode(root.getAttribute('data-theme-mode'));
    }
  }

  function saveMode(mode) {
    try {
      window.localStorage.setItem(STORAGE_KEY, mode);
    } catch (e) {}
  }

  function prefersDark() {
    return !!(mediaQuery && mediaQuery.matches);
  }

  function resolveTheme(mode) {
    if (mode === 'system') {
      return prefersDark() ? 'dark' : 'light';
    }
    return mode;
  }

  function syncButtons(mode) {
    for (var i = 0; i < buttons.length; i++) {
      var button = buttons[i];
      var option = button.getAttribute('data-theme-option');
      button.setAttribute('aria-pressed', option === mode ? 'true' : 'false');
    }
  }

  function applyTheme(mode) {
    var normalized = normalizeMode(mode);
    var resolved = resolveTheme(normalized);
    root.setAttribute('data-theme-mode', normalized);
    root.setAttribute('data-theme', resolved);
    syncButtons(normalized);
  }

  for (var i = 0; i < buttons.length; i++) {
    buttons[i].addEventListener('click', function () {
      var option = normalizeMode(this.getAttribute('data-theme-option'));
      saveMode(option);
      applyTheme(option);
    });
  }

  function handleSystemChange() {
    if (normalizeMode(root.getAttribute('data-theme-mode')) === 'system') {
      applyTheme('system');
    }
  }

  if (mediaQuery) {
    if (typeof mediaQuery.addEventListener === 'function') {
      mediaQuery.addEventListener('change', handleSystemChange);
    } else if (typeof mediaQuery.addListener === 'function') {
      mediaQuery.addListener(handleSystemChange);
    }
  }

  window.addEventListener('storage', function (event) {
    if (!event || event.key === STORAGE_KEY || event.key === null) {
      var next = event && event.key === null
        ? 'system'
        : (event && event.key === STORAGE_KEY ? normalizeMode(event.newValue) : readStoredMode());
      applyTheme(next);
    }
  });

  applyTheme(readStoredMode());
})();
