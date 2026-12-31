package dev.qiyan.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val Context.hosts
    get() = applicationContext as QiYanApp
internal val swatches =
    listOf(0xff266bb6, 0xff138573, 0xff8354bc, 0xffc16136, 0xffbd4972, 0xff558233)

internal fun Context.prefs(name: String, route: String) =
    getSharedPreferences(if (route == hosts.primary) name else "$name.$route", Context.MODE_PRIVATE)

class QiYanApp : Application() {
    internal val recent = RecentChats()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        recent.clear()
    }

    private val index by lazy { getSharedPreferences("servers", MODE_PRIVATE) }

    private fun uuid() = UUID.randomUUID().toString()

    // Existing 0.4 installations keep their preferences and Keystore aliases in place.
    val primary by lazy {
        index.getString("primary", null) ?: uuid().also { index.edit { putString("primary", it) } }
    }
    var routes by mutableStateOf<List<String>>(emptyList())
        private set

    var clients by mutableStateOf<List<Client>>(emptyList())
        private set

    var current by mutableStateOf<Client?>(null)
        private set

    var locked by mutableStateOf(false)
        private set

    var watching by mutableStateOf(false)
        private set

    private var foreground = false
    private var lastInput = 0L

    fun visible(client: Client) = foreground && current === client

    fun viewing(route: String, key: String): Boolean {
        val active = current ?: return false
        return foreground && active.route == route && active.selected?.key == key
    }

    fun foreground(value: Boolean) {
        foreground = value
        if (value) current?.becameVisible() else current?.presence()
    }

    fun interact() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!foreground || now - lastInput < 1000) return
        lastInput = now
        current?.presence(true)
    }

    private var screens = 0
    // A gated activity counts only after the unlock prompt succeeds.
    internal val hasScreen
        get() = screens > 0
    internal val needsConnection
        get() = hasScreen || (watching && monitor != null)

    internal fun canStream(client: Client) = hasScreen && current === client

    internal fun started(delta: Int, quickReturn: Boolean = false) {
        screens += delta
        reconcile(quickReturn)
        StatusWidget.render(this)
    }

    internal fun reconcile(quickReturn: Boolean = false) {
        clients.forEach { if (it.route in routes) it.updateTransport(quickReturn) }
    }

    var monitor: Monitor? = null
    var naming by mutableStateOf<Client?>(null)
    private var owners = 0

    fun active() =
        current?.route
            ?: index.getString("active", null)?.takeIf { it in routes }
            ?: routes.firstOrNull()
            ?: primary

    fun label(id: String) = index.getString("name.$id", null) ?: "Server 1"

    fun tint(id: String) = index.getInt("color.$id", 0).coerceIn(swatches.indices)

    fun client(id: String) = clients.find { it.route == id }

    override fun onCreate() {
        super.onCreate()
        if (android.os.Build.VERSION.SDK_INT >= 28 && android.os.Process.isIsolated()) return
        // Drafts live in memory only. Remove private image copies left by process death.
        pasteCache().listFiles()?.forEach { it.delete() }
        cleanHtmlShares()
        downloadCache().listFiles()?.forEach { it.delete() }
        val old = getSharedPreferences("alerts", MODE_PRIVATE)
        if (!index.contains("routes")) {
            val saved = if (Credentials(this, primary).identity() != null) primary else ""
            index.edit {
                putString("routes", saved)
                putBoolean("locked", old.getBoolean("lock", false))
                putBoolean("watch", old.getBoolean("watch", false))
            }
        }
        routes =
            index.getString("routes", "").orEmpty().split(",").filter {
                it.isNotEmpty() && Credentials(this, it).identity() != null
            }
        locked = index.getBoolean("locked", false) && routes.isNotEmpty()
        watching = index.getBoolean("watch", false) && routes.isNotEmpty()
        restoreCloud()
    }

    fun acquire() {
        if (owners++ > 0) return
        val chosen = active()
        clients =
            routes
                .ifEmpty { listOf(if (Credentials(this, primary).legacy) primary else uuid()) }
                .map { Client(this, it) }
        current = client(chosen) ?: clients.first()
    }

    fun release() {
        if (--owners != 0) return
        recent.clear()
        clients.forEach { it.dispose() }
        clients = emptyList()
        current = null
        naming = null
        StatusWidget.render(this)
    }

    fun activate(client: Client) {
        if (client !in clients) return
        val previous = current
        current = client
        if (previous !== client) {
            client.restoreRecent()
            if (previous != null && previous in clients) {
                previous.park()
                previous.presence()
            }
            // A notification can change selection before the unlock callback
            // starts the screen. Leave each client's return window for started().
            if (needsConnection) reconcile()
            if (foreground) client.becameVisible() else client.presence()
        }
        if (client.route in routes) index.edit { putString("active", client.route) }
        monitor?.refresh()
        StatusWidget.render(this)
    }

    fun add() {
        val entry =
            clients.firstOrNull { it.route !in routes }
                ?: Client(this, uuid()).also { clients = clients + it }
        activate(entry)
    }

    fun linked(client: Client) {
        if (client.route in routes) return
        routes = routes + client.route
        index.edit { putString("routes", routes.joinToString(",")) }
        val defaultName =
            generateSequence(1) { it + 1 }
                .map { "Server $it" }
                .first { candidate -> clients.none { it !== client && it.name == candidate } }
        rename(client, defaultName, (routes.size - 1) % swatches.size)
        if (current == client) {
            activate(client)
            naming = client
        }
    }

    fun rename(client: Client, name: String, color: Int) {
        if (
            client.route !in routes ||
                name.isBlank() ||
                name.length > 32 ||
                color !in swatches.indices
        )
            return
        client.name = name.trim()
        client.color = color
        index.edit {
            putString("name.${client.route}", client.name)
            putInt("color.${client.route}", color)
        }
        monitor?.refresh()
    }

    fun drop(client: Client) {
        if (client !in clients) return
        val id = client.route
        if (naming == client) naming = null
        recent.retain(id, emptyMap())
        routes = routes - id
        index.edit {
            putString("routes", routes.joinToString(","))
            remove("name.$id")
            remove("color.$id")
        }
        clients = clients - client
        client.dispose()
        if (routes.isEmpty()) {
            watch(false)
            lock(false)
        }
        if (clients.isEmpty()) clients = listOf(Client(this, uuid()))
        if (current == client)
            activate(this.client(index.getString("active", null).orEmpty()) ?: clients.first())
        monitor?.refresh()
    }

    fun open(intent: Intent) {
        val id = intent.getStringExtra("server") ?: return
        val destination = client(id)?.takeIf { id in routes } ?: return
        naming = null
        // Choose the chat before activation can resubscribe a different saved selection.
        val key = intent.getStringExtra("conversation")
        val mapping = intent.getStringExtra("mapping")
        if (key == null || mapping.isNullOrBlank()) destination.select(null)
        else destination.openFromNotification(key, mapping)
        activate(destination)
    }

    fun lock(value: Boolean) {
        locked = value
        index.edit { putBoolean("locked", value) }
        clients.forEach { it.alerts.privacyChanged(value) }
        monitor?.refresh()
        StatusWidget.render(this)
    }

    fun watch(value: Boolean) {
        watching = value && canNotify() && routes.isNotEmpty()
        index.edit { putBoolean("watch", watching) }
        val intent = Intent(this, Monitor::class.java)
        if (watching) {
            try {
                startForegroundService(intent)
            } catch (_: RuntimeException) {
                watch(false)
            }
        } else {
            reconcile()
            stopService(intent)
        }
    }
}

