package dev.qiyan.app

import android.app.*
import android.content.Context
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

internal data class Preview(val key: String, val kind: String, val reply: String) {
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

internal fun Identity.installAlertKey(encoded: String) {
    val bytes = Base64.getUrlDecoder().decode(encoded)
    try {
        require(bytes.size == 32)
        val protection =
            KeyProtection.Builder(KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        alertStore()
            .setEntry(
                alertAlias(),
                KeyStore.SecretKeyEntry(SecretKeySpec(bytes, "AES")),
                protection,
            )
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
    Preview(conversation, kind, json.optString("preview"))
}
    .getOrNull()

internal fun genericAlert(context: Context) =
    Notification.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notify)
        .setContentTitle("QiYan")
        .setContentText("New activity · Open QiYan to review")
        .setContentIntent(openChat(context, null))
        .setAutoCancel(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE)

internal fun Notification.Builder.details(
    context: Context,
    title: String,
    status: String,
    reply: String,
): Notification.Builder {
    setPublicVersion(genericAlert(context).build())
    if (reply.isBlank()) return setContentTitle(title).setContentText(status)
    val text =
        if (reply.codePointCount(0, reply.length) > 160)
            reply.substring(0, reply.offsetByCodePoints(0, 159)) + "…"
        else reply
    return setContentTitle("$title · $status")
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
}
