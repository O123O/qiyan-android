package dev.qiyan.app

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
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
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.Protocol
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

// Android may repeat a DNS or multicast lookup whenever the HTTP pool goes idle,
// even with a healthy chat socket. Scope the peer to one pinned hostname and network.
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
    val scope = network()
    if (scope == null) return transport
    val local = SessionDns(host, transport.dns, scope, savedPeer, network)
    return transport.newBuilder().dns(local).eventListener(local).build()
}

internal val OkHttpClient.localPeerHint: String?
    get() = (dns as? SessionDns)?.hint

private const val IDLE_MS = 10 * 60_000L
private const val MAX_AGE_MS = 60 * 60_000L

internal class SessionDns(
    private val host: String,
    private val system: Dns,
    private val network: String,
    saved: String?,
    private val currentNetwork: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
) : EventListener(), Dns {
    private data class Peer(val address: InetAddress, val first: Long, val last: Long) {
        fun fresh(now: Long) = now - last in 0 until IDLE_MS && now - first in 0 until MAX_AGE_MS
    }

    private fun persistable(ip: InetAddress) =
        ip.address.size == 4 && (ip.isSiteLocalAddress || (host.endsWith(".local") && ip.isLoopbackAddress))

    // Retain the original scoped IPv6 address, including its interface, in memory only.
    private fun reusable(ip: InetAddress) = persistable(ip) ||
        (host.endsWith(".local") && (ip.isLinkLocalAddress || ip.address.size == 16))

    @Volatile var onInvalidated: (() -> Unit)? = null

    // The pairing owns this hint. Boot count and Android network handle identify its
    // Wi-Fi or VPN connection. Older, untimed hints expire on upgrade.
    @Volatile private var peer: Peer? =
        if (saved == null) null
        else runCatching {
            val parts = saved.split('/')
            require(parts.size == 4 && parts[0] == network)
            val ip = InetAddress.getByAddress(Base64.getUrlDecoder().decode(parts[3]))
            require(persistable(ip))
            Peer(ip, parts[1].toLong(), parts[2].toLong()).takeIf { it.fresh(clock()) }
        }.getOrNull()

    val hint: String?
        get() {
            val current = peer?.takeIf { it.fresh(clock()) } ?: return null
            if (!persistable(current.address)) return null
            return "$network/${current.first}/${current.last}/" +
                Base64.getUrlEncoder().withoutPadding().encodeToString(current.address.address)
        }

    // This listener belongs only to the direct, pinned HTTPS client. connectEnd
    // follows TLS verification for new HTTPS connections. Pooled requests and DNS
    // hits alone cannot renew an address.
    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        val url = call.request().url
        if (url.isHttps && url.host == host && protocol != null)
            inetSocketAddress.address?.let(::verified)
    }

    override fun connectFailed(
        call: Call,
        inetSocketAddress: InetSocketAddress,
        proxy: Proxy,
        protocol: Protocol?,
        ioe: IOException,
    ) {
        if (call.request().url.host == host) inetSocketAddress.address?.let(::failed)
    }

    @Synchronized
    internal fun verified(address: InetAddress) {
        val now = clock()
        if (!reusable(address) || network != currentNetwork()) return failed()
        val first = peer?.takeIf { it.address == address }?.first ?: now
        peer = Peer(address, first, now)
    }

    @Synchronized
    internal fun failed(address: InetAddress? = null) {
        val current = peer ?: return
        if (address != null && address != current.address) return
        peer = null
        onInvalidated?.invoke()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname == host) peer?.let {
            if (it.fresh(clock()) && network == currentNetwork()) return listOf(it.address)
            failed(it.address)
        }
        return system.lookup(hostname)
    }
}
