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

    @Test
    fun sameSignInSkipsOnlyConfirmedUnchangedPushRegistrations() {
        val config = requireNotNull(PushConfig.parse(client()))
        val current = PushUpdate("route", "fid", "attempt", config, true, setOf("worker:mobile"))
        assertTrue(current.confirmedBy(current.copy()))
        assertFalse(current.confirmedBy(null))
        for (changed in listOf(
            current.copy(route = "other"),
            current.copy(fid = "new"),
            current.copy(attempt = "new"),
            current.copy(config = PushConfig.parse(client().put("projectId", "other-demo"))),
            current.copy(previews = false),
            current.copy(muted = emptySet()),
        )) assertFalse(changed.confirmedBy(current))
        val removal = PushUpdate("route")
        assertFalse(removal.confirmedBy(removal))
    }

    @Test
    fun offlineRotationPublishesOnceWithTheOriginalSettings() {
        val config = requireNotNull(PushConfig.parse(client()))
        val update = PushUpdate("route", "fid", "attempt", config, true, setOf("worker:mobile"))
        val sent = mutableListOf<String>()
        update.refreshOffline(
            current = { update },
            authenticate = { Grant("access", true, true, config) },
            send = { sent.add(it) },
        )
        assertEquals(listOf("access"), sent)
        val body = update.body()
        assertEquals("fid", body.getString("fid"))
        assertEquals("route", body.getString("route"))
        assertEquals(config.senderId, body.getString("senderId"))
        assertEquals("worker:mobile", body.getJSONArray("muted").getString(0))
        assertTrue(body.getBoolean("previews"))
        assertFalse(body.getBoolean("routing"))
        val basic = update.copy(previews = false).body()
        assertTrue(basic.getBoolean("routing"))
        assertFalse(basic.getBoolean("previews"))
        assertFalse(body.has("attempt"))
    }

    @Test
    fun offlineRotationRechecksConsentAndProjectAfterAuthentication() {
        val config = requireNotNull(PushConfig.parse(client()))
        val update = PushUpdate("route", "fid", "attempt", config, true)
        val grant = Grant("access", false, true, config)
        val stale =
            listOf(
                null,
                PushUpdate("route"),
                update.copy(fid = "new-id"),
                update.copy(attempt = "new-attempt"),
                update.copy(previews = false),
                update.copy(muted = setOf("qiyan")),
            )
        for (replacement in stale) {
            var current: PushUpdate? = update
            update.refreshOffline(
                { current },
                {
                    current = replacement
                    grant
                },
            ) {
                fail()
            }
            update.refreshOffline({ current }, { error("stale registration") }) { fail() }
        }
        val changed = PushConfig.parse(client().put("projectId", "another-project"))
        update.refreshOffline({ update }, { grant.copy(pushConfig = changed) }) { fail() }
        update.refreshOffline({ update }, { grant.copy(pushAvailable = false) }) { fail() }
        update.refreshOffline({ update }, { null }) { fail() }
    }

    @Test
    fun optOutClearsServerPreferencesWithoutRegisteringAgain() {
        val removal = PushUpdate("route")
        removal.refreshOffline({ removal }, { error("must not authenticate") }) { fail() }
        val body = removal.body()
        assertTrue(body.has("fid"))
        assertTrue(body.isNull("fid"))
        assertFalse(body.has("senderId"))
        assertFalse(body.getBoolean("previews"))
        assertFalse(body.getBoolean("routing"))
        assertEquals(0, body.getJSONArray("muted").length())
    }
}
