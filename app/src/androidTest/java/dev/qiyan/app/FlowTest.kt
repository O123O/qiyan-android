package dev.qiyan.app

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun awaitText(text: String) {
        ui.waitUntil(15000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(label: String) = ui.onNodeWithContentDescription(label).performClick()

    private fun login(secret: String) {
        ui.onNodeWithTag("server").performTextReplacement("http://127.0.0.1:18765")
        ui.onNodeWithTag("token").performTextReplacement(secret)
        ui.onNodeWithText("Connect").performClick()
    }

    @Test
    fun conversationFlow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 33)
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, POST)
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 37)
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                "android.permission.ACCESS_LOCAL_NETWORK",
            )
        if (ui.onAllNodesWithText("Connect").fetchSemanticsNodes().isEmpty()) {
            tap("Connection settings")
            ui.onNodeWithText("Disconnect").performClick()
        }
        login("invalid")
        awaitText("Access denied. Check the web token.")
        login("fixture-only")
        awaitText("mobile")
        assertEquals("fixture-only", Credentials(context).load())
        assertFalse(
            context
                .getSharedPreferences("connection", Context.MODE_PRIVATE)
                .all
                .values
                .contains("fixture-only")
        )
        tap("Connection settings")
        ui.onNodeWithText("Background monitoring").performClick()
        ui.waitUntil(5000) {
            manager.activeNotifications.any { it.notification.channelId == "monitor" }
        }
        ui.onNodeWithText("Quiet hours").performClick()
        ui.onNodeWithText("From 22:00").assertExists()
        ui.onNodeWithText("Quiet hours").performClick()
        ui.onNodeWithText("Done").performScrollTo().performClick()
        tap("Search")
        ui.onNodeWithText("Search projects or assistants").performTextInput("mobile")
        tap("Search")
        ui.onNodeWithText("mobile").performClick()
        awaitText("Trace")
        ui.onNodeWithTag("timeline").performScrollToNode(hasText("Load older"))
        awaitText("Load older")
        ui.onNodeWithText("Load older").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Load older").fetchSemanticsNodes().isEmpty() }
        val marker = "Test " + java.util.UUID.randomUUID().toString().take(8)
        ui.onNodeWithTag("composer").performTextInput(marker)
        ui.activityRule.scenario.recreate()
        awaitText(marker)
        tap("Send")
        awaitText(marker)
        awaitText("All done. " + marker)
        ui.waitUntil(8000) { manager.activeNotifications.any { it.tag == "worker:mobile" } }
        val notification =
            manager.activeNotifications.first { it.tag == "worker:mobile" }.notification
        assertEquals(
            "Task finished",
            notification.extras.getString(android.app.Notification.EXTRA_TEXT),
        )
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val reply = notification.actions.single()
            assertTrue(reply.isAuthenticationRequired)
            val intent = android.content.Intent()
            val input = android.os.Bundle().apply { putCharSequence("reply", "Quick " + marker) }
            android.app.RemoteInput.addResultsToIntent(reply.remoteInputs, intent, input)
            reply.actionIntent.send(context, 0, intent)
            awaitText("All done. Quick " + marker)
        }
        ui.onAllNodesWithText("Trace").onFirst().assertIsDisplayed().performClick()
        awaitText("Checked the build output.")
        ui.onNodeWithText("Close").performClick()
        val client = (context.applicationContext as QiYanApp).current!!
        ui.runOnIdle {
            val uri =
                android.net.Uri.parse(
                    "android.resource://" + context.packageName + "/" + R.drawable.qiyan
                )
            client.upload(client.selected!!, uri, "icon.png")
        }
        ui.waitUntil(12000) { !client.uploading }
        assertTrue(client.draft.endsWith("-icon.png"))
        ui.onNodeWithTag("composer").performTextClearance()
        ui.runOnIdle {
            client.alerts.mute("worker:mobile", true)
            client.alerts.receive(
                org.json.JSONObject(
                    """{"kind":"turn-failed","conversation":{"kind":"worker","nickname":"mobile"}}"""
                ),
                client.sessions,
            )
        }
        ui.waitUntil(5000) { manager.activeNotifications.none { it.tag == "worker:mobile" } }
        ui.runOnIdle { client.alerts.mute("worker:mobile", false) }
        tap("Goal")
        ui.onNodeWithTag("objective").performTextReplacement("Build for Android")
        ui.onNodeWithText("Set goal").performClick()
        awaitText("Build for Android")
        tap("Back")
        ui.onNodeWithText("QiYan").performClick()
        ui.onNodeWithTag("composer").performTextInput(marker)
        tap("Send")
        awaitText("Ready to help. " + marker)
        tap("Back")
        tap("Connection settings")
        ui.onNodeWithText("Disconnect").performClick()
        awaitText("Connect")
        assertNull(Credentials(context).load())
        ui.waitUntil(5000) { manager.activeNotifications.isEmpty() }
    }
}
