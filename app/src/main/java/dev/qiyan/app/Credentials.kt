package dev.qiyan.app

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.io.IOException
import java.security.*
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

data class Invitation(val origin: String, val code: String, val certificate: String? = null)

fun invitation(text: String): Invitation? {
    if (text.length > 4800) return null
    val p = text.trim().split('|', limit = 5)
    val pinned = p.size == 4 && p[0] == "qiyan-pair-v2"
    if (
        (!pinned && (p.size != 3 || p[0] != "qiyan-pair-v1")) ||
            p[1].length > 512 ||
            !p[2].matches(Regex("[a-zA-Z0-9_-]{43}"))
    )
        return null
    val origin = serverOrigin(p[1]) ?: return null
    if (
        origin != p[1] ||
            !(origin.startsWith("https://") ||
                Regex("""http://(127\.0\.0\.1|localhost|\[::1])(:\d+)?""").matches(origin))
    )
        return null
    if (!pinned) return Invitation(origin, p[2])
    if (!origin.startsWith("https://")) return null
    if (runCatching { localCertificate(p[3]) }.isFailure) return null
    return Invitation(origin, p[2], p[3])
}

class AccessDenied : IOException()

data class Identity(
    val origin: String,
    val id: String,
    val alias: String,
    val certificate: String? = null,
)

data class Grant(
    val token: String,
    val readOnly: Boolean,
    val pushAvailable: Boolean,
    val pushConfig: PushConfig?,
)

private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

private fun proof(alias: String, message: String): String {
    val key = keys().getKey(alias, null) as? PrivateKey ?: throw AccessDenied()
    return Signature.getInstance("SHA256withECDSA").run {
        initSign(key)
        update(message.toByteArray())
        encode(sign())
    }
}

// A login makes sequential challenge and access requests. Cancel just its
// current call, including when a stop races the handoff between the two.
internal suspend fun <T> withLoginCalls(http: Call.Factory, login: (Call.Factory) -> T): T =
    withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { result ->
            val active = AtomicReference<Call?>()
            result.invokeOnCancellation { active.get()?.cancel() }
            val calls = Call.Factory { request ->
                val call = http.newCall(request)
                active.set(call)
                result.context.ensureActive()
                call
            }
            result.resumeWith(runCatching { login(calls) })
        }
    }

private fun request(
    http: Call.Factory,
    origin: String,
    route: String,
    body: JSONObject,
): JSONObject {
    val req =
        Request.Builder()
            .url("$origin/api/device/$route")
            .header("X-QiYan-Device", "1")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
    return http.newCall(req).execute().use {
        if (it.code == 401) throw AccessDenied()
        if (!it.isSuccessful) throw IOException("Pairing endpoint unavailable")
        val source = it.body!!.source()
        if (source.request(8193)) throw IOException("Invalid device response")
        JSONObject(source.readUtf8())
    }
}

class Credentials(context: Context, route: String = context.hosts.active()) {
    private val prefs = context.prefs("connection", route)
    val legacy
        get() = prefs.contains("sealed")

    val origin
        get() = prefs.getString("origin", "").orEmpty()

    val readOnly
        get() = prefs.getBoolean("read", true)

    fun identity(): Identity? {
        val id = prefs.getString("device", null) ?: return null
        val alias = prefs.getString("alias", null) ?: return null
        return Identity(origin, id, alias, prefs.getString("certificate", null))
    }

    fun claim(http: OkHttpClient, invite: Invitation, alias: String): Pair<Identity, String> {
        val pub =
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
                initialize(
                    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build()
                )
                generateKeyPair().public.encoded
            }
        val fingerprint =
            MessageDigest.getInstance("SHA-256")
                .digest(pub)
                .take(6)
                .joinToString("") { "%02X".format(it) }
                .chunked(4)
                .joinToString(" · ")
        val body =
            JSONObject()
                .put("code", invite.code)
                .put("origin", invite.origin)
                .put("name", Build.MODEL.take(64).ifBlank { "Android" })
                .put("publicKey", encode(pub))
                .put("signature", proof(alias, "qiyan-link-v1\n${invite.origin}\n${invite.code}"))
        val id = request(http, invite.origin, "claim", body).getString("id")
        require(UUID.fromString(id).toString() == id)
        return Identity(invite.origin, id, alias, invite.certificate) to fingerprint
    }

    // Null means that the owner has not yet confirmed this phone in the Web UI.
    fun grant(http: Call.Factory, identity: Identity): Grant? {
        val (origin, id, alias) = identity
        val body = JSONObject().put("id", id)
        val result = request(http, origin, "challenge", body)
        if (result.optBoolean("pending")) return null
        val nonce = result.getString("nonce")
        require(nonce.matches(Regex("[A-Za-z0-9_-]{43}")))
        body
            .put("nonce", nonce)
            .put("signature", proof(alias, "qiyan-access-v1\n$origin\n$id\n$nonce"))
        val answer = request(http, origin, "access", body)
        val token = answer.getString("token")
        require(token.matches(Regex("qd_[A-Za-z0-9_-]{43}")))
        return Grant(
            token,
            answer.optString("access") != "control",
            answer.optBoolean("pushAvailable"),
            PushConfig.parse(answer.optJSONObject("pushConfig")),
        )
    }

    internal val peerHint
        get() = prefs.getString("wifiPeer", null)

    internal fun forgetPeer() {
        if (peerHint != null) prefs.edit { remove("wifiPeer") }
    }

    fun save(identity: Identity, grant: Grant, peer: String? = null) {
        prefs.edit {
            clear()
            putString("origin", identity.origin)
            putString("certificate", identity.certificate)
            putString("device", identity.id)
            putString("alias", identity.alias)
            putBoolean("read", grant.readOnly)
            putString("wifiPeer", peer)
        }
    }

    fun clear() {
        val linked = identity()
        val alias = linked?.alias
        val old = legacy
        prefs.edit { clear() }
        if (alias != null) delete(alias)
        if (linked != null) delete(linked.alertAlias())
        if (old) delete("connection")
    }

    fun delete(alias: String) {
        runCatching { keys().deleteEntry(alias) }
    }
}
