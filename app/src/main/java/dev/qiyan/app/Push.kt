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

private fun Context.cloud() = getSharedPreferences("cloud", Context.MODE_PRIVATE)

fun Context.restoreCloud() {
    if (BuildConfig.PUSH_CONFIGURED && cloud().getBoolean("optIn", false))
        FirebaseApp.initializeApp(this)
}

class Push(private val app: Application) {
    private val prefs = app.cloud()
    var enabled by mutableStateOf(prefs.getBoolean("optIn", false))
        private set

    var message by mutableStateOf("")
        private set

    fun start() {
        if (!BuildConfig.PUSH_CONFIGURED || !app.canNotify()) return
        enabled = true
        prefs.edit { putBoolean("optIn", true) }
        message = "Setting up Google notifications…"
        registrationWorker.execute {
            val result = runCatching {
                app.restoreCloud()
                val messaging = FirebaseMessaging.getInstance()
                Tasks.await(messaging.register(), 45, TimeUnit.SECONDS)
                messaging.isAutoInitEnabled = true
                Tasks.await(FirebaseInstallations.getInstance().id, 30, TimeUnit.SECONDS)
            }
            android.os.Handler(app.mainLooper).post {
                if (enabled && prefs.getBoolean("optIn", false)) {
                    result.fold(::registered) { failed() }
                }
            }
        }
    }

    private fun failed() {
        stop()
        message = "Registration failed. Check Google Play services and network access."
    }

    fun stop() {
        val wasEnabled = enabled
        enabled = false
        message = ""
        prefs.edit { clear() }
        val vault = Credentials(app)
        vault.identity()?.let { vault.delete(it.alertAlias()) }
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.activeNotifications
            .filter { it.id == CLOUD_ID }
            .forEach { manager.cancel(it.tag, it.id) }
        if (wasEnabled)
            registrationWorker.execute {
                runCatching {
                    val messaging = FirebaseMessaging.getInstance()
                    messaging.isAutoInitEnabled = false
                    Tasks.await(messaging.unregister(), 45, TimeUnit.SECONDS)
                }
            }
    }

    fun registered(fid: String) {
        if (!enabled) return
        prefs.edit { putString("fid", fid) }
        (app as QiYanApp).current?.syncPush()
    }

    fun fid() = prefs.getString("fid", null)

    fun report(success: Boolean) {
        message =
            if (!success) "Unable to update the server. Reconnect and try again."
            else if (enabled) "Ready for background alerts" else ""
    }
}

class PushService : FirebaseMessagingService() {
    override fun onRegistered(installationId: String) {
        if (!cloud().getBoolean("optIn", false)) return
        cloud().edit { putString("fid", installationId) }
        android.os.Handler(mainLooper).post { (application as QiYanApp).current?.syncPush() }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        showCloudAlert(this, message.data)
    }
}

fun showCloudAlert(context: Context, data: Map<String, String>) {
    val prefs = context.cloud()
    val identity = Credentials(context).identity() ?: return
    if (!prefs.getBoolean("optIn", false) || !context.canNotify()) return
    val event = data["event"] ?: return
    if (runCatching { UUID.fromString(event).toString() }.getOrNull() != event) return
    val settings = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    if (settings.getString("cursor", null) == event || !markFirst(context, event)) return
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
    val detail = data["box"]?.let { identity.preview(event, it) }
    if (detail != null && settings.getStringSet("muted", emptySet())?.contains(detail.key) == true)
        return
    val visible =
        detail != null &&
            settings.getBoolean("previews", false) &&
            !settings.getBoolean("lock", false) &&
            !context.getSystemService(KeyguardManager::class.java).isDeviceLocked
    if (!prefs.getBoolean("optIn", false) || identity != Credentials(context).identity()) return
    if (visible) {
        val alert =
            genericAlert(context)
                .setContentIntent(openChat(context, detail.key))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .details(
                    context,
                    detail.title,
                    requireNotNull(alertStatus(detail.kind)),
                    detail.reply,
                )
                .build()
        manager.notify(detail.key, CLOUD_ID, alert)
    } else {
        manager.notify(CLOUD_ID, genericAlert(context).build())
    }
}

@Synchronized
fun markFirst(context: Context, event: String): Boolean {
    val prefs = context.cloud()
    if (!prefs.getBoolean("optIn", false)) return true
    val recent = prefs.getString("recent", "").orEmpty().split(",")
    if (event in recent) return false
    prefs.edit { putString("recent", (recent.takeLast(127) + event).joinToString(",")) }
    return true
}
