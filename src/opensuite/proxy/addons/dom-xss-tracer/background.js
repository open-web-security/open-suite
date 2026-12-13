// DOM XSS tracer: the add-on's background. It keeps the on/off choice, puts the page-side hook into pages while the tracer is on,
// and keeps what the pages report, for each tab, for the DevTools panel to show.
'use strict';

const HOOK_ID = 'dom-xss-tracer-hook';
const MAX_PER_TAB = 100;      // findings kept for a tab; the oldest go first
const MAX_TABS = 20;          // tabs with findings kept; a tab not looked at for longest goes first
const KEY = 'findings:';

// Writes to the stored lists are made one after another, so two findings arriving together are both kept.
let writes = Promise.resolve();
function later(job) {
  writes = writes.then(job).catch(function (e) { console.warn('DOM XSS tracer:', e); });
  return writes;
}

async function isOn() {
  const stored = await chrome.storage.local.get('enabled');
  return stored.enabled === true;
}

/** Puts the hook into, or takes it out of, the pages opened from now on, and shows the choice on the toolbar icon. */
async function apply(on) {
  const registered = await chrome.scripting.getRegisteredContentScripts({ ids: [HOOK_ID] });
  if (registered.length > 0) await chrome.scripting.unregisterContentScripts({ ids: [HOOK_ID] });
  if (on) {
    await chrome.scripting.registerContentScripts([{
      id: HOOK_ID, matches: ['<all_urls>'], js: ['hook.js'], runAt: 'document_start', world: 'MAIN',
      allFrames: true, matchOriginAsFallback: true, persistAcrossSessions: true
    }]);
  }
  await chrome.action.setBadgeText({ text: on ? 'ON' : '' });
  await chrome.action.setBadgeBackgroundColor({ color: '#b3261e' });
  await chrome.action.setTitle({ title: on ? 'DOM XSS tracer: on. Click to switch off.' : 'DOM XSS tracer: off. Click to switch on.' });
}

async function setOn(on) {
  await chrome.storage.local.set({ enabled: on });
  await apply(on);
}

async function addFinding(tabId, finding) {
  const key = KEY + tabId;
  const all = await chrome.storage.session.get(null);
  const list = Array.isArray(all[key]) ? all[key] : [];
  const same = list.some(function (f) { return f.sink === finding.sink && f.value === finding.value && f.url === finding.url; });
  if (same) return;
  list.push({ time: Date.now(), sink: finding.sink, value: finding.value, stack: finding.stack, url: finding.url, top: finding.top === true });
  while (list.length > MAX_PER_TAB) list.shift();
  const keys = Object.keys(all).filter(function (k) { return k.startsWith(KEY) && k !== key; });
  if (keys.length >= MAX_TABS) await chrome.storage.session.remove(keys.slice(0, keys.length - MAX_TABS + 1));
  await chrome.storage.session.set({ [key]: list });
}

chrome.runtime.onMessage.addListener(function (message, sender, respond) {
  if (!message || typeof message !== 'object') return false;
  if (message.type === 'finding' && sender.tab && message.finding && typeof message.finding === 'object') {
    later(function () { return addFinding(sender.tab.id, message.finding); });
    return false;
  }
  if (message.type === 'state') {
    isOn().then(function (on) { respond({ on: on }); });
    return true;
  }
  if (message.type === 'set') {
    later(function () { return setOn(message.on === true); }).then(function () { respond({ on: message.on === true }); });
    return true;
  }
  return false;
});

chrome.action.onClicked.addListener(function () {
  later(async function () { await setOn(!(await isOn())); });
});

chrome.tabs.onRemoved.addListener(function (tabId) {
  later(function () { return chrome.storage.session.remove(KEY + tabId); });
});

// The choice is the user's and outlasts the browser; what is registered with the browser is made to agree with it at each start.
chrome.runtime.onInstalled.addListener(function () { later(async function () { await apply(await isOn()); }); });
chrome.runtime.onStartup.addListener(function () { later(async function () { await apply(await isOn()); }); });
