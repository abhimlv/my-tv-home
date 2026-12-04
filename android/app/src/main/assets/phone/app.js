'use strict';
// TV Home phone page. Talks only to the TV that served it (same origin). The pairing code arrives in the
// URL fragment (never sent to the server in the page request) and is traded once for a per-phone token.
const $ = (s) => document.querySelector(s);
const $$ = (s) => Array.from(document.querySelectorAll(s));
let token = localStorage.getItem('tvh_token');
let state = null;
let pollTimer = null;
let pendingCode = null;   // a fresh pairing code from the URL, used if our token was revoked
const blobs = new Map();   // url -> object URL (images need the auth header, so they are fetched)

function toast(text, ms = 2200) {
  const t = $('#toast'); t.textContent = text; t.classList.remove('hidden');
  clearTimeout(toast.h); toast.h = setTimeout(() => t.classList.add('hidden'), ms);
}

async function api(path, { json, body, method, query } = {}) {
  const headers = { 'X-TVHome': '1' };
  if (token) headers.Authorization = 'Bearer ' + token;
  if (json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(json); }
  const url = '/api/' + path + (query ? '?' + new URLSearchParams(query) : '');
  const r = await fetch(url, { method: method || (body !== undefined ? 'POST' : 'GET'), headers, body, cache: 'no-store' });
  if (r.status === 401) { forget(); throw new Error('This phone is no longer paired.'); }
  if (!r.ok) { let m = 'The TV said no (' + r.status + ')'; try { m = (await r.json()).error || m; } catch (e) {} throw new Error(m); }
  return (r.headers.get('content-type') || '').includes('json') ? r.json() : r.blob();
}

async function img(el, path, query) {
  const key = path + '?' + new URLSearchParams(query || {});
  if (!blobs.has(key)) {
    try { blobs.set(key, URL.createObjectURL(await api(path, { query }))); } catch (e) { return; }
  }
  el.src = blobs.get(key);
}

function forget() {
  localStorage.removeItem('tvh_token'); token = null;
  clearInterval(pollTimer); showPair(pendingCode);
}

// ---------- Pairing ----------
function showPair(code) {
  $('#app').classList.add('hidden'); $('#pair').classList.remove('hidden');
  $('#pair-ask').classList.toggle('hidden', !code);
  $('#pair-help').classList.toggle('hidden', !!code);
  if (code) {
    const ua = navigator.userAgent;
    $('#pair-name').value = localStorage.getItem('tvh_name') || (/iPhone/.test(ua) ? 'iPhone' : /iPad/.test(ua) ? 'iPad' : /Android/.test(ua) ? 'Android phone' : 'Phone');
    $('#pair-go').onclick = async () => {
      $('#pair-err').textContent = '';
      const name = $('#pair-name').value.trim() || 'Phone';
      try {
        const r = await api('pair', { json: { code, name } });
        token = r.token; localStorage.setItem('tvh_token', token); localStorage.setItem('tvh_name', name);
        history.replaceState(null, '', location.pathname);
        start();
      } catch (e) { $('#pair-err').textContent = e.message; }
    };
  }
}

// ---------- Main ----------
function showTab(name) {
  $$('nav button').forEach((b) => b.classList.toggle('on', b.dataset.tab === name));
  $$('.tab').forEach((t) => t.classList.toggle('hidden', t.id !== 'tab-' + name));
}

async function refresh() {
  try {
    state = await api('state');
    $('#dot').className = 'dot ok';
    render();
  } catch (e) {
    $('#dot').className = 'dot bad';
  }
}

