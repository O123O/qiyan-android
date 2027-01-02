package dev.qiyan.app

import android.app.*
import android.content.Context
import androidx.compose.runtime.*
import androidx.core.content.edit
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal const val CLOUD_ID = 55

// FCM can block while checking the current installation when auto-init changes.
// Serialize registration and teardown across activity and service lifetimes.
internal val registrationWorker = Executors.newSingleThreadExecutor()

private fun Context.cloud(route: String) = prefs("cloud", route)

private fun Context.options(route: String) =
    cloud(route).config(Credentials(this, route).identity()?.id)

private fun Context.activePush() =
    hosts.routes.mapNotNull { route -> options(route)?.let { route to it } }

private val publishing = ConcurrentHashMap<String, Call>()

// Main-thread state survives client recreation, but never suppresses recovery after process death.
private val registering = mutableMapOf<String, String>()

internal data class PushUpdate(
    val route: String,
    val fid: String? = null,
    val attempt: String? = null,
    val config: PushConfig? = null,
    val previews: Boolean = false,
    val muted: Set<String> = emptySet(),
) {
    // A quick return can open a new socket under the same grant. Reuse only
    // acknowledged registrations. Removals always reach the server.
    fun confirmedBy(previous: PushUpdate?) = fid != null && this == previous

    fun body(): JSONObject =
        JSONObject()
            .put("fid", fid ?: JSONObject.NULL)
            .put("route", route)
            .put("senderId", config?.senderId)
            .put("previews", previews)
            .put("routing", fid != null && !previews)
            .put("muted", JSONArray(muted.toList()))

    fun refreshOffline(
        current: () -> PushUpdate?,
        authenticate: () -> Grant?,
        send: (String) -> Unit,
    ) {
        if (fid == null || config == null || attempt == null || current() != this) return
        val grant = authenticate() ?: return
        if (grant.pushAvailable && grant.pushConfig == config && current() == this)
            send(grant.token)
    }

    fun publish(app: QiYanApp, identity: Identity, http: OkHttpClient, token: String): Boolean {
        val request =
            Request.Builder()
                .url(identity.origin + "/api/device/push")
                .header("Authorization", "Bearer $token")
                .header("X-QiYan-Device", "1")
                .post(body().toString().toRequestBody("application/json".toMediaType()))
                .build()
        val call = http.newCall(request)
        // A foreground sync can supersede a cold registration in the same process.
        publishing.compute(route) { _, old ->
            if (app.pushUpdate(route, identity) != this) old
            else {
                old?.cancel()
                call
            }
        }
        if (publishing[route] !== call) return false
        try {
            return call.execute().use { response ->
                if (!response.isSuccessful) return@use false
                val key =
                    if (fid != null) {
                        val source = response.body!!.source()
                        if (source.request(1025)) return@use false
                        val registration = JSONObject(source.readUtf8())
                        if (previews) registration.optString("previewKey").ifEmpty { return@use false }
                        // Older servers ignore routing and continue sending generic alerts.
                        else registration.optString("routingKey").takeIf { it.isNotEmpty() }
                    } else null
                // Serialize key changes from cold and foreground registrations. A stale
                // response must never remove the key installed by a newer response.
                synchronized(publishing) {
                    if (publishing[route] !== call || app.pushUpdate(route, identity) != this)
                        return@use false
                    val vault = Credentials(app, route)
                    if (key == null) vault.delete(identity.alertAlias())
                    else {
                        identity.installAlertKey(key)
                        if (app.pushUpdate(route, identity) != this) {
                            vault.delete(identity.alertAlias())
                            return@use false
                        }
                    }
                    true
                }
            }
        } finally {
            publishing.remove(route, call)
        }
    }
}

internal fun QiYanApp.pushUpdate(route: String, identity: Identity): PushUpdate? {
    if (route !in routes || Credentials(this, route).identity() != identity) return null
    val enrollment = cloud(route)
    if (enrollment.getBoolean("remove", false)) return PushUpdate(route)
    val settings = prefs("alerts", route)
    return PushUpdate(
        route,
        enrollment.getString("fid", null) ?: return null,
        enrollment.getString("attempt", null) ?: return null,
        enrollment.config(identity.id) ?: return null,
        settings.getBoolean(RICH_ALERTS, false),
        settings.getStringSet("muted", emptySet()).orEmpty().toSet(),
    )
}

fun Context.restoreCloud() {
    for (route in hosts.routes) {
        val prefs = cloud(route)
        if (!prefs.getBoolean("optIn", false)) continue
        val config = options(route)
        if (config == null || runCatching { config.initialize(this) }.isFailure) {
            prefs.edit {
                clear()
                putBoolean("remove", true)
            }
        }
    }
}

