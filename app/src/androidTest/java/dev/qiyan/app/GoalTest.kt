package dev.qiyan.app

import androidx.compose.material3.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class GoalTest {
    @get:Rule val ui = createComposeRule()

    private val session =
        JSONArray(
                """[{"conversation":{"kind":"worker","nickname":"mobile"},"title":"Mobile",
        "mappingId":"test","status":"idle","goal":{"status":"active","objective":"Ship the app"}}]"""
            )
            .sessions()
            .single()

    @Test
    fun objectiveStaysVisibleWhileGoalChangesIndependentlyOfWorker() {
        val current = mutableStateOf(session)
        ui.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface { GoalSummary(current.value) }
            }
        }
        val statuses =
            mapOf(
                "active" to "Active",
                "complete" to "Completed",
                "blocked" to "Blocked",
                "paused" to "Paused",
                "usageLimited" to "Usage limit reached",
                "budgetLimited" to "Budget limit reached",
                "pending" to "Pending",
                "clearing" to "Clearing",
                "unrecognized" to "Status unknown",
            )
        for ((status, label) in statuses) {
            ui.runOnIdle { current.value = session.copy(goalStatus = status) }
            ui.onNodeWithText("Goal · $label").assertIsDisplayed()
            ui.onNodeWithText("Ship the app").assertIsDisplayed()
        }
        ui.runOnIdle { current.value = session.copy(goal = "") }
        ui.onNodeWithText("Goal · Active").assertDoesNotExist()
        ui.onNodeWithText("Ship the app").assertDoesNotExist()
    }

    @Test
    fun completedAndBlockedGoalsHaveDistinctControls() {
        val current = mutableStateOf(session.copy(goalStatus = "complete"))
        var sent = ""
        ui.setContent {
            MaterialTheme { GoalDialog(current.value, {}) { action, _ -> sent = action } }
        }
        ui.onNodeWithText("Goal · Completed").assertIsDisplayed()
        ui.onNodeWithText("Pause").assertDoesNotExist()
        ui.onNodeWithText("Resume").assertDoesNotExist()
        ui.onNodeWithText("Clear goal").performClick()
        ui.runOnIdle {
            assertEquals("cancel", sent)
            current.value = session.copy(goalStatus = "blocked")
        }
        ui.onNodeWithText("Goal · Blocked").assertIsDisplayed()
        ui.onNodeWithText("Pause").assertDoesNotExist()
        ui.onNodeWithText("Resume").performClick()
        ui.runOnIdle { assertEquals("resume", sent) }
    }
}
