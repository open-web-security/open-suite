// The DOM XSS tracer panel: the on/off switch, and the findings for the tab the developer tools are open on.
// Everything from a page is shown as text (textContent), never as markup.
'use strict';
(function () {
  const tabId = chrome.devtools.inspectedWindow.tabId;
  const KEY = 'findings:' + tabId;
  const on = document.getElementById('on'), state = document.getElementById('state'), reload = document.getElementById('reload');
  const clear = document.getElementById('clear'), count = document.getElementById('count');
  const rows = document.getElementById('rows'), table = document.getElementById('table'), empty = document.getElementById('empty');
  let changedHere = false;

  function cell(row, text, className) {
    const td = document.createElement('td');
    td.textContent = text;
    if (className) td.className = className;
    row.appendChild(td);
    return td;
  }

  function show(list) {
    rows.replaceChildren();
    table.hidden = list.length === 0;
    empty.hidden = list.length !== 0 || !on.checked;
    count.textContent = list.length === 0 ? '' : list.length + (list.length === 1 ? ' finding' : ' findings');
    list.slice().reverse().forEach(function (f) {
      const row = document.createElement('tr');
      row.className = 'finding';
      row.tabIndex = 0;
      row.setAttribute('aria-expanded', 'false');
      cell(row, new Date(f.time).toLocaleTimeString());
      cell(row, f.sink, 'sink');
      cell(row, f.value);
      cell(row, (f.top ? '' : '(frame) ') + f.url);
      const detail = document.createElement('tr');
      detail.className = 'stack';
      detail.hidden = true;
      const td = cell(detail, f.stack || 'No call stack was available.');
      td.colSpan = 4;
      function toggle() { detail.hidden = !detail.hidden; row.setAttribute('aria-expanded', String(!detail.hidden)); }
      row.addEventListener('click', toggle);
      row.addEventListener('keydown', function (e) { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); toggle(); } });
      rows.appendChild(row);
      rows.appendChild(detail);
    });
  }

  async function refresh() {
    const stored = await chrome.storage.session.get(KEY);
    show(Array.isArray(stored[KEY]) ? stored[KEY] : []);
  }

  function showState(isOn) {
    on.checked = isOn;
    state.textContent = isOn ? 'Tracer on' : 'Tracer off';
    reload.hidden = !(isOn && changedHere);
    empty.hidden = !isOn || !table.hidden;
  }

  on.addEventListener('change', async function () {
    changedHere = true;
    const answer = await chrome.runtime.sendMessage({ type: 'set', on: on.checked });
    showState(answer && answer.on === true);
  });
  reload.addEventListener('click', function () { chrome.devtools.inspectedWindow.reload({}); reload.hidden = true; });
  clear.addEventListener('click', async function () {
    const order = (await chrome.storage.session.get('tabs')).tabs;
    await chrome.storage.session.remove(KEY);
    await chrome.storage.session.set({ tabs: (Array.isArray(order) ? order : []).filter(function (id) { return id !== tabId; }) });
    await refresh();
  });
  chrome.storage.onChanged.addListener(function (changes, area) {
    if (area === 'session' && changes[KEY]) refresh();
    if (area === 'local' && changes.enabled) showState(changes.enabled.newValue === true);
  });

  chrome.runtime.sendMessage({ type: 'state' }).then(function (answer) { showState(answer && answer.on === true); return refresh(); });
})();
