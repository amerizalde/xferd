/* xferd web client — router + boot. */
'use strict';
(() => {
  const view = document.getElementById('view');

  // ---- router (hash based) ------------------------------------------------
  // files keeps the leading '/' of its path suffix; bucket/album forms drop it.
  const bucketRest = rest => stripPrefix(rest.replace(/^\//, ''), 'bucket/');
  const albumRest = rest => stripPrefix(rest.replace(/^\//, ''), 'album/');
  const routes = {
    files:     rest => Views.files(view, rest ? decodeURIComponent(rest) : ''),
    images:    rest => Views.media(view, 'images', decodeURIComponent(bucketRest(rest))),
    videos:    rest => Views.media(view, 'videos', decodeURIComponent(bucketRest(rest))),
    music:     rest => Views.music(view, decodeURIComponent(albumRest(rest))),
    docs:      () => Views.docs(view),
    apps:      () => Views.apps(view),
    clipboard: () => Views.clipboard(view),
  };
  const tabOrder = ['files', 'images', 'videos', 'music', 'docs', 'apps', 'clipboard'];

  function stripPrefix(rest, prefix) {
    return rest && rest.startsWith(prefix) ? rest.slice(prefix.length) : '';
  }

  function route() {
    const hash = location.hash || '#/files';
    const m = hash.match(/^#\/([a-z]+)(\/.*)?$/);
    const name = m && routes[m[1]] ? m[1] : 'files';
    document.querySelectorAll('.tab').forEach(t =>
      t.classList.toggle('active', t.dataset.route === name));
    document.querySelectorAll('.tab').forEach(t =>
      t.setAttribute('aria-current', t.dataset.route === name ? 'page' : 'false'));
    Views.Viewer.close();
    const rest = m && m[2] ? m[2] : '';
    Promise.resolve(routes[name](rest)).catch(e => U.error(view, e.message, route));
  }
  window.addEventListener('hashchange', route);

  // ---- global keyboard shortcuts -------------------------------------------
  document.addEventListener('keydown', e => {
    if (e.ctrlKey || e.metaKey || e.altKey) return;
    const t = e.target;
    if (t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.isContentEditable)) return;
    if (Views.Viewer.isOpen()) return; // viewer owns ←/→/Esc
    const n = parseInt(e.key, 10);
    if (n >= 1 && n <= tabOrder.length) {
      location.hash = '#/' + tabOrder[n - 1];
      e.preventDefault();
    }
  });

  // keep file drops inside the app, never let the browser navigate away
  document.addEventListener('dragover', e => e.preventDefault());
  document.addEventListener('drop', e => e.preventDefault());

  // ---- status bar -------------------------------------------------------------
  function footer() {
    API.version().then(v => {
      document.getElementById('versionline').textContent =
        `${v.app || 'xferd'} ${v.versionName} (${v.versionCode}) · sdk ${v.sdk}`;
    }).catch(() => {
      document.getElementById('versionline').textContent = 'server unreachable';
    });
    API.info().then(info => {
      const sp = info.storagePaths && info.storagePaths.internal;
      if (!sp) return;
      const free = sp.availableBytes, total = sp.totalBytes;
      document.getElementById('storage-summary').textContent =
        total ? `${U.fmtBytes(free)} free of ${U.fmtBytes(total)}` : '';
    }).catch(() => {});
  }

  // ---- boot ---------------------------------------------------------------------
  if (!location.hash) location.hash = '#/files';
  footer();
  route();
})();
