package dev.xferd.server

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream

/**
 * Static SPA layer (SPEC §3):
 *  - single-layer gzip when the client sends Accept-Encoding: gzip
 *  - plain bytes for plain clients
 *  - Vary: Accept-Encoding on every response
 *  - unknown non-API paths fall back to the SPA index (client-side routing)
 * Assets are stored uncompressed, so at most one gzip layer is ever applied.
 */
object Static {
    private const val ASSET_ROOT = "web"

    fun serve(ctx: Context, session: NanoHTTPD.IHTTPSession): Resp {
        var path = session.uri ?: "/"
        if (path.isEmpty()) path = "/"
        if (path.endsWith("/")) path += "index.html"
        val rel = path.trimStart('/')
        val am = ctx.assets
        val entries = (am.list(ASSET_ROOT)?.toList() ?: emptyList())
        val target = if (entries.contains(rel)) rel else "index.html"
        val bytes = try {
            am.open("$ASSET_ROOT/$target").use { it.readBytes() }
        } catch (t: Throwable) {
            return jsonErr(Status.NOT_FOUND, "asset missing: $target")
        }
        val mime = mimeFor(target)
        val wantsGzip = session.headers["accept-encoding"]?.contains("gzip", true) == true
        val (body, encoded) = if (wantsGzip) gzipBytes(bytes) to true else bytes to false
        val r = NanoHTTPD.newFixedLengthResponse(
            Status.OK, mime, ByteArrayInputStream(body), body.size.toLong())
        if (encoded) r.addHeader("Content-Encoding", "gzip")
        r.addHeader("Vary", "Accept-Encoding")
        return r
    }
}

/**
 * F-Droid compliance flow for MANAGE_EXTERNAL_STORAGE (SPEC §4): the app shows
 * an in-app explanation first (MainActivity), then hands the user to the
 * system "All files access" settings page.
 */
class StorageGrant(private val activity: Activity) {

    fun granted(): Boolean =
        Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    fun openSettings(requestCode: Int) {
        val pkg = Uri.parse("package:" + activity.packageName)
        try {
            activity.startActivityForResult(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg), requestCode)
            return
        } catch (t: Throwable) { /* OEM builds without the per-app page */ }
        try {
            activity.startActivityForResult(
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), requestCode)
            return
        } catch (t: Throwable) { /* Android 10 and below: app details fallback */ }
        try {
            activity.startActivityForResult(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg), requestCode)
        } catch (t: Throwable) {
            // No settings entry available at all; user can skip (media-only mode).
        }
    }
}
