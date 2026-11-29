package dev.xferd.server

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * MediaStore query layer (SPEC §3 + §3.1).
 *
 * Platform-verified pitfall: provider-side `_id IN (...)` / `album_id IN (...)`
 * selections on the audio tables can return 64-bit virtual bucket ids (or zero
 * rows on affected Samsung builds). All id filters therefore run Kotlin-side,
 * after full cursor iteration. mTime values are seconds (MediaStore
 * DATE_MODIFIED), matching the golden fixtures.
 */
object Media {

    private const val MEDIA_TYPE_IMAGE = 3
    private const val MEDIA_TYPE_VIDEO = 2
    private const val MEDIA_TYPE_AUDIO = 1
    private const val MEDIA_TYPE_DOCUMENT = 6

    fun images(ctx: Context): Resp = gallery(
        ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)

    fun videos(ctx: Context): Resp = gallery(
        ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)

    private fun gallery(ctx: Context, uri: Uri): Resp {
        val cols = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
        val arr = JSONArray()
        ctx.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            val iId = c.getColumnIndex(MediaStore.MediaColumns._ID)
            val iPath = c.getColumnIndex(MediaStore.MediaColumns.DATA)
            val iSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val iMime = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
            val iMt = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            val iBucket = c.getColumnIndex(MediaStore.MediaColumns.BUCKET_ID)
            val iBucketName = c.getColumnIndex(
                MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            while (c.moveToNext()) {
                arr.put(JSONObject()
                    .put("id", c.getLong(iId))
                    .put("path", c.getString(iPath) ?: "")
                    .put("size", c.getLong(iSize))
                    .put("mime", c.getString(iMime) ?: JSONObject.NULL)
                    .put("mTime", c.getLong(iMt))
                    .put("bucketId", c.getLong(iBucket).toString())
                    .put("bucketName", c.getString(iBucketName) ?: ""))
            }
        }
        return jsonOk(Status.OK, JSONObject().put("content", arr))
    }

