#!/usr/bin/env python3
"""xferd mock server — stdlib-only simulation of the SPEC-3 HTTP API.

Serves:
  * the golden fixtures from ../spec/probes (adapted: media paths rewritten
    into a generated fakeroot, POST filters return ALL rows per SPEC 3.1),
  * a fake Android filesystem tree ("fakeroot") for /api/ls + /api/fs,
  * real playable media (mp3/mp4 via ffmpeg when present, WAV/dummy fallback),
  * generated deterministic thumbnails at /api/content/thumb/<id>,
  * the static SPA in ../ (web/) on http://0.0.0.0:4445 .

Run:  python3 mock/mock_server.py [port]
"""
import io
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import threading
import urllib.parse
import zipfile
import zlib
from email.parser import BytesParser
from email.policy import default as email_policy
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
WEBROOT = os.path.dirname(HERE)                     # .../xferd/web
PROBES = os.path.join(os.path.dirname(WEBROOT), "spec", "probes")
FAKEROOT = os.path.join(HERE, "fakeroot")
INT_ROOT = "/storage/emulated/0"
PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 4445

_lock = threading.Lock()
_clipboard = {"content": "Hello from the xferd mock clipboard\nsecond line — edit me and press Send."}


# --------------------------------------------------------------------------
# helpers
# --------------------------------------------------------------------------
def load_fixture(name):
    with open(os.path.join(PROBES, name), "rb") as f:
        return json.loads(f.read().decode("utf-8"))


def load_fixture_bytes(name):
    with open(os.path.join(PROBES, name), "rb") as f:
        return f.read()


def png_bytes(w, h, rgb, stripes=True):
    """Deterministic solid/striped RGB PNG built from scratch (zlib+struct)."""
    row_solid = bytes(rgb) * w
    row_dark = bytes(max(0, c - 60) for c in rgb) * w
    raw = b""
    for y in range(h):
        raw += b"\x00" + (row_solid if (not stripes or y % 20 < 12) else row_dark)

    def chunk(tag, data):
        c = struct.pack(">I", len(data)) + tag + data
        return c + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)
    body = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr)
            + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))
    return body


def id_rgb(media_id):
    h = zlib.crc32(str(media_id).encode()) & 0xFFFFFFFF
    return ((h >> 16) & 0xFF, (h >> 8) & 0xFF, (h & 0xFF))


# --------------------------------------------------------------------------
# fakeroot construction (idempotent)
# --------------------------------------------------------------------------
MEDIA_POOL = []      # list of (relname, mime) under Music/Mock
VIDEO_POOL = []      # list of (relname, mime) under Movies/Mock


def _ff(cmd):
    """Run ffmpeg quietly; return True on success."""
    try:
        r = subprocess.run(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                           timeout=20, stdin=subprocess.DEVNULL)
        return r.returncode == 0
    except Exception:
        return False


def wav_bytes(seconds=1.5, freq=440.0, rate=8000):
    frames = bytearray()
    import math
    n = int(seconds * rate)
    for i in range(n):
        env = min(1.0, i / 200.0, (n - i) / 200.0)
        v = int(11000 * env * math.sin(2 * math.pi * freq * i / rate))
        frames += struct.pack("<h", v)
    hdr = b"RIFF" + struct.pack("<I", 36 + len(frames)) + b"WAVEfmt " + \
        struct.pack("<IHHIIHH", 16, 1, 1, rate, rate * 2, 2, 16) + \
        b"data" + struct.pack("<I", len(frames))
    return hdr + bytes(frames)


def _merge_dir(src, dst):
    """Merge directory src into existing directory dst (file collisions: src wins)."""
    for name in os.listdir(src):
        s, d = os.path.join(src, name), os.path.join(dst, name)
        if os.path.isdir(s) and os.path.isdir(d):
            _merge_dir(s, d)
        elif os.path.isdir(s):
            shutil.move(s, d)
        else:
            os.replace(s, d)


