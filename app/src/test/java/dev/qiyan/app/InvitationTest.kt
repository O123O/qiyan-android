package dev.qiyan.app

import org.junit.Assert.*
import org.junit.Test

class InvitationTest {
    private val code = "x".repeat(43)

    private fun parse(url: String) = invitation("qiyan-pair-v1|$url|$code")

    @Test
    fun safeOrigins() {
        assertNotNull(parse("https://example.org"))
        assertNotNull(parse("http://127.0.0.1:9520"))
        assertNotNull(parse("http://localhost"))
    }

    @Test
    fun rejectsOtherSchemesEmbeddedCredentialsAndAmbiguousInvites() {
        listOf(
                "http://example.org",
                "http://localhost.example.org",
                "https://example.org/path",
                "https://example.org?token=foo",
                "https://example.org@localhost",
                "file:///",
                "https://example.org#x",
            )
            .forEach { assertNull(parse(it)) }
        assertNull(invitation("qiyan-pair-v1|https://example.org|short"))
        assertNull(invitation("https://example.org"))
    }
}
