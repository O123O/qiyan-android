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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal const val CLOUD_ID = 55

// FCM can block while checking the current installation when auto-init changes.
// Serialize registration and teardown across activity and service lifetimes.
internal val registrationWorker = Executors.newSingleThreadExecutor()

private fun Context.cloud(route: String) = prefs("cloud", route)

private fun Context.options(route: String) =
    cloud(route).config(Credentials(this, route).identity()?.id)

private fun Context.activePush() =
    hosts.routes.mapNotNull { route -> options(route)?.let { route to it } }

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
        }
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
                if (prefs.getString("attempt", null) == attempt) {
                    result.fold({ registered(app, route, it, attempt) }) {
                        val active = app.client(route)?.push ?: this
                        active.stop()
                        active.message =
                            "Registration failed. Check server settings, Google Play services and network access."
                    }
                }
            }
        }
    }

    fun stop() {
        val wasEnabled = enabled
        enabled = false
        message = ""
        prefs.edit {
            clear()
            putBoolean("remove", true)
        }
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

    fun report(success: Boolean) {
        if (success && !enabled) prefs.edit { remove("remove") }
        message =
            if (!success) "Unable to update the server. Reconnect and try again."
            else if (enabled) "Ready for background alerts" else ""
    }
}

// Only the current pairing can publish a registration. An old callback may arrive
// after a user turned push off or completed a new pairing in the same process.
private fun registered(context: Context, route: String, fid: String, attempt: String) {
    val prefs = context.cloud(route)
    if (
        prefs.getString("attempt", null) != attempt ||
            prefs.config(Credentials(context, route).identity()?.id) == null
    )
        return
    if (prefs.getString("fid", null) == fid) return
    prefs.edit { putString("fid", fid) }
    context.hosts.client(route)?.syncPush()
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
    if (!prefs.getBoolean("optIn", false) || !context.canNotify()) return
    val event = data["event"] ?: return
    if (runCatching { UUID.fromString(event).toString() }.getOrNull() != event) return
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
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(CHANNEL, "Conversation updates", NotificationManager.IMPORTANCE_DEFAULT)
    )
    val delivery = settings.getString("delivery", null)
    if (delivery == Delivery.Off.wire) return
    val detail = data["box"]?.let { identity.preview(event, it) }
    if (
        detail != null &&
            delivery != Delivery.Always.wire &&
            context.hosts.viewing(route, detail.key)
    )
        return
    if (detail != null && settings.getStringSet("muted", emptySet())?.contains(detail.key) == true)
        return
    val visible =
        detail != null &&
            settings.getBoolean("previews", false) &&
            !context.hosts.locked &&
            !context.getSystemService(KeyguardManager::class.java).isDeviceLocked
    if (!prefs.getBoolean("optIn", false) || identity != Credentials(context, route).identity())
        return
    if (visible) {
        val alert =
            genericAlert(context)
                .setColor(swatches[context.hosts.tint(route)].toInt())
                .setContentIntent(openChat(context, detail.key, route))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .details(
                    context,
                    context.serverTitle(route, detail.title),
                    requireNotNull(alertStatus(detail.kind)),
                    detail.reply,
                )
                .build()
        manager.notify("$route/${detail.key}", CLOUD_ID, alert)
    } else {
        val builder = genericAlert(context).setContentIntent(openChat(context, null, route))
        if (
            !context.hosts.locked &&
                !context.getSystemService(KeyguardManager::class.java).isDeviceLocked
        )
            builder
                .setContentTitle(context.serverTitle(route, "QiYan"))
                .setPublicVersion(genericAlert(context).build())
        manager.notify("$route/", CLOUD_ID, builder.build())
    }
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