def build_fakeroot():
    global MEDIA_POOL, VIDEO_POOL
    have_ff = shutil.which("ffmpeg")
    os.makedirs(FAKEROOT, exist_ok=True)

    # Preflight: remove 'zz-*' test artifacts from previous runs so every
    # server start is hermetic (selftest/browser tests use the zz- namespace).
    for dirpath, dirnames, filenames in os.walk(FAKEROOT, topdown=False):
        for n in list(dirnames) + list(filenames):
            if n.startswith("zz-") or n in ("selftest.zip", "alt.zip", "drop-test.txt",
                                            "zz-browser-test", "subup", "rawfile",
                                            "file-a.txt", "raw-upload.bin"):
                t = os.path.join(dirpath, n)
                try:
                    shutil.rmtree(t) if os.path.isdir(t) else os.remove(t)
                except OSError:
                    pass

    def p(*parts):
        return os.path.join(FAKEROOT, *parts)

    def write(path, data):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        if not os.path.exists(path):
            with open(path, "wb") as f:
                f.write(data)

    def cp_ffmpeg(dst, args):
        if os.path.exists(dst) and os.path.getsize(dst) > 100:
            return True
        if not have_ff:
            return False
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        return _ff(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y"] + args + [dst])

    # plain text / small files
    write(p("internal", "Download", "mock-note.txt"),
          b"xferd mock file\nThis file lives in the mock fakeroot and is served via /api/fs.\n")
    write(p("internal", "Download", "readme-mock.txt"),
          b"Mock server tree. Uploads land in Download/. Nothing here is real device data.\n")
    write(p("internal", "Download", "Invoices", "invoice-001.csv"),
          b"id,desc,amount\n1,flux capacitor,1.21\n2,hover board,88\n")
    write(p("internal", "Download", "Invoices", "invoice-002.csv"),
          b"id,desc,amount\n3,plutonium,1.5\n")
    write(p("internal", "Documents", "mock-notes.txt"),
          b"Shopping list: batteries, duct tape, ethernet cable.\n")
    write(p("internal", "Documents", "mock-list.csv"), b"a,b\n1,2\n3,4\n")
    write(p("root", "tmp", "xferd-probe.txt"), b"root probe\n")

    # tiny fake PDFs (valid minimal pdf so downloads sniff right)
    pdf = (b"%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\ntrailer<</Root 1 0 R>>\n%%EOF\n")
    write(p("internal", "Documents", "mock-sample.pdf"), pdf)
    write(p("internal", "Download", "mock-sample.pdf"), pdf)

    # camera photos: PNG bytes under .jpg names (browsers sniff; curl fine)
    write(p("internal", "DCIM", "Camera", "IMG_mock_sunset.jpg"),
          png_bytes(640, 480, (200, 120, 40)))
    write(p("internal", "DCIM", "Camera", "IMG_mock_night.jpg"),
          png_bytes(640, 480, (40, 60, 140)))
    write(p("internal", "Pictures", "mock-wallpaper.png"), png_bytes(800, 500, (30, 150, 90)))
    write(p("internal", "DCIM", "MIA", "mock_thumb.jpg"), png_bytes(320, 240, (140, 40, 140)))
    os.makedirs(p("internal", "DCIM", "Screenshots"), exist_ok=True)

    # audio pool: 4 mp3 tones (ffmpeg) else WAV fallback
    tones = [("Mock_Tone_A", 440.0), ("Mock_Tone_B", 554.4),
             ("Mock_Tone_C", 659.3), ("Mock_Tone_D", 330.0)]
    for i, (name, freq) in enumerate(tones):
        mp3 = p("internal", "Music", "Mock", name + ".mp3")
        ok = cp_ffmpeg(mp3, ["-f", "lavfi", "-i", f"sine=frequency={freq}:duration=2.5",
                             "-af", "afade=t=in:st=0:d=0.2,afade=t=out:st=2.1:d=0.4",
                             "-c:a", "libmp3lame", "-b:a", "32k"])
        if not ok:
            write(mp3[:-4] + ".wav", wav_bytes(2.0, freq))
            MEDIA_POOL.append((name + ".wav", "audio/wav"))
        else:
            MEDIA_POOL.append((name + ".mp3", "audio/mpeg"))

    # video pool: 3 tiny h264 mp4s (ffmpeg) else dummy bytes
    for src, name in [("testsrc=size=160:120:rate=12", "Mock_Clip_Alpha"),
                      ("testsrc2=size=160:120:rate=12", "Mock_Clip_Beta"),
                      ("smptebars=size=160:120:rate=12", "Mock_Clip_Gamma")]:
        dst = p("internal", "Movies", "Mock", name + ".mp4")
        ok = cp_ffmpeg(dst, ["-f", "lavfi", "-i", src + ":duration=3",
                             "-pix_fmt", "yuv420p", "-c:v", "libx264",
                             "-preset", "ultrafast", "-crf", "34", "-an"])
        if not ok:
            write(dst, b"\x00\x00\x00\x18ftypmp42\x00\x00\x00\x00mp42isom" + b"\x00" * 512)
        VIDEO_POOL.append((name + ".mp4", "video/mp4"))

    # fake APKs for the apps tab
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("AndroidManifest.xml", b"<manifest package='mock'/>")
        z.writestr("classes.dex", b"dex\n035\x00mock")
    apk = buf.getvalue()
    for pkg, _title in PKGS:
        write(p("data-app", pkg, "base.apk"), apk)


PKGS = [
    ("com.mock.gallery", "Mock Gallery"),
    ("com.mock.music", "Mock Music Player"),
    ("com.mock.camera", "Mock Camera"),
    ("com.mock.notes", "Sticky Notes"),
    ("org.mock.browser", "Lantern Browser"),
    ("com.sweech", "Sweech (legacy, installed)"),
]

_pkg_icons = {}


def pkg_icon(pkg):
    if pkg in _pkg_icons:
        return _pkg_icons[pkg]
    data = None
    if pkg == "com.sweech":
        try:  # golden fixture: observed PNG bytes of the launcher icon
            data = load_fixture_bytes("packages_icon_com.sweech.json")
        except Exception:
            data = None
    if data is None:
        data = png_bytes(128, 128, id_rgb(pkg))
    _pkg_icons[pkg] = data
    return data


# --------------------------------------------------------------------------
# fixture adaptation (once at startup)
# --------------------------------------------------------------------------
INFO = load_fixture("info.json")
IMAGES = load_fixture("content_images.json")
FILES = load_fixture("content_files.json")
ALBUMS = load_fixture("content_albums.json")
MEDias = load_fixture("content_albumsMedias_dummy_.json")

VIDEOS = {"content": []}
FS_ID_BY_PATH = {}


def adapt_fixtures():
    """Rewrite media paths onto the generated pool (runs after fakeroot build)."""
    # Materialize every content/files fixture path on disk so docs-tab
    # download/zip of selection have real bytes behind them.
    for f in FILES.get("content", []):
        real = fs_real(f.get("path", ""))
        if real and not os.path.exists(real):
            os.makedirs(os.path.dirname(real), exist_ok=True)
            with open(real, "wb") as fh:
                body = (f.get("content") or f.get("name") or "mock document\n").encode()
                if str(f.get("path", "")).endswith(".pdf"):
                    fh.write(b"%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\ntrailer<</Root 1 0 R>>\n%%EOF\n")
                else:
                    fh.write(body)
            try:
                os.utime(real, (f.get("mTime", 1700000000), f.get("mTime", 1700000000)))
            except OSError:
                pass

    # SPEC 3.1: POST filters return ALL rows; paths point at real mock media
    for i, t in enumerate(MEDias["content"]):
        rel, mime = MEDIA_POOL[i % len(MEDIA_POOL)]
        t["path"] = INT_ROOT + "/Music/Mock/" + rel
        t["mime"] = mime

    VIDEOS["content"] = []
    for i in range(12):
        rel, mime = VIDEO_POOL[i % len(VIDEO_POOL)]
        bucket = ["Camera", "Screenshots", "Archive"][i % 3]
        VIDEOS["content"].append({
            "id": 900000000 + i,
            "path": INT_ROOT + "/Movies/Mock/" + rel,
            "size": 120000 + 977 * i,
            "mime": mime,
            "mTime": 1700000000 + 86400 * i,
            "bucketId": str(700 + i % 3),
            "bucketName": bucket,
        })
    # map media paths (fixtures + pool) to ids so /api/fs can serve them
    FS_ID_BY_PATH.clear()
    FS_ID_BY_PATH.update({e["path"]: e["id"] for e in IMAGES["content"]})
    FS_ID_BY_PATH.update({e["path"]: e["id"] for e in VIDEOS["content"]})

_thumb_cache = {}


def thumb_bytes(media_id, w=240, h=180):
    key = (media_id, w, h)
    if key not in _thumb_cache:
        with _lock:
            _thumb_cache.setdefault(key, png_bytes(w, h, id_rgb(media_id)))
    return _thumb_cache[key]


# --------------------------------------------------------------------------
# filesystem mapping
# --------------------------------------------------------------------------
def fs_real(abs_path):
    """Map an absolute device path onto the fakeroot tree."""
    def mapped(sub, rel):
        return os.path.normpath(os.path.join(FAKEROOT, sub,
                                             os.path.relpath(abs_path, rel)))
    if abs_path == INT_ROOT or abs_path.startswith(INT_ROOT + "/"):
        return mapped("internal", INT_ROOT)
    if abs_path == "/data/app" or abs_path.startswith("/data/app/"):
        return mapped("data-app", "/data/app")
    if abs_path == "/":
        return os.path.join(FAKEROOT, "root")
    if abs_path.startswith("/storage/"):  # other mounts (sdcard)
        return mapped("storage", "/storage")
    return None


def safe_join(base, rel):
    """Join rel under base, rejecting traversal. Returns None if unsafe."""
    rel = urllib.parse.unquote(rel)
    parts = [s for s in rel.replace("\\", "/").split("/") if s not in ("", ".")]
    if any(s == ".." for s in parts):
        return None
    full = os.path.normpath(os.path.join(base, *parts))
    if not full.startswith(base + os.sep) and full != base:
        return None
    return full


def ls_device(abs_path):
    real = fs_real(abs_path)
    name = os.path.basename(abs_path.rstrip("/"))
    if abs_path == "/":
        name = ""
    node = {"name": name, "isDir": True, "size": 0,
            "mTime": 1640995200000, "isReadable": True, "isWritable": True,
            "content": []}
    if abs_path == "/":
        for label, target in (("storage", "/storage"), ("data", "/data"), ("tmp", None)):
            node["content"].append({"name": label, "isDir": True,
                                    "size": 0, "mTime": 1640995200000})
        return node
    if abs_path == "/storage":
        node["content"].append({"name": "emulated", "isDir": True, "size": 0,
                                "mTime": 1640995200000})
        return node
    if abs_path == "/data":
        node["content"].append({"name": "app", "isDir": True, "size": 0,
                                "mTime": 1640995200000})
        return node
    if real is None or not os.path.isdir(real):
        return node
    for entry in sorted(os.listdir(real)):
        fp = os.path.join(real, entry)
        st = os.stat(fp)
        node["content"].append({
            "name": entry, "isDir": os.path.isdir(fp),
            "size": 0 if os.path.isdir(fp) else st.st_size,
            "mTime": int(st.st_mtime * 1000),
        })
    return node


# --------------------------------------------------------------------------
# HTTP handler
# --------------------------------------------------------------------------
CTYPES = {
    ".html": "text/html; charset=utf-8", ".css": "text/css; charset=utf-8",
    ".js": "text/javascript; charset=utf-8", ".svg": "image/svg+xml",
    ".json": "application/json; charset=utf-8", ".png": "image/png",
    ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".gif": "image/gif",
    ".mp3": "audio/mpeg", ".wav": "audio/wav", ".ogg": "audio/ogg",
    ".m4a": "audio/mp4", ".mp4": "video/mp4", ".webm": "video/webm",
    ".pdf": "application/pdf", ".apk": "application/vnd.android.package-archive",
    ".txt": "text/plain; charset=utf-8", ".csv": "text/csv; charset=utf-8",
}
GZ_EXT = (".html", ".css", ".js", ".svg", ".json", ".txt", ".csv")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "xferd-mock/1.0"

    # ---- plumbing -------------------------------------------------------
    def log_message(self, format, *args):  # noqa: A002 (matches base signature)
        sys.stderr.write("[mock] %s\n" % (format % args))

    def _api_common(self, status, ctype="application/json; charset=utf-8",
                    extra=None):
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Connection", "close")
        self.send_header("Cache-Control", "no-store")
        self.close_connection = True
        for k, v in (extra or {}).items():
            self.send_header(k, v)

    def send_json(self, obj, status=200):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self._api_common(status)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def send_bytes(self, data, ctype, status=200, disposition=None):
        self._api_common(status, ctype)
        if disposition:
            self.send_header("Content-Disposition", disposition)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    def send_file(self, real, ctype, disposition=None):
        size = os.path.getsize(real)
        rng = self.headers.get("Range")
        start, end = 0, size - 1
        status = 200
        if rng:
            m = re.match(r"bytes=(\d*)-(\d*)$", rng)
            if m:
                if m.group(1):
                    start = int(m.group(1))
                    end = int(m.group(2)) if m.group(2) else size - 1
                else:
                    start = max(0, size - int(m.group(2)))
                if start > end or start >= size:
                    self.send_error(416)
                    return
                status = 206
        length = end - start + 1
        self._api_common(status, ctype, {"Accept-Ranges": "bytes"})
        if status == 206:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        if disposition:
            self.send_header("Content-Disposition", disposition)
        self.send_header("Content-Length", str(length))
        self.end_headers()
        if self.command == "HEAD":
            return
        with open(real, "rb") as f:
            f.seek(start)
            remaining = length
            while remaining > 0:
                chunk = f.read(min(65536, remaining))
                if not chunk:
                    break
                self.wfile.write(chunk)
                remaining -= len(chunk)

    def read_body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(n) if n else b""

    # ---- routes ----------------------------------------------------------
    def do_GET(self):
        self.handle_api_body("GET")

    def do_HEAD(self):
        self.handle_api_body("GET")

    def do_POST(self):
        self.handle_api_body("POST")

    def handle_api_body(self, method):
        raw = self.path
        path, _, query = raw.partition("?")
        q = urllib.parse.parse_qs(query, keep_blank_values=True)
        path = urllib.parse.unquote(path)
        try:
            if path.startswith("/api/"):
                self.route_api(method, path, q)
            else:
                self.route_static(path)
        except BrokenPipeError:
            pass
        except Exception as e:  # keep server alive, report as JSON
            try:
                self.send_json({"error": str(e)}, 500)
            except Exception:
                pass

    # ---- API -------------------------------------------------------------
    def route_api(self, method, path, q):
        if path == "/api/info":
            return self.send_json(INFO)
        if path == "/api/version":
            return self.send_json({"versionName": "1.0.0-mock", "versionCode": 1,
                                   "app": "xferd", "sdk": 36})
        if path == "/api/clipboard":
            if method == "POST":
                body = self.read_body()
                try:
                    data = json.loads(body.decode("utf-8") or "{}")
                except Exception:
                    return self.send_json({"error": "bad json"}, 400)
                _clipboard["content"] = str(data.get("content", ""))
                return self.send_json({"ok": True})
            return self.send_json(dict(_clipboard))
        if path == "/api/content/images":
            return self.send_json(IMAGES)
        if path == "/api/content/videos":
            return self.send_json(VIDEOS)
        if path == "/api/content/files":
            return self.send_json(FILES)
        if path == "/api/content/albums":
            if method == "POST":
                self.read_body()
                return self.send_json(ALBUMS)  # SPEC 3.1: all rows
            return self.send_json(ALBUMS)
        if path == "/api/content/albumsMedias":
            self.read_body()  # ids ignored on purpose (SPEC 3.1)
            return self.send_json(MEDias)
        if path in ("/api/content/imageThumbnails", "/api/content/videoThumbnails"):
            return self.send_json({"content": {}})
        if path.startswith("/api/content/thumb/"):
            media_id = path[len("/api/content/thumb/"):]
            return self.send_bytes(thumb_bytes(media_id), "image/png")
        if path == "/api/packages/list":
            content = [{"name": n, "title": t, "hasIcon": True,
                        "path": f"/data/app/{n}/base.apk"} for n, t in PKGS]
            return self.send_json({"content": content})
        if path.startswith("/api/packages/icon/"):
            pkg = path[len("/api/packages/icon/"):]
            known = {n for n, _ in PKGS}
            if pkg not in known:
                return self.send_json({"error": "no icon"}, 404)
            return self.send_bytes(pkg_icon(pkg), "image/png")
        if path.startswith("/api/ls"):
            abs_path = path[len("/api/ls"):]
            return self.send_json(ls_device(abs_path))
        if path.startswith("/api/fs"):
            abs_path = path[len("/api/fs"):]
            return self.route_fs(method, abs_path, q)
        if path.startswith("/api/fileops/"):
            return self.route_fileops(method, path)
        return self.send_json({"error": "unknown api route", "path": path}, 404)

    # ---- /api/fs ---------------------------------------------------------
    def route_fs(self, method, abs_path, q):
        if method == "POST":
            return self.route_fs_post(abs_path)
        disposition = None
        if "attachment" in q:
            att = q["attachment"][0]
            fname = att if att else os.path.basename(abs_path.rstrip("/"))
            enc = urllib.parse.quote(fname)
            disposition = f"attachment; filename*=UTF-8''{enc}"
        real = fs_real(abs_path)
        if real and os.path.isfile(real):
            ext = os.path.splitext(real)[1].lower()
            return self.send_file(real, CTYPES.get(ext, "application/octet-stream"),
                                  disposition)
        # media known from fixtures: serve generated bytes on the fly
        media_id = FS_ID_BY_PATH.get(abs_path)
        if media_id is not None:
            ext = os.path.splitext(abs_path)[1].lower()
            data = thumb_bytes(media_id, 800, 600) if ext in (
                ".png", ".jpg", ".jpeg", ".gif", ".webp") else None
            if data is None:
                pool = VIDEO_POOL[0] if ext in (".mp4", ".webm", ".mkv") else MEDIA_POOL[0]
                r = fs_real(INT_ROOT + "/" + ("Movies/Mock/" if ext == ".mp4"
                                              else "Music/Mock/") + pool[0])
                if r and os.path.isfile(r):
                    return self.send_file(r, CTYPES.get(ext, "application/octet-stream"),
                                          disposition)
                data = b"\x00" * 256
            return self.send_bytes(data, CTYPES.get(ext, "image/png"), 200, disposition)
        if real and os.path.isdir(real):
            return self.send_json({"error": "is a directory"}, 400)
        return self.send_json({"error": "not found", "path": abs_path}, 404)

    def route_fs_post(self, abs_path):
        real = fs_real(abs_path)
        if real is None:
            return self.send_json({"error": "path outside fakeroot"}, 400)
        ctype = self.headers.get("Content-Type", "")
        body = self.read_body()
        if ctype.startswith("multipart/form-data"):
            msg = BytesParser(policy=email_policy).parsebytes(
                ("Content-Type: " + ctype + "\r\n\r\n").encode() + body)
            saved = []
            for part in msg.iter_parts():
                rel = part.get_param("name", header="content-disposition")
                if not rel:
                    continue
                target = safe_join(real, rel)
                if target is None:
                    continue
                payload = part.get_payload(decode=True)
                if payload is None:
                    continue
                os.makedirs(os.path.dirname(target), exist_ok=True)
                with open(target, "wb") as f:
                    f.write(bytes(payload))
                saved.append(rel)
            return self.send_json({"ok": True, "saved": saved})
        # raw single-file upload to full path
        os.makedirs(os.path.dirname(real), exist_ok=True)
        with open(real, "wb") as f:
            f.write(body)
        return self.send_json({"ok": True, "path": abs_path})

    # ---- fileops ----------------------------------------------------------
    def route_fileops(self, method, path):
        if method != "POST":
            return self.send_json({"error": "POST required"}, 405)
        body = self.read_body()
        text = body.decode("utf-8", "replace")
        if text.startswith("json="):
            text = urllib.parse.unquote(text[5:])
        try:
            data = json.loads(text or "{}")
        except Exception:
            return self.send_json({"error": "bad json"}, 400)
        base = fs_real(data.get("baseDir", ""))
        if base is None:
            return self.send_json({"error": "bad baseDir"}, 400)
        items = data.get("items", [])
        if isinstance(items, str):
            items = [items]
        if path == "/api/fileops/mkdir":
            target = safe_join(base, data.get("dir", ""))
            if target is None:
                return self.send_json({"error": "bad dir"}, 400)
            os.makedirs(target, exist_ok=True)
            return self.send_json({"ok": True})
        if path == "/api/fileops/delete":
            removed = []
            for it in items:
                t = safe_join(base, it)
                if t and os.path.isdir(t):
                    shutil.rmtree(t, ignore_errors=True)
                elif t and os.path.isfile(t):
                    os.remove(t)
                removed.append(it)
            return self.send_json({"ok": True, "removed": removed})
        if path == "/api/fileops/move":
            dst = fs_real(data.get("dst", data.get("destDir", data.get("dstDir", ""))))
            if dst is None:
                return self.send_json({"error": "bad dst"}, 400)
            os.makedirs(dst, exist_ok=True)
            moved = []
            for it in items:
                src = safe_join(base, it)
                if not (src and os.path.exists(src)):
                    continue
                target = os.path.join(dst, os.path.basename(src))
                if src == target:
                    continue
                if os.path.isdir(src) and os.path.isdir(target):
                    _merge_dir(src, target)  # Android FileOps merge semantics
                    shutil.rmtree(src, ignore_errors=True)
                elif os.path.exists(target):
                    os.replace(src, target)
                else:
                    shutil.move(src, target)
                moved.append(it)
            return self.send_json({"ok": True, "moved": moved})
        if path == "/api/fileops/zip":
            zip_name = data.get("zipName") or "xferd-selection.zip"
            flat = bool(data.get("flatten", False))
            buf = io.BytesIO()
            with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
                for it in items:
                    src = safe_join(base, it)
                    if not src or not os.path.exists(src):
                        continue
                    if os.path.isfile(src):
                        z.write(src, os.path.basename(src) if flat else it)
                    else:
                        for root, _dirs, fns in os.walk(src):
                            for fn in fns:
                                fp = os.path.join(root, fn)
                                arc = os.path.relpath(fp, base)
                                if flat:
                                    arc = os.path.basename(fp)
                                z.write(fp, arc)
            return self.send_bytes(buf.getvalue(), "application/zip", 200,
                                   "attachment; filename*=UTF-8''" +
                                   urllib.parse.quote(zip_name))
        return self.send_json({"error": "unknown fileops route"}, 404)

    # ---- static ----------------------------------------------------------
    def route_static(self, path):
        target = safe_join(WEBROOT, path)
        if target is None:
            target = WEBROOT
        if os.path.isdir(target):
            target = os.path.join(target, "index.html")
        if not os.path.isfile(target):
            # SPA fallback: unknown non-API paths serve the index (SPEC §3)
            target = os.path.join(WEBROOT, "index.html")
            if not os.path.isfile(target):
                return self.send_error(404)
        ext = os.path.splitext(target)[1].lower()
        ctype = CTYPES.get(ext, "application/octet-stream")
        data = open(target, "rb").read()
        gz = "gzip" in (self.headers.get("Accept-Encoding") or "")
        headers = {"Vary": "Accept-Encoding"}
        if gz and ext in GZ_EXT:
            data = gzip_once(data)
            headers["Content-Encoding"] = "gzip"
        self._api_common(200, ctype, headers)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)


def gzip_once(data):
    buf = io.BytesIO()
    with gzip_GzipFileWrapper(buf, "wb", 9) as g:
        g.write(data)
    return buf.getvalue()


# gzip module import kept out of the top to avoid shadowing the 'gzip' name
import gzip as _gzip  # noqa: E402


def gzip_GzipFileWrapper(buf, mode, level):
    return _gzip.GzipFile(fileobj=buf, mode=mode, compresslevel=level, mtime=0)


def main():
    build_fakeroot()
    adapt_fixtures()
    mp3n = sum(1 for _, m in MEDIA_POOL if m == "audio/mpeg")
    print(f"xferd mock: webroot={WEBROOT} fakeroot={FAKEROOT} "
          f"(media pool: {mp3n}/{len(MEDIA_POOL)} mp3, {len(VIDEO_POOL)} mp4)")
    print(f"xferd mock: listening on http://0.0.0.0:{PORT}")
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()


if __name__ == "__main__":
    main()
