package dev.qiyan.app

import java.net.InetAddress
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

// A server can close the socket before sending a certificate (e.g. an IP allowlist).
// Do not advise re-pairing unless the failure actually concerns the peer identity.
internal fun privateTlsError(failure: Throwable): String? {
    val causes = generateSequence(failure) { it.cause }.take(12).toList()
    return when {
        causes.any { it is CertificateException || it is SSLPeerUnverifiedException } ->
            "Could not verify this server. Check its hostname and certificate before pairing again."
        causes.any { it is SSLException } ->
            "Secure connection failed. Check the VPN and the server’s allowed client addresses."
        else -> null
    }
}

// The invitation carries a single public leaf, never a CA or a private key.
internal fun localCertificate(encoded: String): X509Certificate {
    require(encoded.length in 1..4096)
    val bytes = Base64.getUrlDecoder().decode(encoded)
    val leaf =
        CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream())
            as X509Certificate
    require(leaf.basicConstraints < 0 && leaf.encoded.contentEquals(bytes))
    leaf.checkValidity()
    return leaf
}

internal fun OkHttpClient.withCertificate(encoded: String?): OkHttpClient {
    if (encoded == null) return this
    val leaf = localCertificate(encoded)
    val store =
        KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("paired", leaf)
        }
    val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    factory.init(store)
    val delegate = factory.trustManagers.filterIsInstance<X509TrustManager>().single()
    val trust =
        object : X509TrustManager by delegate {
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                if (chain.firstOrNull() != leaf)
                    throw CertificateException("Server certificate changed")
                leaf.checkValidity()
                delegate.checkServerTrusted(chain, authType)
            }
        }
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    // OkHttp retains its standard hostname verification and redirect policy.
    return newBuilder()
        .proxy(java.net.Proxy.NO_PROXY)
        .sslSocketFactory(tls.socketFactory, trust)
        .build()
}

// Android may multicast another .local lookup whenever the HTTP pool goes idle,
// even with a healthy chat socket. Scope the peer to one pinned hostname.
// Only the resolver changes. TLS still checks the original name and certificate.
internal fun OkHttpClient.sessionTransport(
    origin: String,
    certificate: String?,
    savedPeer: String? = null,
    network: () -> String? = { null },
): OkHttpClient {
    if (certificate == null) return this
    val transport = withCertificate(certificate)
    val host = origin.toHttpUrl().host
    if (!host.endsWith(".local")) return transport
    val local = SessionDns(host, transport.dns, network(), savedPeer)
    return transport
        .newBuilder()
        .dns(local)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            // Only the TLS peer supplies the address. Never take it from headers.
            if (response.handshake != null && response.request.url.host == host)
                local.peer = chain.connection()?.route()?.socketAddress?.address
            response
        }
        .build()
}

// A new login can use the last verified IPv4 peer on the same Wi-Fi network.
// Do not persist scoped IPv6 addresses or any DNS information for public servers.
internal val OkHttpClient.localPeerHint: String?
    get() {
        val local = dns as? SessionDns ?: return null
        val network = local.network ?: return null
        val bytes = local.peer?.address?.takeIf { it.size == 4 } ?: return null
        return "$network/" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

private class SessionDns(
    private val host: String,
    private val system: Dns,
    val network: String?,
    saved: String?,
) : Dns {
    @Volatile
    var peer: InetAddress? =
        if (network != null && saved != null && saved.startsWith("$network/"))
            runCatching {
                val bytes = Base64.getUrlDecoder().decode(saved.substringAfter('/'))
                require(bytes.size == 4)
                InetAddress.getByAddress(bytes)
            }
                .getOrNull()
        else null

    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname == host)
            peer?.let {
                return listOf(it)
            }
        return system.lookup(hostname)
    }
}
