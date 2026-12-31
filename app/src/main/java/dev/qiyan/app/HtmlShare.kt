package dev.qiyan.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.TimeUnit

private val lifetime = TimeUnit.MINUTES.toMillis(10)
private const val MAX_DOCUMENTS = 4

private fun Context.htmlCache() = File(cacheDir, "html-shares")

class HtmlProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val name = uri.lastPathSegment ?: throw FileNotFoundException()
        if (mode != "r" || '/' in name) throw FileNotFoundException()
        val created = File(requireNotNull(context).htmlCache(), name).lastModified()
        // Timers may be delayed by sleep. Reject new reads even before cleanup runs.
        if (System.currentTimeMillis() - created !in 0 until lifetime)
            throw FileNotFoundException()
        return super.openFile(uri, mode)
    }
}

private fun expire(file: File) {
    val age = System.currentTimeMillis() - file.lastModified()
    if (age !in 0 until lifetime) file.delete()
    else Handler(Looper.getMainLooper()).postDelayed({ file.delete() }, lifetime - age)
}

// Reschedule outstanding deletions after process death.
internal fun Context.cleanHtmlShares() {
    htmlCache().listFiles()?.forEach(::expire)
}

// Only the selected app receives a temporary read grant to one complete document.
// Keep server addresses, project paths and authorization headers out of the intent.
@Synchronized
internal fun Context.htmlIntent(bytes: ByteArray, downloaded: File? = null): Intent {
    val directory = htmlCache().apply { mkdirs() }
    val now = System.currentTimeMillis()
    directory.listFiles()?.sortedByDescending { it.lastModified() }?.forEachIndexed { i, old ->
        if (i >= MAX_DOCUMENTS - 1 || now - old.lastModified() !in 0 until lifetime)
            check(old.delete() || !old.exists())
    }
    val file = File.createTempFile("report-", ".html", directory)
    try {
        if (downloaded == null) file.writeBytes(bytes)
        else {
            check(downloaded.renameTo(file))
            check(file.setLastModified(now))
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.html", file)
        expire(file)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "text/html")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

internal fun Context.discardHtml(intent: Intent) {
    val name = intent.data?.lastPathSegment ?: return
    if (name.startsWith("report-") && '/' !in name) File(htmlCache(), name).delete()
}

internal fun htmlChooser(intent: Intent): Intent = Intent.createChooser(intent, "Open HTML with")

internal fun Context.openHtml(intent: Intent, choose: Boolean = false) {
    if (choose) {
        startActivity(htmlChooser(intent))
        return
    }
    // Resolve a hostless URI to avoid domain-specific link handlers.
    val browser =
        Intent(Intent.ACTION_VIEW, "https:".toUri())
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .resolveActivity(packageManager)
            ?.packageName
    if (browser != null) {
        val preferred = Intent(intent).setPackage(browser)
        if (preferred.resolveActivity(packageManager) != null) {
            startActivity(preferred)
            return
        }
    }
    startActivity(htmlChooser(intent))
}
