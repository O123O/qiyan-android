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

    private fun stream(size: Int, delivered: Int = size): Response {
        val body = object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength() = size.toLong()
            private val data = okio.Buffer().write(ByteArray(delivered) { 42 })
            override fun source() = data
        }
        return reply("", "file").newBuilder()
            .header("X-QiYan-Stream", "1")
            .body(body)
            .build()
    }

    @Test
    fun onlyLargeTransfersUseTemporaryStorage() {
        val dir = java.nio.file.Files.createTempDirectory("qiyan-file-test").toFile()
        try {
            fun read(size: Int) = stream(size).use { readPreview(it, false, true, dir) as FileResult.Ready }
            val small = read(MEMORY_LIMIT)
            assertNull(small.file)
            assertEquals(MEMORY_LIMIT, small.bytes.size)
            assertTrue(dir.listFiles()!!.isEmpty())
            val large = read(MEMORY_LIMIT + 1)
            assertTrue(large.bytes.isEmpty())
            assertEquals(MEMORY_LIMIT + 1L, large.file!!.length())
            large.input().use {
                large.discard()
                assertTrue(dir.listFiles()!!.isEmpty())
                assertEquals(MEMORY_LIMIT + 1L, it.copyTo(java.io.OutputStream.nullOutputStream()))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun interruptedOrAmbiguousTransfersLeaveNoFiles() {
        val dir = java.nio.file.Files.createTempDirectory("qiyan-file-test").toFile()
        try {
            for (response in listOf(
                stream(MEMORY_LIMIT + 1, MEMORY_LIMIT),
                stream(MEMORY_LIMIT + 1, MEMORY_LIMIT + 2),
                stream(-1, 1),
                stream(3, 1),
                reply("x", "file"),
                stream(4).newBuilder().header("X-QiYan-Truncated", "1").build(),
                stream(4).newBuilder().header("Content-Encoding", "gzip").build(),
            )) {
                assertTrue(runCatching { response.use { readPreview(it, false, true, dir) } }.isFailure)
                assertTrue(dir.listFiles()!!.isEmpty())
            }
            val interrupted = runCatching {
                stream(MEMORY_LIMIT + 1).use {
                    readPreview(it, false, true, dir) { throw java.io.IOException("disconnect") }
                }
            }
            assertTrue(interrupted.isFailure)
            assertTrue(dir.listFiles()!!.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
