package dev.qiyan.app

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.*
import androidx.core.content.edit
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

const val POST = "android.permission.POST_NOTIFICATIONS"
// Earlier opt-ins covered excerpts delivered only while the phone was unlocked.
// Use a new preference so every existing pairing requires fresh consent.
internal const val RICH_ALERTS = "richAlerts"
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

enum class Delivery(val wire: String, val label: String, val description: String) {
    Automatic(
        "automatic",
        "Automatic",
        "Stay quiet while you work in the Web UI or read this chat.",
    ),
    Always("always", "Always", "Notify even while using the Web UI or reading this chat."),
    Phone(
        "phone",
        "Phone session only",
        "Start when you use this server on your phone. Pause when you return to the Web UI.",
    ),
    Off("off", "Off", "Silence conversation alerts from this server."),
}

class Alerts(private val app: QiYanApp, private val route: String) {
    private val prefs = app.prefs("alerts", route)
    private val manager = app.getSystemService(NotificationManager::class.java)
    val watching
        get() = app.watching

    val locked
        get() = app.locked

    var delivery by
        mutableStateOf(
            Delivery.entries.find { it.wire == prefs.getString("delivery", null) }
                ?: Delivery.Automatic
        )
        private set

    var urgent by mutableStateOf(prefs.getBoolean("urgent", false))
        private set

    internal val deliveryPending
        get() = prefs.getBoolean("deliveryPending", false)

    fun delivery(mode: Delivery, important: Boolean = urgent) {
        delivery = mode
        urgent = important
        prefs.edit {
            putString("delivery", mode.wire)
            putBoolean("urgent", important)
            // Enabling push later can publish an installation before the next hello.
            putBoolean("deliveryPending", true)
        }
        if (mode == Delivery.Off) dismissDetails()
        app.client(route)?.connect()
    }

    var previews by mutableStateOf(prefs.getBoolean(RICH_ALERTS, false))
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

    val service
        get() = app.monitor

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

    fun watch(value: Boolean) = app.watch(value)