    fun files(ctx: Context): Resp {
        val uri = MediaStore.Files.getContentUri("external")
        val cols = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.TITLE,
            "media_type")
        val arr = JSONArray()
        ctx.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            val iId = c.getColumnIndex(MediaStore.MediaColumns._ID)
            val iPath = c.getColumnIndex(MediaStore.MediaColumns.DATA)
            val iSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val iMime = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
            val iMt = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            val iTitle = c.getColumnIndex(MediaStore.MediaColumns.TITLE)
            val iType = c.getColumnIndex("media_type")
            while (c.moveToNext()) {
                val type = c.getInt(iType)
                // Documents tab set: non-media rows (PDFs, office docs, archives…)
                if (type == MEDIA_TYPE_IMAGE || type == MEDIA_TYPE_VIDEO ||
                    type == MEDIA_TYPE_AUDIO
                ) continue
                arr.put(JSONObject()
                    .put("id", c.getLong(iId))
                    .put("path", c.getString(iPath) ?: "")
                    .put("size", c.getLong(iSize))
                    .put("mime", c.getString(iMime) ?: JSONObject.NULL)
                    .put("mTime", c.getLong(iMt))
                    .put("title", c.getString(iTitle) ?: JSONObject.NULL)
                    .put("mediaType", type))
            }
        }
        return jsonOk(Status.OK, JSONObject().put("content", arr))
    }

    /** ids == null → all albums (spec §3.1: filter Kotlin-side, never in selection). */
    fun albums(ctx: Context, ids: List<Long>?): Resp {
        val cols = arrayOf(
            MediaStore.Audio.Albums._ID,
            MediaStore.Audio.Albums.ALBUM,
            MediaStore.Audio.Albums.NUMBER_OF_SONGS,
            MediaStore.Audio.Albums.ARTIST)
        val idSet = ids?.toHashSet()
        val arr = JSONArray()
        ctx.contentResolver.query(
            MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, cols, null, null,
            MediaStore.Audio.Albums.DEFAULT_SORT_ORDER
        )?.use { c ->
            val iId = c.getColumnIndex(MediaStore.Audio.Albums._ID)
            val iName = c.getColumnIndex(MediaStore.Audio.Albums.ALBUM)
            val iNum = c.getColumnIndex(MediaStore.Audio.Albums.NUMBER_OF_SONGS)
            val iArtist = c.getColumnIndex(MediaStore.Audio.Albums.ARTIST)
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                if (idSet != null && id !in idSet) continue
                arr.put(JSONObject()
                    .put("id", id.toString())
                    .put("name", c.getString(iName) ?: "")
                    .put("art", JSONObject.NULL)
                    .put("numSongs", c.getLong(iNum))
                    .put("artist", c.getString(iArtist) ?: "<unknown>"))
            }
        }
        return jsonOk(Status.OK, JSONObject().put("content", arr))
    }

    fun albumMedias(ctx: Context, ids: List<Long>?): Resp {
        val cols = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.Audio.Media.ARTIST_ID,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TRACK,
            MediaStore.MediaColumns.TITLE,
            MediaStore.Audio.Media.YEAR)
        val idSet = ids?.toHashSet()
        // Samsung provider answers the albums table with a legacy shim whose
        // _ID namespace does NOT match tracks' ALBUM_ID. Album NAME is the
        // stable join: resolve requested ids to names, match tracks by either.
        val nameSet: HashSet<String>? = idSet?.let { req ->
            HashSet<String>().apply {
                ctx.contentResolver.query(
                    MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Audio.Albums._ID, MediaStore.Audio.Albums.ALBUM),
                    null, null, null
                )?.use { c ->
                    val iAid = c.getColumnIndex(MediaStore.Audio.Albums._ID)
                    val iAlb = c.getColumnIndex(MediaStore.Audio.Albums.ALBUM)
                    while (c.moveToNext()) {
                        if (iAid >= 0 && c.getLong(iAid) in req) {
                            c.getString(iAlb)?.let { add(it) }
                        }
                    }
                }
            }
        }
        val arr = JSONArray()
        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, null, null,
            MediaStore.Audio.Media.DEFAULT_SORT_ORDER
        )?.use { c ->
            val iId = c.getColumnIndex(MediaStore.MediaColumns._ID)
            val iPath = c.getColumnIndex(MediaStore.MediaColumns.DATA)
            val iSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val iMime = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
            val iMt = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            val iName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val iArtistId = c.getColumnIndex(MediaStore.Audio.Media.ARTIST_ID)
            val iArtist = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
            val iAlbumId = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
            val iAlbum = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
            val iDur = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
            val iTrack = c.getColumnIndex(MediaStore.Audio.Media.TRACK)
            val iTitle = c.getColumnIndex(MediaStore.MediaColumns.TITLE)
            val iYear = c.getColumnIndex(MediaStore.Audio.Media.YEAR)
            while (c.moveToNext()) {
                val albumId = c.getLong(iAlbumId)
                if (idSet != null && albumId !in idSet &&
                    c.getString(iAlbum) !in (nameSet ?: emptySet())
                ) continue
                val track = c.getInt(iTrack)
                val year = if (iYear >= 0) c.getInt(iYear) else 0
                arr.put(JSONObject()
                    .put("id", c.getLong(iId))
                    .put("path", c.getString(iPath) ?: "")
                    .put("size", c.getLong(iSize))
                    .put("mime", c.getString(iMime) ?: JSONObject.NULL)
                    .put("mTime", c.getLong(iMt))
                    .put("name", c.getString(iName) ?: "")
                    .put("artistId", c.getLong(iArtistId))
                    .put("artist", c.getString(iArtist) ?: "<unknown>")
                    .put("albumId", albumId.toString())
                    .put("album", c.getString(iAlbum) ?: "<unknown>")
                    .put("duration", c.getLong(iDur))
                    .put("track", if (track > 0) track else JSONObject.NULL)
                    .put("title", c.getString(iTitle) ?: "")
                    .put("year", if (year > 0) year else JSONObject.NULL))
            }
        }
        return jsonOk(Status.OK, JSONObject().put("content", arr))
    }

    /** Legacy thumbnail maps: empty on Android 10+ (private paths) — SPEC §3. */
    fun thumbnailMap(): Resp =
        jsonOk(Status.OK, JSONObject().put("content", JSONObject()))

    /** Per-id thumbnail via ContentResolver.loadThumbnail (SPEC §3).
     *  Probe images/video/audio URIs directly: Samsung's provider answers the
     *  unified files URI with a legacy shim (audio rows), so media_type
     *  lookup there is unreliable. */
    fun thumb(ctx: Context, idStr: String): Resp {
        val id = idStr.toLongOrNull() ?: return jsonErr(Status.BAD_REQUEST, "bad id")
        val candidates = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        )
        var lastErr: Throwable? = null
        for (b in candidates) {
            val uri = Uri.withAppendedPath(b, id.toString())
            try {
                val bytes = if (Build.VERSION.SDK_INT >= 29) {
                    val bmp = ctx.contentResolver.loadThumbnail(uri, Size(256, 256), null)
                    val out = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    out.toByteArray()
                } else {
                    ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: continue
                }
                return NanoHTTPD.newFixedLengthResponse(
                    Status.OK, "image/jpeg",
                    java.io.ByteArrayInputStream(bytes), bytes.size.toLong())
            } catch (t: Throwable) {
                lastErr = t
            }
        }
        return jsonErr(Status.NOT_FOUND, "thumbnail failed: ${lastErr?.message ?: "no item id $id"}")
    }
}
