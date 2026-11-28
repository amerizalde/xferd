# xferd — Clean-Room Server Specification

Codename **xferd** (placeholder — final name TBD). A LAN file & media server for
Android: the device serves its media library and (optionally) its filesystem to
any browser on the local network. No cloud, no accounts, no analytics.

## 0. Provenance & clean-room rules (READ FIRST)

This project is a **clean-room reimplementation**. Its legal basis:

- The API contract below was derived from **observed HTTP behavior** (live probes
  in `spec/probes/*.json`, kept as golden fixtures) and functional testing.
  API behavior is factual data, not copyrightable expression.
- **Forbidden inputs for implementers:** the original app's APK, any decompiled
  source (`jadx-out/`, `apktool-out/`), the original web UI bundle
  (`site/index.html`), and any code from the legacy `com.andrew.sweech` tree
  (it was written against decompiled sources). Do not read, copy, or "port"
  from those. Write every line from this spec.
- All UI, icons, text, and web client must be **original**. The legacy Polymer
  UI is a legal contamination vector — do not look at it.
- Third-party deps must be F-Droid-compliant (Apache-2.0/MIT/BSD):
  NanoHTTPD (2.3.x), ZXing core (QR), nothing else. No GMS, no ads, no tracking.

## 1. Product

- Android app (Kotlin). Foreground service runs an embedded HTTP server on a
  configurable port (default **4445**).
- A browser on the LAN opens `http://<device-ip>:<port>` and gets a single-page
  app with: File Browser, Images, Videos, Music, Documents, Apps, Clipboard.
- Media streams in-browser (audio/video player), files download, uploads via
  drag-drop/picker.

## 2. App architecture

- `minSdk 26`, `targetSdk 35` (F-Droid/Play current requirement), Kotlin.
- Foreground service: notification shows server URL + stop action;
  `FOREGROUND_SERVICE_DATA_SYNC` type; `START_STICKY`; wake lock while running;
  stop server on Wi-Fi disconnect.
- Main screen (native): server URL (tap to copy), start/stop FAB, settings
  (port), share-URL button, **version line** and **donation line** (see §7).
- HTTP: NanoHTTPD 2.3.x embedded.
  NanoHTTPD 2.3.1 API pitfalls (verified by microprobe, 11/26):
  `addHeader` not `setHeader`; `setKeepAlive(false)` is a no-op — use
  `addHeader("Connection","close")`; body via `session.getHeaders()`
  content-length, do NOT close `session.getInputStream()` in a POST body reader
  (kills the socket before the response ships); `parseBody()` files-map values
  are temp-path strings.

## 3. HTTP API contract (golden fixtures in spec/probes/)

All JSON endpoints accept GET; `Content-Type: application/json; charset=utf-8`.
Path-SUFFIX routing (the absolute filesystem path is appended to the route,
NOT query params):

| Route | Method | Response |
|---|---|---|
| `/api/info` | GET | `{storagePaths:{root,internal,externals[]}}, {directories:{alarms,documents,downloads,movies,music,notifications,pictures,podcasts,ringtones,camera}}` each `{path,exists}`, `brand,model,sdk,premium:bool,hasSdCardWritePermission:bool` |
| `/api/ls<abs>` | GET | `{name,isDir,size,mTime,isReadable,isWritable,content:[{name,isDir,size,mTime}]}` (mTime in ms here; content-table mTime is seconds) |
| `/api/fs<abs>` | GET | file bytes; `?attachment` / `?attachment=name` for download disposition |
| `/api/fs<dir>` | POST | multipart upload, field name = relative path |
| `/api/fs<abs>` | POST | raw single-file upload to full path |
| `/api/content/images` | GET | `{content:[{id,path,size,mime,mTime,bucketId,bucketName}]}` |
| `/api/content/videos` | GET | same shape as images |
| `/api/content/files` | GET | `{content:[{id,path,size,mime,mTime,title,mediaType}]}` |
| `/api/content/albums` | GET | `{content:[{id,name,art:null,numSongs,artist}]}` |
| `/api/content/albums` | POST `{ids:[..]}` | albums matching ids |
| `/api/content/albumsMedias` | POST `{ids:[album ids]}` | `{content:[{id,path,size,mime,mTime,name,artistId,artist,albumId,album,duration,track,title,year}]}` |
| `/api/content/imageThumbnails` | GET | map of media id → thumbnail path (empty `{}` on Android 10+) |
| `/api/content/videoThumbnails` | GET | same |
| `/api/fileops/delete` | POST `{baseDir,items[]}` | |
| `/api/fileops/mkdir` | POST `{baseDir,dir}` | |
| `/api/fileops/move` | POST `{baseDir,items[],dst}` | |
| `/api/fileops/zip` | POST `{baseDir,items,zipName,flatten}` (body may be prefixed `json=`) | streamed zip, deflate level 9 |
| `/api/packages/list` | GET | `{content:[{name,title,hasIcon,path}` (installed APK paths) |
| `/api/packages/icon/<pkg>` | GET | PNG of launcher icon |
| `/api/clipboard` | GET | `{content:string}` |
| `/api/clipboard` | POST `{content:string}` | writes device clipboard |
| `/api/version` | GET | `{versionName,versionCode,app,sdk}` |

Behavioral notes (live-verified facts):

