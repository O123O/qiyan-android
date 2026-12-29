package dev.qiyan.app

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.*
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

const val POST = "android.permission.POST_NOTIFICATIONS"
private const val LIVE = "monitor"
const val CHANNEL = "attention"
private const val SERVICE_ID = 52
private const val ALERT_ID = 53
private const val REPLY = "reply"
private const val STOP = "interrupt"

fun quietNow(start: Int, end: Int, now: Int) =
    if (start < end) now in start until end else start > end && (now >= start || now < end)

fun Context.canNotify() =
    (Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(POST) == PackageManager.PERMISSION_GRANTED) &&
        getSystemService(NotificationManager::class.java).areNotificationsEnabled()

private fun Context.alertPrefs() = getSharedPreferences("alerts", Context.MODE_PRIVATE)

// The activity and the optional foreground service share one socket and one retry loop.
class QiYanApp : Application(), ViewModelStoreOwner {
    override fun onCreate() {
        super.onCreate()
        restoreCloud()
    }

    override val viewModelStore = ViewModelStore()
    private var owners = 0
    var current: Client? = null
        private set

    fun acquire(): Client {
        owners++
        return current
            ?: ViewModelProvider(this, ViewModelProvider.AndroidViewModelFactory(this))[
                    Client::class.java]
                .also { current = it }
    }

    fun release() {
        if (--owners == 0) {
            current = null
            viewModelStore.clear()
            StatusWidget.render(this)
        }
    }
}

class Screen(app: Application) : AndroidViewModel(app) {
    private val owner = app as QiYanApp
    val client = owner.acquire()

    override fun onCleared() {
        owner.release()
    }
}

class Alerts(private val app: Application) {
    private val prefs = app.alertPrefs()
    private val manager = app.getSystemService(NotificationManager::class.java)
    var watching by mutableStateOf(prefs.getBoolean("watch", false))
        private set

    var previews by mutableStateOf(prefs.getBoolean("previews", false))
        private set

    var locked by mutableStateOf(prefs.getBoolean("lock", false))
        private set

    var muted by mutableStateOf(prefs.getStringSet("muted", emptySet()).orEmpty().toSet())
        private set

    var start by mutableIntStateOf(prefs.getInt("start", 22 * 60))
        private set

    var end by mutableIntStateOf(prefs.getInt("end", 7 * 60))
        private set

    var quiet by mutableStateOf(prefs.getBoolean("quiet", false))
        private set

    var cursor: String
        get() = prefs.getString("cursor", "").orEmpty()
        set(value) {
            prefs.edit { putString("cursor", value) }
        }

    var service: Monitor? = null

    init {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                "Conversation updates",
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
        manager.createNotificationChannel(
            NotificationChannel(LIVE, "Live status", NotificationManager.IMPORTANCE_LOW)
        )
    }

    fun watch(value: Boolean) {
        watching = value && app.canNotify() && Credentials(app).origin.isNotEmpty()
        prefs.edit { putBoolean("watch", watching) }
        val intent = Intent(app, Monitor::class.java)
        if (watching) {
            try {
                app.startForegroundService(intent)
            } catch (_: RuntimeException) {
                watch(false)
            }
        } else app.stopService(intent)
    }

