package dev.qiyan.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Worker availability and the goal's lifecycle are independent.
internal enum class GoalState(
    val label: String,
    val icon: Symbol,
    val accent: Color,
    val action: String? = null,
) {
    Active("Active", Symbol.Goal, Color(0xff155da4), "pause"),
    Completed("Completed", Symbol.Completed, Color(0xff08765c)),
    Blocked("Blocked", Symbol.Blocked, Color(0xffb3331e), "resume"),
    Paused("Paused", Symbol.Paused, Color(0xff925009), "resume"),
    UsageLimited("Usage limit reached", Symbol.Paused, Color(0xff925009), "resume"),
    BudgetLimited("Budget limit reached", Symbol.Paused, Color(0xff925009), "resume"),
    Pending("Pending", Symbol.Clock, Color(0xff925009)),
    Clearing("Clearing", Symbol.Clock, Color(0xff52677d)),
    Unknown("Status unknown", Symbol.Goal, Color(0xff52677d)),
}

internal val Session.goalState: GoalState
    get() =
        when (goalStatus) {
            "active" -> GoalState.Active
            "complete",
            "completed" -> GoalState.Completed
            "blocked" -> GoalState.Blocked
            "paused" -> GoalState.Paused
            "usageLimited" -> GoalState.UsageLimited
            "budgetLimited" -> GoalState.BudgetLimited
            "pending" -> GoalState.Pending
            "clearing" -> GoalState.Clearing
            else -> GoalState.Unknown
        }

internal val GoalState.tint: Color
    @Composable
    get() =
        if (MaterialTheme.colorScheme.surface.luminance() < .5f) lerp(accent, Color.White, .55f)
        else accent

@Composable
private fun GoalLabel(state: GoalState) {
    val tint = state.tint
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Glyph(state.icon, tint = tint, size = 16)
        Text(
            "Goal · ${state.label}",
            color = tint,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            lineHeight = 17.sp,
        )
    }
}

@Composable
internal fun GoalSummary(session: Session, modifier: Modifier = Modifier) {
    if (session.goal.isBlank()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        GoalLabel(session.goalState)
        Text(
            session.goal,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 14.sp,
            lineHeight = 19.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun GoalDialog(s: Session, close: () -> Unit, submit: (String, String?) -> Unit) {
    var text by remember { mutableStateOf(s.goal) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Project goal") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val state = s.goalState
                if (s.goal.isNotBlank()) {
                    GoalLabel(state)
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedTextField(
                    text,
                    { text = it },
                    Modifier.testTag("objective"),
                    label = { Text("Objective") },
                    minLines = 3,
                    maxLines = 6,
                )
                if (s.goal.isNotBlank()) {
                    state.action?.let { action ->
                        TextButton(onClick = { submit(action, null) }) {
                            Text(if (action == "pause") "Pause" else "Resume")
                        }
                    }
                    if (state != GoalState.Clearing)
                        TextButton(onClick = { submit("cancel", null) }) {
                            Text(
                                if (state == GoalState.Completed) "Clear goal" else "Cancel goal",
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank() && text.length <= 16000,
                onClick = { submit("set", text) },
            ) {
                Text("Set goal")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Close") } },
    )
}
