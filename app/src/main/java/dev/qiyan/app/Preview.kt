package dev.qiyan.app

import android.app.*
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

internal data class Preview(
    val key: String,
    val kind: String,
    val reply: String,
    val mapping: String? = null,
) {
    val title
        get() = if (key == "qiyan") "QiYan" else key.substringAfter(':')
}

internal fun alertStatus(kind: String) =
    when (kind) {
        "turn-finished" -> "Task finished"
        "turn-failed" -> "Task failed"
        "blocked" -> "Permission blocked · Tap to review"
        else -> null
    }

internal fun Identity.alertAlias() = "$alias-alert"

private fun alertStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

// Reconnects usually return the same key. Keep only fingerprints in memory
// and recheck the alias because opting out deletes the Keystore entry.
private val imported = android.util.LruCache<String, ByteArray>(32)

@Synchronized
internal fun Identity.installAlertKey(encoded: String) {
    val bytes = Base64.getUrlDecoder().decode(encoded)
    try {
        require(bytes.size == 32)
        val alias = alertAlias()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val store = alertStore()
        if (digest.contentEquals(imported.get(alias)) && store.containsAlias(alias)) return
        imported.remove(alias)
        val protection =
            KeyProtection.Builder(KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        store.setEntry(
            alias,
            KeyStore.SecretKeyEntry(SecretKeySpec(bytes, "AES")),
            protection,
        )
        imported.put(alias, digest)
    } finally {
        bytes.fill(0)
    }
}

internal fun Identity.preview(event: String, box: String): Preview? = runCatching {
    val data = Base64.getUrlDecoder().decode(box)
    require(data.size == 12 + 1152 + 16)
    val key = alertStore().getKey(alertAlias(), null) as SecretKey
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
    cipher.updateAAD("qiyan-alert-v1\n$id\n$event".toByteArray())
    val json = JSONObject(cipher.doFinal(data, 12, data.size - 12).decodeToString())
    val conversation = json.getString("key")
    val kind = json.getString("kind")
    require(Regex("qiyan|worker:[a-z0-9][a-z0-9_-]{0,63}").matches(conversation))
    require(alertStatus(kind) != null)
    val mapping =
        if (json.has("mappingId")) json.getString("mappingId").also { require(it.isNotBlank()) }
        else null
    Preview(conversation, kind, json.optString("preview"), mapping)
}
    .getOrNull()

// Android can show VISIBILITY_PRIVATE in full when the user enables sensitive
// content. Only rely on the redacted version when the OS will use it.
internal fun previewVisibility(app: QiYanApp): Int {
    val channel =
        app.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(CHANNEL)
            ?.lockscreenVisibility
    if (channel == Notification.VISIBILITY_SECRET || channel == Notification.VISIBILITY_PUBLIC)
        return Notification.VISIBILITY_SECRET
    if (!app.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        return Notification.VISIBILITY_PRIVATE
    // This readable platform setting isn't exposed as an SDK constant. Treat
    // missing or restricted values as permission to show private content.
    val redacted =
        runCatching {
                Settings.Secure.getInt(
                    app.contentResolver,
                    "lock_screen_allow_private_notifications",
                    -1,
                ) == 0
            }
            .getOrDefault(false)
    return if (redacted) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_SECRET
}

internal fun conversationAlert(
    app: QiYanApp,
    route: String,
    detail: Preview?,
    previews: Boolean,
): Notification.Builder {
    val title = "${app.label(route)} · ${detail?.title ?: "QiYan"}"
    // Old encrypted alerts identified a worker by nickname only.
    val open = openChat(app, detail?.takeIf { it.mapping != null }?.key, route, detail?.mapping)
    // Android chooses between these versions as the phone locks and unlocks. Both open
    // the same conversation through MainActivity's normal authentication gate.
    fun basic() =
        Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(swatches[app.tint(route)].toInt())
            .setContentTitle(title)
            .setContentText("New activity · Open QiYan to review")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE)

    val alert =
        basic()
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(basic().build())
    if (Build.VERSION.SDK_INT >= 29) alert.setAllowSystemGeneratedContextualActions(false)
    if (detail == null) return alert
    val status = requireNotNull(alertStatus(detail.kind))
    val reply = detail.reply
    if (!previews || reply.isBlank()) return alert.setContentText(status)
    val text =
        if (reply.codePointCount(0, reply.length) > 160)
            reply.substring(0, reply.offsetByCodePoints(0, 159)) + "…"
        else reply
    return alert.setVisibility(previewVisibility(app))
        .setContentTitle("$title · $status")
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
}
