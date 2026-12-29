package dev.qiyan.app

import android.content.Context
import android.content.SharedPreferences
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import org.json.JSONObject

@ConsistentCopyVisibility
data class PushConfig
private constructor(
    val projectId: String,
    val senderId: String,
    val appId: String,
    private val apiKey: String,
) {
    companion object {
        fun parse(value: JSONObject?): PushConfig? {
            if (value == null || value.length() != 4) return null
            val project = value.optString("projectId")
            val sender = value.optString("senderId")
            val app = value.optString("appId")
            val key = value.optString("apiKey")
            if (
                !Regex("[a-z][a-z0-9-]{4,29}").matches(project) ||
                    !Regex("[0-9]{1,20}").matches(sender) ||
                    !Regex("1:$sender:android:[a-fA-F0-9]{1,64}").matches(app) ||
                    !Regex("A[A-Za-z0-9_-]{38}").matches(key)
            )
                return null
            return PushConfig(project, sender, app, key)
        }
    }

    fun encode(): String =
        JSONObject()
            .put("projectId", projectId)
            .put("senderId", senderId)
            .put("appId", appId)
            .put("apiKey", apiKey)
            .toString()

    override fun toString() = "PushConfig(redacted)"

    fun sameApp(other: PushConfig) =
        other.projectId == projectId && other.senderId == senderId && other.appId == appId

    fun initialize(context: Context): FirebaseApp {
        val options =
            FirebaseOptions.Builder()
                .setApplicationId(appId)
                .setGcmSenderId(senderId)
                .setProjectId(projectId)
                .setApiKey(apiKey)
                .build()
        val current = runCatching { FirebaseApp.getInstance() }.getOrNull()
        if (current != null) {
            check(
                current.options.applicationId == appId &&
                    current.options.projectId == projectId &&
                    current.options.gcmSenderId == senderId
            )
            return current
        }
        return FirebaseApp.initializeApp(context.applicationContext, options)
    }
}

internal fun SharedPreferences.config(deviceId: String?): PushConfig? {
    if (deviceId == null || getString("device", null) != deviceId || !getBoolean("optIn", false))
        return null
    val json = getString("config", null) ?: return null
    return runCatching { PushConfig.parse(JSONObject(json)) }.getOrNull()
}