- Static serving: single-layer gzip only. Pre-compressed assets are
  decompressed and re-compressed per request (`Accept-Encoding`),
  `Vary: Accept-Encoding`; plain clients get plain bytes. Unknown non-API
  paths return the SPA index (client-side routing).
- Every `/api/*` response sends `Connection: close` (browser pools keep-alive
  sockets across server restarts → "works only after refresh" bug class).
- Thumbnails: on Android 10+ MediaStore thumbnail paths are private; serve
  `ContentResolver.loadThumbnail` bytes via a per-id endpoint
  `/api/content/thumb/<id>` instead (client uses it for the grid; the empty
  map response from the legacy endpoints is expected).

### 3.1 MediaStore filtering — device-verified platform behavior (appendix)

Observed on Samsung OneUI (live tests 11/26, SM-X710 / Android 16 and
SM-T505 / Android 13): queries with a provider-side `_id IN (...)` /
`album_id IN (...)` selection on the audio tables can return
**64-bit virtual bucket ids** on POST-scheduled cursors (e.g.
`1245063739966982989`) while GET-scheduled queries in the same process return
32-bit real ids; on affected builds every WHERE clause yields 0 rows.
Spec decision for this project: album/track POST endpoints return ALL rows
(the small-library UX assumption: album grid complete, detail shows all
tracks). Implement the id-filter as a **Kotlin-side filter after cursor
iteration** — never as provider selection. Re-verify on the SM-X710 target
device during bring-up; if provider filtering works there, restore POST
filtering.

## 4. Permissions

- `INTERNET`, `ACCESS_WIFI_STATE`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `WAKE_LOCK`.
- Media: `READ_MEDIA_AUDIO`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`
  (runtime-requested; chain: storage → media → notification → start).
- Full file browser: `MANAGE_EXTERNAL_STORAGE` (the "All files access" grant).
  Acceptable on F-Droid for file-transfer/file-manager apps with an in-app
  explanation screen (required by F-Droid review: show why + link to the
  system settings page). NOT acceptable on Google Play (restricted permission)
  — if Play is ever pursued, ship a SAF-only flavor (`ACTION_OPEN_DOCUMENT_TREE`,
  persist the tree URI, serve the picked subtree).
- Apps tab: `QUERY_ALL_PACKAGES` (F-Droid: explain in app description).

## 5. Web UI (must be original — do NOT look at the legacy Polymer client)

Functional requirements, SPA, hash/history routing per tab:

- **File Browser**: storage root summary (used/total), folder tree, download
  (single + zip of selection), upload (drag-drop + picker), mkdir/delete/move.
- **Images / Videos**: bucket (folder) grid → detail grid → fullscreen viewer
  with arrows (←/→, Esc), download button; thumbnails via `/api/content/thumb/<id>`.
- **Music**: album grid (album art + name + track count) → album detail
  (title/artist/track/duration, inline audio player, download).
- **Documents**: list + upload (+ zip selection).
- **Apps**: installed apps (icon, name) → download APK.
- **Clipboard**: show device clipboard, send text to device.
- Player/media URLs point at `/api/fs<abs-path>` (direct stream + attachment
  download).

## 6. Privacy

- LAN-only server; binds all interfaces, no port forwarding, no UPnP, no relay.
- No analytics, no accounts, no crash reporting.
- Only outbound call: donation stats (see §7), **opt-in** (default: on),
  documented: it reveals the client's IP to a public blockchain explorer.
- F-Droid requires a privacy-policy URL — host a static page (GitHub Pages)
  stating exactly the above.

## 7. Donations (no paywall — everything is free, forever)

- BTC address (BIP44 P2PKH, generated 11/27, seed held offline by the owner):
  `1Ha8NJwpzKn3dWnSvKYmK42wpcudrgGPjX`
- In-app "Donate" on the main screen: QR code (ZXing core) of the address +
  tap-to-copy.
- **Stats line next to the version** on the main screen:
  `Sweech-style version line: "xferd v1.0.0 (1) · Android 36 — ☕ 0.0000 BTC (0 tx)"`
  Data source: `GET https://mempool.space/api/address/<addr>` →
  `(chain_stats.funded_txo_sum - spent_txo_sum)/1e8` BTC balance + `tx_count`.
  Fetch on screen start / pull-to-refresh; render offline-cached value with a
  "stale" marker if the call fails. Setting toggle: "show donation stats"
  (privacy opt-out kills the outbound call).
- `premium` flag in `/api/info` = `donation_tx_count > 0 && < threshold` is
  NOT used. Keep `premium:false` fixed; the JSON key exists for client
  compatibility only. No feature gating on donations.
- Lightning LUD-19 / liquid optional later. Crypto stats = public chain data
  only; no server-side component.

## 8. Testing

- `spec/probes/*.json` = golden fixtures for response shapes.
- JVM harness pattern: run the Static/serving layer on a plain JVM
  (android stubs) to test gzip layering offline:
  `curl -H 'Accept-Encoding: gzip' … | gunzip` → `<!DOCTYPE` (exactly one layer).
- Live loop: wireless adb (pair once, keep connection), install → wake →
  start service → curl gauntlet on `http://<ip>:<port>` (info, ls, fs download,
  images/videos/albums/albumsMedias, clipboard GET/POST round-trip, zip,
  version).

## 9. Release (F-Droid first)

See `RELEASING-FDROID.md` (checklist, metadata, reproducible builds,
fdroiddata MR).
