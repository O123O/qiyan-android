package dev.qiyan.app

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class LoginCancellationTest {
    @Test
    fun cancellationClosesOnlyTheStalledLoginAndRejectsLateErrors() = runBlocking {
        val http = OkHttpClient()
        val request = Request.Builder().url("http://localhost/").build()
        val replacement = http.newCall(request)
        for (error in listOf(IOException(), AccessDenied())) {
            val first = CompletableDeferred<okhttp3.Call>()
            val release = CountDownLatch(1)
            var stale = false
            val job = launch {
                try {
                    withLoginCalls(http) { calls ->
                        first.complete(calls.newCall(request))
                        release.await(5, TimeUnit.SECONDS)
                        throw error
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    ensureActive()
                    stale = true
                }
            }
            val call = first.await()
            job.cancel()
            release.countDown()
            job.join()
            assertTrue(call.isCanceled())
            assertFalse(replacement.isCanceled())
            assertFalse(stale)
        }
    }
}
