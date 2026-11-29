package dev.xferd.server

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Method
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * All /api routes (SPEC §3). Path-suffix routing: the absolute filesystem
 * path is appended to the route (e.g. /api/ls/storage/emulated/0/DCIM).
 * Every response from this router gets Connection: close (SPEC §3).
 */
object Api {

    fun serve(ctx: Context, s: NanoHTTPD.IHTTPSession): Resp {
        val uri = s.uri ?: "/"
        val get = s.method == Method.GET
        val post = s.method == Method.POST
        return when {
            uri == "/api/version" && get -> version()
            uri == "/api/info" && get -> info(ctx)

            uri == "/api/ls" -> ls("/")
            uri.startsWith("/api/ls/") -> ls(uri.substring("/api/ls".length))

            uri == "/api/fs" -> jsonErr(Status.BAD_REQUEST, "path suffix required: /api/fs<abs-path>")
            uri.startsWith("/api/fs/") -> fs(ctx, s, uri.substring("/api/fs".length))

            uri == "/api/content/images" && get -> Media.images(ctx)
            uri == "/api/content/videos" && get -> Media.videos(ctx)
            uri == "/api/content/files" && get -> Media.files(ctx)
            uri == "/api/content/albums" && get -> Media.albums(ctx, null)
            uri == "/api/content/albums" && post -> Media.albums(ctx, bodyIds(s))
            uri == "/api/content/albumsMedias" && post -> Media.albumMedias(ctx, bodyIds(s))
            uri == "/api/content/albumsMedias" && get -> Media.albumMedias(ctx, null)
            uri == "/api/content/imageThumbnails" && get -> Media.thumbnailMap()
            uri == "/api/content/videoThumbnails" && get -> Media.thumbnailMap()
            uri.startsWith("/api/content/thumb/") -> Media.thumb(ctx, uri.substringAfterLast('/'))

            uri == "/api/fileops/delete" && post -> fileopsDelete(s)
            uri == "/api/fileops/mkdir" && post -> fileopsMkdir(s)
            uri == "/api/fileops/move" && post -> fileopsMove(s)
            uri == "/api/fileops/zip" && post -> fileopsZip(s)

            uri == "/api/packages/list" && get -> packagesList(ctx)
            uri.startsWith("/api/packages/icon/") && get -> packagesIcon(ctx, uri.substring("/api/packages/icon/".length))

            uri == "/api/clipboard" && get -> clipboardGet(ctx)
            uri == "/api/clipboard" && post -> clipboardPost(ctx, s)

            uri.startsWith("/api/") -> jsonErr(Status.NOT_FOUND, "no route: $uri")
            else -> jsonErr(Status.NOT_FOUND, "no route: $uri")
        }.api()
    }

    private fun bodyIds(s: NanoHTTPD.IHTTPSession): List<Long>? {
        val arr = jsonBody(s)?.optJSONArray("ids") ?: return null
        return (0 until arr.length()).mapNotNull { i ->
            // MediaStore ids are 64-bit hashes; Android's org.json optLong
            // coerces numeric strings through Double (loses precision > 2^53).
            // Parse strings exactly as Long.
            when (val v = arr.opt(i)) {
                is Number -> v.toLong()
                is String -> v.trim().toLongOrNull()
                else -> null
            }
        }
    }

    // ---------------------------------------------------------------- version

    private fun version(): Resp = jsonOk(Status.OK, JSONObject()
        .put("versionName", BuildConfig.VERSION_NAME)
        .put("versionCode", BuildConfig.VERSION_CODE)
        .put("app", "xferd")
        .put("sdk", Build.VERSION.SDK_INT))

    // ------------------------------------------------------------------- info

    private fun storageNode(name: String?, f: File): JSONObject = JSONObject()
        .put("name", name ?: JSONObject.NULL)
        .put("path", f.path)
        .put("availableBytes", f.usableSpace)
        .put("totalBytes", f.totalSpace)

