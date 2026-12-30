package dev.qiyan.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.math.max
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import org.json.JSONObject

internal sealed interface FileResult {
    data class Failed(val reason: String) : FileResult

    class Ready(
        val kind: String,
        val bytes: ByteArray,
        val truncated: Boolean,
        val bitmap: Bitmap? = null,
        val file: File? = null,
    ) : FileResult {
        fun input() = file?.inputStream() ?: bytes.inputStream()
        fun discard() {
            file?.delete()
        }
    }
}

internal fun decodeImage(bytes: ByteArray, thumbnail: Boolean, file: File? = null): Bitmap? {
    fun decode(options: BitmapFactory.Options) =
        if (file == null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        else BitmapFactory.decodeFile(file.path, options)
    val opts =
        BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inSampleSize = 1
        }
    decode(opts)
    val w = opts.outWidth
    val h = opts.outHeight
    if (w !in 1..32000 || h !in 1..32000 || w.toLong() * h > 100_000_000) return null
    val side = if (thumbnail) 720 else 2560
    val pixels = if (thumbnail) 440000 else 4000000
    while (
        max(w, h) / opts.inSampleSize > side ||
            w.toLong() * h / opts.inSampleSize / opts.inSampleSize > pixels
    ) {
        opts.inSampleSize = opts.inSampleSize * 2
    }
    opts.inJustDecodeBounds = false
    return decode(opts)
}

internal const val MEMORY_LIMIT = 4 * 1024 * 1024
private const val BUFFER_SIZE = 64 * 1024

internal fun android.content.Context.downloadCache() = File(cacheDir, "transfers")

// The stream protocol requires an exact byte count. Never publish a partial
// document to another app, even if a proxy returns a clean but short response.
// Keep a free-space reserve without asking Android to evict other apps' caches.
@android.annotation.SuppressLint("UsableSpace")
private fun readStream(
    response: Response,
    directory: File,
    progress: (Float) -> Unit,
): FileResult {
    check(response.headers("Content-Encoding").all { it.equals("identity", ignoreCase = true) })
    check(response.header("X-QiYan-Stream") == "1" && response.header("X-QiYan-Truncated") == "0")
    val kind = response.header("X-QiYan-Kind")
    check(kind != null && kind in setOf("image", "pdf", "text", "file"))
    val body = requireNotNull(response.body)
    val size = body.contentLength()
    check(size >= 0)
    var file: File? = null
    try {
        val bytes =
            if (size <= MEMORY_LIMIT) {
                val data = ByteArray(size.toInt())
                val source = body.source()
                source.readFully(data)
                check(source.exhausted())
                data
            } else {
                check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
                if (size > directory.usableSpace - 16L * 1024 * 1024)
                    return FileResult.Failed("Not enough free space on this device.")
                val temp = File.createTempFile("download-", ".tmp", directory)
                file = temp
                temp.outputStream().use { output ->
                    val input = body.byteStream()
                    val buffer = ByteArray(BUFFER_SIZE)
                    var remaining = size
                    var updated = 0L
                    while (remaining > 0) {
                        val count = input.read(buffer, 0, minOf(remaining, BUFFER_SIZE.toLong()).toInt())
                        check(count > 0)
                        output.write(buffer, 0, count)
                        remaining -= count
                        val now = System.nanoTime()
                        if (updated == 0L || now - updated >= 200_000_000L || remaining == 0L) {
                            progress((size - remaining).toFloat() / size)
                            updated = now
                        }
                    }
                    check(input.read() == -1)
                }
                byteArrayOf()
            }
        // A valid download can still be too large to decode. Allow Save a copy.
        val image = if (kind == "image") decodeImage(bytes, false, file) else null
        val result = FileResult.Ready(kind, bytes, false, image, file)
        file = null // Ownership passes to the viewer.
        return result
    } finally {
        file?.delete()
    }
}

internal fun readPreview(
    response: Response,
    thumbnail: Boolean,
    raw: Boolean,
    streamDirectory: File? = null,
    saveOnly: Boolean = false,
    progress: (Float) -> Unit = {},
): FileResult {
    if (response.code != 200 || response.header("Content-Range") != null)
        return FileResult.Failed(
            when (response.code) {
                401,
                403 -> "Reconnect with control access to preview files."
                400 -> "Update your QiYan server to use file previews."
                409 -> "Conversation changed. Reopen the file."
                413 -> if (streamDirectory != null) "File exceeds the server limit." else "File exceeds the preview limit."
                415 -> "This file type is unsupported."
                else -> "File unavailable. Check the project path or upload."
            }
        )
    if (streamDirectory != null) {
        if (saveOnly) check(response.header("X-QiYan-Kind") == "file")
        return readStream(response, streamDirectory, progress)
    }
    val source = response.body!!.source()
    val data =
        if (raw) null
        else {
            check(!source.request(6L * 1024 * 1024 + 1))
            JSONObject(source.readUtf8())
        }
    val kind = data?.getString("kind") ?: checkNotNull(response.header("X-QiYan-Kind"))
    check(kind in setOf("text", "image", "pdf", "file") && (!thumbnail || kind == "image"))
    val truncated =
        data?.getBoolean("truncated")
            ?: when (response.header("X-QiYan-Truncated")) {
                "1" -> true
                "0" -> false
                else -> error("Invalid preview headers")
            }
    check(!truncated || kind == "text")
    val limit = if (kind == "text") 128 * 1024 else MEMORY_LIMIT
    val bytes =
        if (data == null) {
            check(!source.request(limit + 1L))
            source.readByteArray()
        } else {
            val content = data.getString("content")
            if (kind == "text") content.toByteArray() else Base64.decode(content, Base64.DEFAULT)
        }
    check(bytes.size <= limit)
    val image =
        if (kind == "image" && !saveOnly)
            decodeImage(bytes, thumbnail)
                ?: return FileResult.Failed("This image cannot be displayed.")
        else null
    return FileResult.Ready(
        kind,
        if (thumbnail) byteArrayOf() else bytes,
        truncated,
        image,
    )
}

internal suspend fun Call.readFile(
    thumbnail: Boolean,
    raw: Boolean,
    streamDirectory: File?,
    saveOnly: Boolean,
    progress: (Float) -> Unit,
): FileResult =
    suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        val unavailable =
            FileResult.Failed("Unable to load this file. Check the connection and try again.")
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cont.resume(
                        if (e is java.net.UnknownHostException)
                            FileResult.Failed(
                                "Cannot resolve server name. Check your Wi-Fi or VPN."
                            )
                        else unavailable
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    val result =
                        try {
                            response.use { readPreview(it, thumbnail, raw, streamDirectory, saveOnly, progress) }
                        } catch (_: Exception) {
                            unavailable
                        }
                    cont.resume(result) { _, value, _ -> (value as? FileResult.Ready)?.discard() }
                }
            }
        )
    }
