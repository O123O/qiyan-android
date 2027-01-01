package dev.qiyan.app

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.noties.markwon.Markwon
import kotlinx.coroutines.launch

private val navy = Color(0xff073361)
private val coral = Color(0xffcc401d)
private val colors
    @Composable get() = MaterialTheme.colorScheme
private val muted
    @Composable get() = colors.onSurfaceVariant
const val LOCAL = "android.permission.ACCESS_LOCAL_NETWORK"

private val LocalMarkdown = staticCompositionLocalOf<Markwon> { error("Missing markdown renderer") }

class MainActivity : ComponentActivity() {
    internal val screen by viewModels<Screen>()
    private val client
        get() = screen.client

    // The app lock removes Chat and Setup while an external activity is open.
    private val saveDocument =
        registerForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.CreateDocument(
                "application/octet-stream"
            )
        ) {
            screen.saveResult(it)
        }

    internal fun saveCopy(target: FileTarget, content: FileResult.Ready) {
        val active = client
        if (active.readOnly || screen.saving != null || target.session(active) == null) return
        try {
            // Hold a read handle across the document picker. Locking QiYan can
            // dispose the viewer and unlink its temporary file in the meantime.
            screen.saving = PendingSave(active.route, target, content.input())
            saveDocument.launch(target.file.name)
        } catch (_: Exception) {
            screen.saveResult(null)
            android.widget.Toast.makeText(
                    this,
                    "Unable to prepare a copy",
                    android.widget.Toast.LENGTH_SHORT,
                )
                .show()
        }
    }

    private val document = registerForActivityResult(OpenDocument()) { screen.documentResult(it) }
    private val scan = registerForActivityResult(ScanContract()) { screen.scanResult(it.contents) }
    private val localPermission =
        registerForActivityResult(RequestPermission()) {
            // Public HTTPS servers can still be reached without local network access.
            screen.permissionResult()
        }

    internal fun chooseDocument(source: Client, session: Session) {
        val current = screen.document
        if (current != null && current.uri == null) return
        if (source !== client || client.readOnly || !session.matches(client.selected)) return
        screen.document = PendingDocument(source.route, session.key, session.mapping)
        document.launch(arrayOf("*/*"))
    }

    internal fun scanInvitation(source: Client) {
        if (screen.scanning != null || screen.requestingPermission != null) return
        if (source !== client || source.link != Link.Setup) return
        screen.scanning = source.route
        scan.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setBeepEnabled(false)
                .setOrientationLocked(false)
                .setPrompt("Scan the code in Linked devices")
        )
    }

    internal fun confirmInvitation(source: Client, invite: Invitation) {
        if (screen.requestingPermission != null) return
        if (screen.invitationFor(source) !== invite) return
        screen.pendingInvite = null
        if (
            Build.VERSION.SDK_INT >= 37 &&
                checkSelfPermission(LOCAL) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            screen.requestingPermission = source.route to invite
            localPermission.launch(LOCAL)
        } else source.pair(invite)
    }

    private var gated by mutableStateOf(false)
    private val prompts = UnlockPrompts()
    private var unlockError by mutableStateOf<String?>(null)

    private fun lockScreen(quickReturn: Boolean = false) {
        prompts.reset()
        unlockError = null
        gated = client.alerts.locked
        if (gated) {
            client.hosts.foreground(false)
            screen.stop(quickReturn)
        }
    }

    private val screenEvents =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> lockScreen()
                    Intent.ACTION_USER_PRESENT -> unlock()
                }
            }
        }

    private fun deviceReady(): Boolean {
        val keyguard = getSystemService(KeyguardManager::class.java)
        return getSystemService(PowerManager::class.java).isInteractive &&
            !keyguard.isKeyguardLocked &&
            !keyguard.isDeviceLocked
    }

    override fun onStart() {
        super.onStart()
        if (!gated || !client.alerts.locked) screen.start()
        ContextCompat.registerReceiver(
            this,
            screenEvents,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_PRESENT) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onResume() {
        super.onResume()
        if (client.alerts.watching && client.alerts.service == null) client.alerts.watch(true)
        if (client.alerts.locked && !deviceReady()) lockScreen()
        // Lifecycle reaches RESUMED after onResume. Focus may already have returned.
        if (gated && client.alerts.locked) window.decorView.post { unlock() }
        else client.hosts.foreground(true)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) unlock()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        client.hosts.interact()
    }

    override fun onPause() {
        client.hosts.foreground(false)
        super.onPause()
    }

    override fun onStop() {
        unregisterReceiver(screenEvents)
        val quickReturn = !isFinishing && deviceReady()
        lockScreen(quickReturn)
        if (!isChangingConfigurations) screen.stop(quickReturn)
        super.onStop()
    }

    override fun onDestroy() {
        prompts.reset()
        super.onDestroy()
    }

    private fun unlock(manual: Boolean = false, credentialOnly: Boolean = false) {
        if (Build.VERSION.SDK_INT < 30 || !gated || !client.alerts.locked) return
        // Some phones resume the activity behind Keyguard, before the sensor is available.
        if (
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                !hasWindowFocus() ||
                !deviceReady()
        )
            return
        val signal = prompts.begin(manual) ?: return
        unlockError = null
        val authenticators =
            if (credentialOnly) Authenticators.DEVICE_CREDENTIAL
            else Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL
        try {
            BiometricPrompt.Builder(this)
                .setTitle("Unlock QiYan")
                .setAllowedAuthenticators(authenticators)
                .build()
                .authenticate(
                    signal,
                    mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(
                            result: BiometricPrompt.AuthenticationResult
                        ) {
                            if (!prompts.finish(signal) || !deviceReady()) return
                            gated = false
                            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
                                screen.start()
                            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                                client.hosts.foreground(true)
                        }

                        override fun onAuthenticationError(code: Int, message: CharSequence) {
                            if (!prompts.finish(signal)) return
                            if (
                                code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                                    code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                            )
                                unlockError = message.toString()
                        }
                    },
                )
        } catch (_: RuntimeException) {
            if (prompts.finish(signal))
                unlockError = "Could not open the system unlock prompt. Try again."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        gated = client.alerts.locked
        if (savedInstanceState == null) screen.open(intent, gated)
        setContent {
            if (Build.VERSION.SDK_INT < 33) {
                val secure = client.alerts.locked
                SideEffect {
                    val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
                    if (secure) window.addFlags(flag) else window.clearFlags(flag)
                }
            }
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
            val renderer = remember {
                Markwon.builder(this)
                    .usePlugin(io.noties.markwon.SoftBreakAddsNewLinePlugin.create())
                    .build()
            }
            CompositionLocalProvider(LocalMarkdown provides renderer) {
                MaterialTheme(colorScheme = palette) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(
                            Modifier.safeDrawingPadding().imePadding(),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            val client = screen.client
                            key(client.route) {
                                Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                                    if (gated && client.alerts.locked) {
                                        Column(
                                            Modifier.fillMaxSize(),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center,
                                        ) {
                                            Logo(70)
                                            Spacer(Modifier.height(22.dp))
                                            unlockError?.let {
                                                Text(
                                                    it,
                                                    color = colors.error,
                                                    modifier = Modifier.padding(16.dp),
                                                )
                                            }
                                            Button(onClick = { unlock(manual = true) }) {
                                                Text("Unlock QiYan")
                                            }
                                            TextButton(
                                                onClick = {
                                                    unlock(manual = true, credentialOnly = true)
                                                }
                                            ) {
                                                Text("Use screen lock")
                                            }
                                        }
                                    } else if (client.route !in client.hosts.routes) Setup(client)
                                    else {
                                        if (client.hosts.naming === client)
                                            NameServer(client, true) { client.hosts.naming = null }
                                        (client.error ?: client.connectionError)?.let { message ->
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
                                                TextButton(
                                                    onClick = {
                                                        if (client.error != null) client.error = null
                                                        else client.connectionError = null
                                                    }
                                                ) {
                                                    Text("Dismiss")
                                                }
                                            }
                                        }
                                        val active = client.selected
                                        if (active == null) ServerPages(client) { page, current ->
                                            Conversations(page, current)
                                        }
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
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screen.open(intent, gated && client.alerts.locked)
    }
}

@Composable
fun Logo(size: Int) {
    Image(painterResource(R.drawable.qiyan), null, Modifier.size(size.dp).clip(CircleShape))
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
private fun Conversations(client: Client, current: Boolean) {
    fun active() = current && client.hosts.current === client
    var servers by remember { mutableStateOf(false) }
    if (current) ServerPicker(client, servers) { servers = false }
    var settings by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    if (current && settings) SettingsSheet(client) { settings = false }
    var search by remember { mutableStateOf(false) }
    val sessions = client.sessions
    val matches = remember(sessions, query) {
        if (query.isEmpty()) sessions else sessions.filter {
            it.title.contains(query, true) ||
                it.project.contains(query, true) ||
                it.provider.contains(query, true)
        }
    }
    val workers = remember(matches) { matches.projectWorkers() }
    val assistant = matches.firstOrNull { !it.worker }
    val start = remember(client) { client.projectPosition }
    val index = remember(client) { start?.resolve(workers, assistant != null) ?: 0 }
    val projectScroll = rememberLazyListState(index, start?.offset ?: 0)
    if (current) DisposableEffect(client, projectScroll) {
        onDispose {
            val first = projectScroll.firstVisibleItemIndex
            val key = projectScroll.layoutInfo.visibleItemsInfo.firstOrNull { it.index == first }?.key
            client.projectPosition = ProjectPosition(key as? String, first, projectScroll.firstVisibleItemScrollOffset)
        }
    }
    BackHandler(current && search) {
        search = false
        query = ""
    }
    SlideIn(enabled = client.hosts.routes.size == 1) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) { ServerButton(client) { if (active()) servers = true } }
                Spacer(Modifier.width(10.dp))
                if (!client.resuming)
                    Status(
                        when {
                            client.online -> "online"
                            client.lookupFailed -> "DNS failed"
                            else -> "reconnecting"
                        }
                    )
                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = {
                        if (active()) {
                            search = !search
                            query = ""
                        }
                    }
                ) {
                    Icon(if (search) Icons.Default.Close else Icons.Default.Search, "Search")
                }
                IconButton(onClick = { if (active()) settings = true }) {
                    Glyph(Symbol.Settings, "Connection settings")
                }
            }
            Row(
                Modifier.fillMaxWidth().switchOnDoubleTap(client) { if (active()) servers = true }
                    .padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Conversations",
                    Modifier.weight(1f),
                    fontSize = 31.sp,
                    letterSpacing = (-.9).sp,
                    fontWeight = FontWeight.Bold,
                )
                ServerDots(client)
            }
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
            LazyColumn(
                state = if (search) rememberLazyListState() else projectScroll,
                modifier = Modifier.testTag("project-list"),
                contentPadding =
                    PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (assistant != null) {
                    item(key = "qiyan") {
                        Surface(
                            onClick = { if (active()) client.select(assistant) },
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
                        onClick = { if (active()) client.select(session) },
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
                            GoalSummary(session, Modifier.padding(top = 14.dp))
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
                                        remember(session.listTime) { session.listTime.shortTime() },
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
private fun Chat(client: Client, s: Session) {
    BackHandler { client.select(null) }
    var servers by remember { mutableStateOf(false) }
    ServerPicker(client, servers) { servers = false }
    val viewer = remember(client, s.key, s.mapping, client.readOnly) { Viewer(client, s) }
    FileActions(viewer, s)
    var goal by remember { mutableStateOf(false) }
    var stop by remember(s.turn) { mutableStateOf(false) }
    if (goal) GoalDialog(s, close = { goal = false }) { action, objective ->
        client.goal(s, action, objective)
        goal = false
    }
    if (stop && !client.readOnly && client.online)
        AlertDialog(
            onDismissRequest = { stop = false },
            title = { Text("Stop this turn?") },
            text = { Text("Queued messages will still run.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        client.interrupt(s)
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
    // Restore only a row still in the in-memory page. Switching servers
    // should never fetch older pages just to find a previous position.
    val position = remember(client, s.key, s.mapping) {
        client.chatPosition?.let { (id, offset) ->
            val index = client.rows.asReversed().indexOfFirst { it.id == id }
            if (index < 0) null else index to offset
        }
    }
    val scroll = rememberLazyListState(position?.first ?: 0, position?.second ?: 0)
    val scope = rememberCoroutineScope()
    val nearBottom by remember {
        derivedStateOf {
            scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset < 60
        }
    }
    val last by remember(client) { derivedStateOf { client.rows.lastOrNull()?.id } }
    // In reverse layout the previous first row is anchored by key. Even a single
    // frame can insert several rows, so remember whether the reader was following.
    var follow by remember { mutableStateOf(position == null) }
    LaunchedEffect(scroll) {
        scroll.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) follow = false
        }
    }
    LaunchedEffect(nearBottom, scroll.isScrollInProgress) {
        // Switching servers clears the old timeline before Compose disposes
        // it. Save the anchor when a scroll settles, while rows still exist.
        if (!scroll.isScrollInProgress && client.hosts.current === client && s.matches(client.selected)) {
            if (nearBottom) {
                follow = true
                client.chatPosition = null
            } else {
                // Layout can also change in place when switching Markdown modes.
                snapshotFlow {
                    val first = scroll.layoutInfo.visibleItemsInfo.firstOrNull {
                        it.index == scroll.firstVisibleItemIndex
                    }
                    (first?.key as? String)?.let { it to scroll.firstVisibleItemScrollOffset }
                }.collect { anchor ->
                    if (anchor != null && client.hosts.current === client && s.matches(client.selected))
                        client.chatPosition = anchor
                }
            }
        }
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
            Column(
                Modifier.weight(1f).testTag("chat-heading")
                    .switchOnDoubleTap(client) { servers = true }
                    .padding(start = 10.dp)
            ) {
                Text(
                    s.title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (client.showingCache && client.resuming) "${client.name} · Cached"
                    else if (client.showingCache && !client.online) "${client.name} · Cached · Reconnecting…"
                    else if (client.showingCache && !client.loading) "${client.name} · Cached · Refresh failed"
                    else if (client.showingCache) "${client.name} · Cached · Updating…"
                    else if (client.lookupFailed) "${client.name} · Cannot resolve server name"
                    else if (!client.online && !client.resuming) "${client.name} · Reconnecting…"
                    else
                        listOf(client.name, s.status, s.model.ifBlank { s.provider }, s.effort)
                            .filter { it.isNotEmpty() }
                            .joinToString(" · "),
                    color = muted,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
            }
            if (!client.resuming && (client.error != null || !client.online || (client.showingCache && !client.loading)))
                IconButton(onClick = client::refresh) {
                    Icon(Icons.Default.Refresh, "Refresh conversation")
                }
            if (!client.readOnly)
                IconButton(enabled = client.online, onClick = { viewer.entering = true }) {
                    Glyph(Symbol.Eye, "Preview file")
                }
            if (s.worker && !client.readOnly)
                IconButton(enabled = client.online, onClick = { goal = true }) {
                    Glyph(
                        Symbol.Goal,
                        "Goal",
                        tint = if (s.goal.isBlank()) muted else s.goalState.tint,
                    )
                }
            if (!client.readOnly && s.turn.isNotBlank())
                IconButton(enabled = client.online, onClick = { stop = true }) {
                    Glyph(Symbol.Stop, "Stop turn", tint = colors.secondary)
                }
        }
        HorizontalDivider(color = colors.outlineVariant)
        if (s.goal.isNotBlank())
            Surface(
                color = s.goalState.tint.copy(alpha = .09f),
                enabled = client.online && !client.readOnly,
                onClick = { goal = true },
            ) {
                GoalSummary(s, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp))
            }
        Box(Modifier.weight(1f).fillMaxWidth().background(colors.surfaceContainer)) {
            if (last == null) {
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
                    Bubble(row, s, client, viewer, scroll, row.id == last)
                }
                if (client.history)
                    item("older") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(
                                enabled = client.activeSubscription != null && !client.loading,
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
                Glyph(Symbol.Clock, size = 14, tint = muted)
                Text(
                    client.status,
                    Modifier.padding(horizontal = 10.dp),
                    maxLines = 2,
                    fontSize = 13.sp,
                    color = muted,
                )
            }
        client.tasks?.let { TaskStatus(it) }
        if (client.readOnly)
            Text(
                "Read-only device",
                Modifier.align(Alignment.CenterHorizontally).padding(18.dp),
                color = muted,
            )
        else
            Composer(client, s) {
                follow = true
                client.send(s)
                scope.launch { scroll.scrollToItem(0) }
            }
    }
}

private val markup = setOf('*', '_', '#', '>', '~', '`', '[', '\n', '\\')

@Composable
internal fun TaskStatus(tasks: RunningTasks) {
    val expandable = tasks.agents.isNotEmpty()
    var expanded by remember(expandable) { mutableStateOf(false) }
    val toggle = if (!expandable) Modifier else Modifier
        .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
        .clickable(
            role = androidx.compose.ui.semantics.Role.Button,
            onClickLabel = if (expanded) "Hide subagent models" else "Show subagent models",
        ) { expanded = !expanded }
    Row(
        Modifier.fillMaxWidth().then(toggle).heightIn(min = if (expandable) 48.dp else 32.dp)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(colors.primary, CircleShape))
        Text(tasks.summary, Modifier.weight(1f).padding(horizontal = 12.dp),
            fontSize = 13.sp, color = colors.onSurfaceVariant)
        if (expandable)
            Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                null, tint = colors.onSurfaceVariant)
    }
    if (expanded) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 160.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tasks.agents.forEach { agent ->
                Column(
                    Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(agent.description, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
                    Text(agent.model ?: "Model not reported", fontSize = 13.sp, lineHeight = 18.sp,
                        color = if (agent.model != null) colors.primary else muted)
                }
            }
            val remaining = tasks.subagents - tasks.agents.size
            if (remaining > 0) Text("+$remaining more", color = muted, fontSize = 13.sp)
        }
    }
}

@Composable
internal fun Paragraph(
    body: String,
    open: MessageLinks?,
    code: Boolean = false,
    plain: Boolean = false,
) {
    val links = remember(body, open != null) { open != null && inlineReferences(body).isNotEmpty() }
    val dark = isSystemInDarkTheme()
    val tokens = remember(body, code) { if (code || plain) emptyList() else inlineFormulas(body) }
    if (
        !links &&
            tokens.isNotEmpty() &&
            remember(body) {
                var start = 0
                tokens.all { formula ->
                    val plain = body.substring(start, formula.range.first).none { it in markup }
                    start = formula.range.last + 1
                    plain
                } && body.substring(start).none { it in markup }
            }
    ) {
        InlineMath(body, tokens, dark)
        return
    }
    val layout = inlineLayout(body, tokens, dark)
    if (!links && layout == null && (plain || !remember(body) { body.any { it in markup } })) {
        SelectionContainer { Text(body, fontSize = 16.sp, lineHeight = 24.sp) }
        return
    }
    val color = colors.onSurface.toArgb()
    val renderer = LocalMarkdown.current
    val linkColor = colors.primary.toArgb()
    val openLatest by rememberUpdatedState(open)
    AndroidView(
        factory = { MessageText(it) },
        modifier =
            Modifier.fillMaxWidth()
                .then(
                    if (layout?.entries?.isNotEmpty() == true) Modifier.testTag("inline-formula")
                    else Modifier
                )
                .semantics { text = AnnotatedString(body) },
        onReset = {
            it.tag = null
            it.linkMenu = null
        },
        update = { view ->
            view.linkMenu = open?.menu
            view.setTextColor(color)
            view.setLinkTextColor(linkColor)
            val signature = listOf(layout ?: body, plain, open != null, dark)
            if (view.tag != signature) {
                // Do not dispatch arbitrary schemes or open files from agent output.
                val formatted =
                    android.text.SpannableStringBuilder(
                        if (plain) body
                        else
                            renderer.toMarkdown(
                                if (code) body else imageLabels(layout?.prepare() ?: body)
                            )
                    )
                layout?.restore(formatted)
                val styled = android.text.SpannableString(formatted)
                styled.linkDestinations(
                    if (open == null) null else { target -> openLatest?.open?.invoke(target) }
                )
                highlight(styled, dark)
                view.text = styled
                view.tag = signature
            }
        },
    )
}

@Composable
private fun Composer(client: Client, s: Session, onSend: () -> Unit) {
    val editor = client.editor ?: return
    val reason = remember(editor) { derivedStateOf { client.sendBlockReason } }.value
    var showWarning by remember(editor) { mutableStateOf(false) }
    // The socket can drop after composition but before the click handler runs.
    if (reason == null && showWarning) SideEffect { showWarning = false }
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant),
        shape = RoundedCornerShape(28.dp),
    ) {
        Column {
            if (showWarning && reason != null) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        reason,
                        modifier =
                            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        color = colors.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (!client.online && !client.resuming && !client.sending)
                        TextButton(onClick = client::refresh) { Text("Reconnect") }
                }
            }
            PastedImages(editor, client.sending)
            Row(
                Modifier.padding(4.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Attach(client, s)
                BasicTextField(
                    state = editor.field,
                    inputTransformation = editor.trackChanges,
                    modifier =
                        Modifier.weight(1f)
                            .testTag("composer")
                            .receiveImages(client, s)
                            .padding(end = 8.dp, top = 12.dp, bottom = 12.dp),
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                    cursorBrush = SolidColor(colors.primary),
                    textStyle =
                        TextStyle(fontSize = 16.sp, lineHeight = 24.sp, color = colors.onSurface),
                    decorator = { field ->
                        Box {
                            if (editor.field.text.isEmpty())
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
                    onClick = {
                        // A tap on a blocked button must never queue a send across a reconnect.
                        if (reason != null || client.sendBlockReason != null) showWarning = true
                        else {
                            showWarning = false
                            onSend()
                        }
                    },
                    modifier = Modifier.semantics {
                        contentDescription = "Send"
                        if (client.sending) stateDescription = "Sending"
                    },
                    colors =
                        IconButtonDefaults.filledIconButtonColors(
                            containerColor =
                                if (reason == null) colors.primary else colors.secondaryContainer,
                            contentColor = if (reason == null) colors.onPrimary else muted,
                        ),
                ) {
                    if (client.sending)
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Glyph(Symbol.Up)
                }
            }
        }
    }
}

@Composable
private fun Bubble(
    row: Row,
    s: Session,
    client: Client,
    viewer: Viewer,
    scroll: LazyListState,
    latest: Boolean,
) {
    val source =
        if (!s.worker && row.author.isNotBlank())
            client.sessions.find { it.key == "worker:" + row.author } ?: s
        else s
    var showSource by remember(row.id) { mutableStateOf(false) }
    // The list is reversed. Preserve the distance from the bottom of the viewport
    // to this row's header, even when the new representation is much shorter.
    var anchor by remember(row.id) { mutableStateOf<Pair<Int, Int>?>(null) }
    var floor by remember(row.id, latest) { mutableIntStateOf(0) }
    if (anchor != null)
        LaunchedEffect(showSource, latest) {
            // A same-height toggle has no size callback. Never carry its anchor into later edits.
            withFrameNanos {}
            withFrameNanos {}
            anchor = null
        }
    val mine = row.role == "you"
    val agent = row.role == "agent"
    val time = remember(row.at) { row.at.shortTime() }
    Column(
        Modifier.fillMaxWidth()
            .heightIn(min = with(LocalDensity.current) { floor.toDp() })
            .onSizeChanged { size ->
                val (index, top) = anchor ?: return@onSizeChanged
                anchor = null
                if (
                    scroll.layoutInfo.visibleItemsInfo.any { it.key == row.id && it.index == index }
                )
                    scroll.requestScrollToItem(index, size.height - top)
            },
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
    ) {
        if (agent) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(source, 26)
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
                            .clickable(enabled = client.activeSubscription != null && !client.showingCache) {
                                client.showTrace(s, row.turn)
                            }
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
                if (row.state != "streaming") {
                    IconButton(
                        onClick = {
                            val item = scroll.layoutInfo.visibleItemsInfo.find { it.key == row.id }
                            if (item != null) {
                                val top = item.offset + item.size
                                anchor = item.index to top
                                floor = if (item.index == 0) top.coerceAtLeast(0) else 0
                            }
                            showSource = !showSource
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Glyph(
                            if (showSource) Symbol.Eye else Symbol.Code,
                            if (showSource) "Show rendered message" else "Show message source",
                            muted,
                            18,
                        )
                    }
                }
                CopyMessage(row.body)
            }
            Spacer(Modifier.height(5.dp))
            if (showSource) SourceText(row.body)
            else if (row.state == "streaming")
                SelectionContainer { Text(row.body, fontSize = 16.sp, lineHeight = 24.sp) }
            else MessageContent(viewer, source, row.body)
            if (row.status in setOf("failed", "interrupted"))
                Text(row.status, color = colors.error, fontSize = 13.sp)
        } else if (mine) {
            Surface(
                color = colors.secondaryContainer,
                shape = RoundedCornerShape(20.dp, 20.dp, 5.dp, 20.dp),
                modifier = Modifier.fillMaxWidth(.88f).wrapContentWidth(Alignment.End),
            ) {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    MessageContent(viewer, source, row.body, plain = true)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                CopyMessage(row.body)
                Text(
                    when {
                        row.state != "pending" -> time
                        s.provider == "cursor" -> "Waiting for Cursor"
                        else -> "Waiting for worker"
                    },
                    Modifier.padding(top = 3.dp, end = 2.dp),
                    color = muted,
                    fontSize = 12.sp,
                )
            }
        } else {
            SelectionContainer { Text(row.body, color = muted, fontSize = 14.sp) }
            CopyMessage(row.body)
        }
    }
}

@Composable
internal fun copyAction(body: String, onCopied: () -> Unit): () -> Unit {
    val clipboard = LocalClipboard.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    return {
        scope.launch {
            try {
                val data = ClipData.newPlainText("QiYan", body)
                data.description.extras =
                    android.os.PersistableBundle().apply {
                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                    }
                clipboard.setClipEntry(ClipEntry(data))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                android.widget.Toast.makeText(
                        context,
                        "Could not copy. Select a shorter passage.",
                        android.widget.Toast.LENGTH_SHORT,
                    )
                    .show()
                return@launch
            }
            onCopied()
        }
    }
}

@Composable
private fun CopyMessage(body: String) {
    var copied by remember { mutableStateOf(false) }
    if (copied) {
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(1600)
            copied = false
        }
    }
    IconButton(
        onClick = copyAction(body) { copied = true },
        modifier = Modifier.size(40.dp),
    ) {
        if (copied) Icon(Icons.Default.Check, "Copied", Modifier.size(17.dp), tint = muted)
        else Glyph(Symbol.Copy, "Copy message", muted, 17)
    }
}

@Composable
internal fun SourceText(body: String) {
    val color = colors.onSurface.toArgb()
    AndroidView(
        modifier =
            Modifier.fillMaxWidth().testTag("message-source").semantics {
                text = AnnotatedString(body)
            },
        factory = { context ->
            TextView(context).apply {
                tag = "message-source"
                typeface = android.graphics.Typeface.MONOSPACE
                textSize = 14f
                setLineSpacing(0f, 1.2f)
                setTextIsSelectable(true)
            }
        },
        update = { view ->
            view.setTextColor(color)
            if (!android.text.TextUtils.equals(view.text, body)) view.text = body
        },
    )
}