    private fun dismissDetails() {
        manager.activeNotifications
            .filter { it.id == ALERT_ID || it.id == CLOUD_ID }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    fun previews(value: Boolean) {
        previews = value
        prefs.edit { putBoolean("previews", value) }
        if (!value) {
            dismissDetails()
            val vault = Credentials(app)
            vault.identity()?.let { vault.delete(it.alertAlias()) }
        }
    }

    fun lock(value: Boolean) {
        locked = value
        prefs.edit { putBoolean("lock", value) }
        if (value) dismissDetails()
        service?.refresh()
    }

    fun mute(key: String, value: Boolean) {
        muted = if (value) muted + key else muted - key
        prefs.edit { putStringSet("muted", muted) }
        if (value) {
            manager.cancel(key, ALERT_ID)
            manager.cancel(key, CLOUD_ID)
        }
        service?.refresh()
    }

    fun schedule(enabled: Boolean, from: Int = start, to: Int = end) {
        quiet = enabled
        start = from
        end = to
        prefs.edit {
            putBoolean("quiet", enabled)
            putInt("start", from)
            putInt("end", to)
        }
    }

    fun reset() {
        watch(false)
        manager.cancelAll()
        prefs.edit { clear() }
        previews = false
        locked = false
        muted = emptySet()
        quiet = false
        start = 1320
        end = 420
    }

    fun connected() {
        if (!prefs.contains("epoch"))
            prefs.edit { putString("epoch", UUID.randomUUID().toString()) }
    }

    private fun action(session: Session, verb: String): Notification.Action {
        val reply = verb == REPLY
        val action =
            Intent(app, QuickAction::class.java).apply {
                data =
                    Uri.Builder()
                        .scheme("qiyan")
                        .authority(verb)
                        .appendPath(prefs.getString("epoch", ""))
                        .appendPath(session.key)
                        .appendPath(session.mapping)
                        .appendPath(if (reply) UUID.randomUUID().toString() else session.turn)
                        .build()
                this.action = verb
            }
        val flags =
            PendingIntent.FLAG_ONE_SHOT or
                (if (reply) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE)
        val pending = PendingIntent.getBroadcast(app, 0, action, flags)
        return Notification.Action.Builder(null, if (reply) "Reply" else "Stop task", pending)
            .apply {
                if (reply)
                    addRemoteInput(
                        RemoteInput.Builder(REPLY).setLabel("Reply to " + session.title).build()
                    )
                if (Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true)
            }
            .build()
    }

    fun live(client: Client): Notification {
        val active = client.sessions.filter { it.status == "working" && it.key !in muted }
        val single = active.singleOrNull()
        val label =
            when {
                !client.online -> "Reconnecting…"
                active.isEmpty() -> "Watching for updates"
                locked -> "Tasks in progress"
                single != null -> single.title + " is working"
                else -> "${active.size} conversations working"
            }
        val intent = Intent(app, Monitor::class.java).setAction("pause")
        return base(app, LIVE, "QiYan", label, single?.key)
            .apply {
                setOnlyAlertOnce(true)
                setOngoing(true)
                setShowWhen(false)
                if (client.online && active.isNotEmpty()) {
                    setProgress(0, 0, true)
                    if (
                        !locked &&
                            !client.readOnly &&
                            single != null &&
                            single.turn.isNotBlank() &&
                            Build.VERSION.SDK_INT >= 31
                    )
                        addAction(action(single, STOP))
                }
                addAction(
                    Notification.Action.Builder(
                            null,
                            "Stop monitoring",
                            PendingIntent.getService(app, 0, intent, PendingIntent.FLAG_IMMUTABLE),
                        )
                        .build()
                )
            }
            .build()
    }

    fun receive(e: JSONObject, sessions: List<Session>) {
        val id = e.optString("alertCursor")
        if (id.isNotBlank()) {
            if (id == cursor) return
            cursor = id
            if (!markFirst(app, id)) return
        }
        val key = e.getJSONObject("conversation").key()
        val s = sessions.find { it.key == key } ?: return
        if (
            !app.canNotify() ||
                key in muted ||
                (quiet && quietNow(start, end, LocalTime.now().toSecondOfDay() / 60))
        )
            return
        val message = alertStatus(e.optString("kind")) ?: return
        val hidden = locked || app.getSystemService(KeyguardManager::class.java).isDeviceLocked
        val title = if (hidden) "QiYan" else s.title
        val reply = if (!hidden && previews) e.optString("preview") else ""
        val n =
            base(app, CHANNEL, title, message, key)
                .details(app, title, message, reply)
                .apply {
                    setAutoCancel(true)
                    setCategory(Notification.CATEGORY_MESSAGE)
                    if (
                        !locked &&
                            !Credentials(app).readOnly &&
                            id.isNotEmpty() &&
                            Build.VERSION.SDK_INT >= 31
                    )
                        addAction(action(s, REPLY))
                }
                .build()
        manager.notify(key, ALERT_ID, n)
    }
}

fun openChat(context: Context, key: String?): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
    if (key != null) intent.putExtra("conversation", key).setData(Uri.fromParts("qiyan", key, null))
    return PendingIntent.getActivity(
        context,
        0,
        intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

private fun base(c: Context, channel: String, title: String, text: String, key: String?) =
    Notification.Builder(c, channel)
        .setSmallIcon(R.drawable.ic_notify)
        .setContentTitle(title)
        .setContentText(text)
        .setColor(0xff245791.toInt())
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setContentIntent(openChat(c, key))

class Monitor : Service() {
    private lateinit var client: Client

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        client = (application as QiYanApp).acquire()
        client.alerts.service = this
        startForeground(SERVICE_ID, client.alerts.live(client))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (
            intent?.action == "pause" ||
                !client.alerts.watching ||
                !canNotify() ||
                Credentials(this).origin.isEmpty()
        ) {
            client.alerts.watch(false)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    fun refresh() {
        if (canNotify())
            getSystemService(NotificationManager::class.java)
                .notify(SERVICE_ID, client.alerts.live(client))
        else client.alerts.watch(false)
    }

    override fun onDestroy() {
        client.alerts.service = null
        (application as QiYanApp).release()
        super.onDestroy()
    }
}

class QuickAction : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.alertPrefs()
        val parts = intent.data?.pathSegments ?: return
        if (
            parts.size != 4 ||
                parts[0] != prefs.getString("epoch", null) ||
                prefs.getBoolean("lock", false) ||
                context.getSystemService(KeyguardManager::class.java).isDeviceLocked
        )
            return
        val key = parts[1]
        if (
            !Regex("qiyan|worker:[a-z0-9][a-z0-9_-]{0,63}").matches(key) ||
                prefs.getStringSet("muted", emptySet())?.contains(key) == true
        )
            return
        val body = JSONObject().put("mappingId", parts[2])
        val path =
            when (intent.action) {
                STOP -> {
                    body.put("turnId", parts[3])
                    "interrupt"
                }
                REPLY -> {
                    val reply =
                        RemoteInput.getResultsFromIntent(intent)
                            ?.getCharSequence(REPLY)
                            ?.toString()
                            ?.trim()
                    if (reply.isNullOrBlank()) return
                    body.put("text", reply).put("clientId", parts[3])
                    "messages"
                }
                else -> return
            }
        val manager = context.getSystemService(NotificationManager::class.java)
        if (path == "messages") manager.cancel(key, ALERT_ID)
        val pending = goAsync()
        thread {
            try {
                val ok = runCatching {
                    val vault = Credentials(context)
                    val identity = vault.identity() ?: return@thread
                    val origin = identity.origin
                    val token =
                        vault.grant(http, identity)?.takeUnless { it.readOnly }?.token
                            ?: return@thread
                    if (
                        parts[0] != prefs.getString("epoch", null) ||
                            prefs.getBoolean("lock", false)
                    )
                        return@thread
                    val request =
                        Request.Builder()
                            .url(origin + "/api/v1/conversations/" + key + "/" + path)
                            .header("Authorization", "Bearer " + token)
                            .post(body.toString().toRequestBody("application/json".toMediaType()))
                            .build()
                    http.newCall(request).execute().use {
                        it.isSuccessful && JSONObject(it.body!!.string()).optBoolean("ok")
                    }
                }
                    .getOrDefault(false)
                if (!ok && parts[0] == prefs.getString("epoch", null) && context.canNotify())
                    manager.notify(
                        key,
                        ALERT_ID,
                        base(
                                context,
                                CHANNEL,
                                "QiYan",
                                "Action unconfirmed · Check conversation",
                                key,
                            )
                            .setAutoCancel(true)
                            .build(),
                    )
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val http =
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .callTimeout(7, TimeUnit.SECONDS)
                .build()
    }
}
