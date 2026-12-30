package dev.qiyan.app

import android.app.Service
import android.content.*
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import java.io.File
import kotlin.math.max
import kotlinx.coroutines.*

// Untrusted PDFs are parsed by a separate, isolated UID. Only a read-only file
// descriptor crosses into it. Only the requested page is rasterized.
class PdfService : Service() {
    private var renderer: PdfRenderer? = null
    private val binder =
        object : IPdfPages.Stub() {
            override fun openDocument(file: ParcelFileDescriptor): Int =
                synchronized(this@PdfService) {
                    renderer?.close()
                    renderer = null
                    val pdf =
                        try {
                            PdfRenderer(file)
                        } catch (e: Exception) {
                            file.close()
                            return 0
                        }
                    renderer = pdf
                    pdf.pageCount
                }

            override fun page(index: Int): Bitmap? =
                synchronized(this@PdfService) {
                    val pdf = renderer ?: return null
                    if (index !in 0 until pdf.pageCount) return null
                    pdf.openPage(index).use { page ->
                        val factor = 1920.0 / max(page.width, page.height).coerceAtLeast(1)
                        val bmp =
                            createBitmap(
                                (page.width * factor).toInt().coerceIn(1, 1920),
                                (page.height * factor).toInt().coerceIn(1, 1920),
                                Bitmap.Config.ARGB_8888,
                            )
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
        }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        synchronized(this) {
            renderer?.close()
            renderer = null
        }
        super.onDestroy()
    }
}

internal suspend fun Context.withPdf(content: FileResult.Ready, display: suspend (IPdfPages, Int) -> Unit) {
    val ready = CompletableDeferred<IPdfPages>()
    val connection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                ready.complete(IPdfPages.Stub.asInterface(service))
            }

            override fun onServiceDisconnected(name: ComponentName) {
                ready.completeExceptionally(IllegalStateException())
            }
        }
    check(bindService(Intent(this, PdfService::class.java), connection, Context.BIND_AUTO_CREATE))
    try {
        val pages = withTimeoutOrNull(8000) { ready.await() } ?: error("Viewer unavailable")
        val count =
            withContext(Dispatchers.IO) {
                val file = content.file ?: File.createTempFile("qiyan-pdf-", ".tmp", cacheDir)
                try {
                    if (content.file == null) file.writeBytes(content.bytes)
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
                        pages.openDocument(it)
                    }
                } finally {
                    if (content.file == null) file.delete()
                }
            }
        check(count > 0)
        display(pages, count)
    } finally {
        unbindService(connection)
    }
}
