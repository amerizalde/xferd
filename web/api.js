/* xferd web client — API layer (SPEC §3 routes, path-suffix style). */
'use strict';
const API = (() => {

  const cache = new Map();

  async function getJSON(url) {
    const r = await fetch(url);
    if (!r.ok) throw new Error(url + ' → HTTP ' + r.status);
    return r.json();
  }

  async function postJSON(url, body) {
    const r = await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body ?? {}),
    });
    if (!r.ok) throw new Error(url + ' → HTTP ' + r.status);
    const text = await r.text();
    try { return text ? JSON.parse(text) : {}; } catch { return {}; }
  }

  function cached(url) {
    if (!cache.has(url)) {
      cache.set(url, getJSON(url).catch(e => { cache.delete(url); throw e; }));
    }
    return cache.get(url);
  }
  function invalidate(...prefixes) {
    for (const key of [...cache.keys()])
      if (prefixes.some(p => key.startsWith(p))) cache.delete(key);
  }

  const ls = path => getJSON('/api/ls' + U.encPath(path));

  // /api/fs<abs> — stream/play URL, and attachment download URL
  const fsUrl = path => '/api/fs' + U.encPath(path);
  const fsDownloadUrl = (path, name) =>
    '/api/fs' + U.encPath(path) + '?attachment=' + encodeURIComponent(name || '');

  async function zip({ baseDir, items, zipName, flatten = false }) {
    const r = await fetch('/api/fileops/zip', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ baseDir, items, zipName, flatten }),
    });
    if (!r.ok) throw new Error('zip → HTTP ' + r.status);
    return r.blob();
  }

  // multipart upload into a directory; field name = relative path (SPEC §3)
  async function uploadDir(dir, filePairs, onProgress) {
    let done = 0;
    for (const [rel, file] of filePairs) {
      const fd = new FormData();
      fd.append(rel, file, file.name);
      const r = await fetch('/api/fs' + U.encPath(dir), { method: 'POST', body: fd });
      if (!r.ok) throw new Error('upload ' + rel + ' → HTTP ' + r.status);
      onProgress && onProgress(++done, filePairs.length, rel);
    }
    invalidate('/api/ls');
    return true;
  }

  // raw single-file upload to a full path
  async function uploadRaw(absPath, file, onProgress) {
    const r = await fetch('/api/fs' + U.encPath(absPath), {
      method: 'POST',
      headers: { 'Content-Type': 'application/octet-stream' },
      body: file,
    });
    if (!r.ok) throw new Error('upload → HTTP ' + r.status);
    invalidate('/api/ls');
    return true;
  }

  return {
    info: () => cached('/api/info'),
    version: () => cached('/api/version'),
    ls,
    images: () => cached('/api/content/images'),
    videos: () => cached('/api/content/videos'),
    files: () => cached('/api/content/files'),
    albums: () => cached('/api/content/albums'),
    albumsMedias: ids => postJSON('/api/content/albumsMedias', { ids }),
    albumsByIds: ids => postJSON('/api/content/albums', { ids }),
    thumbUrl: id => '/api/content/thumb/' + encodeURIComponent(id),
    packages: () => cached('/api/packages/list'),
    iconUrl: pkg => '/api/packages/icon/' + encodeURIComponent(pkg),
    clipboardGet: () => getJSON('/api/clipboard'),
    clipboardPut: content => postJSON('/api/clipboard', { content }),
    mkdir: (baseDir, dir) => postJSON('/api/fileops/mkdir', { baseDir, dir }),
    del: (baseDir, items) => postJSON('/api/fileops/delete', { baseDir, items }),
    move: (baseDir, items, dst) => postJSON('/api/fileops/move', { baseDir, items, dst }),
    zip,
    uploadDir, uploadRaw,
    fsUrl, fsDownloadUrl,
    invalidate,
  };
})();
