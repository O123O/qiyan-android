package dev.qiyan.app

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.*

@Composable
fun Setup(client: Client) {
    val activity = LocalActivity.current as MainActivity
    val screen = activity.screen
    val colors = MaterialTheme.colorScheme
    var manual by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    val busy = client.link == Link.Connecting
    val canReturn = client.hosts.routes.isNotEmpty()
    fun cancel() {
        screen.pendingInvite = null
        client.forget()
        if (canReturn) client.hosts.drop(client)
    }
    BackHandler(canReturn || busy) { cancel() }
    screen.invitationFor(client)?.let { invite ->
        AlertDialog(
            onDismissRequest = { screen.pendingInvite = null },
            title = { Text("Link this phone?") },
            text = {
                Text(
                    (if (invite.certificate == null)
                        "Confirm this is your QiYan server before continuing."
                    else
                        "This code includes a private server certificate. Only continue if you got the code directly from your own computer.") +
                        "\n\n" +
                        invite.origin
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        text = ""
                        manual = false
                        activity.confirmInvitation(client, invite)
                    }
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(onClick = { screen.pendingInvite = null }) { Text("Cancel") }
            },
        )
    }
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 30.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Logo(76)
        Spacer(Modifier.height(22.dp))
        Text(
            if (!busy) "Link to QiYan"
            else if (client.fingerprint.isEmpty()) "Connecting…" else "Check the code",
            color = colors.primary,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-1).sp,
            fontSize = 32.sp,
        )
        Spacer(Modifier.height(10.dp))
        if (busy) {
            Text(client.server, color = colors.onSurfaceVariant)
            if (client.fingerprint.isNotEmpty()) {
                Spacer(Modifier.height(24.dp))
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    color = colors.secondaryContainer,
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(vertical = 26.dp),
                    ) {
                        Text(
                            client.fingerprint,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                            modifier = Modifier.testTag("fingerprint"),
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    "Compare this code with Linked devices in the Web UI. Approve only if both codes match.",
                    lineHeight = 24.sp,
                )
            }
            Spacer(Modifier.height(24.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = ::cancel) { Text("Cancel") }
        } else {
            Text(
                "Open Linked devices in the QiYan Web UI and choose Link a phone.",
                color = colors.onSurfaceVariant,
                fontSize = 17.sp,
                lineHeight = 25.sp,
            )
            Spacer(Modifier.height(24.dp))
            if (manual) {
                OutlinedTextField(
                    text,
                    { text = it },
                    Modifier.fillMaxWidth().testTag("invitation"),
                    label = { Text("Pairing code") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(16.dp),
                )
                Spacer(Modifier.height(14.dp))
            }
            client.error?.let {
                Text(it, color = colors.error, modifier = Modifier.padding(bottom = 12.dp))
            }
            Button(
                onClick = {
                    if (manual) screen.parseInvitation(client, text)
                    else activity.scanInvitation(client)
                },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(if (manual) "Link phone" else "Scan QR code", fontSize = 17.sp)
            }
            TextButton(
                onClick = {
                    manual = !manual
                    client.error = null
                    text = ""
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (manual) "Use the camera" else "Enter pairing code")
            }
            if (canReturn)
                TextButton(onClick = ::cancel, modifier = Modifier.fillMaxWidth()) {
                    Text("Back to servers")
                }
            Spacer(Modifier.height(22.dp))
            Text(
                "Each phone has its own key. You can revoke access from the Web UI at any time.",
                fontSize = 14.sp,
                lineHeight = 21.sp,
                color = colors.onSurfaceVariant,
            )
            AppVersion(Modifier.padding(top = 16.dp))
        }
    }
}
