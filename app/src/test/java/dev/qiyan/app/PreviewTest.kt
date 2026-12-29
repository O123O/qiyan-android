package dev.qiyan.app

import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class PreviewTest {
    private fun reply(value: String, kind: String? = null, truncated: String = "0"): Response {
        val builder =
            Response.Builder()
                .protocol(Protocol.HTTP_1_1)
                .request(Request.Builder().url("https://example.org/").build())
                .message("OK")
                .code(200)
                .body(value.toResponseBody())
        if (kind != null)
            builder.header("X-QiYan-Kind", kind).header("X-QiYan-Truncated", truncated)
        return builder.build()
    }

    @Test
    fun bytesAndOldJsonHaveTheSameResult() {
        val text = "hello π"
        val current =
            reply(text, "text", "1").use { readPreview(it, false, true) as FileResult.Ready }
        val old =
            reply("""{"kind":"text","content":"hello π","truncated":true}""").use {
                readPreview(it, false, false) as FileResult.Ready
            }
        assertArrayEquals(text.toByteArray(), current.bytes)
        assertArrayEquals(old.bytes, current.bytes)
        assertTrue(old.truncated && current.truncated)
        assertEquals(
            "pdf",
            reply("PDF", "pdf").use { (readPreview(it, false, true) as FileResult.Ready).kind },
        )
    }

    @Test
    fun partialHttpBodiesCannotBeSaved() {
        for (status in listOf(200, 206)) {
            val partial =
                reply("PDF", "pdf")
                    .newBuilder()
                    .code(status)
                    .header("Content-Range", "bytes 0-2/20")
                    .build()
            assertTrue(partial.use { readPreview(it, false, true) is FileResult.Failed })
        }
    }

    @Test
    fun missingHeadersAndOversizedBodiesAreRejected() {
        for (r in
            listOf(
                reply("<html>"),
                reply("invalid", "unsupported"),
                reply("x", "text", "unknown"),
                reply("x".repeat(128 * 1024 + 1), "text"),
                reply("x".repeat(4 * 1024 * 1024 + 1), "pdf"),
            )) {
            assertTrue(runCatching { r.use { readPreview(it, false, true) } }.isFailure)
        }
    }
}
