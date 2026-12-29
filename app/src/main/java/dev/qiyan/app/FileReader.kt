package dev.qiyan.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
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
    ) : FileResult
}

private fun decodeImage(bytes: ByteArray, thumbnail: Boolean): Bitmap? {
    val opts =
        BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inSampleSize = 1
        }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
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
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

private fun readPreview(response: Response, thumbnail: Boolean): FileResult {
    if (!response.isSuccessful)
        return FileResult.Failed(
            when (response.code) {
                401,
                403 -> "Reconnect with control access to preview files."
                400 -> "Update your QiYan server to use file previews."
                409 -> "Conversation changed. Reopen the file."
                413 -> "File exceeds the preview limit."
                415 -> "This file type is unsupported."
                else -> "File unavailable. Check the project path or upload."
            }
        )
    val source = response.body!!.source()
    check(!source.request(6L * 1024 * 1024 + 1))
    val data = JSONObject(source.readUtf8())
    val kind = data.getString("kind")
    check(kind in setOf("text", "image", "pdf", "file") && (!thumbnail || kind == "image"))
    val content = data.getString("content")
    val bytes =
        if (kind == "text") content.toByteArray() else Base64.decode(content, Base64.DEFAULT)
    check(bytes.size <= if (kind == "text") 128 * 1024 else 4 * 1024 * 1024)
    val image =
        if (kind == "image")
            decodeImage(bytes, thumbnail)
                ?: return FileResult.Failed("This image cannot be displayed.")
        else null
    return FileResult.Ready(
        kind,
        if (thumbnail) byteArrayOf() else bytes,
        data.getBoolean("truncated"),
        image,
    )
}

internal suspend fun Call.readFile(thumbnail: Boolean): FileResult =
    suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        val unavailable =
            FileResult.Failed("Unable to load this file. Check the connection and try again.")
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cont.resume(unavailable)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result =
                        try {
                            response.use { readPreview(it, thumbnail) }
                        } catch (_: Exception) {
                            unavailable
                        }
                    cont.resume(result)
                }
            }
        )
    }
