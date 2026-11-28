/* xferd web client — shared helpers (no dependencies, no frameworks). */
'use strict';
const U = (() => {

  // ---- DOM ---------------------------------------------------------------
  function el(tag, opts = {}, children = []) {
    const node = document.createElement(tag);
    if (opts.cls) node.className = opts.cls;
    if (opts.text !== undefined) node.textContent = opts.text;
    if (opts.attrs) for (const k in opts.attrs) node.setAttribute(k, opts.attrs[k]);
    if (opts.on) for (const k in opts.on) node.addEventListener(k, opts.on[k]);
    for (const c of children) if (c) node.appendChild(c);
    return node;
  }

  function icon(name, cls) {
    return el('i', { cls: 'ic' + (cls ? ' ' + cls : ''), attrs: { style: `--m:url(icons/${name}.svg)` } });
  }

  function clear(node) { while (node.firstChild) node.removeChild(node.firstChild); return node; }

  // ---- formatting ---------------------------------------------------------
  function fmtBytes(n) {
    if (n === null || n === undefined) return '';
    const u = ['B', 'KB', 'MB', 'GB', 'TB'];
    let i = 0, v = n;
    while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
    return (i === 0 ? v : v.toFixed(v >= 100 ? 0 : 1)) + ' ' + u[i];
  }

  function fmtDate(secOrMs) {
    if (!secOrMs) return '';
    // heuristic: values above 1e11 are epoch millis, else epoch seconds
    const ms = secOrMs > 1e11 ? secOrMs : secOrMs * 1000;
    const d = new Date(ms);
    if (isNaN(d.getTime())) return '';
    const p = n => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
  }

  function fmtDur(ms) {
    if (ms === null || ms === undefined) return '';
    const s = Math.round(ms / 1000);
    const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
    const p = n => String(n).padStart(2, '0');
    return h ? `${h}:${p(m)}:${p(sec)}` : `${m}:${p(sec)}`;
  }

  // ---- paths ---------------------------------------------------------------
  function encPath(p) {
    return String(p).split('/').map(s => encodeURIComponent(s)).join('/');
  }

  // ---- state views ---------------------------------------------------------
  function loading(box, kind = 'grid') {
    clear(box);
    box.appendChild(el('div', { cls: 'skl-' + kind },
      Array.from({ length: kind === 'grid' ? 12 : 6 }, () => el('div', { cls: 'skl' }))));
  }

  function empty(box, text, sub) {
    clear(box);
    box.appendChild(el('div', { cls: 'state' }, [
      icon('info', 'state-ic'),
      el('div', { cls: 'state-text', text }),
      sub ? el('div', { cls: 'state-sub', text: sub }) : null,
    ]));
  }

  function error(box, msg, retry) {
    clear(box);
    box.appendChild(el('div', { cls: 'state state-err' }, [
      icon('alert', 'state-ic'),
      el('div', { cls: 'state-text', text: 'Request failed' }),
      el('div', { cls: 'state-sub', text: String(msg) }),
      retry ? el('button', { cls: 'btn', text: 'Retry', on: { click: retry } }) : null,
    ]));
  }

  // ---- toasts ----------------------------------------------------------------
  function toast(msg, kind = 'info', ms = 3500) {
    const host = document.getElementById('toasts') || ensureToasts();
    const t = el('div', { cls: 'toast toast-' + kind, text: msg });
    host.appendChild(t);
    requestAnimationFrame(() => t.classList.add('show'));
    setTimeout(() => { t.classList.remove('show'); setTimeout(() => t.remove(), 300); }, ms);
  }

  function ensureToasts() {
    const t = el('div', { attrs: { id: 'toasts', 'aria-live': 'polite' } });
    document.getElementById('overlays').appendChild(t);
    return t;
  }

  // ---- modal dialogs ------------------------------------------------------------
  // modal({title, body(nodes), actions:[{name,label,primary}]}) → Promise<name|undefined>
  function modal({ title, body = [], actions = [{ name: 'cancel', label: 'Close' }] }) {
    return new Promise(resolve => {
      const backdrop = el('div', { cls: 'backdrop' });
      const btns = actions.map(a =>
        el('button', {
          cls: 'btn ' + (a.primary ? 'btn-primary' : ''), text: a.label,
          on: { click: () => { close(); resolve(a.name); } },
        }));
      const dlg = el('div', { cls: 'dialog', attrs: { role: 'dialog', 'aria-modal': 'true' } }, [
        el('div', { cls: 'dialog-head' }, [
          el('div', { cls: 'dialog-title', text: title }),
          el('button', { cls: 'icon-btn', on: { click: () => { close(); resolve(undefined); } } }, [icon('x')]),
        ]),
        el('div', { cls: 'dialog-body' }, body),
        el('div', { cls: 'dialog-actions' }, btns),
      ]);
      backdrop.appendChild(dlg);
      backdrop.addEventListener('click', e => { if (e.target === backdrop) { close(); resolve(undefined); } });
      document.getElementById('overlays').appendChild(backdrop);
      const first = dlg.querySelector('input, textarea, button.btn');
      if (first) first.focus();
      function onKey(e) { if (e.key === 'Escape') { close(); resolve(undefined); } }
      document.addEventListener('keydown', onKey);
      function close() { document.removeEventListener('keydown', onKey); backdrop.remove(); }
    });
  }

  function confirmBox(title, message, okLabel = 'Delete') {
    return modal({
      title,
      body: [el('p', { cls: 'dialog-text', text: message })],
      actions: [
        { name: 'cancel', label: 'Cancel' },
        { name: 'ok', label: okLabel, primary: true },
      ],
    }).then(v => v === 'ok');
  }

  function promptBox(title, label, value = '', okLabel = 'OK') {
    const input = el('input', { cls: 'field', attrs: { type: 'text', value } });
    return modal({
      title,
      body: [el('label', { cls: 'field-label' }, [el('span', { text: label }), input])],
      actions: [{ name: 'cancel', label: 'Cancel' }, { name: 'ok', label: okLabel, primary: true }],
    }).then(v => v === 'ok' ? input.value.trim() : null);
  }

  // ---- downloads -----------------------------------------------------------------
  function saveBlob(blob, name) {
    const a = el('a', { attrs: { href: URL.createObjectURL(blob), download: name } });
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(a.href), 30000);
  }

  function debounce(fn, ms = 200) {
    let t;
    return (...args) => { clearTimeout(t); t = setTimeout(() => fn(...args), ms); };
  }

  // single active <audio> across all inline players
  let activeAudio = null;
  function manageAudio(audio) {
    audio.addEventListener('play', () => {
      if (activeAudio && activeAudio !== audio) activeAudio.pause();
      activeAudio = audio;
    });
  }

  return { el, icon, clear, fmtBytes, fmtDate, fmtDur, encPath, loading, empty, error,
           toast, modal, confirmBox, promptBox, saveBlob, debounce, manageAudio };
})();
