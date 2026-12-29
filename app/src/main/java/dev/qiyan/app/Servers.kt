package dev.qiyan.app

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import java.util.UUID

internal val Context.hosts
    get() = applicationContext as QiYanApp
internal val swatches =
    listOf(0xff266bb6, 0xff138573, 0xff8354bc, 0xffc16136, 0xffbd4972, 0xff558233)

internal fun Context.prefs(name: String, route: String) =
    getSharedPreferences(if (route == hosts.primary) name else "$name.$route", Context.MODE_PRIVATE)

internal fun Context.serverTitle(route: String, title: String): String {
    val name = hosts.label(route)
    return if (hosts.routes.size > 1 || name != "Server 1") "$name · $title" else title
}

class QiYanApp : Application() {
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
        current?.presence(value)
    }

    fun interact() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!foreground || now - lastInput < 1000) return
        lastInput = now
        current?.presence(true)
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
            previous?.presence()
            client.presence(foreground)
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
        activate(destination)
        val key = intent.getStringExtra("conversation")
        if (key == null) destination.select(null) else destination.openFromNotification(key)
    }

    fun lock(value: Boolean) {
        locked = value
        index.edit { putBoolean("locked", value) }
        clients.forEach {
            it.alerts.privacyChanged(value)
            if (it.alerts.previews && it.route in routes) it.connect()
        }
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
        } else stopService(intent)
    }
}

class Screen(app: Application) : AndroidViewModel(app) {
    private val owner = app as QiYanApp

    init {
        owner.acquire()
    }

    val client
        get() = requireNotNull(owner.current)

    override fun onCleared() {
        owner.release()
    }
}