let lastAppsKey = '', lastPhotosKey = '', lastArt = null;
function render() {
  const s = state;
  $('#me').textContent = 'Paired as “' + s.you + '”.';
  // now playing
  const np = s.media.np;
  $('#np').classList.toggle('hidden', !np);
  $('#np-off').classList.toggle('hidden', !!s.media.access);
  if (np) {
    $('#np-app').textContent = (np.playing ? 'Now playing' : 'Paused') + (np.app ? ' · ' + np.app : '');
    $('#np-title').textContent = np.title; $('#np-sub').textContent = np.sub;
    $('#np-play').textContent = np.playing ? '❚❚' : '▶︎';
    $('#np-next').classList.toggle('hidden', !np.skip);
    if (np.art && lastArt !== np.rev) { lastArt = np.rev; blobs.delete('art?'); img($('#np-art'), 'art'); }
    if (!np.art) $('#np-art').removeAttribute('src');
  }
  const warn = { unavailable: 'Arrow keys need Network debugging on the TV (Developer options).',
    not_allowed: 'Allow debugging on the TV (a prompt appears) to use arrow keys.' }[s.dpad];
  $('#dpad-warn').textContent = warn || ''; $('#dpad-warn').classList.toggle('hidden', !warn);
  // sleep
  const left = s.sleepAt > 0 ? Math.max(0, Math.round((s.sleepAt - s.now) / 60000)) : 0;
  $$('#sleep button').forEach((b) => b.classList.toggle('on', left === 0 ? b.dataset.m === '0' : false));
  $('#sleep-status').textContent = left > 0
    ? 'TV goes to standby at ' + new Date(Date.now() + (s.sleepAt - s.now)).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }) + ' (' + left + ' min).'
    : 'Off';
  // apps (rebuild only when the list changes)
  const appsKey = s.apps.map((a) => a.k + a.off).join('|');
  if (appsKey !== lastAppsKey) {
    lastAppsKey = appsKey;
    const box = $('#apps'); box.textContent = '';
    for (const a of s.apps) {
      const b = document.createElement('button'); b.className = 'app' + (a.off ? ' off' : '');
      const im = document.createElement('img'); im.alt = ''; im.loading = 'lazy';
      const sp = document.createElement('span'); sp.textContent = a.l + (a.off ? ' · not connected' : '');
      b.append(im, sp); box.append(b);
      img(im, 'icon', { k: a.k });
      b.onclick = () => act(() => api('launch', { json: { k: a.k } }), 'Opening ' + a.l);
    }
  }
  // photos
  const photosKey = s.bgs.map((p) => p.id).join('|') + '#' + s.bg;
  if (photosKey !== lastPhotosKey) {
    lastPhotosKey = photosKey;
    const box = $('#photos'); box.textContent = '';
    for (const p of s.bgs) {
      const b = document.createElement('button'); if (p.id === s.bg && !s.rotate) b.className = 'cur';
      const im = document.createElement('img'); im.alt = p.n; im.loading = 'lazy';
      b.append(im); box.append(b);
      img(im, 'thumb', { id: p.id });
      b.onclick = () => openSheet(p, im.src);
    }
  }
}

async function act(fn, ok) {
  try { await fn(); if (ok) toast(ok); setTimeout(refresh, 600); } catch (e) { toast(e.message, 3500); }
}

function openSheet(p, src) {
  $('#sheet-img').src = src || ''; $('#sheet-name').textContent = p.n;
  $('#sheet-del').classList.toggle('hidden', !p.user);
  const close = () => $('#sheet').classList.add('hidden');
  $('#sheet-show').onclick = () => { close(); act(() => api('photo/show', { json: { id: p.id } }), 'Showing on the TV'); };
  $('#sheet-bg').onclick = () => { close(); act(() => api('photo/bg', { json: { id: p.id } }), 'Background set'); };
  $('#sheet-del').onclick = () => { if (confirm('Delete this photo from the TV?')) { close(); act(() => api('photo/delete', { json: { id: p.id } }), 'Deleted'); } };
  $('#sheet-close').onclick = close;
  $('#sheet').onclick = (e) => { if (e.target.id === 'sheet') close(); };
  $('#sheet').classList.remove('hidden');
}