    private fun dismissDetails() {
        manager.activeNotifications
            .filter { it.tag?.startsWith("$route/") == true }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    fun previews(value: Boolean) {
        previews = value
        prefs.edit { putBoolean(RICH_ALERTS, value) }
        if (!value) {
            dismissDetails()
            service?.refresh()
            val vault = Credentials(app, route)
            vault.identity()?.let { vault.delete(it.alertAlias()) }
        }
    }

    fun lock(value: Boolean) = app.lock(value)

    fun privacyChanged(value: Boolean) {
        if (value) dismissDetails()
    }

    fun mute(key: String, value: Boolean) {
        muted = if (value) muted + key else muted - key
        prefs.edit { putStringSet("muted", muted) }
        if (value) {
            manager.cancel("$route/$key", ALERT_ID)
            manager.cancel("$route/$key", CLOUD_ID)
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
        dismissDetails()
        prefs.edit { clear() }
        previews = false
        delivery = Delivery.Automatic
        urgent = false
        muted = emptySet()
        quiet = false
        start = 1320
        end = 420
    }

    fun connected() {
        if (deliveryPending) prefs.edit { remove("deliveryPending") }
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
                        .appendPath(route)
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
                if (reply) addRemoteInput(RemoteInput.Builder(REPLY).setLabel("Reply").build())
                if (Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true)
            }
            .build()
    }

    // Include tap and stop targets, but ignore unrelated updates such as activity timestamps.
    internal data class LiveStatus(
        val route: String,
        val color: Int,
        val label: String,
        val key: String?,
        val tapMapping: String?,
        val progress: Boolean,
        val stopMapping: String?,
        val stopTurn: String?,
    )

    internal fun live(
        client: Client,
        previous: LiveStatus? = null,
        post: (Notification) -> Unit,
    ): LiveStatus {
        var linked = 0
        var online = 0
        var active = 0
        var single: Session? = null
        for (server in app.clients) {
            if (server.route !in app.routes) continue
            linked++
            if (server.online) online++
            val muted = server.alerts.muted
            for (session in server.sessions) {
                if (session.status != "working" || session.key in muted) continue
                active++
                single = if (active == 1) session else null
            }
        }
        val multi = linked > 1
        val label =
            when {
                multi && !locked -> "$online of $linked online · $active working"
                !client.online -> "Reconnecting…"
                active == 0 -> "Watching for updates"
                locked -> "Tasks in progress"
                single == null -> "$active conversations working"
                !previews || app.getSystemService(KeyguardManager::class.java).isDeviceLocked ->
                    "Task in progress"
                else -> single.title + " is working"
            }
        val stop = single?.takeIf {
            client.online &&
                !locked &&
                !multi &&
                !client.readOnly &&
                it.turn.isNotBlank() &&
                Build.VERSION.SDK_INT >= 31
        }
        val status =
            LiveStatus(
                route,
                client.color,
                label,
                if (multi) null else single?.key,
                if (multi) null else single?.mapping,
                client.online && active > 0,
                stop?.mapping,
                stop?.turn,
            )
        if (status == previous) return status
        val intent = Intent(app, Monitor::class.java).setAction("pause")
        val notification =
            base(app, LIVE, "QiYan", label, status.key, route, status.tapMapping)
                .apply {
                    setOnlyAlertOnce(true)
                    setOngoing(true)
                    setShowWhen(false)
                    setPublicVersion(
                        Notification.Builder(app, LIVE)
                            .setSmallIcon(R.drawable.ic_notify)
                            .setContentTitle("QiYan")
                            .setContentText("Background monitoring")
                            .setShowWhen(false)
                            .build()
                    )
                    if (status.progress) setProgress(0, 0, true)
                    if (stop != null) addAction(action(stop, STOP))
                    addAction(
                        Notification.Action.Builder(
                                null,
                                "Stop monitoring",
                                PendingIntent.getService(
                                    app,
                                    0,
                                    intent,
                                    PendingIntent.FLAG_IMMUTABLE,
                                ),
                            )
                            .build()
                    )
                }
                .build()
        post(notification)
        return status
    }

    fun receive(e: JSONObject, sessions: List<Session>) {
        val key = e.getJSONObject("conversation").key()
        val s = sessions.find { it.key == key } ?: return
        if (e.has("mappingId") && e.optString("mappingId") != s.mapping) return
        val id = e.optString("alertCursor")
        if (id.isNotBlank()) {
            if (id == cursor) return
            cursor = id
            if (!markFirst(app, id, route)) return
        }
        if (
            !app.canNotify() ||
                delivery == Delivery.Off ||
                (delivery != Delivery.Always && app.viewing(route, key)) ||
                key in muted ||
                (quiet && quietNow(start, end, LocalTime.now().toSecondOfDay() / 60))
        )
            return
        val kind = e.optString("kind")
        if (alertStatus(kind) == null) return
        val detail = Preview(key, kind, e.optString("preview"), s.mapping)
        val n =
            conversationAlert(app, route, detail, previews)
                .apply {
                    if (
                        !locked &&
                            previews &&
                            !app.getSystemService(KeyguardManager::class.java).isDeviceLocked &&
                            !Credentials(app, route).readOnly &&
                            id.isNotEmpty() &&
                            Build.VERSION.SDK_INT >= 31
                    )
                        addAction(action(s, REPLY))
                }
                .build()
        manager.notify("$route/$key", ALERT_ID, n)
    }
}

fun openChat(
    context: Context,
    key: String?,
    route: String? = null,
    mapping: String? = null,
): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
    if (route != null) {
        intent.putExtra("server", route)
        intent.data =
            Uri.Builder()
                .scheme("qiyan")
                .authority("open")
                .appendPath(route)
                .appendPath(key.orEmpty())
                .appendPath(mapping.orEmpty())
                .build()
    }
    if (mapping != null) intent.putExtra("mapping", mapping)
    if (key != null) intent.putExtra("conversation", key)
    return PendingIntent.getActivity(
        context,
        0,
        intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

private fun base(
    c: Context,
    channel: String,
    title: String,
    text: String,
    key: String?,
    route: String,
    mapping: String? = null,
) =
    Notification.Builder(c, channel)
        .setSmallIcon(R.drawable.ic_notify)
        .setContentTitle(title)
        .setContentText(text)
        .setColor(swatches[c.hosts.tint(route)].toInt())
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setContentIntent(openChat(c, key, route, mapping))

class Monitor : Service() {
    private var lastStatus: Alerts.LiveStatus? = null

    private val owner
        get() = application as QiYanApp

    private val client
        get() =
            owner.current?.takeIf { it.route in owner.routes }
                ?: owner.clients.first { it.route in owner.routes }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        owner.acquire()
        owner.monitor = this
        if (owner.routes.isEmpty()) {
            stopSelf()
            return
        }
        val current = client
        lastStatus = current.alerts.live(current) { startForeground(SERVICE_ID, it) }
        owner.reconcile()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (
            intent?.action == "pause" || !owner.watching || !canNotify() || owner.routes.isEmpty()
        ) {
            owner.watch(false)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    fun refresh() {
        if (owner.routes.isEmpty()) return
        if (!canNotify()) {
            owner.watch(false)
            return
        }
        val current = client
        lastStatus =
            current.alerts.live(current, lastStatus) {
                getSystemService(NotificationManager::class.java).notify(SERVICE_ID, it)
            }
    }

    override fun onDestroy() {
        owner.monitor = null
        owner.reconcile()
        (application as QiYanApp).release()
        super.onDestroy()
    }
}

class QuickAction : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pathParts = intent.data?.pathSegments ?: return
        val route = pathParts.firstOrNull()?.takeIf { it in context.hosts.routes } ?: return
        val parts = pathParts.drop(1)
        val prefs = context.prefs("alerts", route)
        if (
            parts.size != 4 ||
                parts[0] != prefs.getString("epoch", null) ||
                context.hosts.locked ||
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
        if (path == "messages") manager.cancel("$route/$key", ALERT_ID)
        val pending = goAsync()
        thread {
            try {
                val ok = runCatching {
                    val vault = Credentials(context, route)
                    val identity = vault.identity() ?: return@thread
                    val origin = identity.origin
                    val paired = http.withCertificate(identity.certificate)
                    val token =
                        vault.grant(paired, identity)?.takeUnless { it.readOnly }?.token
                            ?: return@thread
                    if (parts[0] != prefs.getString("epoch", null) || context.hosts.locked)
                        return@thread
                    val request =
                        Request.Builder()
                            .url(origin + "/api/v1/conversations/" + key + "/" + path)
                            .header("Authorization", "Bearer " + token)
                            .post(body.toString().toRequestBody("application/json".toMediaType()))
                            .build()
                    paired.newCall(request).execute().use {
                        it.isSuccessful && JSONObject(it.body!!.string()).optBoolean("ok")
                    }
                }
                    .getOrDefault(false)
                if (!ok && parts[0] == prefs.getString("epoch", null) && context.canNotify())
                    manager.notify(
                        "$route/$key",
                        ALERT_ID,
                        base(
                                context,
                                CHANNEL,
                                "QiYan",
                                "Action unconfirmed · Check conversation",
                                key,
                                route,
                                parts[2],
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
