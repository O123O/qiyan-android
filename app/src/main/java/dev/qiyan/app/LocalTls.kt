package dev.qiyan.app

import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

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