private fun stopFirebase() {
    val current = runCatching { FirebaseApp.getInstance() }.getOrNull() ?: return
    runCatching {
        val messaging = FirebaseMessaging.getInstance()
        messaging.isAutoInitEnabled = false
        Tasks.await(messaging.unregister(), 20, TimeUnit.SECONDS)
    }
    runCatching { Tasks.await(FirebaseInstallations.getInstance().delete(), 20, TimeUnit.SECONDS) }
    current.delete()
}

class Push(private val app: QiYanApp, private val route: String) {
    private val prefs = app.cloud(route)
    var config by mutableStateOf(prefs.config(Credentials(app, route).identity()?.id))
        private set

    var enabled by mutableStateOf(config != null)
        private set

    var message by mutableStateOf("")
        private set

    fun configure(identity: Identity, next: PushConfig?) {
        if (enabled && (next == null || prefs.config(identity.id) != next)) {
            stop()
            message = "Firebase settings changed. Enable push again to use this project."
        }
        config = next
        if (enabled && fid() == null) start()
    }

    fun start() {
        val options = config ?: return
        if (registering[route]?.let { it == prefs.getString("attempt", null) } == true) return
        if (app.activePush().any { (other, value) -> other != route && !options.sameApp(value) }) {
            message =
                "Push is active for a different Firebase project. Turn it off there first, or use background monitoring."
            return
        }
        val device = Credentials(app, route).identity()?.id ?: return
        if (!app.canNotify()) return
        val attempt = UUID.randomUUID().toString()
        enabled = true
        prefs.edit {
            clear()
            putString("device", device)
            putString("config", options.encode())
            putString("attempt", attempt)
            putBoolean("optIn", true)
            putBoolean("pending", true)
        }
        registering[route] = attempt
        message = "Setting up Google notifications…"
        registrationWorker.execute {
            if (prefs.getString("attempt", null) != attempt) return@execute
            val result = runCatching {
                options.initialize(app)
                val messaging = FirebaseMessaging.getInstance()
                Tasks.await(messaging.register(), 45, TimeUnit.SECONDS)
                messaging.isAutoInitEnabled = true
                Tasks.await(FirebaseInstallations.getInstance().id, 30, TimeUnit.SECONDS)
            }
            android.os.Handler(app.mainLooper).post {
                registering.remove(route, attempt)
                if (prefs.getString("attempt", null) == attempt) {
                    result.fold({ registered(app, route, it, attempt) }) {
                        val active = app.client(route)?.push ?: this
                        active.stop()
                        app.client(route)?.pushStateChanged()
                        active.message =
                            "Registration failed. Check server settings, Google Play services and network access."
                    }
                }
            }
        }
    }

    fun stop() {
        registering.remove(route)
        val wasEnabled = enabled
        enabled = false
        message = ""
        prefs.edit {
            clear()
            putBoolean("remove", true)
        }
        publishing.remove(route)?.cancel()
        val vault = Credentials(app, route)
        vault.identity()?.let { vault.delete(it.alertAlias()) }
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.activeNotifications
            .filter { it.id == CLOUD_ID && it.tag?.startsWith("$route/") == true }
            .forEach { manager.cancel(it.tag, it.id) }
        if (wasEnabled && app.activePush().isEmpty()) registrationWorker.execute { stopFirebase() }
    }

    fun disconnect() {
        stop()
        config = null
        prefs.edit { clear() }
    }

    fun fid() = prefs.getString("fid", null)

    fun needsRemoval() = prefs.getBoolean("remove", false)

    internal fun needsSync(deliveryPending: Boolean = false) =
        needsRemoval() || prefs.getBoolean("pending", false) || (enabled && deliveryPending)

    fun pending() {
        prefs.edit { putBoolean("pending", true) }
        message = "Waiting for the server to confirm notification settings."
    }

    fun report(success: Boolean) {
        if (success) prefs.edit {
            remove("pending")
            if (!enabled) remove("remove")
        }
        message =
            if (!success) "Unable to update the server. Reconnect and try again."
            else if (enabled) "Ready for background alerts" else ""
    }
}

