(function () {
  'use strict';
  var toggle = document.getElementById('nav-toggle');
  var menu = document.getElementById('primary-nav');
  if (!toggle || !menu) { return; }
  var zh = (document.documentElement.getAttribute('lang') || '').toLowerCase().indexOf('zh') === 0;

  function setOpen(open) {
    menu.classList.toggle('is-open', open);
    toggle.setAttribute('aria-expanded', open ? 'true' : 'false');
    toggle.setAttribute('aria-label', open ? (zh ? '关闭导航菜单' : 'Close navigation menu') : (zh ? '打开导航菜单' : 'Open navigation menu'));
  }

  toggle.addEventListener('click', function () {
    var open = toggle.getAttribute('aria-expanded') !== 'true';
    setOpen(open);
    if (open) {
      var first = menu.querySelector('a');
      if (first) { first.focus(); }
    }
  });

  menu.addEventListener('click', function (event) {
    if (event.target.closest('a')) { setOpen(false); }
  });

  document.addEventListener('keydown', function (event) {
    if (event.key === 'Escape' && toggle.getAttribute('aria-expanded') === 'true') {
      setOpen(false);
      toggle.focus();
    }
  });

  document.addEventListener('click', function (event) {
    if (toggle.getAttribute('aria-expanded') !== 'true') { return; }
    if (!menu.contains(event.target) && !toggle.contains(event.target)) { setOpen(false); }
  });

  document.addEventListener('focusin', function (event) {
    if (toggle.getAttribute('aria-expanded') !== 'true') { return; }
    if (!menu.contains(event.target) && !toggle.contains(event.target)) { setOpen(false); }
  });

  window.addEventListener('resize', function () {
    if (window.innerWidth > 860 && toggle.getAttribute('aria-expanded') === 'true') { setOpen(false); }
  });
})();
