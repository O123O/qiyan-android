package dev.qiyan.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test

class TaskStatusTest {
    @get:Rule val ui = createComposeRule()

    @Test
    fun tapToExpandAndFollowSubagents() {
        val agents = listOf(AgentInfo("Index files", "small"), AgentInfo("Review results", "provider/large"))
        val tasks = mutableStateOf(RunningTasks(0, 2, agents))
        ui.setContent { MaterialTheme { Column { TaskStatus(tasks.value) } } }
        ui.onNodeWithText("small").assertDoesNotExist()
        ui.onNodeWithText("2 subagents running").assertHasClickAction().performClick()
        ui.onNodeWithText("Index files").assertIsDisplayed()
        ui.onNodeWithText("small").assertIsDisplayed()
        ui.onNodeWithText("provider/large").performScrollTo().assertIsDisplayed()
        ui.runOnIdle { tasks.value = RunningTasks(1, 1, agents.drop(1)) }
        ui.onNodeWithText("small").assertDoesNotExist()
        ui.onNodeWithText("provider/large").assertIsDisplayed()
        ui.onNodeWithText("1 background task, 1 subagent running").performClick()
        ui.onNodeWithText("provider/large").assertDoesNotExist()
        ui.runOnIdle { tasks.value = RunningTasks(0, 1, listOf(AgentInfo("Subagent 1", null))) }
        ui.onNodeWithText("1 subagent running").performClick()
        ui.onNodeWithText("Model not reported").assertIsDisplayed()
        ui.runOnIdle { tasks.value = RunningTasks(1, 0, emptyList()) }
        ui.onNodeWithText("Model not reported").assertDoesNotExist()
        ui.onNodeWithText("1 background task running").assertHasNoClickAction()
    }
}
