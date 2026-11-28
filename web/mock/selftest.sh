#!/usr/bin/env bash
# xferd mock self-test — run against a live mock on http://127.0.0.1:4445.
# Usage: bash selftest.sh [base-url]
set -u
B="${1:-http://127.0.0.1:4445}"
T=$(mktemp -d)
pass=0; fail=0
ok()   { echo "PASS  $1"; pass=$((pass+1)); }
bad()  { echo "FAIL  $1 — $2"; fail=$((fail+1)); }
chk()  { # chk <label> <expected> <actual>
  [ "$2" = "$3" ] && ok "$1" || bad "$1" "expected [$2] got [$3]"; }
has()  { # has <label> <needle> <text>
  case "$3" in *"$2"*) ok "$1";; *) bad "$1" "no [$2] in: $(echo "$3" | head -c 200)";; esac; }

code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
body() { curl -s "$@"; }

echo "== xferd mock selftest against $B =="

# 1. static SPA
chk "GET / serves SPA index" "200" "$(code "$B/")"
has "GET / contains DOCTYPE" "<!DOCTYPE" "$(body "$B/")"
chk "GET /app.js" "200" "$(code "$B/app.js")"
chk "GET /style.css" "200" "$(code "$B/style.css")"
chk "GET /icons/folder.svg" "200" "$(code "$B/icons/folder.svg")"
chk "SPA fallback /some/unknown/route" "200" "$(code "$B/some/unknown/route")"
has "fallback serves index" "<!DOCTYPE" "$(body "$B/some/unknown/route")"

# 2. gzip layer (SPEC: single layer, Vary)
if curl -s -H 'Accept-Encoding: gzip' "$B/app.js" -o "$T/gz.bin" \
   && [ "$(head -c 2 "$T/gz.bin" | od -An -tx1 | tr -d " \n")" = "1f8b" ] && \
      [ "$(gunzip -c "$T/gz.bin" | head -c 9)" = "/* xferd " ] && \
      [ "$(gunzip -c "$T/gz.bin" | grep -c '<!DOCTYPE' || true)" = "0" ]; then
  ok "gzip single layer on app.js"
else
  bad "gzip single layer on app.js" "magic/decompress check failed"
fi
has "Vary: Accept-Encoding header" "Vary: Accept-Encoding" "$(curl -s -D- -o /dev/null "$B/style.css")"
chk "plain client gets plain bytes" "200" "$(code "$B/style.css")"

# 3. JSON API basics
chk "GET /api/info" "200" "$(code "$B/api/info")"
has "info has storagePaths" "storagePaths" "$(body "$B/api/info")"
has "info has directories" "directories" "$(body "$B/api/info")"
chk "GET /api/version" "200" "$(code "$B/api/version")"
has "version has versionName" "versionName" "$(body "$B/api/version")"
chk "unknown api 404" "404" "$(code "$B/api/nope")"
chk "Connection: close on api" "close" \
  "$(curl -s -D- -o /dev/null "$B/api/info" | tr -d '\r' | grep -i '^connection:' | tr -d '\r' | cut -d' ' -f2 | tr 'A-Z' 'a-z')"

# 4. content endpoints
chk "images content length = 1022" "1022" "$(body "$B/api/content/images" | jq '.content|length')"
chk "videos content length = 12" "12" "$(body "$B/api/content/videos" | jq '.content|length')"
chk "files content length = 55" "55" "$(body "$B/api/content/files" | jq '.content|length')"
chk "albums content length = 6" "6" "$(body "$B/api/content/albums" | jq '.content|length')"
chk "albums POST returns ALL rows (SPEC 3.1)" "6" \
  "$(curl -s -X POST -H 'Content-Type: application/json' -d '{"ids":[1229649969]}' "$B/api/content/albums" | jq '.content|length')"
chk "albumsMedias POST returns ALL rows" "38" \
  "$(curl -s -X POST -H 'Content-Type: application/json' -d '{"ids":[1229649969]}' "$B/api/content/albumsMedias" | jq '.content|length')"
chk "albumsMedias id present after POST" "1000000501" \
  "$(curl -s -X POST -H 'Content-Type: application/json' -d '{"ids":[1229649969]}' "$B/api/content/albumsMedias" | jq '.content[]|select(.title=="Gilmore_Voicemail")|.id' | head -1)"
chk "imageThumbnails empty map (Android10+)" "0" "$(body "$B/api/content/imageThumbnails" | jq '.content|length')"
if [ "$(body "$B/api/content/thumb/1000000025" | head -c 4 | od -An -tx1 | tr -d " \n")" = "89504e47" ]; then
  ok "thumb/<id> serves PNG bytes"
else
  bad "thumb/<id> serves PNG bytes" "no PNG magic"
