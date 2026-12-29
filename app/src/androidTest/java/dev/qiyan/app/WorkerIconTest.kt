package dev.qiyan.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test

class WorkerIconTest {
    @get:Rule val ui = createComposeRule()

    @Test
    fun workerIconsFollowTheProviderRegardlessOfModel() {
        val session =
            Session(
                key = "worker:mobile",
                title = "Mobile",
                mapping = "test",
                status = "idle",
                provider = "codex",
                host = "",
                project = "",
                model = "claude",
                effort = "",
                goal = "",
                goalStatus = "",
                activityAt = 0,
            )
        val workers =
            mapOf(
                "codex" to "Codex worker",
                "cursor" to "Grok Build (Cursor) worker",
                "claude" to "Claude worker",
                "pi" to "Pi worker",
            )
        ui.setContent {
            Column {
                for (dark in listOf(false, true)) {
                    MaterialTheme(
                        colorScheme = if (dark) darkColorScheme() else lightColorScheme()
                    ) {
                        Column(
                            Modifier.background(if (dark) Color(0xff1c2835) else Color.White)
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            for (size in listOf(42, 36, 26)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    for (id in workers.keys + listOf("custom", "qiyan")) {
                                        Box(
                                            Modifier.width(42.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            val item =
                                                if (id == "qiyan") session.copy(key = "qiyan")
                                                else session.copy(provider = id)
                                            Avatar(item, size)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        for (label in workers.values) ui.onAllNodesWithContentDescription(label)
            .assertCountEquals(6)
    }
}
