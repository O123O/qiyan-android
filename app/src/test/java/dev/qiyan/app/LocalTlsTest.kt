package dev.qiyan.app

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.util.Base64
import javax.net.ssl.*
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class LocalTlsTest {
    private val code = "x".repeat(43)

    private fun store(): KeyStore {
        val dir = java.nio.file.Files.createTempDirectory("qiyan-test").toFile()
        try {
            val file = File(dir, "server.p12")
            val tool = File(System.getProperty("java.home"), "bin/keytool")
            val command =
                listOf(
                    tool.path,
                    "-genkeypair",
                    "-alias",
                    "test",
                    "-keyalg",
                    "EC",
                    "-dname",
                    "CN=localhost",
                    "-ext",
                    "SAN=dns:localhost,dns:workstation.local",
                    "-keystore",
                    file.path,
                    "-storepass",
                    "fixture",
                    "-storetype",
                    "PKCS12",
                )
            assertEquals(0, ProcessBuilder(command).start().waitFor())
            return KeyStore.getInstance("PKCS12").apply {
                file.inputStream().use { load(it, "fixture".toCharArray()) }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun cert(keys: KeyStore) =
        Base64.getUrlEncoder().withoutPadding().encodeToString(keys.getCertificate("test").encoded)

    @Test
    fun earlyTlsResetIsNotACertificateFailure() {
        val reset = SSLHandshakeException("handshake aborted")
        reset.initCause(java.net.SocketException("Connection reset"))
        assertTrue(requireNotNull(privateTlsError(reset)).contains("allowed client addresses"))
        val mismatch = SSLHandshakeException("untrusted")
        mismatch.initCause(java.security.cert.CertificateException("changed"))
        assertTrue(requireNotNull(privateTlsError(mismatch)).contains("certificate"))
        assertEquals(privateTlsError(mismatch), privateTlsError(SSLPeerUnverifiedException("host")))
        assertNull(privateTlsError(java.net.UnknownHostException()))
    }

    @Test
    fun localTrustIsExplicitAndScoped() {
        val keys = store()
        val der = cert(keys)
        val url = "https://workstation.local:9443"
        val encoded = "qiyan-pair-v2|$url|$code|$der"
        assertEquals(der, invitation(encoded)?.certificate)
        assertNull(invitation(encoded.replace("v2", "v1")))
        assertNull(invitation(encoded.replace(url, "http://localhost")))
        assertNotNull(invitation(encoded.replace(url, "https://work.vpn.example")))
        assertNull(invitation(encoded.replace(der, "abcd")))
        assertNull(invitation(encoded + "|extra"))
        assertNull(invitation(encoded.replace(der, "a".repeat(5000))))
        assertNull(invitation("qiyan-pair-v2|$url|$code"))

        val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        km.init(keys, "fixture".toCharArray())
        val tls = SSLContext.getInstance("TLS").apply { init(km.keyManagers, null, null) }
        val base =
            OkHttpClient.Builder()
                .dns(
                    object : okhttp3.Dns {
                        override fun lookup(hostname: String) =
                            listOf(InetAddress.getByName("127.0.0.1"))
                    }
                )
                .retryOnConnectionFailure(false)
                .build()
        fun call(pin: String?, host: String): Int {
            val listener =
                tls.serverSocketFactory.createServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
            listener.soTimeout = 5000
            val server =
                thread(isDaemon = true) {
                    runCatching {
                        listener.accept().use {
                            it.soTimeout = 3000
                            it.getInputStream().bufferedReader().readLine()
                            it.getOutputStream()
                                .write(
                                    "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n"
                                        .toByteArray()
                                )
                        }
                    }
                }
            try {
                val request = Request.Builder().url("https://$host:${listener.localPort}/").build()
                return base.withCertificate(pin).newCall(request).execute().use { it.code }
            } finally {
                listener.close()
                server.join(5000)
            }
        }
        assertEquals(204, call(der, "localhost"))
        assertThrows(IOException::class.java) { call(der, "127.0.0.1") }
        assertThrows(IOException::class.java) { call(cert(store()), "localhost") }
        assertThrows(IOException::class.java) { call(null, "localhost") }
    }

    @Test
    fun pinnedLocalPreviewUsesVerifiedPeerAcrossIdleAndSameWifiReopen() {
        val keys = store()
        val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        km.init(keys, "fixture".toCharArray())
        val tls = SSLContext.getInstance("TLS").apply { init(km.keyManagers, null, null) }
        val loopback = InetAddress.getByName("127.0.0.1")
        val dns =
            object : okhttp3.Dns {
                var calls = 0

                override fun lookup(hostname: String): List<InetAddress> {
                    if (++calls > 1) throw java.net.UnknownHostException()
                    return listOf(loopback)
                }
            }
        val base = OkHttpClient.Builder().dns(dns).retryOnConnectionFailure(false).build()
        val pin = cert(keys)
        tls.serverSocketFactory.createServerSocket(0, 4, loopback).use { server ->
            val origin = "https://workstation.local:${server.localPort}"
            val request =
                Request.Builder().url("$origin/api/v1/conversations/worker:test/preview").build()
            val sizes = listOf(32, 64 * 1024, 128 * 1024, 70000)
            val sender =
                thread(isDaemon = true) {
                    for (size in sizes) {
                        server.accept().use { peer ->
                            peer.soTimeout = 5000
                            val input = peer.getInputStream().bufferedReader()
                            while (!input.readLine().isNullOrEmpty()) {}
                            val output = peer.getOutputStream()
                            // Force a fresh TCP/TLS connection for every file, like an expired pool
                            // entry.
                            output.write(
                                ("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: $size\r\n" +
                                        "X-QiYan-Kind: text\r\nX-QiYan-Truncated: 0\r\n\r\n")
                                    .toByteArray()
                            )
                            output.write(ByteArray(size) { 97 })
                            output.flush()
                        }
                    }
                }
            val session = base.sessionTransport(origin, pin) { "boot:wifiA" }
            assertNull(session.localPeerHint)
            for ((index, size) in sizes.withIndex()) {
                val transport =
                    if (index == sizes.lastIndex) {
                        base.sessionTransport(origin, pin, requireNotNull(session.localPeerHint)) {
                            "boot:wifiA"
                        }
                    } else session
                transport.newCall(request).execute().use {
                    val file = readPreview(it, false, true) as FileResult.Ready
                    assertEquals(size, file.bytes.size)
                }
            }
            sender.join(5000)
            assertEquals(1, dns.calls)
            assertThrows(java.net.UnknownHostException::class.java) {
                session.dns.lookup("other.local")
            }
            assertThrows(java.net.UnknownHostException::class.java) {
                base.sessionTransport(origin, pin).newCall(request).execute().close()
            }
            val hint = requireNotNull(session.localPeerHint)
            assertNull(base.sessionTransport(origin, pin, hint) { "boot:wifiB" }.localPeerHint)
            assertNull(base.sessionTransport(origin, pin, hint) { "reboot:wifiA" }.localPeerHint)
            assertNull(base.sessionTransport(origin, pin, hint).localPeerHint)
            assertNull(
                base.sessionTransport(origin, pin, "boot:wifiA/bad") { "boot:wifiA" }.localPeerHint
            )
            assertSame(base, base.sessionTransport(origin, null))
            assertSame(dns, base.sessionTransport("https://example.org", pin).dns)
            assertEquals(3, dns.calls)
        }
    }
}
