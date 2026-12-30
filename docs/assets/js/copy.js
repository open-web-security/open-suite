(function () {
  'use strict';
  var zh = (document.documentElement.getAttribute('lang') || '').toLowerCase().indexOf('zh') === 0;
  var labels = zh
    ? { copy: '复制', copied: '已复制', manual: '请选择后复制' }
    : { copy: 'Copy', copied: 'Copied', manual: 'Select to copy' };
  document.querySelectorAll('pre.copy button').forEach(function (button) {
    button.addEventListener('click', function () {
      var code = button.parentNode.querySelector('code');
      if (!code) { return; }
      if (!navigator.clipboard || !navigator.clipboard.writeText) {
        button.textContent = labels.manual;
        return;
      }
      navigator.clipboard.writeText(code.textContent).then(function () {
        button.textContent = labels.copied;
        window.setTimeout(function () { button.textContent = labels.copy; }, 1500);
      }).catch(function () {
        button.textContent = labels.manual;
      });
    });
  });
})();