fi

# 5. ls + fs (path-suffix routing, encoding)
chk "GET /api/ls<abs> 200" "200" "$(code "$B/api/ls/storage/emulated/0/Download")"
has "ls lists mock-note.txt" "mock-note.txt" "$(body "$B/api/ls/storage/emulated/0/Download")"
chk "GET /api/fs<abs> 200" "200" "$(code "$B/api/fs/storage/emulated/0/Download/mock-note.txt")"
has "fs serves file bytes" "xferd mock file" "$(body "$B/api/fs/storage/emulated/0/Download/mock-note.txt")"
has "fs ?attachment disposition" "attachment" \
  "$(curl -s -D- -o /dev/null "$B/api/fs/storage/emulated/0/Download/mock-note.txt?attachment" | tr -d '\r' | sed -n 's/^[Cc]ontent-[Dd]isposition: //p')"
has "fs ?attachment=name encodes name" "filename*=UTF-8''my%20note.txt" \
  "$(curl -s -D- -o /dev/null "$B/api/fs/storage/emulated/0/Download/mock-note.txt?attachment=my%20note.txt" | tr -d '\r' | grep -i content-disposition)"
has "fs percent-encoded path" "xferd mock file" \
  "$(body "$B/api/fs/storage/emulated/0/Download/mock-note%2Etxt")"
chk "fs 206 partial content" "206" "$(code -H 'Range: bytes=0-9' "$B/api/fs/storage/emulated/0/Music/Mock/Mock_Tone_A.mp3")"
chk "fs 404 missing file" "404" "$(code "$B/api/fs/storage/emulated/0/nope/none.bin")"
chk "fs fixture image served" "200" "$(code "$B/api/fs/storage/emulated/0/SdCardBackUp/Message/Screenshot_2015-09-18-13-02-32.png")"

# 6. uploads (multipart into dir + raw to abs path)
printf 'upload-multipart-test\n' > "$T/up.txt"
chk "multipart upload field=relpath" "200" \
  "$(code -X POST -F "subup/up.txt=@$T/up.txt" "$B/api/fs/storage/emulated/0/Download")"
has "uploaded file visible in ls" "subup" "$(body "$B/api/ls/storage/emulated/0/Download")"
has "uploaded content served via fs" "upload-multipart-test" \
  "$(body "$B/api/fs/storage/emulated/0/Download/subup/up.txt")"
printf 'raw-upload-test\n' > "$T/raw.bin"
chk "raw upload to abs path" "200" \
  "$(code -X POST --data-binary "@$T/raw.bin" -H 'Content-Type: application/octet-stream' "$B/api/fs/storage/emulated/0/Documents/raw-upload.bin")"
has "raw upload content round-trips" "raw-upload-test" "$(body "$B/api/fs/storage/emulated/0/Documents/raw-upload.bin")"

# 7. fileops: mkdir / zip / move / delete
chk "fileops/mkdir" "200" \
  "$(code -X POST -H 'Content-Type: application/json' -d '{"baseDir":"/storage/emulated/0/Download","dir":"zz-mocktest"}' "$B/api/fileops/mkdir")"
has "mkdir visible in ls" "zz-mocktest" "$(body "$B/api/ls/storage/emulated/0/Download")"
chk "fileops/zip (json body)" "200" \
  "$(code -X POST -H 'Content-Type: application/json' -d '{"baseDir":"/storage/emulated/0/Download","items":["mock-note.txt","Invoices"],"zipName":"selftest.zip","flatten":false}' "$B/api/fileops/zip")"
curl -s -X POST -H 'Content-Type: application/json' \
  -d '{"baseDir":"/storage/emulated/0/Download","items":["mock-note.txt","Invoices"],"zipName":"selftest.zip","flatten":false}' \
  "$B/api/fileops/zip" -o "$T/sel.zip"
if unzip -l "$T/sel.zip" 2>/dev/null | grep -q "Invoices/invoice-001.csv" && \
   unzip -l "$T/sel.zip" 2>/dev/null | grep -q "mock-note.txt"; then
  ok "zip contains selected file + dir entries"
else
  bad "zip contains selected file + dir entries" "$(unzip -l "$T/sel.zip" 2>&1 | tail -3)"
fi
chk "fileops/zip (json= prefixed body)" "200" \
  "$(code -X POST -H 'Content-Type: application/x-www-form-urlencoded' --data-urlencode 'json={"baseDir":"/storage/emulated/0/Download","items":["mock-note.txt"],"zipName":"alt.zip","flatten":true}' "$B/api/fileops/zip")"
curl -s -X POST -H 'Content-Type: application/json' \
  -d '{"baseDir":"/storage/emulated/0","items":["Documents/mock-sample.pdf"],"zipName":"root.zip","flatten":true}' \
  "$B/api/fileops/zip" -o "$T/root.zip"
