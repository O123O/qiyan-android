package dev.qiyan.app

import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.Markwon
import kotlinx.coroutines.launch

private val navy = Color(0xff073361)
private val coral = Color(0xffcc401d)
private val colors
    @Composable get() = MaterialTheme.colorScheme
private val muted
    @Composable get() = colors.onSurfaceVariant
private const val LOCAL = "android.permission.ACCESS_LOCAL_NETWORK"

private val LocalMarkdown = staticCompositionLocalOf<Markwon> { error("Missing markdown renderer") }

class MainActivity : ComponentActivity() {
    private val screen by viewModels<Screen>()
    private val client
        get() = screen.client

    private var gated by mutableStateOf(false)
    private var prompt: android.os.CancellationSignal? = null

    override fun onResume() {
        super.onResume()
        if (client.alerts.watching && client.alerts.service == null) client.alerts.watch(true)
        if (gated) unlock()
    }

    override fun onStop() {
        if (!isChangingConfigurations && client.alerts.locked) gated = true
        super.onStop()
    }

    override fun onDestroy() {
        prompt?.cancel()
        super.onDestroy()
    }

    private fun unlock() {
        if (Build.VERSION.SDK_INT < 30 || prompt != null) return
        val signal = android.os.CancellationSignal()
        prompt = signal
        android.hardware.biometrics.BiometricPrompt.Builder(this)
            .setTitle("Unlock QiYan")
            .setAllowedAuthenticators(
                android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
            .authenticate(
                signal,
                mainExecutor,
                object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult
                    ) {
                        prompt = null
                        gated = false
                    }

                    override fun onAuthenticationError(code: Int, message: CharSequence) {
                        prompt = null
                    }
                },
            )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        gated = client.alerts.locked
        if (savedInstanceState == null)
            intent.getStringExtra("conversation")?.let(client::openFromNotification)
        setContent {
            val palette =
                if (isSystemInDarkTheme())
                    darkColorScheme(
                        primary = Color(0xffa5ccff),
                        secondary = Color(0xffff997b),
                        surface = Color(0xff101922),
                        surfaceContainer = Color(0xff1c2835),
                        onSurfaceVariant = Color(0xffa9bac9),
                        secondaryContainer = Color(0xff233b54),
                        outlineVariant = Color(0xff304253),
                    )
                else
                    lightColorScheme(
                        primary = navy,
                        secondary = coral,
                        surface = Color(0xfff6f8fb),
                        surfaceContainer = Color.White,
                        onSurface = Color(0xff132b44),
                        onSurfaceVariant = Color(0xff58697b),
                        secondaryContainer = Color(0xffe4effb),
                        outlineVariant = Color(0xffe1e6e9),
                    )
            val renderer = remember { Markwon.create(this) }
            CompositionLocalProvider(LocalMarkdown provides renderer) {
                MaterialTheme(colorScheme = palette) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(
                            Modifier.safeDrawingPadding().imePadding(),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                                if (gated && client.alerts.locked) {
                                    Column(
                                        Modifier.fillMaxSize(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                    ) {
                                        Logo(70)
                                        Spacer(Modifier.height(22.dp))
                                        Button(onClick = { unlock() }) { Text("Unlock QiYan") }
                                        TextButton(
                                            onClick = {
                                                client.forget()
                                                gated = false
                                            }
                                        ) {
                                            Text("Disconnect")
                                        }
                                    }
                                } else if (
                                    client.link == Link.Setup || client.link == Link.Connecting
                                )
                                    Setup(client)
                                else {
                                    client.error?.let { message ->
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .background(colors.errorContainer)
                                                .padding(start = 16.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                message,
                                                Modifier.weight(1f),
                                                color = colors.onErrorContainer,
                                            )
                                            TextButton(onClick = { client.error = null }) {
                                                Text("Dismiss")
                                            }
                                        }
                                    }
                                    val active = client.selected
                                    if (active == null) Conversations(client)
                                    else
                                        key(active.key, active.mapping) {
                                            SlideIn { Chat(client, active) }
                                        }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("conversation")?.let(client::openFromNotification)
    }
}

@Composable
fun Logo(size: Int) {
    Image(painterResource(R.drawable.qiyan), null, Modifier.size(size.dp).clip(CircleShape))
}

@Composable
private fun Setup(client: Client) {
    var address by remember { mutableStateOf(client.server) }
    var reveal by remember { mutableStateOf(false) }
    var secret by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    val busy = client.link == Link.Connecting
    val permission =
        rememberLauncherForActivityResult(RequestPermission()) {
            client.login(address, secret)
        }
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Logo(84)
        Spacer(Modifier.height(18.dp))
        Text("QiYan", fontSize = 36.sp, fontWeight = FontWeight.Bold, color = colors.primary)
        Text(
            "Connect to your assistant",
            fontSize = 17.sp,
            color = muted,
            modifier = Modifier.padding(top = 4.dp, bottom = 30.dp),
        )
        OutlinedTextField(
            address,
            { address = it },
            Modifier.fillMaxWidth().testTag("server"),
            singleLine = true,
            enabled = !busy,
            leadingIcon = { Glyph(Symbol.Code) },
            label = { Text("Server address") },
            placeholder = { Text("https://qiyan.example.org") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            shape = RoundedCornerShape(16.dp),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            secret,
            { secret = it },
            Modifier.fillMaxWidth().testTag("token"),
            singleLine = true,
            enabled = !busy,
            label = { Text("Web access token") },
            visualTransformation =
                if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
            leadingIcon = { Icon(Icons.Default.Lock, null, Modifier.size(19.dp)) },
            trailingIcon = {
                IconButton(onClick = { reveal = !reveal }) {
                    Glyph(
                        if (reveal) Symbol.Hidden else Symbol.Eye,
                        if (reveal) "Hide token" else "Show token",
                    )
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            shape = RoundedCornerShape(16.dp),
        )
        Text(
            if (address.trim().startsWith("http://", true))
                "HTTP sends your token in clear text. Only connect over a trusted VPN or local tunnel."
            else "Use your QiYan Web UI address and the token from data/web-token.",
            Modifier.fillMaxWidth().padding(vertical = 14.dp),
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = muted,
        )
        client.error?.let {
            Text(it, color = colors.error, modifier = Modifier.padding(bottom = 14.dp))
        }
        Button(
            onClick = {
                if (
                    Build.VERSION.SDK_INT >= 37 &&
                        ctx.checkSelfPermission(LOCAL) != PackageManager.PERMISSION_GRANTED
                )
                    permission.launch(LOCAL)
                else client.login(address, secret)
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(54.dp),
            shape = RoundedCornerShape(16.dp),
        ) {
            Text(if (busy) "Connecting…" else "Connect", fontSize = 17.sp)
            if (!busy) {
                Spacer(Modifier.width(10.dp))
                Glyph(Symbol.Arrow, size = 19)
            }
        }
        if (busy) TextButton(onClick = client::forget) { Text("Cancel") }
    }
}

@Composable
private fun Dot(status: String) {
    val color =
        when (status) {
            "working",
            "online" -> Color(0xff24936c)
            "idle" -> muted
            "waiting" -> Color(0xffcd8428)
            else -> colors.secondary
        }
    Box(Modifier.size(8.dp).background(color, CircleShape))
}

@Composable
private fun Status(status: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Dot(status)
        Text(status.replaceFirstChar { it.uppercase() }, color = muted, fontSize = 13.sp)
    }
}

@Composable
private fun Conversations(client: Client) {
    var settings by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    if (settings) SettingsSheet(client) { settings = false }
    var search by remember { mutableStateOf(false) }
    BackHandler(search) {
        search = false
        query = ""
    }
    SlideIn {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Status(if (client.online) "online" else "reconnecting")
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = {
                        search = !search
                        query = ""
                    }
                ) {
                    Icon(if (search) Icons.Default.Close else Icons.Default.Search, "Search")
                }
                IconButton(onClick = { settings = true }) {
                    Glyph(Symbol.Settings, "Connection settings")
                }
            }
            Text(
                "Conversations",
                Modifier.padding(start = 20.dp, bottom = 18.dp),
                fontSize = 31.sp,
                letterSpacing = (-.9).sp,
                fontWeight = FontWeight.Bold,
            )
            androidx.compose.animation.AnimatedVisibility(search) {
                val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp).focusRequester(focus),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    placeholder = { Text("Search projects or assistants") },
                    shape = CircleShape,
                )
            }
            val matches =
                client.sessions.filter {
                    it.title.contains(query, true) ||
                        it.project.contains(query, true) ||
                        it.provider.contains(query, true)
                }
            LazyColumn(
                contentPadding =
                    PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                matches
                    .firstOrNull { !it.worker }
                    ?.let { assistant ->
                        item(key = "qiyan") {
                            Surface(
                                onClick = { client.select(assistant) },
                                shape = RoundedCornerShape(24.dp),
                                color = navy,
                                contentColor = Color.White,
                            ) {
                                Box {
                                    Landscape(Modifier.matchParentSize())
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .padding(horizontal = 18.dp, vertical = 27.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Logo(52)
                                        Column(Modifier.weight(1f).padding(start = 13.dp)) {
                                            Text(
                                                "QiYan",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 22.sp,
                                                letterSpacing = (-.4).sp,
                                            )
                                            Text(
                                                if (assistant.status == "working") "Working…"
                                                else "Personal assistant",
                                                color = Color(0xffd6e8fa),
                                                fontSize = 14.sp,
                                            )
                                        }
                                        Box(
                                            Modifier.size(32.dp)
                                                .background(Color.White.copy(.15f), CircleShape),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Glyph(Symbol.Arrow, size = 18)
                                        }
                                    }
                                }
                            }
                        }
                    }
                val workers = matches.filter { it.worker }.sortedByDescending { it.activityAt }
                item(key = "heading") {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 2.dp, top = 16.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Project sessions",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 18.sp,
                            letterSpacing = (-.3).sp,
                        )
                        Text(
                            workers.size.toString(),
                            Modifier.padding(start = 9.dp)
                                .background(colors.secondaryContainer, CircleShape)
                                .padding(horizontal = 8.dp, vertical = 1.dp),
                            color = colors.primary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                        )
                    }
                }
                if (workers.isEmpty())
                    item {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 46.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Glyph(Symbol.Chat, tint = muted, size = 32)
                                Text(
                                    if (query.isEmpty()) "Ask QiYan to start a project."
                                    else "No matching sessions.",
                                    Modifier.padding(top = 12.dp),
                                    color = muted,
                                )
                            }
                        }
                    }
                items(workers, key = { it.key }) { session ->
                    Surface(
                        onClick = { client.select(session) },
                        shape = RoundedCornerShape(20.dp),
                        color = colors.surfaceContainer,
                        modifier = Modifier.animateItem(),
                        border = BorderStroke(1.dp, colors.outlineVariant),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Avatar(session)
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                    Text(
                                        session.title,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        listOf(
                                                session.provider.replaceFirstChar {
                                                    it.uppercase()
                                                },
                                                session.model,
                                            )
                                            .filter { it.isNotEmpty() }
                                            .joinToString(" · "),
                                        fontSize = 13.sp,
                                        color = muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                StatusPill(session.status)
                            }
                            if (session.goal.isNotBlank())
                                Row(
                                    Modifier.padding(top = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Glyph(Symbol.Goal, tint = colors.secondary, size = 16)
                                    Text(
                                        session.goal,
                                        Modifier.padding(start = 8.dp),
                                        fontSize = 14.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            if (session.project.isNotBlank())
                                Row(
                                    Modifier.padding(top = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        session.host,
                                        color = muted,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        modifier = Modifier.widthIn(max = 94.dp),
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text("  /  ", color = muted, fontSize = 12.sp)
                                    Text(
                                        session.project.trimEnd('/').substringAfterLast('/'),
                                        Modifier.weight(1f),
                                        color = muted,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        session.activityAt.shortTime(),
                                        fontSize = 12.sp,
                                        color = muted,
                                    )
                                }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GoalDialog(client: Client, s: Session, close: () -> Unit) {
    var text by remember { mutableStateOf(s.goal) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Project goal") },
        text = {
            Column {
                OutlinedTextField(
                    text,
                    { text = it },
                    Modifier.testTag("objective"),
                    label = { Text("Objective") },
                    minLines = 3,
                )
                if (s.goal.isNotEmpty()) {
                    val paused = s.goalStatus == "paused"
                    TextButton(
                        onClick = {
                            client.goal(if (paused) "resume" else "pause")
                            close()
                        }
                    ) {
                        Text(if (paused) "Resume" else "Pause")
                    }
                    TextButton(
                        onClick = {
                            client.goal("cancel")
                            close()
                        }
                    ) {
                        Text("Cancel goal", color = colors.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank() && text.length <= 16000,
                onClick = {
                    client.goal("set", text)
                    close()
                },
            ) {
                Text("Set goal")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
private fun Chat(client: Client, s: Session) {
    BackHandler { client.select(null) }
    var goal by remember { mutableStateOf(false) }
    var stop by remember { mutableStateOf(false) }
    if (goal) GoalDialog(client, s) { goal = false }
    if (stop)
        AlertDialog(
            onDismissRequest = { stop = false },
            title = { Text("Stop this turn?") },
            text = { Text("Queued messages will still run.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        client.interrupt()
                        stop = false
                    }
                ) {
                    Text("Stop")
                }
            },
            dismissButton = { TextButton(onClick = { stop = false }) { Text("Cancel") } },
        )
    client.trace?.let {
        AlertDialog(
            onDismissRequest = { client.trace = null },
            title = { Text("Reasoning trace") },
            text = {
                SelectionContainer { Text(it, Modifier.verticalScroll(rememberScrollState())) }
            },
            confirmButton = { TextButton(onClick = { client.trace = null }) { Text("Close") } },
        )
    }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val nearBottom by remember {
        derivedStateOf {
            scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset < 60
        }
    }
    val last = client.rows.lastOrNull()?.id
    // In reverse layout the previous first row is anchored by key. Even a single
    // frame can insert several rows, so remember whether the reader was following.
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(scroll) {
        scroll.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) follow = false
        }
    }
    LaunchedEffect(nearBottom, scroll.isScrollInProgress) {
        if (nearBottom && !scroll.isScrollInProgress) follow = true
    }
    LaunchedEffect(last) { if (follow) scroll.scrollToItem(0) }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { client.select(null) }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
            }
            Avatar(s, 36)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(
                    s.title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (!client.online) "Reconnecting…"
                    else
                        listOf(s.status, s.model.ifBlank { s.provider }, s.effort)
                            .filter { it.isNotEmpty() }
                            .joinToString(" · "),
                    color = muted,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
            }
            if (client.error != null || !client.online)
                IconButton(onClick = client::refresh) {
                    Icon(Icons.Default.Refresh, "Refresh conversation")
                }
            if (s.worker)
                IconButton(enabled = client.online, onClick = { goal = true }) {
                    Glyph(
                        Symbol.Goal,
                        "Goal",
                        tint = if (s.goal.isEmpty()) muted else colors.secondary,
                    )
                }
            if (
                s.status == "working" ||
                    client.rows.lastOrNull()?.state == "streaming" ||
                    client.status.isNotEmpty()
            )
                IconButton(enabled = client.online, onClick = { stop = true }) {
                    Glyph(Symbol.Stop, "Stop turn", tint = colors.secondary)
                }
        }
        HorizontalDivider(color = colors.outlineVariant)
        if (s.goal.isNotEmpty())
            Surface(
                color = colors.secondaryContainer,
                onClick = { if (client.online) goal = true },
            ) {
                Row(Modifier.fillMaxWidth().padding(12.dp)) {
                    Glyph(Symbol.Goal, tint = colors.primary, size = 18)
                    Text(
                        s.goal,
                        Modifier.padding(start = 10.dp),
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        Box(Modifier.weight(1f).fillMaxWidth().background(colors.surfaceContainer)) {
            if (client.rows.isEmpty()) {
                if (client.loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
                else if (client.error != null)
                    TextButton(
                        onClick = client::refresh,
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        Text("Retry")
                    }
                else Text("Start a conversation", Modifier.align(Alignment.Center), color = muted)
            }
            LazyColumn(
                Modifier.fillMaxSize().testTag("timeline"),
                state = scroll,
                reverseLayout = true,
                contentPadding = PaddingValues(18.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                items(client.rows.asReversed(), key = { it.id }, contentType = { it.role }) { row ->
                    Bubble(row, s, client)
                }
                if (client.history)
                    item("older") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(
                                enabled = client.online && !client.loading,
                                onClick = client::older,
                            ) {
                                Text(if (client.loading) "Loading…" else "Load older")
                            }
                        }
                    }
            }
            if (!nearBottom)
                SmallFloatingActionButton(
                    onClick = {
                        follow = true
                        scope.launch { scroll.animateScrollToItem(0) }
                    },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                    containerColor = colors.secondaryContainer,
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, "Latest")
                }
        }
        if (client.status.isNotBlank())
            Row(
                Modifier.padding(start = 18.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(
                    client.status,
                    Modifier.padding(horizontal = 10.dp),
                    maxLines = 2,
                    fontSize = 13.sp,
                    color = muted,
                )
            }
        Composer(client, s) {
            follow = true
            client.send()
            scope.launch { scroll.scrollToItem(0) }
        }
    }
}

private val markup = setOf('*', '_', '#', '>', '~', '`', '[', '\n', '\\')

@Composable
private fun Markdown(body: String) {
    if (!remember(body) { body.any { it in markup } }) {
        Text(body, fontSize = 16.sp, lineHeight = 24.sp)
        return
    }
    val color = colors.onSurface.toArgb()
    val renderer = LocalMarkdown.current
    val dark = isSystemInDarkTheme()
    AndroidView(
        factory = {
            TextView(it).apply {
                textSize = 16f
                setLineSpacing(0f, 1.25f)
                setTextIsSelectable(true)
            }
        },
        modifier = Modifier.fillMaxWidth().semantics { text = AnnotatedString(body) },
        onReset = { it.tag = null },
        update = { view ->
            view.setTextColor(color)
            if (view.tag != body) {
                // Do not dispatch arbitrary schemes or open files from agent output.
                val styled = android.text.SpannableString(renderer.toMarkdown(body))
                styled
                    .getSpans(0, styled.length, android.text.style.ClickableSpan::class.java)
                    .forEach { styled.removeSpan(it) }
                highlight(styled, dark)
                view.text = styled
                view.tag = body
            }
        },
    )
}

@Composable
private fun Composer(client: Client, s: Session, onSend: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant),
        shape = RoundedCornerShape(28.dp),
    ) {
        Row(
            Modifier.padding(4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Attach(client, s)
            BasicTextField(
                value = client.draft,
                onValueChange = { client.draft = it },
                modifier =
                    Modifier.weight(1f)
                        .testTag("composer")
                        .padding(end = 8.dp, top = 12.dp, bottom = 12.dp),
                maxLines = 6,
                cursorBrush = SolidColor(colors.primary),
                textStyle =
                    TextStyle(fontSize = 16.sp, lineHeight = 24.sp, color = colors.onSurface),
                decorationBox = { field ->
                    Box {
                        if (client.draft.isEmpty())
                            Text(
                                "Message ${s.title}",
                                color = muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        field()
                    }
                },
            )
            FilledIconButton(
                enabled =
                    client.online &&
                        !client.uploading &&
                        !client.sending &&
                        client.draft.isNotBlank(),
                onClick = onSend,
                colors =
                    IconButtonDefaults.filledIconButtonColors(
                        disabledContainerColor = colors.secondaryContainer,
                        disabledContentColor = muted,
                    ),
            ) {
                if (client.sending)
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Glyph(Symbol.Up, "Send")
            }
        }
    }
}

@Composable
private fun Bubble(row: Row, s: Session, client: Client) {
    val mine = row.role == "you"
    val agent = row.role == "agent"
    val time = remember(row.at) { row.at.shortTime() }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
    ) {
        if (agent) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(s, 26)
                Text(
                    row.author.ifEmpty { s.title },
                    color = colors.primary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp).widthIn(max = 114.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(time, color = muted, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                if (
                    s.worker &&
                        s.provider in setOf("cursor", "pi") &&
                        row.turn.isNotEmpty() &&
                        row.state == "complete"
                ) {
                    Row(
                        Modifier.clip(CircleShape)
                            .clickable(enabled = client.online) { client.showTrace(row.turn) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(Symbol.Spark, tint = muted, size = 15)
                        Text(
                            "Trace",
                            Modifier.padding(start = 5.dp),
                            fontSize = 13.sp,
                            color = muted,
                        )
                    }
                }
                val clipboard = LocalClipboard.current
                val scope = rememberCoroutineScope()
                var copied by remember { mutableStateOf(false) }
                if (row.state == "complete")
                    Box(
                        Modifier.clip(CircleShape)
                            .clickable {
                                scope.launch {
                                    clipboard.setClipEntry(
                                        ClipEntry(ClipData.newPlainText("QiYan", row.body))
                                    )
                                    copied = true
                                    kotlinx.coroutines.delay(1600)
                                    copied = false
                                }
                            }
                            .padding(8.dp)
                    ) {
                        if (copied)
                            Icon(Icons.Default.Check, "Copied", Modifier.size(17.dp), tint = muted)
                        else Glyph(Symbol.Copy, "Copy message", muted, 17)
                    }
            }
            Spacer(Modifier.height(5.dp))
            if (row.state == "streaming")
                SelectionContainer { Text(row.body, fontSize = 16.sp, lineHeight = 24.sp) }
            else Markdown(row.body)
            if (row.status in setOf("failed", "interrupted"))
                Text(row.status, color = colors.error, fontSize = 13.sp)
        } else if (mine) {
            Surface(
                color = colors.secondaryContainer,
                shape = RoundedCornerShape(20.dp, 20.dp, 5.dp, 20.dp),
                modifier = Modifier.fillMaxWidth(.88f).wrapContentWidth(Alignment.End),
            ) {
                SelectionContainer {
                    Text(
                        row.body,
                        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        fontSize = 16.sp,
                        lineHeight = 23.sp,
                        color = colors.onSurface,
                    )
                }
            }
            Text(
                if (row.state == "pending") "Queued" else time,
                Modifier.padding(top = 3.dp, end = 2.dp),
                color = muted,
                fontSize = 12.sp,
            )
        } else SelectionContainer { Text(row.body, color = muted, fontSize = 14.sp) }
    }
}
