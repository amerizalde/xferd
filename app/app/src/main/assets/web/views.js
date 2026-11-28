/* xferd web client — views for each tab. Renders into the #view element. */
'use strict';
const Views = (() => {
  const { el, icon, clear } = U;

  // ======================================================================
  // Files
  // ======================================================================
  const tree = { expanded: new Set(), children: new Map() }; // persist per session

  async function files(box, path) {
    const info = await API.info().catch(() => null);
    const rootPath = (info && info.storagePaths && info.storagePaths.internal &&
                      info.storagePaths.internal.path) || '/storage/emulated/0';
    if (!path) path = rootPath;

    const state = { path, sel: new Set(), data: null };

    const treeEl = el('div', { cls: 'tree' });
    const crumbs = el('div', { cls: 'crumbs' });
    const toolbar = el('div', { cls: 'toolbar' });
    const list = el('div', { cls: 'list' });
    const browser = el('section', { cls: 'browser' }, [crumbs, toolbar, list]);
    const wrap = el('div', { cls: 'files-wrap' }, [treeEl, browser]);
    clear(box).appendChild(wrap);

    // ---- upload plumbing (picker + drag-drop) ----
    const pickerF = document.getElementById('picker-files');
    const pickerD = document.getElementById('picker-folder');
    const doUpload = files_ => {
      const pairs = [...files_].map(f => [f.webkitRelativePath || f.name, f]);
      if (!pairs.length) return;
      const t = `Uploading ${pairs.length} file(s) to ${state.path}`;
      U.toast(t, 'info', 2000);
      API.uploadDir(state.path, pairs, (done, total) => {
        if (done === total) { U.toast(`Uploaded ${total} file(s)`, 'ok'); renderList(); }
      }).catch(e => U.toast(e.message, 'err', 6000));
    };
    pickerF.onchange = () => { doUpload(pickerF.files); pickerF.value = ''; };
    pickerD.onchange = () => { doUpload(pickerD.files); pickerD.value = ''; };

    const dropzone = el('div', { cls: 'dropzone' }, [
      icon('upload', 'big'), el('div', { text: 'Drop files to upload here' })]);
    browser.appendChild(dropzone);
    let dragDepth = 0;
    browser.addEventListener('dragenter', e => {
      if (!e.dataTransfer.types.includes('Files')) return;
      e.preventDefault(); dragDepth++; dropzone.classList.add('show');
    });
    browser.addEventListener('dragover', e => { if (dropzone.classList.contains('show')) e.preventDefault(); });
    browser.addEventListener('dragleave', () => {
      if (--dragDepth <= 0) { dragDepth = 0; dropzone.classList.remove('show'); }
    });
    browser.addEventListener('drop', e => {
      if (!e.dataTransfer.files.length) return;
      e.preventDefault(); dragDepth = 0; dropzone.classList.remove('show');
      doUpload(e.dataTransfer.files);
    });

    // ---- toolbar ----
    const btn = (ico, label, fn, cls) =>
      el('button', { cls: 'btn sm' + (cls ? ' ' + cls : ''), on: { click: fn } },
         [icon(ico), el('span', { text: label })]);
    const selBar = el('div', { cls: 'selbar' });
    function renderSel() {
      clear(selBar);
      if (!state.sel.size) { selBar.classList.remove('show'); return; }
      selBar.classList.add('show');
      const items = [...state.sel];
      const n = items.length;
      selBar.appendChild(el('span', { cls: 'sel-count', text: `${n} selected` }));
      selBar.appendChild(btn('download', 'Download', async () => {
        if (items.length === 1) navDownload(joinPath(state.path, items[0]), items[0]);
        else await zipSel(items);
      }));
      selBar.appendChild(btn('zip', 'Zip', () => zipSel(items)));
      selBar.appendChild(btn('move', 'Move', async () => {
        const dst = await U.promptBox('Move selection', 'Destination folder', state.path, 'Move');
        if (!dst) return;
        await API.move(state.path, items, dst);
        U.toast(`Moved ${n} item(s) to ${dst}`, 'ok'); renderList();
      }));
      selBar.appendChild(btn('trash', 'Delete', async () => {
        if (!await U.confirmBox('Delete items',
              `Delete ${n} item(s) in ${state.path}? This cannot be undone.`)) return;
        await API.del(state.path, items);
        U.toast(`Deleted ${n} item(s)`, 'ok'); state.sel.clear(); renderList();
      }, 'danger'));
    }
    async function zipSel(items) {
      U.toast('Building zip…', 'info');
      const blob = await API.zip({
        baseDir: state.path, items,
        zipName: (leaf(state.path) || 'xferd') + '-selection.zip',
      }).catch(e => { U.toast(e.message, 'err'); throw e; });
      U.saveBlob(blob, (leaf(state.path) || 'xferd') + '-selection.zip');
      U.toast('Zip ready', 'ok');
    }
    toolbar.appendChild(el('div', { cls: 'toolrow' }, [
      btn('plus', 'New folder', async () => {
        const name = await U.promptBox('New folder', 'Folder name', '', 'Create');
        if (!name) return;
        await API.mkdir(state.path, name);
        U.toast('Folder created', 'ok'); renderList();
      }),
      btn('upload', 'Files', () => pickerF.click()),
      btn('folder', 'Folder', () => pickerD.click()),
      btn('refresh', 'Refresh', () => renderList()),
    ]));
    toolbar.appendChild(selBar);

    // ---- listing ----
    function renderCrumbs() {
      clear(crumbs);
      crumbs.appendChild(el('button', { cls: 'crumb crumb-home', on: { click: () => go(rootPath) } },
        [icon('home')]));
      const segs = state.path.split('/').filter(Boolean);
      let acc = '';
      segs.forEach((s, i) => {
        acc += '/' + s;
        const target = acc;
        crumbs.appendChild(icon('chevron-right', 'crumb-sep'));
        crumbs.appendChild(el('button', { cls: 'crumb' + (i === segs.length - 1 ? ' crumb-cur' : ''),
          text: s, on: { click: () => go(target) } }));
      });
    }

    async function renderList() {
      renderCrumbs();
      state.sel.clear(); renderSel();
      U.loading(list, 'list');
      let data;
      try { data = await API.ls(state.path); }
      catch (e) { U.error(list, e.message, renderList); return; }
      state.data = data;
      const entries = (data.content || []).slice()
        .sort((a, b) => (b.isDir - a.isDir) || a.name.localeCompare(b.name));
      clear(list);
      if (!entries.length) {
        U.empty(list, 'This folder is empty',
                'Drag files onto this pane, or use the Upload buttons.');
        return;
      }
      list.appendChild(el('div', { cls: 'row row-head' }, [
        headCheck(), el('span', { cls: 'c-name', text: 'Name' }),
        el('span', { cls: 'c-size', text: 'Size' }),
        el('span', { cls: 'c-date', text: 'Modified' }),
        el('span', { cls: 'c-act', text: '' }),
      ]));
      for (const it of entries) list.appendChild(rowFor(it));
    }

    function headCheck() {
      const all = el('input', { cls: 'chk', attrs: { type: 'checkbox', 'aria-label': 'Select all' } });
      all.addEventListener('change', () => {
        state.sel.clear();
        if (all.checked) for (const it of state.data.content) state.sel.add(it.name);
        list.querySelectorAll('input.chk').forEach(c => { c.checked = all.checked; });
        renderSel();
      });
      return all;
    }

    function rowFor(it) {
      const childPath = joinPath(state.path, it.name);
      const chk = el('input', { cls: 'chk', attrs: { type: 'checkbox', 'aria-label': 'Select ' + it.name } });
      chk.checked = state.sel.has(it.name);
      chk.addEventListener('change', () => {
        chk.checked ? state.sel.add(it.name) : state.sel.delete(it.name);
        renderSel();
      });
      const nameCell = el('span', { cls: 'c-name' }, [
        icon(it.isDir ? 'folder' : 'document', 'row-ic'),
        el('span', { cls: 'row-name', text: it.name }),
      ]);
      const open = () => go(childPath);
      nameCell.addEventListener('click', it.isDir ? open : () => navDownload(childPath, it.name));
      const row = el('div', { cls: 'row' + (it.isDir ? ' row-dir' : '') }, [
        chk, nameCell,
        el('span', { cls: 'c-size', text: it.isDir ? '' : U.fmtBytes(it.size) }),
        el('span', { cls: 'c-date', text: U.fmtDate(it.mTime) }),
        el('span', { cls: 'c-act' }, [
          el('button', { cls: 'icon-btn', title: 'Download', on: { click: () => navDownload(childPath, it.name) } },
             [icon('download')]),
        ]),
      ]);
      return row;
    }

    function go(p) { location.hash = '#/files' + U.encPath(p); }
    function navDownload(p, name) { location.href = API.fsDownloadUrl(p, name); }

    // ---- sidebar tree ----
    const roots = [];
    roots.push({ path: '/', label: 'Device root' });
    if (info && info.storagePaths) {
      const sp = info.storagePaths;
      if (sp.internal) roots.push({ path: sp.internal.path, label: 'Internal storage' });
      (sp.externals || []).forEach((s, i) =>
        roots.push({ path: s.path, label: s.name || ('SD card ' + (i + 1)) }));
    }
    if (info && info.directories) {
      const qs = el('div', { cls: 'tree tree-quick' });
      qs.appendChild(el('div', { cls: 'tree-cap', text: 'Quick places' }));
      for (const k in info.directories) {
        const d = info.directories[k];
        if (!d.exists) continue;
        qs.appendChild(el('button', { cls: 'tree-row', on: { click: () => go(d.path) } },
          [el('span', { cls: 'tw-spacer' }), icon('folder', 'tree-ic'),
           el('span', { cls: 'tree-label', text: k })]));
      }
      treeEl.appendChild(qs);
    }
    const rWrap = el('div', { cls: 'tree tree-roots' });
    treeEl.appendChild(rWrap);

    function treeNode(p, label, depth, parent) {
      const kids = el('div', { cls: 'tree-kids' });
      const chevron = el('span', { cls: 'tw' + (tree.expanded.has(p) ? ' open' : '') },
        [icon('chevron-down')]);
      const row = el('button', {
        cls: 'tree-row' + (p === state.path ? ' tree-cur' : ''),
        attrs: { style: `--indent:${depth}` },
        on: { click: () => go(p) },
      }, [chevron, icon('folder', 'tree-ic'), el('span', { cls: 'tree-label', text: label })]);
      chevron.addEventListener('click', e => {
        e.stopPropagation();
        tree.expanded.has(p) ? tree.expanded.delete(p) : tree.expanded.add(p);
        chevron.classList.toggle('open', tree.expanded.has(p));
        renderKids(p, kids, depth + 1);
      });
      parent.appendChild(el('div', { cls: 'tree-node' }, [row, kids]));
      if (tree.expanded.has(p)) renderKids(p, kids, depth + 1);
      return kids;
    }

    function renderKids(p, kids, depth) {
      clear(kids);
      const dirs = tree.children.get(p);
      if (!dirs) {
        U.toast('Loading tree…', 'info', 800);
        return API.ls(p).then(data => {
          tree.children.set(p, (data.content || []).filter(x => x.isDir));
          renderKids(p, kids, depth);
        }).catch(() => tree.children.set(p, []));
      }
      dirs.forEach(d => treeNode(joinPath(p, d.name), d.name, depth, kids));
    }

    roots.forEach(r => treeNode(r.path, r.label, 0, rWrap));

    await renderList();
  }

  // ======================================================================
  // Fullscreen viewer (images/videos)
  // ======================================================================
  const Viewer = (() => {
    let overlay = null, keyHandler = null;

    function open(items, index, kind) {
      close();
      const state = { i: index };
      const title = el('div', { cls: 'vw-title' });
      const counter = el('div', { cls: 'vw-count' });
      const dl = el('a', { cls: 'btn sm', attrs: { download: '' } }, [icon('download'), el('span', { text: 'Download' })]);
      const stage = el('div', { cls: 'vw-stage' });
      const prev = el('button', { cls: 'vw-nav vw-prev' }, [icon('chevron-left')]);
      const next = el('button', { cls: 'vw-nav vw-next' }, [icon('chevron-right')]);
      const closeBtn = el('button', { cls: 'icon-btn vw-close' }, [icon('x')]);
      overlay = el('div', { cls: 'viewer' }, [
        el('div', { cls: 'vw-bar' }, [title, counter, dl, closeBtn]),
        stage, prev, next,
      ]);
      document.getElementById('overlays').appendChild(overlay);
      document.body.classList.add('no-scroll');

      function render() {
        const it = items[state.i];
        clear(stage);
        title.textContent = it.name || leaf(it.path);
        counter.textContent = `${state.i + 1} / ${items.length}`;
        dl.href = API.fsDownloadUrl(it.path, leaf(it.path));
        dl.setAttribute('download', leaf(it.path));
        const url = API.fsUrl(it.path);
        const video = (it.mime || leaf(it.path)).startsWith('video');
        if (video) {
          stage.appendChild(el('video', { cls: 'vw-media', attrs: { controls: '', autoplay: '', src: url } }));
        } else {
          const box = el('div', { cls: 'vw-imgbox' }, [el('div', { cls: 'spin' })]);
          const img = el('img', { cls: 'vw-media', attrs: { alt: leaf(it.path) } });
          img.onload = () => box.querySelector('.spin')?.remove();
          img.onerror = () => {
            clear(box);
            box.appendChild(el('div', { cls: 'vw-err', text: 'Preview unavailable from server' }));
          };
          box.appendChild(img);
          img.src = url;
          stage.appendChild(box);
          [state.i - 1, state.i + 1].forEach(j => {
            if (j >= 0 && j < items.length) { const p = new Image(); p.src = API.fsUrl(items[j].path); }
          });
        }
      }
      function step(d) {
        state.i = Math.min(items.length - 1, Math.max(0, state.i + d));
        render();
      }
      prev.onclick = () => step(-1);
      next.onclick = () => step(1);
      closeBtn.onclick = close;
      keyHandler = e => {
        if (e.key === 'Escape') { close(); e.preventDefault(); }
        else if (e.key === 'ArrowLeft') { step(-1); e.preventDefault(); }
        else if (e.key === 'ArrowRight') { step(1); e.preventDefault(); }
      };
      document.addEventListener('keydown', keyHandler);
      render();
      overlay.focus?.();
    }

    function close() {
      if (!overlay) return;
      overlay.querySelectorAll('video,audio').forEach(m => m.pause());
      overlay.remove(); overlay = null;
      document.body.classList.remove('no-scroll');
      if (keyHandler) document.removeEventListener('keydown', keyHandler);
      keyHandler = null;
    }
    return { open, close, isOpen: () => !!overlay };
  })();

  // ======================================================================
  // Media (images / videos): bucket grid -> tile grid -> viewer
  // ======================================================================
  async function media(box, kind, bucketId) {
    const listApi = kind === 'videos' ? API.videos : API.images;
    U.loading(box);
    let data;
    try { data = await listApi(); }
    catch (e) { U.error(box, e.message, () => media(box, kind, bucketId)); return; }
    const items = data.content || [];
    const label = kind === 'videos' ? 'video' : 'image';

    if (!bucketId) {
      const groups = new Map();
      for (const it of items) {
        const key = String(it.bucketId ?? '');
        if (!groups.has(key)) groups.set(key, { id: key, name: it.bucketName || '(unsorted)', items: [] });
        groups.get(key).items.push(it);
      }
      const grid = el('div', { cls: 'grid cards' });
      const gs = [...groups.values()].sort((a, b) => a.name.localeCompare(b.name));
      if (!gs.length) return U.empty(box, `No ${label}s found on this device`);
      for (const g of gs) {
        const cover = el('img', { cls: 'card-cover', attrs: { src: API.thumbUrl(g.items[0].id), loading: 'lazy', alt: '' } });
        cover.onerror = () => cover.remove();
        grid.appendChild(el('button', {
          cls: 'card bucket-card',
          on: { click: () => { location.hash = `#/${kind}/bucket/${encodeURIComponent(g.id)}`; } },
        }, [
          el('div', { cls: 'card-imgbox' }, [cover, icon(kind === 'videos' ? 'video' : 'image', 'card-ph')]),
          el('div', { cls: 'card-title', text: g.name }),
          el('div', { cls: 'card-sub', text: `${g.items.length} ${label}${g.items.length === 1 ? '' : 's'}` }),
        ]));
      }
      const head = headBar(`${label[0].toUpperCase()}${label.slice(1)}s — folders`,
        `${items.length} ${label}s in ${gs.length} folders`);
      return clear(box).append(head, grid) && undefined;
    }

    const mine = items.filter(it => String(it.bucketId ?? '') === String(bucketId));
    const name = (mine[0] && mine[0].bucketName) || bucketId;
    const grid = el('div', { cls: 'grid thumbs' });
    mine.forEach((it, i) => {
      const t = el('img', { cls: 'thumb', attrs: { src: API.thumbUrl(it.id), loading: 'lazy', alt: '' } });
      t.onerror = () => { t.classList.add('thumb-broken'); };
      const tile = el('button', { cls: 'tile', title: leaf(it.path) }, [
        el('div', { cls: 'tile-imgbox' }, [t, icon(kind, 'tile-ph')]),
        el('div', { cls: 'tile-name', text: leaf(it.path) }),
        el('div', { cls: 'tile-size', text: U.fmtBytes(it.size) }),
      ]);
      tile.addEventListener('click', () => Viewer.open(mine, i, kind));
      grid.appendChild(tile);
    });
    const head = headBar(name, `${mine.length} ${label}s`, `#/${kind}`);
    if (!mine.length) return U.empty(box, `Nothing in this folder`);
    return clear(box).append(head, grid) && undefined;
  }

  // ======================================================================
  // Music: album grid -> track list with inline audio players
  // ======================================================================
  async function music(box, albumId) {
    U.loading(box);
    let albums;
    try { albums = (await API.albums()).content || []; }
    catch (e) { U.error(box, e.message, () => music(box, albumId)); return; }

    if (!albumId) {
      const grid = el('div', { cls: 'grid cards album-cards' });
      if (!albums.length) return U.empty(box, 'No albums found on this device');
      for (const a of albums) {
        const art = el('img', { cls: 'card-cover', attrs: { src: API.thumbUrl(a.id), loading: 'lazy', alt: '' } });
        art.onerror = () => art.remove();
        grid.appendChild(el('button', {
          cls: 'card album-card',
          on: { click: () => { location.hash = `#/music/album/${encodeURIComponent(a.id)}`; } },
        }, [
          el('div', { cls: 'card-imgbox album-art' }, [art, icon('music', 'card-ph')]),
          el('div', { cls: 'card-title', text: a.name || '(untitled)' }),
          el('div', { cls: 'card-sub', text: `${a.artist || 'Unknown artist'} · ${a.numSongs ?? '?'} track${a.numSongs === 1 ? '' : 's'}` }),
        ]));
      }
      const head = headBar('Music — albums', `${albums.length} albums`);
      return clear(box).append(head, grid) && undefined;
    }

    const album = albums.find(a => String(a.id) === String(albumId)) ||
                  { id: albumId, name: 'Album', artist: '', numSongs: 0 };
    let tracks;
    try { tracks = (await API.albumsMedias([album.id])).content || []; }
    catch (e) { U.error(box, e.message, () => music(box, albumId)); return; }
    // SPEC 3.1: the server returns ALL rows; filter defensively on the client.
    const mine = tracks.filter(t => String(t.albumId) === String(album.id));
    const use = mine.length ? mine : tracks;
    use.sort((a, b) => (a.track || 0) - (b.track || 0) || a.title.localeCompare(b.title));

    const list = el('div', { cls: 'list tracks' });
    for (const t of use) {
      const audio = el('audio', { cls: 'track-audio', attrs: { controls: '', preload: 'none', src: API.fsUrl(t.path) } });
      U.manageAudio(audio);
      list.appendChild(el('div', { cls: 'row track-row' }, [
        el('span', { cls: 'track-n', text: String(t.track || '').padStart(2, '0') || '–' }),
        el('span', { cls: 'c-name' }, [
          el('span', { cls: 'row-name', text: t.title || t.name || leaf(t.path) }),
          el('span', { cls: 'row-sub', text: `${t.artist || 'Unknown artist'} · ${U.fmtBytes(t.size)}` }),
          audio,
        ]),
        el('span', { cls: 'c-size', text: U.fmtDur(t.duration) }),
        el('span', { cls: 'c-act' }, [
          el('a', { cls: 'icon-btn', title: 'Download', attrs: { href: API.fsDownloadUrl(t.path, leaf(t.path)), download: leaf(t.path) } },
             [icon('download')]),
        ]),
      ]));
    }
    const head = headBar(album.name, `${album.artist || 'Unknown artist'} · ${use.length} track${use.length === 1 ? '' : 's'}`, '#/music');
    if (!use.length) return U.empty(box, 'This album has no playable tracks');
    return clear(box).append(head, list) && undefined;
  }

  // ======================================================================
  // Documents
  // ======================================================================
  async function docs(box) {
    U.loading(box, 'list');
    let items, info;
    try {
      [items, info] = await Promise.all([API.files().then(d => d.content || []), API.info().catch(() => null)]);
    } catch (e) { U.error(box, e.message, () => docs(box)); return; }
    const dir = (info && info.directories && info.directories.documents && info.directories.documents.exists &&
                 info.directories.documents.path) ||
                (info && info.directories && info.directories.downloads && info.directories.downloads.path) ||
                '/storage/emulated/0/Download';
    const intRoot = (info && info.storagePaths && info.storagePaths.internal && info.storagePaths.internal.path) || '/storage/emulated/0';
    const sel = new Set();

    const grid = el('div', { cls: 'list' });
    const picker = document.getElementById('picker-files');
    const toolbar = el('div', { cls: 'toolbar' });
    const selBar = el('div', { cls: 'selbar' });

    const btn = (ico, label, fn, cls) =>
      el('button', { cls: 'btn sm' + (cls ? ' ' + cls : ''), on: { click: fn } },
         [icon(ico), el('span', { text: label })]);

    function renderSel() {
      clear(selBar);
      if (!sel.size) { selBar.classList.remove('show'); return; }
      selBar.classList.add('show');
      const names = [...sel];
      selBar.appendChild(el('span', { cls: 'sel-count', text: `${names.length} selected` }));
      selBar.appendChild(btn('zip', 'Zip selection', async () => {
        U.toast('Building zip…', 'info');
        const rels = names.map(n => relOf(intRoot, n));
        const blob = await API.zip({ baseDir: intRoot, items: rels, zipName: 'xferd-documents.zip' });
        U.saveBlob(blob, 'xferd-documents.zip');
        U.toast('Zip ready', 'ok');
      }));
    }

    toolbar.appendChild(el('div', { cls: 'toolrow' }, [
      btn('upload', 'Upload', () => picker.click()),
      btn('refresh', 'Refresh', () => { API.invalidate('/api/content/files'); docs(box); }),
    ]));
    toolbar.appendChild(selBar);
    toolbar.appendChild(el('div', { cls: 'hint', text: `Uploads go to ${dir}` }));

    picker.onchange = () => {
      const pairs = [...picker.files].map(f => [f.name, f]);
      picker.value = '';
      if (!pairs.length) return;
      API.uploadDir(dir, pairs).then(() => {
        U.toast(`Uploaded ${pairs.length} file(s)`, 'ok');
        API.invalidate('/api/content/files'); docs(box);
      }).catch(e => U.toast(e.message, 'err', 6000));
    };

    const head = headBar('Documents', `${items.length} files`);
    clear(box).append(head, toolbar, grid);
    if (!items.length) return U.empty(grid, 'No documents found') && undefined;

    grid.appendChild(el('div', { cls: 'row row-head' }, [
      el('span', { cls: 'c-name', text: 'Name' }), el('span', { cls: 'c-size', text: 'Size' }),
      el('span', { cls: 'c-date', text: 'Modified' }), el('span', { cls: 'c-act', text: '' }),
    ]));
    items.sort((a, b) => (a.title || '').localeCompare(b.title || ''));
    for (const it of items) {
      const name = leaf(it.path);
      const chk = el('input', { cls: 'chk', attrs: { type: 'checkbox', 'aria-label': 'Select ' + name } });
      chk.addEventListener('change', () => { chk.checked ? sel.add(it.path) : sel.delete(it.path); renderSel(); });
      grid.appendChild(el('div', { cls: 'row' }, [
        chk,
        el('span', { cls: 'c-name' }, [
          icon(docIcon(it.mime), 'row-ic'),
          el('span', { cls: 'row-name', text: it.title || name }),
          el('span', { cls: 'row-sub', text: it.path }),
        ]),
        el('span', { cls: 'c-size', text: U.fmtBytes(it.size) }),
        el('span', { cls: 'c-date', text: U.fmtDate(it.mTime) }),
        el('span', { cls: 'c-act' }, [
          el('a', { cls: 'icon-btn', title: 'Download', attrs: { href: API.fsDownloadUrl(it.path, name), download: name } },
             [icon('download')]),
        ]),
      ]));
    }
    return undefined;
  }

  // ======================================================================
  // Apps
  // ======================================================================
  async function apps(box) {
    U.loading(box);
    let items;
    try { items = (await API.packages()).content || []; }
    catch (e) { U.error(box, e.message, () => apps(box)); return; }
    const grid = el('div', { cls: 'grid cards app-cards' });
    if (!items.length) return U.empty(box, 'No installed packages visible') && undefined;
    for (const p of items) {
      const ic = el('img', { cls: 'app-ic', attrs: { src: API.iconUrl(p.name), alt: '', loading: 'lazy' } });
      ic.onerror = () => { ic.remove(); };
      const apkName = (p.title || p.name) + '.apk';
      grid.appendChild(el('div', { cls: 'card app-card' }, [
        el('div', { cls: 'app-icbox' }, [ic, icon('apps', 'card-ph')]),
        el('div', { cls: 'card-title', text: p.title || p.name }),
        el('div', { cls: 'card-sub', text: p.name }),
        el('a', { cls: 'btn sm', attrs: { href: API.fsDownloadUrl(p.path, apkName), download: apkName } },
           [icon('download'), el('span', { text: 'APK' })]),
      ]));
    }
    return clear(box).append(headBar('Apps', `${items.length} installed`), grid) && undefined;
  }

  // ======================================================================
  // Clipboard
  // ======================================================================
  async function clipboard(box) {
    U.loading(box, 'list');
    let data;
    try { data = await API.clipboardGet(); }
    catch (e) { U.error(box, e.message, () => clipboard(box)); return; }
    const ta = el('textarea', { cls: 'clip-area', attrs: { rows: '8', spellcheck: 'false', 'aria-label': 'Clipboard text' } });
    ta.value = data.content ?? '';
    const count = el('span', { cls: 'card-sub' });
    const upd = () => { count.textContent = `${ta.value.length} characters`; };
    ta.addEventListener('input', upd); upd();
    const card = el('div', { cls: 'panel' }, [
      el('div', { cls: 'panel-title' }, [icon('clipboard'), el('span', { text: 'Device clipboard' })]),
      ta,
      el('div', { cls: 'toolrow' }, [
        el('button', { cls: 'btn btn-primary', on: { click: async () => {
          await API.clipboardPut(ta.value);
          U.toast('Text sent to the device clipboard', 'ok');
        } } }, [icon('upload'), el('span', { text: 'Send to device' })]),
        el('button', { cls: 'btn', on: { click: () => clipboard(box) } }, [icon('refresh'), el('span', { text: 'Read from device' })]),
        count,
      ]),
    ]);
    return clear(box).append(headBar('Clipboard', 'Read / write the device clipboard'), card) && undefined;
  }

  // ======================================================================
  // shared bits
  // ======================================================================
  function headBar(title, sub, upHref) {
    const kids = [el('div', { cls: 'head-text' }, [
      el('div', { cls: 'head-title', text: title }),
      sub ? el('div', { cls: 'head-sub', text: sub }) : null,
    ])];
    if (upHref) kids.unshift(el('button', { cls: 'icon-btn', title: 'Up', on: { click: () => { location.hash = upHref; } } }, [icon('chevron-left')]));
    return el('div', { cls: 'view-head' }, kids);
  }

  function docIcon(mime) {
    if (!mime) return 'document';
    if (mime.startsWith('image/')) return 'image';
    if (mime.startsWith('video/')) return 'video';
    if (mime.startsWith('audio/')) return 'music';
    if (mime.includes('zip') || mime.includes('compressed')) return 'zip';
    return 'document';
  }

  const leaf = p => String(p).split('/').filter(Boolean).pop() || String(p);
  const joinPath = (dir, name) => (dir.endsWith('/') ? dir.slice(0, -1) : dir) + '/' + name;
  const relOf = (base, p) => p.startsWith(base + '/') ? p.slice(base.length + 1) : leaf(p);

  return { files, media, music, docs, apps, clipboard, Viewer };
})();