internal data class PendingDocument(
    val route: String,
    val key: String,
    val mapping: String,
    val uri: Uri? = null,
) {
    fun matches(client: Client): Boolean {
        val selected = client.selected ?: return false
        return client.hosts.current === client &&
            !client.readOnly &&
            client.route == route &&
            selected.key == key &&
            selected.mapping == mapping
    }
}

internal class PendingSave(val route: String, val target: FileTarget, val input: java.io.InputStream)

class Screen(app: Application) : AndroidViewModel(app) {
    private val owner = app as QiYanApp

    init {
        owner.acquire()
    }

    val client
        get() = requireNotNull(owner.current)

    // Keep result owners and confirmations across rotation, never in saved state or preferences.
    internal var saving: PendingSave? = null

    internal fun saveResult(uri: Uri?) {
        val choice = saving ?: return
        saving = null
        if (
            uri?.scheme != "content" ||
                client.readOnly ||
                client.route != choice.route ||
                choice.target.session(client) == null
        ) {
            choice.input.close()
            return
        }
        viewModelScope.launch {
            val success =
                try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(owner.contentResolver.openOutputStream(uri, "wt")).use {
                            choice.input.copyTo(it, 64 * 1024)
                        }
                    }
                    true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                } finally {
                    choice.input.close()
                }
            android.widget.Toast.makeText(
                    owner,
                    if (success) "Copy saved" else "Unable to save this file",
                    android.widget.Toast.LENGTH_SHORT,
                )
                .show()
        }
    }

    internal var document by mutableStateOf<PendingDocument?>(null)
    internal var scanning: String? = null
    internal var pendingInvite by mutableStateOf<Pair<String, Invitation>?>(null)
    internal var requestingPermission: Pair<String, Invitation>? = null

    internal fun documentResult(uri: Uri?) {
        val target = document ?: return
        if (target.uri != null) return
        document =
            if (uri?.scheme == "content" && target.matches(client)) target.copy(uri = uri) else null
    }

    internal fun scanResult(raw: String?) {
        val route = scanning ?: return
        scanning = null
        if (raw != null && client.route == route) parseInvitation(client, raw)
    }

    internal fun parseInvitation(source: Client, raw: String) {
        if (source !== client || source.link != Link.Setup) return
        pendingInvite = invitation(raw)?.let { source.route to it }
        source.error =
            if (pendingInvite == null)
                "Use a QiYan pairing code from an HTTPS server or a local tunnel."
            else null
    }

    internal fun invitationFor(source: Client): Invitation? =
        pendingInvite
            ?.takeIf {
                source === client && source.route == it.first && source.link == Link.Setup
            }
            ?.second

    internal fun permissionResult() {
        val (route, invite) = requestingPermission ?: return
        requestingPermission = null
        if (client.route == route && client.link == Link.Setup) client.pair(invite)
    }

    // Retain drafts across rotation and backgrounding, independent of network use.
    private var started = false

    // Keep only the latest tap across rotation. Resolve it against the current
    // pairing and worker mapping after authentication, even with monitoring on.
    private var pendingTap: Intent? = null

    internal fun open(intent: Intent, gated: Boolean) {
        if (!intent.hasExtra("server")) return
        pendingTap = if (gated) intent else null
        if (!gated) owner.open(intent)
    }

    fun start() {
        pendingTap?.let {
            pendingTap = null
            owner.open(it)
        }
        if (started) return
        started = true
        owner.started(1)
    }

    fun stop(quickReturn: Boolean = false) {
        if (!started) return
        started = false
        owner.started(-1, quickReturn)
    }

    override fun onCleared() {
        saveResult(null)
        stop()
        owner.release()
    }
}
