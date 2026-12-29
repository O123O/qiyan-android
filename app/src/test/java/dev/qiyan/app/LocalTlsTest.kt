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
                    "SAN=dns:localhost",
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
}
