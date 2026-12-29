package dev.qiyan.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PushConfigTest {
    private fun client() =
        JSONObject()
            .put("projectId", "sample-demo")
            .put("senderId", "123456789012")
            .put("appId", "1:123456789012:android:abcdef")
            .put("apiKey", "A" + "x".repeat(38))

    @Test
    fun parsesOnlyAndroidOptions() {
        val parsed = requireNotNull(PushConfig.parse(client()))
        assertEquals("sample-demo", parsed.projectId)
        assertEquals(parsed, PushConfig.parse(JSONObject(parsed.encode())))
        assertFalse(parsed.toString().contains("sample-demo"))
        assertFalse(parsed.toString().contains(client().getString("apiKey")))
    }

    @Test
    fun sharingRequiresTheSameFirebaseAndroidApp() {
        val config = requireNotNull(PushConfig.parse(client()))
        fun same(other: JSONObject) = config.sameApp(requireNotNull(PushConfig.parse(other)))
        assertTrue(same(client()))
        assertFalse(same(client().put("projectId", "sample-other")))
        assertFalse(same(client().put("appId", "1:123456789012:android:fff")))
        assertFalse(same(client().put("senderId", "123").put("appId", "1:123:android:abcdef")))
    }

    @Test
    fun malformedOptionsDisablePush() {
        assertNull(PushConfig.parse(null))
        assertNull(PushConfig.parse(JSONObject()))
        assertNull(PushConfig.parse(client().put("projectId", "https://example.org")))
        assertNull(PushConfig.parse(client().put("senderId", "987654321")))
        assertNull(PushConfig.parse(client().put("appId", "1:123456789012:ios:abc")))
        assertNull(PushConfig.parse(client().put("apiKey", "bad")))
        assertNull(PushConfig.parse(client().put("private_key", "unexpected")))
    }
}