    private fun info(ctx: Context): Resp {
        val internal = Environment.getExternalStorageDirectory()
        val externals = JSONArray()
        try {
            val sm = ctx.getSystemService(Context.STORAGE_SERVICE) as StorageManager
            for (v in sm.storageVolumes) {
                if (v.isPrimary) continue
                val d = v.directory ?: continue
                val name = try {
                    if (Build.VERSION.SDK_INT >= 30) v.uuid else null
                } catch (t: Throwable) { null }
                externals.put(storageNode(name, d))
            }
        } catch (t: Throwable) { /* OEM quirks: report no externals */ }

        fun dir(key: String, relative: String): Pair<String, JSONObject> =
            key to JSONObject()
                .put("path", File(internal, relative).path)
                .put("exists", File(internal, relative).isDirectory)

        val dirs = JSONObject()
        for ((k, v) in listOf(
            dir("alarms", "Alarms"),
            dir("documents", "Documents"),
            dir("downloads", "Download"),
            dir("movies", "Movies"),
            dir("music", "Music"),
            dir("notifications", "Notifications"),
            dir("pictures", "Pictures"),
            dir("podcasts", "Podcasts"),
            dir("ringtones", "Ringtones"),
            dir("camera", "DCIM/Camera")
        )) dirs.put(k, v)

        return jsonOk(Status.OK, JSONObject()
            .put("storagePaths", JSONObject()
                .put("root", storageNode(null, File("/")))
                .put("internal", storageNode(null, internal))
                .put("externals", externals))
            .put("directories", dirs)
            .put("brand", Build.BRAND)
            .put("model", Build.MODEL)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("hasSdCardWritePermission",
                Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager())
            .put("premium", false))
    }

    // --------------------------------------------------------------------- ls

