package dev.qiyan.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

private val colorNames = listOf("Blue", "Teal", "Violet", "Amber", "Rose", "Green")

@Composable
fun NameServer(client: Client, fresh: Boolean = false, close: () -> Unit) {
    var name by remember(client) { mutableStateOf(client.name) }
    var color by remember(client) { mutableIntStateOf(client.color) }
    val conflict =
        client.hosts.clients.any { it !== client && it.name.equals(name.trim(), ignoreCase = true) }
    val save = {
        client.hosts.rename(client, name, color)
        close()
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (fresh) "Name this server" else "Edit server") },
        text = {
            Column {
                Text(
                    "This name and color stay on this phone.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(18.dp))
                OutlinedTextField(
                    name,
                    { if (it.length <= 32 && it.none(Char::isISOControl)) name = it },
                    Modifier.fillMaxWidth().testTag("server-name"),
                    singleLine = true,
                    label = { Text("Server name") },
                    shape = RoundedCornerShape(14.dp),
                    isError = conflict,
                )
                if (conflict)
                    Text("Choose a different name.", color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    swatches.forEachIndexed { i, value ->
                        Box(
                            Modifier.weight(1f)
                                .height(48.dp)
                                .clickable { color = i }
                                .semantics { contentDescription = colorNames[i] },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(30.dp).background(Color(value), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (color == i)
                                    Icon(
                                        Icons.Default.Check,
                                        null,
                                        tint = Color.White,
                                        modifier = Modifier.size(19.dp),
                                    )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = save, enabled = name.isNotBlank() && !conflict) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = close) { Text(if (fresh) "Use default" else "Cancel") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerPicker(client: Client, modifier: Modifier = Modifier) {
    val owner = client.hosts
    val colors = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Client?>(null) }
    val accent = Color(swatches[client.color])
    Surface(
        onClick = { open = true },
        modifier = modifier.height(40.dp).semantics { contentDescription = "Switch server" },
        color = accent.copy(alpha = .12f),
        shape = CircleShape,
    ) {
        Row(
            Modifier.padding(start = 13.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(10.dp).background(accent, CircleShape))
            Text(
                client.name,
                Modifier.padding(horizontal = 8.dp).weight(1f, fill = false),
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(20.dp))
        }
    }
    if (open)
        ModalBottomSheet(
            onDismissRequest = { open = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.surface,
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 22.dp)
            ) {
                Text("Servers", fontSize = 25.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(18.dp))
                owner.clients
                    .filter { it.route in owner.routes }
                    .forEach { entry ->
                        val tint = Color(swatches[entry.color])
                        val selected = client === entry
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color =
                                if (selected) tint.copy(alpha = .12f) else colors.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Row(
                                    Modifier.weight(1f)
                                        .clickable {
                                            open = false
                                            owner.activate(entry)
                                        }
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier.size(40.dp).background(tint, CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (selected)
                                            Icon(
                                                Icons.Default.Check,
                                                "Selected",
                                                tint = Color.White,
                                            )
                                        else
                                            Text(
                                                entry.name
                                                    .substring(
                                                        0,
                                                        entry.name.offsetByCodePoints(0, 1),
                                                    )
                                                    .uppercase(),
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                            )
                                    }
                                    Column(Modifier.padding(start = 13.dp)) {
                                        Text(
                                            entry.name,
                                            fontSize = 17.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            when {
                                                entry.online -> "Online"
                                                entry.resuming -> "Syncing…"
                                                entry.lookupFailed -> "Cannot resolve server name"
                                                else -> "Reconnecting…"
                                            },
                                            fontSize = 13.sp,
                                            color = colors.onSurfaceVariant,
                                        )
                                        Text(
                                            entry.server,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = colors.onSurfaceVariant,
                                        )
                                    }
                                }
                                IconButton(onClick = { editing = entry }) {
                                    Icon(
                                        Icons.Default.Edit,
                                        "Edit " + entry.name,
                                        tint = colors.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        open = false
                        owner.add()
                    },
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Link another server")
                }
            }
            editing?.let { entry ->
                if (entry in owner.clients) NameServer(entry) { editing = null }
            }
        }
}