// Only the current pairing can publish a registration. An old callback may arrive
// after a user turned push off or completed a new pairing in the same process.
private fun registered(context: Context, route: String, fid: String, attempt: String) {
    val app = context.hosts
    val prefs = app.cloud(route)
    val vault = Credentials(app, route)
    val identity = vault.identity() ?: return
    if (prefs.getString("attempt", null) != attempt || prefs.config(identity.id) == null) return
    if (prefs.getString("fid", null) == fid) return
    prefs.edit {
        putString("fid", fid)
        putBoolean("pending", true)
    }
    val client = app.client(route)
    if (client != null && client.online) return client.syncPush()

    // No UI or monitor is required. Try once without creating sockets or starting a retry loop.
    // A later foreground connection will reconcile saved settings if the server is unreachable.
    val update = app.pushUpdate(route, identity) ?: return
    registrationWorker.execute {
        var confirmed = false
        runCatching {
            val paired = registrationHttp.withCertificate(identity.certificate)
            update.refreshOffline(
                current = {
                    if (app.client(route)?.online == true) null else app.pushUpdate(route, identity)
                },
                authenticate = { vault.grant(paired, identity) },
                send = { confirmed = update.publish(app, identity, paired, it) },
            )
        }
        android.os.Handler(app.mainLooper).post {
            if (app.pushUpdate(route, identity) != update) return@post
            if (confirmed) prefs.edit { remove("pending") }
            app.client(route)?.pushStateChanged()
        }
    }
}

private val registrationHttp by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()
}

class PushService : FirebaseMessagingService() {
    override fun onRegistered(installationId: String) {
        val attempts =
            activePush().mapNotNull { (route, _) ->
                cloud(route).getString("attempt", null)?.let { route to it }
            }
        if (attempts.isEmpty()) return
        registrationWorker.execute {
            val actual = runCatching {
                Tasks.await(FirebaseInstallations.getInstance().id, 30, TimeUnit.SECONDS)
            }
                .getOrNull()
            if (actual == installationId)
                android.os.Handler(mainLooper).post {
                    for ((route, attempt) in attempts) registered(
                        this,
                        route,
                        installationId,
                        attempt,
                    )
                }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val route = resolvePushRoute(this, message.data) ?: return
        val config = options(route) ?: return
        if (message.from != config.senderId) return
        showCloudAlert(this, message.data, route)
    }
}

internal fun resolvePushRoute(context: Context, data: Map<String, String>): String? {
    val routes = context.hosts.routes
    val route = data["route"]
    // An old sender is safe to disambiguate only with one saved pairing.
    return if (route == null) routes.singleOrNull() else route.takeIf { it in routes }
}

fun showCloudAlert(
    context: Context,
    data: Map<String, String>,
    source: String? = resolvePushRoute(context, data),
) {
    val route = source ?: return
    val prefs = context.cloud(route)
    val identity = Credentials(context, route).identity() ?: return
    if (!prefs.getBoolean("optIn", false)) return
    val event = data["event"] ?: return
    if (runCatching { UUID.fromString(event).toString() }.getOrNull() != event) return
    val attempt = prefs.getString("attempt", null)
    // A delayed packet encrypted under an old key must not consume the live
    // event ID or bypass mute rules. Legacy generic alerts have no box at all.
    val detail = data["box"]?.let { identity.preview(event, it) ?: return }
    // Keep decryption on the Firebase worker. Serialize the final checks and notification
    // with opt-out, privacy changes and disconnect, before the service callback returns.
    runBlocking(Dispatchers.Main.immediate) {
        postCloudAlert(context.hosts, route, identity, attempt, event, detail)
    }
}

internal fun postCloudAlert(
    context: QiYanApp,
    route: String,
    identity: Identity,
    attempt: String?,
    event: String,
    detail: Preview?,
) {
    val prefs = context.cloud(route)
    if (
        route !in context.routes ||
            !prefs.getBoolean("optIn", false) ||
            prefs.getString("attempt", null) != attempt ||
            identity != Credentials(context, route).identity() ||
            !context.canNotify()
    )
        return
    val settings = context.prefs("alerts", route)
    if (settings.getString("cursor", null) == event || !markFirst(context, event, route)) return
    if (
        settings.getBoolean("quiet", false) &&
            quietNow(
                settings.getInt("start", 1320),
                settings.getInt("end", 420),
                LocalTime.now().toSecondOfDay() / 60,
            )
    )
        return
    val delivery = settings.getString("delivery", null)
    if (delivery == Delivery.Off.wire) return
    if (detail != null && delivery != Delivery.Always.wire && context.viewing(route, detail.key))
        return
    if (detail != null && settings.getStringSet("muted", emptySet())?.contains(detail.key) == true)
        return
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(CHANNEL, "Conversation updates", NotificationManager.IMPORTANCE_DEFAULT)
    )
    val alert = conversationAlert(context, route, detail, settings.getBoolean(RICH_ALERTS, false))
    manager.notify("$route/${detail?.key.orEmpty()}", CLOUD_ID, alert.build())
}

@Synchronized
fun markFirst(context: Context, event: String, route: String = context.hosts.active()): Boolean {
    val prefs = context.cloud(route)
    if (!prefs.getBoolean("optIn", false)) return true
    val recent = prefs.getString("recent", "").orEmpty().split(",")
    if (event in recent) return false
    prefs.edit { putString("recent", (recent.takeLast(127) + event).joinToString(",")) }
    return true
}