    private fun ls(abs: String): Resp {
        val f = File(abs)
        if (!f.exists()) return jsonErr(Status.NOT_FOUND, "not found: $abs")
        val o = JSONObject()
            .put("name", f.name)
            .put("isDir", f.isDirectory)
            .put("size", f.length())
            .put("mTime", f.lastModified())
            .put("isReadable", f.canRead())
            .put("isWritable", f.canWrite())
        val arr = JSONArray()
        f.listFiles()?.sortedWith(
            compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() }
        )?.forEach { e ->
            arr.put(JSONObject()
                .put("name", e.name)
                .put("isDir", e.isDirectory)
                .put("size", e.length())
                .put("mTime", e.lastModified()))
        }
        o.put("content", arr)
        return jsonOk(Status.OK, o)
    }

    // --------------------------------------------------------------------- fs

    private fun fs(ctx: Context, s: NanoHTTPD.IHTTPSession, abs: String): Resp =
        if (s.method == Method.GET) fsGet(s, abs)
        else if (s.method == Method.POST) fsPost(s, abs)
        else jsonErr(Status.METHOD_NOT_ALLOWED, "method not allowed")

    private fun fsGet(s: NanoHTTPD.IHTTPSession, abs: String): Resp {
        val f = File(abs)
        if (!f.isFile) return jsonErr(Status.NOT_FOUND, "not a file: $abs")
        val len = f.length()
        val ins = FileInputStream(f)
        val range = s.headers["range"]
        var status = Status.OK
        var sendLen = len
        var start = 0L
        val m = range?.let { Regex("^bytes=(\\d+)-(\\d*)$").find(it.trim()) }
        if (m != null) {
            start = m.groupValues[1].toLong()
            val end = m.groupValues[2].toLongOrNull() ?: (len - 1)
            if (start > end || start >= len) {
                ins.close()
                val r416 = jsonErr(Status.RANGE_NOT_SATISFIABLE, "unsatisfiable range")
                r416.addHeader("Content-Range", "bytes */$len")
                return r416
            }
            val clampedEnd = minOf(end, len - 1)
            ins.skip(start)
            sendLen = clampedEnd - start + 1
            status = Status.PARTIAL_CONTENT
        }
        val r = NanoHTTPD.newFixedLengthResponse(
            status, mimeFor(abs), ins, sendLen)
        r.addHeader("Accept-Ranges", "bytes")
        if (m != null) {
            r.addHeader("Content-Range", "bytes $start-${start + sendLen - 1}/$len")
        }
        // ?attachment  /  ?attachment=NAME  → download disposition (SPEC §3)
        val qs = s.queryParameterString ?: ""
        val hasAttachment = s.parms.containsKey("attachment") ||
            qs == "attachment" || qs.startsWith("attachment&")
        if (hasAttachment) {
            val name = s.parms["attachment"]?.takeIf { it.isNotBlank() } ?: f.name
            val safe = name.replace('"', '_').replace(Regex("[\\r\\n\t]"), "")
            val enc = URLEncoder.encode(safe, "UTF-8").replace("+", "%20")
            r.addHeader("Content-Disposition", "attachment; filename=\"$safe\"; filename*=UTF-8''$enc")
        }
        return r
    }

    private fun fsPost(s: NanoHTTPD.IHTTPSession, abs: String): Resp {
        val target = File(abs)
        return if (target.isDirectory) {
            // Multipart upload: field name = relative path. parseBody populates
            // files-map values with TEMP PATH STRINGS (SPEC §2 pitfall).
            val files = HashMap<String, String>()
            try {
                s.parseBody(files)
            } catch (e: NanoHTTPD.ResponseException) {
                return jsonErr(e.status, e.message ?: "bad multipart body")
            } catch (e: IOException) {
                return jsonErr(Status.BAD_REQUEST, "upload read failed")
            }
            var count = 0
            val canonDir = target.canonicalFile
            for ((rel, tempPath) in files) {
                val tmp = File(tempPath)
                if (rel.isBlank() || rel.split('/', '\\').any { it == ".." }) {
                    tmp.delete()
                    continue
                }
                val dest = File(target, rel)
                dest.parentFile?.mkdirs()
                val ok = try {
                    dest.canonicalFile.path.startsWith(canonDir.path) &&
                        runCatching { copyStream(FileInputStream(tmp), FileOutputStream(dest)) }.isSuccess
                } catch (t: Throwable) {
                    false
                }
                tmp.delete()
                if (ok) count++
            }
            jsonOk(Status.OK, JSONObject().put("ok", true).put("uploaded", count))
        } else {
            // Raw single-file upload to the full path.
            target.parentFile?.mkdirs()
            val bytes = rawBody(s)
            try {
                target.writeBytes(bytes)
            } catch (t: Throwable) {
                return jsonErr(Status.INTERNAL_ERROR, "write failed: ${t.message}")
            }
            jsonOk(Status.OK, JSONObject().put("ok", true).put("size", bytes.size))
        }
    }

    // ---------------------------------------------------------------- fileops

    private fun fileopsDelete(s: NanoHTTPD.IHTTPSession): Resp {
        val o = jsonBody(s) ?: return jsonErr(Status.BAD_REQUEST, "json body required")
        val baseDir = o.optString("baseDir")
        if (baseDir.isBlank()) return jsonErr(Status.BAD_REQUEST, "baseDir required")
        val items = o.optJSONArray("items") ?: JSONArray().put(o.optString("item"))
        var deleted = 0
        for (i in 0 until items.length()) {
            val item = items.optString(i)
            if (item.isBlank()) continue
            val f = File(baseDir, item)
            if (f.deleteRecursively()) deleted++
        }
        return jsonOk(Status.OK, JSONObject().put("ok", true).put("deleted", deleted))
    }

    private fun fileopsMkdir(s: NanoHTTPD.IHTTPSession): Resp {
        val o = jsonBody(s) ?: return jsonErr(Status.BAD_REQUEST, "json body required")
        val baseDir = o.optString("baseDir")
        val dir = o.optString("dir")
        if (baseDir.isBlank() || dir.isBlank())
            return jsonErr(Status.BAD_REQUEST, "baseDir and dir required")
        val d = File(baseDir, dir)
        val created = d.isDirectory || d.mkdirs()
        return if (created)
            jsonOk(Status.OK, JSONObject().put("ok", true).put("path", d.path))
        else
            jsonErr(Status.INTERNAL_ERROR, "mkdir failed: ${d.path}")
    }

    private fun fileopsMove(s: NanoHTTPD.IHTTPSession): Resp {
        val o = jsonBody(s) ?: return jsonErr(Status.BAD_REQUEST, "json body required")
        val baseDir = o.optString("baseDir")
        val dst = o.optString("dst")
        val items = o.optJSONArray("items") ?: return jsonErr(Status.BAD_REQUEST, "items required")
        if (baseDir.isBlank() || dst.isBlank())
            return jsonErr(Status.BAD_REQUEST, "baseDir and dst required")
        val dstDir = File(baseDir, dst)
        dstDir.mkdirs()
        var moved = 0
        for (i in 0 until items.length()) {
            val src = File(baseDir, items.optString(i))
            if (!src.exists()) continue
            val dest = File(dstDir, src.name)
            val ok = src.renameTo(dest) || (runCatching { deepMove(src, dest) }.isSuccess)
            if (ok) moved++
        }
        return jsonOk(Status.OK, JSONObject().put("ok", true).put("moved", moved))
    }

    private fun deepMove(from: File, to: File): Boolean {
        if (from.isDirectory) {
            to.mkdirs()
            val kids = from.listFiles() ?: return false
            var allOk = true
            for (k in kids) allOk = deepMove(k, File(to, k.name)) && allOk
            from.delete()
            return allOk
        }
        copyStream(FileInputStream(from), FileOutputStream(to))
        return from.delete() && to.exists()
    }

    private fun fileopsZip(s: NanoHTTPD.IHTTPSession): Resp {
        val o = jsonBody(s) ?: return jsonErr(Status.BAD_REQUEST, "json body required (raw, body may be prefixed 'json=')")
        val baseDir = o.optString("baseDir")
        if (baseDir.isBlank()) return jsonErr(Status.BAD_REQUEST, "baseDir required")
        val zipName = o.optString("zipName").ifBlank { "xferd.zip" }
        val flatten = o.optBoolean("flatten", false)
        val items = when (val v = o.opt("items")) {
            is JSONArray -> (0 until v.length()).map { v.optString(it) }
            is String -> listOf(v)
            null -> emptyList()
            else -> listOf(v.toString())
        }.filter { it.isNotBlank() }
        if (items.isEmpty()) return jsonErr(Status.BAD_REQUEST, "items required")
        return zipStream(baseDir, items, zipName, flatten)
    }

    private fun zipStream(baseDir: String, items: List<String>, zipName: String, flatten: Boolean): Resp {
        val pipIn = java.io.PipedInputStream(1 shl 16)
        val pipOut = java.io.PipedOutputStream(pipIn)
        Thread {
            try {
                ZipOutputStream(java.io.BufferedOutputStream(pipOut)).use { z ->
                    z.setLevel(9) // SPEC §3: deflate level 9
                    val base = File(baseDir)
                    for (item in items) {
                        val src = File(base, item)
                        if (!src.exists()) continue
                        val entryBase = if (flatten) src.name else item.trimStart('/').replace('\\', '/')
                        addTree(z, src, entryBase)
                    }
                }
            } catch (t: Throwable) {
                // Reader (NanoHTTPD worker) sees end-of-stream; nothing to report.
            }
        }.apply { isDaemon = true }.start()
        val r = NanoHTTPD.newChunkedResponse(Status.OK, "application/zip", pipIn)
        val enc = URLEncoder.encode(zipName, "UTF-8").replace("+", "%20")
        val safe = zipName.replace('"', '_')
        r.addHeader("Content-Disposition", "attachment; filename=\"$safe\"; filename*=UTF-8''$enc")
        return r
    }

    private fun addTree(z: ZipOutputStream, f: File, entryBase: String) {
        if (f.isFile) {
            z.putNextEntry(ZipEntry(entryBase))
            FileInputStream(f).use { it.copyTo(z) }
            z.closeEntry()
        } else {
            val kids = f.listFiles()
            if (kids.isNullOrEmpty()) {
                z.putNextEntry(ZipEntry("$entryBase/"))
                z.closeEntry()
            } else {
                for (k in kids) {
                    addTree(z, k, if (entryBase.endsWith("/")) entryBase + k.name else "$entryBase/${k.name}")
                }
            }
        }
    }

    // --------------------------------------------------------------- packages

    private fun packagesList(ctx: Context): Resp {
        val pm = ctx.packageManager
        val arr = JSONArray()
        for (p in pm.getInstalledPackages(0)) {
            val ai = p.applicationInfo ?: continue
            arr.put(JSONObject()
                .put("name", p.packageName)
                .put("title", ai.loadLabel(pm).toString())
                .put("hasIcon", ai.icon != 0)
                .put("path", ai.sourceDir ?: ""))
        }
        return jsonOk(Status.OK, JSONObject().put("content", arr))
    }

    private fun packagesIcon(ctx: Context, pkg: String): Resp {
        val pm = ctx.packageManager
        val d: Drawable = try {
            pm.getApplicationIcon(pkg)
        } catch (e: PackageManager.NameNotFoundException) {
            return jsonErr(Status.NOT_FOUND, "unknown package: $pkg")
        }
        var w = d.intrinsicWidth
        var h = d.intrinsicHeight
        if (w <= 0 || h <= 0) {
            w = 128; h = 128
        }
        val max = 128
        val scale = max.toFloat() / maxOf(w, h)
        val bw = (w * scale).toInt().coerceAtLeast(8)
        val bh = (h * scale).toInt().coerceAtLeast(8)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        d.setBounds(0, 0, bw, bh)
        d.draw(canvas)
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        val bytes = out.toByteArray()
        return NanoHTTPD.newFixedLengthResponse(
            Status.OK, "image/png",
            java.io.ByteArrayInputStream(bytes), bytes.size.toLong())
    }

    // -------------------------------------------------------------- clipboard

    private fun clipboardGet(ctx: Context): Resp {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.let { clip ->
            if (clip.itemCount > 0) clip.getItemAt(0).coerceToText(ctx).toString() else null
        }
        return jsonOk(Status.OK, JSONObject().put("content", text ?: JSONObject.NULL))
    }

    private fun clipboardPost(ctx: Context, s: NanoHTTPD.IHTTPSession): Resp {
        val o = jsonBody(s) ?: return jsonErr(Status.BAD_REQUEST, "json body required")
        val text = o.optString("content", "")
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        try {
            cm.setPrimaryClip(ClipData.newPlainText("xferd", text))
        } catch (t: Throwable) {
            return jsonErr(Status.INTERNAL_ERROR, "clipboard write failed: ${t.message}")
        }
        return jsonOk(Status.OK, JSONObject().put("ok", true))
    }
}
