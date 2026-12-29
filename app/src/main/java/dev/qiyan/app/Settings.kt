package dev.qiyan.app

import android.app.KeyguardManager
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.LocalTime

@Composable
private fun Toggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), fontSize = 16.sp)
        Switch(checked, onChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(client: Client, close: () -> Unit) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val alerts = client.alerts
    var granted by remember { mutableStateOf(ctx.canNotify()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(ctx) {
        granted = ctx.canNotify()
        onPauseOrDispose {}
    }
    var denied by remember { mutableStateOf(false) }
    val permit =
        rememberLauncherForActivityResult(RequestPermission()) {
            granted = it
            denied = !it
        }
    fun systemSettings() {
        ctx.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        )
    }
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Logo(40)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text("Connection", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    Text(client.server, color = colors.onSurfaceVariant, fontSize = 13.sp)
                }
                if (!client.online)
                    TextButton(
                        onClick = {
                            client.connect()
                            close()
                        }
                    ) {
                        Text("Retry")
                    }
                TextButton(
                    onClick = {
                        client.disconnect()
                        close()
                    }
                ) {
                    Text("Disconnect", color = colors.error)
                }
            }
            Spacer(Modifier.height(18.dp))
            Text("Notifications", color = colors.primary, fontWeight = FontWeight.Bold)
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = colors.surfaceContainer,
                modifier = Modifier.padding(vertical = 10.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    if (!granted) {
                        Button(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= 33 && !denied) permit.launch(POST)
                                else systemSettings()
                            }
                        ) {
                            Text(if (denied) "Open Android settings" else "Enable notifications")
                        }
                    } else {
                        if (client.push.config != null) {
                            Toggle("Google push alerts", client.push.enabled) {
                                if (it) client.push.start()
                                else {
                                    client.push.stop()
                                    client.syncPush()
                                }
                            }
                            Text(
                                client.push.message.ifEmpty {
                                    "Uses this server’s Firebase project. Google receives a delivery ID, a random event ID and any encrypted preview."
                                },
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = colors.onSurfaceVariant,
                            )
                            HorizontalDivider(
                                Modifier.padding(top = 10.dp),
                                color = colors.outlineVariant,
                            )
                        }
                        if (client.pushAvailable && client.push.config == null) {
                            Text(
                                "Google push needs Android configuration on this server. You can still use background monitoring.",
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        if (!alerts.locked) {
                            Toggle("Rich notifications", alerts.previews) {
                                alerts.previews(it)
                                client.connect()
                            }
                            Text(
                                "Show the worker, task status and up to 160 characters of the reply when unlocked. Push previews are encrypted for this phone.",
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = colors.onSurfaceVariant,
                            )
                            HorizontalDivider(Modifier.padding(top = 10.dp))
                        }
                        Toggle("Background monitoring", alerts.watching) { alerts.watch(it) }
                        Text(
                            "Keep a live status notification and stay connected after closing the app. Uses more battery.",
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = colors.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(color = colors.outlineVariant)
                        Toggle("Quiet hours", alerts.quiet) { alerts.schedule(it) }
                        if (alerts.quiet) {
                            Row {
                                for (from in listOf(true, false)) {
                                    val time = if (from) alerts.start else alerts.end
                                    OutlinedButton(
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            TimePickerDialog(
                                                    ctx,
                                                    { _, h, m ->
                                                        val minute = h * 60 + m
                                                        if (from)
                                                            alerts.schedule(true, from = minute)
                                                        else alerts.schedule(true, to = minute)
                                                    },
                                                    time / 60,
                                                    time % 60,
                                                    true,
                                                )
                                                .show()
                                        },
                                    ) {
                                        Text(
                                            (if (from) "From " else "Until ") +
                                                LocalTime.ofSecondOfDay(time * 60L)
                                        )
                                    }
                                    if (from) Spacer(Modifier.width(8.dp))
                                }
                            }
                            if (alerts.start == alerts.end)
                                Text("Choose different times to silence alerts.", fontSize = 13.sp)
                        }
                    }
                    TextButton(onClick = ::systemSettings) { Text("Sounds & Android settings") }
                }
            }
            if (
                Build.VERSION.SDK_INT >= 30 &&
                    (ctx.getSystemService(KeyguardManager::class.java).isDeviceSecure ||
                        alerts.locked)
            ) {
                Toggle("Require unlock", alerts.locked) {
                    alerts.lock(it)
                    if (alerts.previews) client.connect()
                    StatusWidget.render(ctx)
                }
                Text(
                    "Use biometrics or screen lock when opening QiYan. Hides worker names and previews and disables quick actions.",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = colors.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(18.dp))
            Text("Mute conversations", fontWeight = FontWeight.Bold, color = colors.primary)
            client.sessions.forEach { s ->
                Toggle(s.title, s.key in alerts.muted) {
                    alerts.mute(s.key, it)
                    if (client.push.enabled) client.syncPush()
                }
            }
            Spacer(Modifier.height(12.dp))
            Button(onClick = close, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text("Done")
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}