// Resize on the phone (keeps uploads small and drops the original file's metadata).
function shrink(file) {
  return new Promise((resolve, reject) => {
    const url = URL.createObjectURL(file);
    const im = new Image();
    im.onload = () => {
      const s = Math.min(1, 1920 / Math.max(im.naturalWidth, im.naturalHeight));
      const c = document.createElement('canvas');
      c.width = Math.round(im.naturalWidth * s); c.height = Math.round(im.naturalHeight * s);
      c.getContext('2d').drawImage(im, 0, 0, c.width, c.height);
      URL.revokeObjectURL(url);
      c.toBlob((b) => (b ? resolve(b) : reject(new Error('Could not read that photo'))), 'image/jpeg', 0.88);
    };
    im.onerror = () => { URL.revokeObjectURL(url); reject(new Error('Could not read that photo')); };
    im.src = url;
  });
}

async function upload(files) {
  const status = $('#upload-status');
  const list = Array.from(files);
  for (let i = 0; i < list.length; i++) {
    status.textContent = 'Sending ' + (i + 1) + ' of ' + list.length + '…';
    try {
      const blob = await shrink(list[i]);
      const last = i === list.length - 1;
      await api('photo', { body: blob, query: {
        show: $('#opt-show').checked && last ? '1' : '0',
        bg: $('#opt-bg').checked && last ? '1' : '0' } });
    } catch (e) { status.textContent = e.message; return; }
  }
  status.textContent = list.length === 1 ? 'Sent.' : 'Sent ' + list.length + ' photos.';
  lastPhotosKey = ''; refresh();
}

function start() {
  $('#pair').classList.add('hidden'); $('#app').classList.remove('hidden');
  refresh();
  clearInterval(pollTimer);
  pollTimer = setInterval(() => { if (document.visibilityState === 'visible') refresh(); }, 3000);
}

function init() {
  $$('nav button').forEach((b) => (b.onclick = () => showTab(b.dataset.tab)));
  $$('[data-key]').forEach((b) => (b.onclick = () => act(() => api('key', { json: { k: b.dataset.key } }))));
  // D-pad: tap = one press; hold (not OK) = repeat, like the remote.
  $$('[data-dpad]').forEach((b) => {
    let t1 = 0, t2 = 0;
    const send = () => api('dpad', { json: { k: b.dataset.dpad } }).catch((e) => toast(e.message, 3000));
    const stop = () => { clearTimeout(t1); clearInterval(t2); };
    b.addEventListener('pointerdown', (e) => {
      e.preventDefault(); send();
      if (b.dataset.dpad !== 'ok') t1 = setTimeout(() => { t2 = setInterval(send, 140); }, 450);
    });
    ['pointerup', 'pointerleave', 'pointercancel'].forEach((ev) => b.addEventListener(ev, stop));
  });
  $('#np-play').onclick = () => act(() => api('key', { json: { k: 'playpause' } }));
  $('#np-next').onclick = () => act(() => api('key', { json: { k: 'next' } }));
  $$('#sleep button').forEach((b) => (b.onclick = () => act(() => api('sleep', { json: { m: +b.dataset.m } }),
    b.dataset.m === '0' ? 'Sleep timer off' : 'TV sleeps in ' + b.dataset.m + ' min')));
  $('#msg-send').onclick = () => {
    const t = $('#msg').value.trim(); if (!t) return;
    act(() => api('message', { json: { t } }), 'Shown on the TV').then(() => { $('#msg').value = ''; });
  };
  $('#files').onchange = (e) => { if (e.target.files.length) upload(e.target.files); e.target.value = ''; };
  $('#unpair').onclick = () => { if (confirm('Unpair this phone from the TV?')) api('unpair', { json: {} }).finally(forget); };
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible' && token) refresh(); });

  const m = location.hash.match(/[#&]p=([A-Za-z0-9_-]+)/);
  pendingCode = m ? m[1] : null;
  if (m && !token) showPair(m[1]);
  else if (token) { if (m) history.replaceState(null, '', location.pathname); start(); }
  else showPair(null);
}
init();
