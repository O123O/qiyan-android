package dev.qiyan.app

import android.app.*
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.*
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

private const val RETURN_WINDOW_MS = 15_000L
private const val RESUME_NOTICE_MS = 1_000L

enum class Link {
    Setup,
    Connecting,
    Resuming,
    Online,
    Retrying,
}

class Client(private val app: QiYanApp, val route: String) {
    val hosts
        get() = app

    var name by mutableStateOf(app.label(route))
    var color by mutableIntStateOf(app.tint(route))
    private val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val alerts = Alerts(app, route)
    val push = Push(app, route)
    var pushAvailable by mutableStateOf(false)
        private set

    private var pushUpdating = false
    private enum class PendingPush { None, Welcome, Settings }
    private var pendingPush = PendingPush.None
    private var confirmedPush: PushUpdate? = null
    private val vault = Credentials(app, route)
    private val baseHttp =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            // Retire idle HTTP connections before the server's five-second keep-alive
            // timeout. A stale pooled socket can otherwise lose a non-retryable POST.
            .connectionPool(ConnectionPool(4, 4, TimeUnit.SECONDS))
            .pingInterval(30, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    @Volatile private var http = baseHttp
    private var socket: WebSocket? = null
    private var reconnect: Job? = null
    private var idleClose: Job? = null
    private var idleUntil = 0L
    private var socketNetwork: Long? = null
    private var rendering: Job? = null
    private var handshake: Job? = null
    private val retries by lazy { app.retries.getOrPut(route) { RetrySchedule() } }
    internal var retryPaused by mutableStateOf(false)
        private set
    private var token = ""
    private var authentication: Job? = null
    var fingerprint by mutableStateOf("")
        private set

    var readOnly by mutableStateOf(vault.readOnly)
        private set

    private var generation = 0
    private var subscription = ""
    private var acknowledged by mutableStateOf(false)
    internal val activeSubscription
        get() = subscription.takeIf { acknowledged && streaming && it.isNotEmpty() }
    private var timeline = Timeline()
    private var requested = ""
    private val drafts = mutableStateMapOf<String, EditorDraft>()
    private var pendingOpen: Pair<String, String>? = null
    private var suspended = route in app.routes
    private var connectedAt: Long? = null
    internal val streaming
        get() = online && requested.isNotEmpty()

    var server by mutableStateOf(vault.origin)
        private set

    var link by mutableStateOf(Link.Setup)
        private set

    var sessions by mutableStateOf(emptyList<Session>())
        private set

    internal var projectPosition: ProjectPosition? = null
    internal var chatPosition: Pair<String, Int>? = null

    var selected by mutableStateOf<Session?>(null)
        private set

    var rows by mutableStateOf(emptyList<Row>())
        private set

    var showingCache by mutableStateOf(false)
        private set

    var history by mutableStateOf(false)
        private set

    var loading by mutableStateOf(false)
        private set

    var uploading by mutableStateOf(false)
        private set

    var sending by mutableStateOf(false)
        private set

    var status by mutableStateOf("")
        private set

    internal var tasks by mutableStateOf<RunningTasks?>(null)
        private set

    var error by mutableStateOf<String?>(null)
    var connectionError by mutableStateOf<String?>(null)
    var trace by mutableStateOf<String?>(null)
    private var traceRequest = 0L
    private var pageRequest = 0L
    internal val editor
        get() = drafts[selected?.key]

    val draft: String
        get() = drafts[selected?.key]?.text.orEmpty()

    fun editDraft(session: Session, value: String) {
        if (session.matches(selected) && !readOnly)
            editor?.let {
                it.replace(value)
            }
    }

    val online
        get() = link == Link.Online

    // A planned pause isn't a failure. Keep actions gated on online until the
    // server has accepted the socket and confirmed current conversations.
    val resuming
        get() = link == Link.Resuming

    init {
        if (vault.legacy) {
            vault.clear()
            error = "Device pairing replaces the saved web token. Link this phone from the Web UI."
        } else if (suspended) link = Link.Connecting
    }

    // A network handle survives activity/process restarts, but can be reused after boot.
    // Missing network information simply disables reuse on the next sign-in.
    private fun networkHandle() = runCatching {
        app.getSystemService(ConnectivityManager::class.java).activeNetwork?.networkHandle
    }.getOrNull()

    private fun localNetwork(): String? = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val net = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(net) ?: return null
        if (
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        )
            return null
        val boot = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT)
        "$boot:${net.networkHandle}"
    }
        .getOrNull()

    var lookupFailed by mutableStateOf(false)
        private set

    fun pair(invite: Invitation) {
        if (link != Link.Setup) return
        if (app.clients.any { it !== this && it.server == invite.origin }) {
            error = "This server is already linked. Switch to it in Servers."
            return
        }
        server = invite.origin
        link = Link.Connecting
        error = null
        val alias = "qiyan-" + UUID.randomUUID()
        authentication = clientScope.launch {
            try {
                http =
                    withContext(Dispatchers.IO) {
                        baseHttp.sessionTransport(
                            invite.origin,
                            invite.certificate,
                            network = ::localNetwork,
                        )
                    }
                val (identity, code) =
                    withContext(Dispatchers.IO) { vault.claim(http, invite, alias) }
                fingerprint = code
                val grant =
                    withTimeoutOrNull(125000L) {
                        var result: Grant? = null
                        while (result == null) {
                            delay(1500)
                            result = withContext(Dispatchers.IO) { vault.grant(http, identity) }
                        }
                        result
                    } ?: throw AccessDenied()
                fingerprint = ""
                authenticated(identity, grant)
            } catch (e: CancellationException) {
                throw e
            } catch (_: AccessDenied) {
                reject("Pairing expired or was declined. Generate a new code.")
            } catch (_: java.net.UnknownHostException) {
                reject("Cannot find the server name. Check Wi-Fi or VPN and the server hostname.")
            } catch (_: Exception) {
                reject("Unable to pair. Check the address, certificate and server version.")
            } finally {
                if (vault.identity()?.alias != alias) vault.delete(alias)
            }
        }
    }

    private fun authenticated(identity: Identity, grant: Grant) {
        (http.dns as? SessionDns)?.let { dns ->
            dns.onInvalidated = {
                clientScope.launch { if (http.dns === dns) vault.forgetPeer() }
            }
        }
        vault.save(identity, grant, http.localPeerHint)
        lookupFailed = false
        connectionError = null
        if (route !in app.routes && app.visible(this)) pendingInteraction = true
        app.linked(this)
        readOnly = grant.readOnly
        pushAvailable = grant.pushAvailable
        push.configure(identity, grant.pushConfig.takeIf { pushAvailable })
        confirmedPush = null
        token = grant.token
        if (app.needsConnection) openSocket()
        else {
            suspended = true
            link = Link.Retrying
        }
    }

    private fun close() {
        tasks = null
        acknowledged = false
        idleClose?.cancel()
        idleClose = null
        idleUntil = 0L
        authentication?.cancel()
        reconnect?.cancel()
        handshake?.cancel()
        heartbeat?.cancel()
        heartbeat = null
        socket?.cancel()
        socket = null
    }

    fun forget() {
        close()
        generation++
        http.dispatcher.cancelAll()
        push.disconnect()
        confirmedPush = null
        pushAvailable = false
        pushUpdating = false
        pendingPush = PendingPush.None
        vault.clear()
        lookupFailed = false
        connectionError = null
        fingerprint = ""
        server = ""
        readOnly = true
        alerts.reset()
        sessions = emptyList()
        sending = false
        uploading = false
        drafts.values.forEach { it.clear() }
        drafts.clear()
        token = ""
        requested = ""
        pendingOpen = null
        error = null
        select(null)
        link = Link.Setup
        if (route in app.routes) app.drop(this)
        StatusWidget.render(app)
    }

    private fun request(path: String) =
        Request.Builder().url(server + path).header("Authorization", "Bearer $token")

    internal fun updateTransport(quickReturn: Boolean = false) {
        // Android can freeze a cached process before the delayed close runs.
        val now = android.os.SystemClock.elapsedRealtime()
        val returning = now < idleUntil && app.hasScreen &&
            socketNetwork != null && socketNetwork == networkHandle()
        val expired = idleClose != null && !returning
        idleClose?.cancel()
        idleClose = null
        idleUntil = 0L
        if (!app.needsConnection) {
            // Retain an outage across stops, but never carry old failures
            // into the next session after leaving a healthy connection.
            if (online) retries.reset()
            val brief = quickReturn && (online || resuming) && !suspended && socketNetwork != null
            // The server suppresses push for connected phones. Android can freeze
            // us before the delayed close, so disconnect push clients immediately.
            // Closing also preserves the server's resume cursor for longer chats.
            val parked = app.current !== this || (!loading && rows.size <= HISTORY_PAGE)
            if (brief && online && !app.locked && !push.enabled && !push.needsRemoval() && parked) {
                if (streaming) {
                    subscribe()
                    showingCache = rows.isNotEmpty() && rows.all { it.state == "complete" }
                }
                idleUntil = now + RETURN_WINDOW_MS
                idleClose = clientScope.launch {
                    delay(RETURN_WINDOW_MS)
                    idleClose = null
                    updateTransport()
                }
                return
            }
            if (!suspended) {
                if (app.current !== this && !online && !resuming && !retries.pending &&
                    (authentication?.isActive == true || handshake?.isActive == true)
                ) retries.interrupted(now)
                suspended = true
                close()
                if (brief) idleUntil = now + RETURN_WINDOW_MS
                link = if (brief) Link.Resuming else Link.Retrying
                StatusWidget.render(app)
            }
        } else if (retries.pending) {
            suspended = false
            scheduleRetry(now)
        } else if (suspended && returning) {
            // Reuse the in-memory grant only for this short same-network return.
            // The server checks it on upgrade. A failed upgrade goes through login.
            suspended = false
            openSocket()
        } else if (suspended || expired) {
            connect()
        } else if (online && ((app.canStream(this) && selected != null) != streaming)) {
            subscribe()
        }
    }

    fun connect() = connect(networkHandle())

    private fun connect(network: Long?) {
        if (!app.needsConnection || route !in app.routes) return
        retries.started(network, app.networkRevision)
        retryPaused = false
        suspended = false
        connectedAt = null
        close()
        link = if (sessions.isEmpty()) Link.Connecting else Link.Retrying
        alerts.service?.refresh()
        StatusWidget.render(app)
        val identity = vault.identity() ?: return forget()
        authentication = clientScope.launch {
            try {
                if (identity.certificate != null)
                    http =
                        withContext(Dispatchers.IO) {
                            baseHttp.sessionTransport(
                                identity.origin,
                                identity.certificate,
                                if (http === baseHttp) vault.peerHint else http.localPeerHint,
                                ::localNetwork,
                            )
                        }
                val grant =
                    withLoginCalls(http) { vault.grant(it, identity) } ?: throw AccessDenied()
                authenticated(identity, grant)
            } catch (e: CancellationException) {
                throw e
            } catch (_: AccessDenied) {
                ensureActive()
                reject("Device access has ended. Pair again in Linked devices.")
            } catch (e: Exception) {
                ensureActive()
                // An address can change while a network stays connected. The existing
                // reconnect cycle must resolve it afresh after an unsuccessful login.
                (http.dns as? SessionDns)?.failed()
                vault.forgetPeer()
                lookupFailed = e is java.net.UnknownHostException
                connectionError = if (identity.certificate != null) privateTlsError(e) else null
                retry()
            }
        }
    }

    private fun retry() {
        if (suspended || !app.needsConnection) return
        val now = android.os.SystemClock.elapsedRealtime()
        retries.failed(now, stable = connectedAt?.let { now - it >= 30_000L } == true)
        scheduleRetry(now)
        alerts.service?.refresh()
        StatusWidget.render(app)
    }

    private fun scheduleRetry(now: Long) {
        reconnect?.cancel()
        // A change may have happened during sign-in or while we were stopped.
        val network = networkHandle()
        if (retries.changedNetwork(network, app.networkRevision)) return connect(network)
        val canPause = app.canPauseRetries && !push.needsSync(alerts.deliveryPending)
        val wait = retries.remaining(now, app.canStream(this), canPause)
        link = Link.Retrying
        retryPaused = wait == null
        if (wait == null) return
        if (wait == 0L) return connect(network)
        reconnect = clientScope.launch {
            delay(wait)
            connect()
        }
    }

    // A token rotation can arrive after an inactive server has already paused.
    internal fun pushStateChanged() {
        if (app.needsConnection && route in app.routes && retries.pending)
            scheduleRetry(android.os.SystemClock.elapsedRealtime())
    }

    internal fun networkAvailable(network: Long) {
        if (route in app.routes && retries.pending && retries.changedNetwork(network, app.networkRevision))
            connect(network)
    }

    internal fun retryIfWaiting() {
        if (route !in app.routes || !retries.pending) return
        // A notification may select a server before the screen is unlocked.
        retries.reset()
        if (app.needsConnection) connect()
    }

    private var previewBytes = false
    internal var previewStream by mutableStateOf(false)
        private set
    var supportsPresence by mutableStateOf(false)
        private set

    private var heartbeat: Job? = null
    private var pendingInteraction = false

    fun presence(interacted: Boolean = false) {
        val visible = app.visible(this)
        if (!visible) pendingInteraction = false else if (interacted) pendingInteraction = true
        if (!supportsPresence || !online) return
        val state =
            when {
                !visible -> "idle"
                pendingInteraction -> "active"
                else -> "heartbeat"
            }
        val msg = JSONObject().put("type", "presence").put("state", state)
        if (visible) msg.put("conversation", selected?.conversation())
        if (socket?.send(msg.toString()) == true) pendingInteraction = false
        if (!visible) {
            heartbeat?.cancel()
            heartbeat = null
        } else if (heartbeat?.isActive != true)
            heartbeat = clientScope.launch {
                while (isActive) {
                    delay(15000)
                    presence()
                }
            }
    }

    private fun openSocket() {
        val reusingGrant = resuming
        socketNetwork = networkHandle()
        retries.started(socketNetwork, app.networkRevision)
        val delivery = JSONObject().put("mode", alerts.delivery.wire).put("urgent", alerts.urgent)
        val cursor = alerts.cursor
        val previews = alerts.previews
        socket =
            http.newWebSocket(
                request("/ws").build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(
                            JSONObject()
                                .put("type", "hello")
                                .put("protocol", 1)
                                .put("alertsAfter", cursor)
                                .put("delivery", delivery)
                                .put("previews", previews)
                                .toString()
                        )
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        // OkHttp invokes this in frame order, off the UI thread.
                        val frame = runCatching { JSONObject(text) }.getOrNull()
                        clientScope.launch {
                            if (webSocket !== socket) return@launch
                            try {
                                receive(requireNotNull(frame))
                            } catch (_: Exception) {
                                reject("The server returned an invalid v1 message.")
                            }
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, null)
                        failed(webSocket, code == 4003, expiredGrant = code == 4001, reusingGrant = reusingGrant)
                    }

                    override fun onFailure(
                        webSocket: WebSocket,
                        t: Throwable,
                        response: Response?,
                    ) {
                        failed(webSocket, false, t is java.net.UnknownHostException,
                            expiredGrant = response?.code == 401, reusingGrant = reusingGrant)
                    }
                },
            )
        handshake = clientScope.launch {
            if (resuming) {
                delay(RESUME_NOTICE_MS)
                if (resuming) link = Link.Retrying
                delay(15_000L - RESUME_NOTICE_MS)
            } else delay(15_000L)
            socket?.let { failed(it, false) }
        }
    }

    private fun reject(message: String) {
        val selected = app.current == this
        val linked = route in app.routes
        forget()
        if (selected && linked) app.current?.error = "$name · $message" else error = message
    }

    private fun failed(
        ws: WebSocket,
        unauthorized: Boolean,
        dnsError: Boolean = false,
        expiredGrant: Boolean = false,
        reusingGrant: Boolean = false,
    ) {
        clientScope.launch {
            if (ws !== socket) return@launch
            lookupFailed = dnsError
            if (unauthorized) {
                reject("This phone was unlinked. Pair again in Linked devices.")
                return@launch
            }
            // An unexpected loss may mean the server moved. Deliberate closes already
            // cleared socket and returned above, so they retain the verified address.
            if (!expiredGrant) {
                (http.dns as? SessionDns)?.failed()
                vault.forgetPeer()
            }
            if (!app.needsConnection) updateTransport()
            else if (expiredGrant && reusingGrant && !online) connect()
            else {
                close()
                retry()
            }
        }
    }

    fun openFromNotification(key: String, mapping: String) {
        if (!online) {
            select(null)
            pendingOpen = key to mapping
            return
        }
        val target = sessions.find { it.key == key && it.mapping == mapping }
        if (target != null && target.matches(selected) && streaming) return
        select(target)
        if (target == null) error = "Conversation is no longer available."
    }

    // Keep a detached preview only. Never save a revoked or reassigned conversation.
    internal fun park() {
        val old = selected
        if (old != null && rows.isNotEmpty() && sessions.any { old.matches(it) })
            app.recent.save(route, old, rows)
        if (app.current !== this && requested.isNotEmpty()) {
            if (online) socket?.send("""{"type":"unsubscribe"}""")
            requested = ""
        }
        rendering?.cancel()
        timeline = Timeline()
        subscription = ""
        loading = old != null
        history = false
        status = ""
        tasks = null
        trace = null
        rows = emptyList()
        showingCache = false
    }

    internal fun restoreRecent() {
        val session = selected ?: return
        if (app.current !== this || rows.isNotEmpty() || !sessions.any { session.matches(it) })
            return
        rows = app.recent.take(route, session)
        showingCache = rows.isNotEmpty()
    }

    fun select(session: Session?) {
        pendingOpen = null
        chatPosition = null
        park()
        if (session != null) drafts.getOrPut(session.key) { EditorDraft() }
        selected = session
        loading = session != null
        error = null
        restoreRecent()
        if (online) {
            subscribe()
            presence()
        }
    }

    private fun subscribe() {
        tasks = null
        acknowledged = false
        val session = selected?.takeIf { app.canStream(this) }
        if (session == null) {
            if (requested.isNotEmpty()) socket?.send("""{"type":"unsubscribe"}""")
            requested = ""
            subscription = ""
            rendering?.cancel()
            return
        }
        requested = session.key
        if (showingCache) loading = true
        val cached = JSONArray()
        if (showingCache) for (row in rows) if (row.revision.isNotEmpty()) cached.put(row.revision)
        val cmd =
            JSONObject()
                .put("type", "subscribe")
                .put("conversation", session.conversation())
                .put("mappingId", session.mapping)
                .put("historyLimit", HISTORY_PAGE)
                .put("cached", cached)
        if (subscription.isNotEmpty())
            cmd.put(
                "resume",
                JSONObject().put("subscriptionId", subscription).put("afterSeq", timeline.seq),
            )
        socket?.send(cmd.toString())
    }

    private fun receive(e: JSONObject) {
        when (e.getString("type")) {
            "welcome" -> {
                if (e.getInt("protocol") != 1) {
                    reject("This server does not support protocol v1.")
                    return
                }
                previewBytes = e.optBoolean("previewBytes")
                previewStream = previewBytes && e.optBoolean("previewStream")
                supportsPresence = e.optBoolean("presence")
                alerts.connected()
                alerts.cursor = e.optString("alertCursor")
                requested = ""
            }
            "sessions" -> {
                reject("Update the QiYan server to client API v1.")
                return
            }
            "conversations" -> {
                handshake?.cancel()
                val justConnected = !online
                if (justConnected) connectedAt = android.os.SystemClock.elapsedRealtime()
                link = Link.Online
                // Registration callbacks switch from offline work to this client
                // once online. Reconcile after that handoff so a rotation can't slip past it.
                if (justConnected && ((pushAvailable && push.enabled) || push.needsRemoval()))
                    syncPush(onWelcome = true)
                val next = e.getJSONArray("conversations").sessions()
                val mappings = next.associate { it.key to it.mapping }
                app.recent.retain(route, mappings)
                for (previous in sessions) if (mappings[previous.key] != previous.mapping)
                    drafts.remove(previous.key)?.clear()
                sessions = next
                alerts.service?.refresh()
                StatusWidget.render(app)
                val active = selected
                val fresh = sessions.firstOrNull { it.key == active?.key }
                val target = pendingOpen
                if (target != null) openFromNotification(target.first, target.second)
                else if (active != null && active.mapping != fresh?.mapping) {
                    select(null)
                    error = "Conversation is no longer available."
                } else {
                    selected = fresh
                    if (fresh != null && app.canStream(this) && requested != fresh.key) subscribe()
                }
                if (justConnected) presence()
            }
            "activity" -> {
                val key = e.getJSONObject("conversation").key()
                sessions = sessions.map {
                    if (it.key == key) it.withActivity(e) else it
                }
            }
            "attention" -> alerts.receive(e, sessions)
            "error" -> {
                if (e.optString("code") == "protocol")
                    reject("Incompatible server. Update QiYan to client API v1.")
                else {
                    loading = false
                    error = e.optString("message", "Connection error")
                }
            }
            "subscribed" -> {
                if (!streaming || e.getJSONObject("conversation").key() != selected?.key) return
                val id = e.getString("subscriptionId")
                if (id != subscription) {
                    rendering?.cancel()
                    timeline = Timeline()
                    trace = null
                    history = false
                }
                subscription = id
                acknowledged = true
            }
            "ended" ->
                if (e.optString("subscriptionId") == subscription) {
                    tasks = null
                    subscription = ""
                    requested = ""
                    timeline = Timeline()
                    trace = null
                    rows = emptyList()
                    showingCache = false
                    loading = true
                }
            else -> {
                if (subscription.isEmpty() || e.optString("subscriptionId") != subscription) return
                if (!timeline.apply(e, if (showingCache) rows else emptyList())) {
                    subscription = ""
                    if (showingCache) {
                        // Ask for a clean snapshot on the same authenticated socket.
                        rows = emptyList()
                        showingCache = false
                        loading = true
                        subscribe()
                        return
                    }
                    close()
                    retry()
                    return
                }
                if (e.getString("type") == "state") {
                    status = timeline.state
                    tasks = timeline.tasks
                }
                if (!timeline.resetting && e.has("seq")) {
                    if (e.getString("type") == "reset-end") {
                        pageRequest++
                        loading = false
                        if (showingCache) {
                            history = timeline.cursor != null
                            rows = timeline.rows()
                            showingCache = false
                            return
                        }
                    }
                    // Live edits can precede reset-begin. Preserve the exact rows offered
                    // to the server until the reset commits, while still applying edits.
                    if (!showingCache) renderSoon(streamingText = e.getString("type") == "append")
                }
            }
        }
    }

    // Coalesce a burst of deltas into one display update. Protocol sequence
    // accounting is synchronous even when the display skips intermediate frames.
    private fun renderSoon(streamingText: Boolean) {
        if (rendering?.isActive == true) return
        rendering = clientScope.launch {
            delay(if (streamingText) 48L else 16L)
            if (!timeline.resetting) {
                history = timeline.cursor != null
                rows = timeline.rows()
            }
        }
    }

    fun changePreviews(value: Boolean) {
        alerts.previews(value)
        if (push.enabled) {
            // Use the existing grant even if the UI stops during the next handshake.
            syncPush()
        }
        connect()
    }

    fun syncPush(onWelcome: Boolean = false) {
        if (!onWelcome) {
            if (push.enabled) push.pending()
            pushStateChanged()
        }
        // A server can clear a saved registration even with its sender disabled.
        if ((!pushAvailable && !push.needsRemoval()) || token.isEmpty()) return
        if (pushUpdating) {
            if (!onWelcome) pendingPush = PendingPush.Settings
            else if (pendingPush == PendingPush.None) pendingPush = PendingPush.Welcome
            return
        }
        val identity = vault.identity() ?: return
        val update = app.pushUpdate(route, identity) ?: return
        if (onWelcome && !push.needsSync() && update.confirmedBy(confirmedPush)) return
        confirmedPush = null
        val access = token
        val current = generation
        pushUpdating = true
        clientScope.launch {
            val ok =
                withContext(Dispatchers.IO) {
                    runCatching { update.publish(app, identity, http, access) }.getOrDefault(false)
                }
            if (generation == current) {
                pushUpdating = false
                if (app.pushUpdate(route, identity) == update) {
                    if (ok && access == token && update.fid != null) confirmedPush = update
                    push.report(ok)
                    pushStateChanged()
                }
                if (pendingPush != PendingPush.None) {
                    val pending = pendingPush
                    pendingPush = PendingPush.None
                    syncPush(onWelcome = pending == PendingPush.Welcome)
                }
            }
        }
    }

    fun disconnect() {
        val req =
            if (token.isNotEmpty())
                request("/api/device/unlink")
                    .header("X-QiYan-Device", "1")
                    .post("{}".toRequestBody("application/json".toMediaType()))
                    .build()
            else null
        forget()
        if (req != null)
            http
                .newCall(req)
                .enqueue(
                    object : Callback {
                        override fun onFailure(call: Call, e: java.io.IOException) {}

                        override fun onResponse(call: Call, response: Response) {
                            response.close()
                        }
                    }
                )
    }

    fun refresh() {
        if (!online) {
            connect()
            return
        }
        if (subscription.isBlank()) subscribe() else socket?.send("""{"type":"refresh"}""")
        loading = true
        error = null
    }

    private fun action(
        path: String,
        body: JSONObject? = null,
        isCurrent: () -> Boolean = { true },
        onRejected: () -> Unit = {},
        done: (JSONObject?) -> Unit,
    ) {
        val current = generation
        val req =
            request(path)
                .apply {
                    if (body != null)
                        post(body.toString().toRequestBody("application/json".toMediaType()))
                }
                .build()
        clientScope.launch {
            val result =
                withContext(Dispatchers.IO) {
                    runCatching {
                        http.newCall(req).execute().use {
                            if (it.code == 401) return@use JSONObject().put("unauthorized", true)
                            JSONObject(it.body!!.string())
                        }
                    }
                        .getOrNull()
                }
            if (generation != current || !isCurrent()) return@launch
            if (result?.has("unauthorized") == true) {
                done(null)
                error = "Session ended. Check the conversation before retrying."
                connect()
                return@launch
            }
            val failure = result?.optJSONObject("error")
            if (failure?.optString("code") == "stale-cursor" && body == null) {
                done(null)
                refresh()
                return@launch
            }
            if (failure?.optString("code") == "invalid") onRejected()
            if (failure != null) error = failure.optString("message")
            else if (result == null) error = "No response. Check the conversation before retrying."
            try {
                done(if (failure == null) result else null)
            } catch (_: org.json.JSONException) {
                error = "Unexpected response from the server."
            }
        }
    }

    internal suspend fun preview(
        session: Session,
        path: String,
        thumbnail: Boolean,
        complete: Boolean = false,
        saveOnly: Boolean = false,
        progress: (Float) -> Unit = {},
    ): FileResult {
        val current = generation
        fun valid() =
            generation == current &&
                !readOnly &&
                app.current === this &&
                sessions.any { session.matches(it) }
        val ended = FileResult.Failed("Conversation unavailable.")
        if (!online || !valid()) return ended
        val endpoint = "/api/v1/conversations/${session.key}/preview"
        val bytes = previewBytes
        val stream = previewStream && !thumbnail && (saveOnly || complete || Destination.File(path).isBinary)
        val request =
            if (bytes) {
                val download =
                    when {
                        stream && saveOnly -> "&download=1&stream=1&save=1"
                        stream -> "&download=1&stream=1"
                        complete || saveOnly -> "&download=1"
                        else -> ""
                    }
                request(
                        "$endpoint?path=${Uri.encode(path)}&mappingId=${Uri.encode(session.mapping)}$download"
                    )
                    .apply { if (stream) header("Accept-Encoding", "identity") }
                    .build()
            } else {
                // Negotiate once on connection. Never retry a denied read on another route.
                val body = JSONObject().put("path", path).put("mappingId", session.mapping)
                request(endpoint)
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()
            }
        val directory = if (stream) app.downloadCache() else null
        val result = http.newCall(request).readFile(thumbnail, bytes, directory, saveOnly, progress)
        if (valid()) return result
        (result as? FileResult.Ready)?.discard()
        return ended
    }

    internal fun paste(session: Session, uri: Uri, grant: Any) {
        val draft = editor ?: return
        if (
            uri.scheme != "content" ||
                readOnly ||
                app.current !== this ||
                !session.matches(selected)
        )
            return
        stageImage(
            app,
            clientScope,
            draft,
            uri,
            grant,
            current = { drafts[session.key] === draft && !readOnly },
        )
    }

    private suspend fun uploadFile(name: String, data: RequestBody): String? {
        val req = request("/api/upload?name=" + Uri.encode(name)).post(data).build()
        return withContext(Dispatchers.IO) {
            runCatching {
                http.newCall(req).execute().use {
                    if (!it.isSuccessful) return@use null
                    JSONObject(it.body!!.string()).getString("path").takeIf(String::isNotBlank)
                }
            }
                .getOrNull()
        }
    }

    fun upload(session: Session, uri: Uri, name: String) {
        if (uploading || sending || readOnly || !online || !session.matches(selected)) return
        val target = editor ?: return
        val current = generation
        uploading = true
        clientScope.launch {
            val path = uploadFile(name, Attachment(app, uri))
            if (current != generation) return@launch
            uploading = false
            if (path == null)
                error =
                    "Upload failed. Check access and file size (up to 32 MiB or your server limit)."
            else if (drafts[session.key] !== target)
                error = "The session changed. File path omitted."
            else {
                target.replace(
                    listOf(target.text.trimEnd(), path).filter { it.isNotBlank() }.joinToString(" ")
                )
            }
        }
    }

    internal val sendBlockReason: String?
        get() {
            val draft = editor ?: return "Open a conversation first."
            return when {
                readOnly -> "This device has read-only access."
                sending -> "A message is already being sent."
                resuming -> "Restoring the connection. Tap Send again when ready."
                !online -> offlineSendReason(lookupFailed, connectionError)
                uploading -> "Wait for the file upload to finish."
                draft.pending > 0 -> "Wait for the images to finish loading."
                draft.images.isEmpty() && draft.field.text.isBlank() ->
                    "Type a message or attach an image."
                else -> null
            }
        }

    fun send(session: Session) {
        if (!session.matches(selected) || sendBlockReason != null) return
        val original = editor ?: return
        original.problem = null
        val revision = original.revision
        val text = original.text
        val images = original.images.toList()
        sending = true
        val current = generation
        clientScope.launch {
            for (image in images) {
                if (image.uploaded == null) {
                    val path =
                        uploadFile(
                            image.name,
                            image.file.asRequestBody("application/octet-stream".toMediaType()),
                        )
                    if (generation != current) return@launch
                    image.uploaded = path
                    if (
                        path == null ||
                            drafts[session.key] !== original ||
                            sessions.none { session.matches(it) } ||
                            readOnly
                    ) {
                        sending = false
                        original.problem =
                            if (path == null)
                                "Image upload failed. Check your connection and server size limit."
                            else "Conversation changed. Message not sent."
                        return@launch
                    }
                }
            }
            val body =
                (listOf(text.trimEnd()) + images.map { requireNotNull(it.uploaded) })
                    .filter { it.isNotBlank() }
                    .joinToString("\n")
            val payload = original.submission?.takeIf { it.text == body } ?: Draft(body)
            if (original.revision == revision) original.submission = payload
            action(
                "/api/v1/conversations/${session.key}/messages",
                session.messageBody(payload),
                onRejected = { original.submission = null },
            ) {
                sending = false
                if (it?.optBoolean("ok") == true && drafts[session.key] === original) {
                    original.acknowledge(revision, images)
                }
            }
        }
    }

    fun older() {
        val session = selected ?: return
        val cursor = timeline.cursor ?: return
        if (loading || activeSubscription == null) return
        val active = timeline
        val request = ++pageRequest
        loading = true
        action(
            "/api/v1/conversations/${session.key}/rows?subscriptionId=$subscription&before=${Uri.encode(cursor)}",
            isCurrent = { timeline === active && pageRequest == request },
        ) {
            loading = false
            if (it != null && active.cursor == cursor) {
                active.older(it)
                history = active.cursor != null
                rows = active.rows()
            }
        }
    }

    fun showTrace(session: Session, turn: String) {
        if (activeSubscription == null || showingCache || !session.matches(selected)) return
        val active = timeline
        val request = ++traceRequest
        trace = "Loading…"
        action(
            "/api/v1/conversations/${session.key}/turns/${Uri.encode(turn)}/trace?subscriptionId=$subscription",
            isCurrent = { timeline === active && trace != null && traceRequest == request },
        ) {
            trace = it?.traceText()?.ifBlank { "No trace available." } ?: "Unable to read trace."
        }
    }

    fun interrupt(session: Session) {
        if (!online || readOnly) return
        val body = session.interruptBody(selected) ?: return
        action("/api/v1/conversations/${session.key}/interrupt", body) {}
    }

    fun goal(session: Session, name: String, objective: String? = null) {
        if (!online || readOnly || !session.worker || !session.matches(selected)) return
        action("/api/v1/conversations/${session.key}/goal", session.goalBody(name, objective)) {}
    }

    fun dispose() {
        drafts.values.forEach { it.clear() }
        drafts.clear()
        clientScope.cancel()
        close()
        http.dispatcher.cancelAll()
    }
}
