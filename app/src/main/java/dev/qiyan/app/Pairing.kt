package dev.qiyan.app

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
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
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
fun Setup(client: Client) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var manual by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<Invitation?>(null) }
    val busy = client.link == Link.Connecting
    val canReturn = client.hosts.routes.isNotEmpty()
    fun cancel() {
        client.forget()
        if (canReturn) client.hosts.drop(client)
    }
    BackHandler(canReturn || busy) { cancel() }
    val permit =
        rememberLauncherForActivityResult(RequestPermission()) {
            pending?.let(client::pair)
            pending = null
        }
    fun parse(raw: String) {
        pending = invitation(raw)
        client.error =
            if (pending == null) "Use a QiYan pairing code from an HTTPS server or a local tunnel."
            else null
    }
    val scan =
        rememberLauncherForActivityResult(ScanContract()) { result ->
            result.contents?.let(::parse)
        }
    pending?.let { invite ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Link this phone?") },
            text = {
                Text("Confirm this is your QiYan server before continuing.\n\n" + invite.origin)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        text = ""
                        manual = false
                        if (
                            Build.VERSION.SDK_INT >= 37 &&
                                ctx.checkSelfPermission(LOCAL) != PackageManager.PERMISSION_GRANTED
                        )
                            permit.launch(LOCAL)
                        else {
                            pending = null
                            client.pair(invite)
                        }
                    }
                ) {
                    Text("Continue")
                }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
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
                    if (manual) parse(text)
                    else
                        scan.launch(
                            ScanOptions()
                                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setBeepEnabled(false)
                                .setOrientationLocked(false)
                                .setPrompt("Scan the code in Linked devices")
                        )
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
        }
    }
}
