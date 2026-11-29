package dev.xferd.server

import fi.iki.elonen.NanoHTTPD
import android.webkit.MimeTypeMap
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPOutputStream

typealias Resp = NanoHTTPD.Response
typealias Status = NanoHTTPD.Response.Status

const val JSON_MIME = "application/json; charset=utf-8"

fun jsonOk(status: Status, obj: JSONObject): Resp =
    NanoHTTPD.newFixedLengthResponse(status, JSON_MIME, obj.toString())

fun jsonErr(status: Status, message: String): Resp =
    jsonOk(status, JSONObject().put("error", message))

// Spec §3: every API response closes the connection.
fun Resp.api(): Resp {
    addHeader("Connection", "close")
    return this
}

fun gzipBytes(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(bytes.size / 4 + 64)
    GZIPOutputStream(out).use { it.write(bytes) }
    return out.toByteArray()
}

// Explicit media-type map first: OEM MimeTypeMap tables are unreliable
// (Samsung OneUI maps .m4a -> audio/mpeg, which breaks Chromium's audio
// demuxer on MP4-container files; the system MediaPlayer sniffs and copes).
private val extMime = mapOf(
    "m4a" to "audio/mp4", "mp4" to "video/mp4", "m4v" to "video/mp4",
    "mp3" to "audio/mpeg", "aac" to "audio/aac", "ogg" to "audio/ogg",
    "oga" to "audio/ogg", "opus" to "audio/ogg", "flac" to "audio/flac",
    "wav" to "audio/wav", "webm" to "video/webm", "mkv" to "video/x-matroska",
    "mov" to "video/quicktime", "avi" to "video/x-msvideo", "ts" to "video/mp2t")

fun mimeFor(path: String): String {
    val ext = path.substringAfterLast('.', "").lowercase()
    extMime[ext]?.let { return it }
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
}

/**
 * Reads the request body without ever closing session.getInputStream():
 * NanoHTTPD owns that stream and closing it kills the socket before the
 * response ships (SPEC §2 pitfall, live-verified).
 */
fun rawBody(session: NanoHTTPD.IHTTPSession): ByteArray {
    val declared = session.headers["content-length"]?.toLongOrNull()
    val ins: InputStream = session.inputStream
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var remaining = declared ?: Long.MAX_VALUE
    while (remaining > 0) {
        val n = ins.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
        if (n <= 0) break
        out.write(buf, 0, n)
        remaining -= n
    }
    return out.toByteArray()
}

fun jsonBody(session: NanoHTTPD.IHTTPSession): JSONObject? {
    val raw = String(rawBody(session), Charsets.UTF_8)
    val body = if (raw.startsWith("json=")) raw.substring(5) else raw
    return try {
        JSONObject(body)
    } catch (t: Throwable) {
        null
    }
}

fun copyStream(from: InputStream, to: java.io.OutputStream) {
    from.use { input -> to.use { output -> input.copyTo(output) } }
}
