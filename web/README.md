# xferd web UI

An original, dependency-free single-page web UI for the [xferd](../SPEC.md)
Android LAN server (SPEC section 5). Vanilla HTML + CSS + JS — no frameworks,
no CDN, no build step. Works fully offline from a tablet (2560×1600
landscape) down to a phone.

## Quick start (mock server)

```sh
python3 mock/mock_server.py 4445     # stdlib only; regenerates mock/fakeroot/ on start
# open http://127.0.0.1:4445
bash mock/selftest.sh               # 61 API/static assertions (curl + python)
```

The mock serves every SPEC section 3 endpoint using the golden fixtures in
`../spec/probes/`, a generated fake Android filesystem (`mock/fakeroot/`),
real playable mp3/mp4 media (built with ffmpeg when available), on-the-fly
PNG thumbnails, multipart + raw uploads, range streaming, gzip, zip/move/
delete/mkdir, clipboard and packages. All API responses send
`Cache-Control: no-store` so a stale SPA can never get stuck.

Point the real app at it by opening `http://<device-ip>:4445/` — the UI is
identical; the mock just stands in for the Android NanoHTTPD server.

## Files

| file | role |
|---|---|
| `index.html` | app shell: top bar, 7 tabs, view container, status bar, hidden upload pickers |
| `app.js` | hash router, boot (GET /api/info), keyboard shortcuts, donation ticker |
| `views.js` | the 7 views + fullscreen viewer + upload/selection logic |
| `api.js` | fetch layer for every SPEC 3 route, small TTL cache |
| `util.js` | DOM builders, formatters, loading/empty/error states, dialogs, toasts, drag-drop helper |
| `style.css` | dark + light via `prefers-color-scheme`, CSS variables, system font stack, responsive grids |
| `icons/*.svg` | 23 hand-drawn line icons (currentColor via CSS mask) |
| `mock/mock_server.py` | the mock server + fakeroot builder |
| `mock/selftest.sh` | end-to-end assertions against a running mock |

## Tabs & controls

Hash routes are deep-linkable, e.g. `#/files/storage/emulated/0/Download`.

### Files (`#/files` → `#/files/<abs path>`)
- **Sidebar** — *Quick places* (from `/api/info` directories) and a lazy
  **device tree**: ▶ chevron expands a folder in place (`/api/ls`), click a
  name to navigate.
- **Breadcrumbs** — `storage › emulated › 0 › Download`; every segment is a link.
- **List rows** — checkbox, icon, name, size, mtime, per-row ⬇ (download with
  `?attachment=`). Click a folder row to open it; click a file row to open
  the fullscreen viewer/preview.
- **Toolbar** — `+ New folder` (mkdir dialog), `Files…` / `Folder…` upload
  pickers, `Refresh`.
- **Selection bar** (appears when ≥1 row is checked) — `N selected`,
  `Download` (one-by-one), `Zip` (client-side ZIP builder →
  `X-selection.zip`), `Move` (asks for a target dir, `/api/fileops/move`),
  `Delete` (confirm dialog, `/api/fileops/delete`), `Clear`.
  Header checkbox = select all.
- **Drag & drop** — drop files/folders anywhere; a full-screen overlay shows
  the target; uploads go to the current folder (folder drops preserve
  relative paths via the multipart field names).

### Images / Videos (`#/images` → `#/images/bucket/<id>`)
- Folder grid: one card per MediaStore bucket with a thumbnail cover
  (`/api/content/thumb/<id>`) and item counts.
- Open a folder: thumbnail tile grid. Click any tile → **fullscreen viewer**.

### Music (`#/music` → `#/music/album/<id>`)
- Album grid (album art from the album's first track, `/api/fs` of the
  folder cover when the mock/app provides one), artist + track counts.
- Open an album: track list, each row with an inline `<audio>` player
  streaming from `/api/fs/<url-encoded path>`, plus ⬇. Album playback is
  sequential (start one track, the rest pause).

### Documents (`#/docs`)
- Flat list of `/api/content/files` (PDFs etc.). Click → inline preview:
  PDFs in a `<iframe>`, text/plain fetched and shown, others fall back to
  download.

### Apps (`#/apps`)
- Grid of installed packages from `/api/packages/list` with icons from
  `/api/packages/icon/<pkg>`. Each card is an **APK download** link
  (`/api/fs<apkPath>?attachment=<name>.apk`).

### Clipboard (`#/clipboard`)
- Current device clipboard from `GET /api/clipboard` (text, image file,
  intent, app).
- Edit box + `Send to clipboard` (`POST /api/clipboard`) — round-trips.
- `Refresh`, and `Copy` to the browser clipboard when available.

### Fullscreen viewer (images, videos, files preview)
- **← / →** previous / next (also on-screen ‹ › buttons), **Esc** closes,
  counter `i / N`, filename, size. Videos get native `<video controls>`.
  `Download` and `Copy path` in the viewer bar.

## Status bar & ticker
- Left: `xferd <version> (id: …)` from `/api/info` (falls back to
  `/api/version` on old servers), and `premium: true/false` when present.
- Right: free/total bytes from `/api/storage` (shown in mock; real app
  exposes it via `GET /api/info` stats).
- Optional donation ticker: shows only when `/api/info` carries
  `donationAddress`; disabled entirely by the `Donations: off` toggle in the
  status bar (persisted in localStorage).

## Keyboard shortcuts
| key | action |
|---|---|
| `1`–`7` | switch tab |
| `←` / `→` / `Esc` | viewer navigation / close |
| `u` | upload files to current folder |

(Focused inputs and open dialogs are excluded.)

## Notes for the Android integration
- Every absolute path is URL-encoded segment-by-segment before it is
  appended to a route (`/api/fs/storage/emulated/0/Movies/Big%20Bang%201.mp4`).
- Uploads: `multipart/form-data` with the **field name = relative path**
  inside the target dir (folder drops keep structure); single-file raw POST
  with the full path as suffix is also wired.
- `<audio>`/`<video>`/`<iframe>` sources are plain `/api/fs` URLs, so the
  browser's own HTTP range requests drive seeking.
- Gzip + `Connection: close` are expected from the server (the client is
  agnostic); `Cache-Control: no-store` on API responses is recommended for
  the real server too (see SPEC 3.3 restart bug class).