if unzip -l "$T/root.zip" 2>/dev/null | grep -q "mock-sample.pdf"; then
  ok "zip with storage-root baseDir includes nested items"
else
  bad "zip with storage-root baseDir includes nested items" "$(unzip -l "$T/root.zip" 2>&1 | tail -3)"
fi
curl -s -X POST -H 'Content-Type: application/json' \
  -d '{"baseDir":"/storage/emulated/0","items":["Documents/mock-sample.pdf","Documents/mock-notes.txt"],"zipName":"docs.zip"}' \
  "$B/api/fileops/zip" -o "$T/docs.zip"
if unzip -l "$T/docs.zip" 2>/dev/null | grep -q "mock-notes.txt" && \
   unzip -l "$T/docs.zip" 2>/dev/null | grep -q "mock-sample.pdf"; then
  ok "docs zip of selection includes fixture-backed files"
else
  bad "docs zip of selection includes fixture-backed files" "$(unzip -l "$T/docs.zip" 2>&1 | tail -3)"
fi
chk "fileops/move" "200" \
  "$(code -X POST -H 'Content-Type: application/json' -d '{"baseDir":"/storage/emulated/0/Download","items":["zz-mocktest"],"dst":"/storage/emulated/0/Documents"}' "$B/api/fileops/move")"
has "moved dir visible at dst" "zz-mocktest" "$(body "$B/api/ls/storage/emulated/0/Documents")"
chk "fileops/delete" "200" \
  "$(code -X POST -H 'Content-Type: application/json' -d '{"baseDir":"/storage/emulated/0","items":["Download/zz-mocktest","Documents/zz-mocktest","Documents/raw-upload.bin","Download/subup"]}' "$B/api/fileops/delete")"
chk "delete removed dir (ls of dir 404 via fs)" "404" "$(code "$B/api/fs/storage/emulated/0/Documents/zz-mocktest/rawfile")"

# 8. clipboard round-trip
chk "clipboard GET" "200" "$(code "$B/api/clipboard")"
chk "clipboard POST" "200" \
  "$(code -X POST -H 'Content-Type: application/json' -d '{"content":"selftest-δ-123"}' "$B/api/clipboard")"
has "clipboard round-trip (unicode)" "selftest-δ-123" "$(body "$B/api/clipboard")"

# 9. packages
chk "packages/list" "200" "$(code "$B/api/packages/list")"
chk "packages list has entries" "6" "$(body "$B/api/packages/list" | jq '.content|length')"
if [ "$(body "$B/api/packages/icon/com.mock.gallery" | head -c 4 | od -An -tx1 | tr -d " \n")" = "89504e47" ]; then
  ok "packages/icon PNG"
else
  bad "packages/icon PNG" "no PNG magic"
fi
chk "APK download via fs" "200" "$(code "$B/api/fs/data/app/com.mock.gallery/base.apk")"

# 10. python-urllib SPA smoke (node-free): every asset referenced by index.html loads
python3 - "$B" <<'PY'
import sys, urllib.request, re
base = sys.argv[1]
html = urllib.request.urlopen(base + "/").read().decode()
refs = re.findall(r'(?:href|src)="([^"]+)"', html)
bad = []
for r in refs:
    if r.startswith(("http", "#")):
        continue
    u = base + "/" + r.lstrip("/")
    try:
        code = urllib.request.urlopen(u).getcode()
    except Exception as e:
        code = str(e)
    if code != 200:
        bad.append(f"{r} -> {code}")
print("urllib SPA asset check:", "OK" if not bad else "FAILURES " + "; ".join(bad))
sys.exit(1 if bad else 0)
PY
[ $? -eq 0 ] && ok "urllib: all index.html assets 200" || bad "urllib: all index.html assets 200" "asset(s) missing"

# media endpoint reachable via urllib (audio player src)
python3 - "$B" <<'PY'
import sys, urllib.request, json
base = sys.argv[1]
tracks = json.load(urllib.request.urlopen(urllib.request.Request(
    base + "/api/content/albumsMedias", data=b'{"ids":[1229649969]}',
    headers={"Content-Type": "application/json"})))["content"]
t = tracks[0]
u = base + "/api/fs" + urllib.parse.quote(t["path"])
r = urllib.request.urlopen(u)
print("stream check:", r.getcode(), r.headers.get_content_type(), len(r.read()))
sys.exit(0 if r.getcode() == 200 else 1)
PY
[ $? -eq 0 ] && ok "urllib: track stream URL 200" || bad "urllib: track stream URL 200" "see stdout"

echo
echo "== selftest done: $pass passed, $fail failed =="
[ "$fail" -eq 0 ]
