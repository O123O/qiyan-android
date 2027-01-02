package dev.qiyan.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun awaitText(text: String) {
        ui.waitUntil(15000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun socket(client: Client) =
        Client::class.java.getDeclaredField("socket").apply { isAccessible = true }
            .get(client) as WebSocket

    private fun tap(label: String) = ui.onNodeWithContentDescription(label).performClick()

    private var base = "http://127.0.0.1:18765"
    private val http = OkHttpClient()

    private fun admin(action: String, id: String? = null, access: String = "control"): JSONObject {
        val data =
            JSONObject()
                .put("action", action)
                .put("origin", base)
                .put("id", id)
                .put("access", access)
        val req =
            Request.Builder()
                .url(base + "/api/devices")
                .header("Authorization", "Bearer fixture-only")
                .header("X-QiYan-Device", "1")
                .post(data.toString().toRequestBody())
                .build()
        return http.newCall(req).execute().use {
            check(it.isSuccessful)
            JSONObject(it.body!!.string())
        }
    }

    private fun pair(access: String, name: String? = null): String {
        val invite = admin("start")
        ui.onNodeWithText("Enter pairing code").performClick()
        ui.onNodeWithTag("invitation")
            .performTextReplacement("qiyan-pair-v1|" + base + "|" + invite.getString("code"))
        // The keyboard can still be moving the form after the input is replaced.
        ui.onNodeWithText("Link phone")
            .performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        awaitText("Continue")
        ui.onNodeWithText("Continue").performClick()
        awaitText("Check the code")
        val pending = admin("list").getJSONObject("pending")
        val id = pending.getString("id")
        ui.onNodeWithTag("fingerprint")
            .assertTextEquals(pending.getString("fingerprint").chunked(4).joinToString(" · "))
        admin("approve", id, access)
        awaitText("Name this server")
        if (name != null) ui.onNodeWithTag("server-name").performTextReplacement(name)
        ui.onNodeWithText("Save").performClick()
        awaitText("mobile")
        return id
    }

    @Test
    fun pendingBrowserSend() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 37)
            inst.uiAutomation.grantRuntimePermission(ctx.packageName, LOCAL)
        pair("control")
        ui.onNodeWithText("mobile").performClick()
        awaitText("Trace")
        val id = java.util.UUID.randomUUID()
        val req =
            Request.Builder()
                .url("$base/api/input")
                .header("Cookie", "qiyan_web_token=fixture-only")
                .header("Content-Type", "application/json")
                .post(
                    """{"text":"delayed steer","target":"mobile","clientInputId":"$id"}""".toRequestBody()
                )
                .build()
        http.newCall(req).execute().use { assertTrue(it.isSuccessful) }
        awaitText("Waiting for Cursor")
        val client = ctx.hosts.current!!
        ui.runOnIdle {
            assertEquals(1, client.rows.count { it.body == "delayed steer" && it.state == "pending" })
            val worker = client.selected!!
            client.select(null)
            client.select(worker)
        }
        ui.waitUntil(8000) { !client.showingCache && client.rows.any { it.state == "pending" } }
        ui.onNodeWithText("Waiting for Cursor").assertIsDisplayed()
        awaitText("All done. delayed steer")
        ui.onNodeWithText("Waiting for Cursor").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(1, client.rows.count { it.body == "delayed steer" && it.state == "complete" })
            client.disconnect()
        }
        awaitText("Link to QiYan")
    }

    @Test
    fun richMessages() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 37)
            inst.uiAutomation.grantRuntimePermission(context.packageName, LOCAL)
        pair("control")
        ui.onNodeWithText("mobile").performClick()
        awaitText("Trace")
        val msg =
            "Energy \$E=mc^2\$ and \\(x_1\\)\n\n\$\$\\frac{a+b}{c} = " +
                "x_1 + ".repeat(10) +
                "x_2\$\$\n\n| Experiment | Measured duration | Expected duration |\n|---|---|---|\n| **A** \$x_1\$ | 42 | 43 |\n\n```kotlin\nval answer = \"a very long line in a code block that scrolls sideways\"\n```"
        val raw = "All done. " + msg
        val client = context.hosts.current!!
        ui.runOnIdle { client.editDraft(client.selected!!, msg) }
        tap("Send")
        ui.waitUntil(12000) { client.rows.any { it.body == raw } }
        ui.waitUntil(12000) {
            ui.onAllNodesWithTag("inline-formula").fetchSemanticsNodes().size == 2
        }
        ui.onNodeWithTag("display-formula").assertExists()
        for (tag in listOf("equation-scroll", "table-scroll", "code-scroll")) {
            val node = ui.onNodeWithTag(tag)
            val range =
                node
                    .fetchSemanticsNode()
                    .config[
                        androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange]
            assertTrue("Overflows " + tag, range.maxValue() > 0f)
            node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) {
                it(90f, 0f)
            }
            ui.waitUntil(3000) { range.value() > 0f }
        }
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        ui.onAllNodesWithContentDescription("Copy message")
            .onFirst()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.waitUntil(4000) { clipboard.primaryClip?.getItemAt(0)?.text?.toString() == raw }
        val before =
            ui.onAllNodesWithContentDescription("Show message source")
                .onFirst()
                .fetchSemanticsNode()
                .boundsInRoot
                .top
        ui.onAllNodesWithContentDescription("Show message source")
            .onFirst()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.onNodeWithTag("message-source").assertTextEquals(raw)
        assertEquals(
            before,
            ui.onNodeWithContentDescription("Show rendered message")
                .fetchSemanticsNode()
                .boundsInRoot
                .top,
            3f,
        )
        val window = ui.activity.window
        ui.runOnIdle {
            val v = window.decorView.findViewWithTag<android.widget.TextView>("message-source")
            assertTrue(v.isTextSelectable)
            val start = raw.indexOf("E=mc")
            android.text.Selection.setSelection(v.text as android.text.Spannable, start, start + 6)
            assertTrue(v.onTextContextMenuItem(android.R.id.copy))
        }
        ui.waitUntil(4000) { clipboard.primaryClip?.getItemAt(0)?.text?.toString() == "E=mc^2" }
        ui.onNodeWithContentDescription("Show rendered message")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.onNodeWithTag("table-scroll").assertExists()
        assertEquals(
            before,
            ui.onAllNodesWithContentDescription("Show message source")
                .onFirst()
                .fetchSemanticsNode()
                .boundsInRoot
                .top,
            3f,
        )
        ui.runOnIdle { client.disconnect() }
        awaitText("Link to QiYan")
    }

    private fun tapLink(label: String, hold: Boolean = false) {
        ui.waitForIdle()
        val inst = InstrumentationRegistry.getInstrumentation()
        val root = ui.activity.window.decorView
        var point: FloatArray? = null
        fun locate(view: android.view.View) {
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) locate(view.getChildAt(i))
            }
            if (view !is MessageText || !view.isShown) return
            val text = view.text as? android.text.Spanned ?: return
            if (!text.startsWith("All done.")) return
            for (link in
                text.getSpans(0, text.length, android.text.style.ClickableSpan::class.java)) {
                val start = text.getSpanStart(link)
                val end = text.getSpanEnd(link)
                if (text.subSequence(start, end).toString() != label) continue
                val xy = IntArray(2)
                view.getLocationOnScreen(xy)
                val layout = view.layout
                val mid = (start + end) / 2
                val line = layout.getLineForOffset(mid)
                val inset = if (end - start == 1) view.paint.measureText(label) / 4f else 0f
                val x = xy[0] + view.totalPaddingLeft + layout.getPrimaryHorizontal(mid) + inset
                val y =
                    xy[1] +
                        view.totalPaddingTop +
                        (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
                point = floatArrayOf(x, y)
            }
        }
        // The keyboard and incoming reply can still move the target after Compose is idle.
        var since = 0L
        ui.waitUntil(7000) {
            val previous = point
            point = null
            ui.runOnIdle { if (root.hasWindowFocus()) locate(root) }
            val now = android.os.SystemClock.uptimeMillis()
            if (!previous.contentEquals(point)) since = now
            point != null && now - since >= 320
        }
        val (x, y) = requireNotNull(point)
        val down = android.os.SystemClock.uptimeMillis()
        for (action in
            listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event =
                android.view.MotionEvent.obtain(
                    down,
                    android.os.SystemClock.uptimeMillis(),
                    action,
                    x,
                    y,
                    0,
                )
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            inst.sendPointerSync(event)
            event.recycle()
            if (hold && action == android.view.MotionEvent.ACTION_DOWN)
                android.os.SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout() + 180L)
        }
    }

    @Test
    fun pasteImage() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 29)
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 37)
            inst.uiAutomation.grantRuntimePermission(context.packageName, LOCAL)
        pair("control")
        ui.onNodeWithText("mobile").performClick()
        awaitText("Trace")
        val resolver = context.contentResolver
        val uri =
            requireNotNull(
                resolver.insert(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    android.content.ContentValues().apply {
                        put(
                            android.provider.MediaStore.Images.Media.DISPLAY_NAME,
                            "qiyan-paste-fixture.png",
                        )
                        put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                    },
                )
            )
        try {
            requireNotNull(resolver.openOutputStream(uri)).use {
                android.graphics.Bitmap.createBitmap(
                        96,
                        48,
                        android.graphics.Bitmap.Config.ARGB_8888,
                    )
                    .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            val clip = context.getSystemService(android.content.ClipboardManager::class.java)
            val field = ui.onNodeWithTag("composer")
            field.performClick()
            field.performTextInput("Describe this")
            fun paste() {
                ui.runOnIdle {
                    clip.setPrimaryClip(android.content.ClipData.newUri(resolver, "image", uri))
                }
                field.performSemanticsAction(
                    androidx.compose.ui.semantics.SemanticsActions.PasteText
                )
                ui.waitUntil(5000) {
                    ui.onAllNodesWithContentDescription("Pasted image 1")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
            }
            paste()
            field.assertTextEquals("Describe this")
            val client = context.hosts.current!!
            val revision = ui.runOnIdle { client.editor!!.revision }
            field.performTextReplacement("different")
            field.performTextReplacement("Describe this")
            ui.runOnIdle {
                val editor = client.editor!!
                editor.acknowledge(revision, emptyList())
                assertEquals("Describe this", editor.text)
                assertNull(editor.images.single().uploaded)
            }
            tap("Remove image 1")
            ui.onNodeWithContentDescription("Pasted image 1").assertDoesNotExist()
            paste()
            resolver.delete(uri, null, null)
            tap("Send")
            ui.waitUntil(12000) {
                client.rows.any {
                    it.body.startsWith("All done. Describe this") &&
                        it.body.endsWith("-pasted-image.png")
                }
            }
            ui.onNodeWithContentDescription("Pasted image 1").assertDoesNotExist()
            ui.runOnIdle {
                assertTrue(client.draft.isEmpty())
                client.disconnect()
            }
            awaitText("Link to QiYan")
        } finally {
            runCatching { resolver.delete(uri, null, null) }
        }
    }

    private fun showsText(node: android.view.accessibility.AccessibilityNodeInfo, marker: String): Boolean {
        // Chromium exposes virtual descendants which a text search can miss.
        if (node.text?.toString() == marker) return true
        return (0 until node.childCount).any { node.getChild(it)?.let { child -> showsText(child, marker) } == true }
    }

    @Test
    fun largeHtmlInChrome() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("chrome") == "1")
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val automation = inst.uiAutomation
        val dir = context.downloadCache().apply { mkdirs() }
        val file = java.io.File.createTempFile("browser-test-", ".tmp", dir)
        val marker = "Report loaded " + System.nanoTime()
        file.bufferedWriter().use { out ->
            out.write("<!doctype html><meta charset=utf-8><title>Test report</title><!--")
            val block = "x".repeat(64 * 1024)
            repeat(240) { out.write(block) }
            out.write("--><h1>$marker</h1>")
        }
        val intent = context.htmlIntent(byteArrayOf(), file)
        try {
            val activity = ui.activity
            ui.runOnIdle { activity.openHtml(intent) }
            ui.waitUntil(20000) {
                val root = automation.rootInActiveWindow
                root?.packageName == "com.android.chrome" && showsText(root, marker)
            }
        } finally {
            automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            context.discardHtml(intent)
        }
    }

    @Test
    fun filePreviews() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 37)
            inst.uiAutomation.grantRuntimePermission(context.packageName, LOCAL)
        pair("control")
        ui.onNodeWithText("mobile").performClick()
        awaitText("Trace")
        val screen = ui.activity.screen
        fun open(path: String, disconnectBeforePreview: Boolean = false) {
            tap("Preview file")
            ui.onNodeWithTag("file-path").performTextReplacement(path)
            if (disconnectBeforePreview) ui.runOnIdle { screen.stop() }
            ui.onNodeWithText("Preview")
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        ui.onNodeWithTag("composer").performTextInput("Read Notes.md or [the guide](Notes.md)")
        tap("Send")
        tapLink("Notes.md", hold = true)
        awaitText("Download")
        ui.onNodeWithText("Open").performClick()
        awaitText("Show source")
        tap("Close preview")
        tapLink("the guide")
        awaitText("Show source")
        ui.onNodeWithText("Show source").performClick()
        awaitText("# Release notes\nA project preview.")
        tap("Close preview")
        open("report.pdf")
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            awaitText("Page 1 of 2")
            ui.waitUntil(8000) {
                ui.onAllNodesWithContentDescription("PDF page 1").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("Next").performClick()
            awaitText("Page 2 of 2")
            ui.waitUntil(8000) {
                ui.onAllNodesWithContentDescription("PDF page 2").fetchSemanticsNodes().isNotEmpty()
            }
        }
        tap("Close preview")
        val msg =
            "[Docs](https://example.org/help) and https://example.org/bare\n![Brand](logo.png)"
        ui.onNodeWithTag("composer").performTextInput(msg)
        tap("Send")
        ui.waitUntil(15000) {
            ui.onAllNodesWithContentDescription("Image logo.png").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithContentDescription("Image logo.png")
            .onFirst()
            .performScrollTo()
            .performTouchInput { longClick() }
        awaitText("Download")
        ui.onNodeWithText("Open").performClick()
        awaitText("Save a copy")
        ui.onNodeWithContentDescription("logo.png").assertIsDisplayed()
        tap("Close preview")
        tapLink("Brand")
        awaitText("Save a copy")
        ui.onNodeWithContentDescription("logo.png").assertIsDisplayed()
        tap("Close preview")
        tapLink("Docs")
        awaitText("Open in browser?")
        awaitText("https://example.org/help")
        ui.onNodeWithText("Cancel").performClick()
        tapLink("https://example.org/bare")
        awaitText("Open in browser?")
        awaitText("https://example.org/bare")
        ui.onNodeWithText("Cancel").performClick()
        val client = context.hosts.current!!
        fun previewUpload(name: String, content: String) {
            val file = java.io.File(context.cacheDir, name).apply { writeText(content) }
            try {
                ui.runOnIdle {
                    client.upload(client.selected!!, android.net.Uri.fromFile(file), name)
                }
                ui.waitUntil(10000) { client.draft.endsWith(name) }
                val path = ui.runOnIdle { client.draft }
                tap("Send")
                ui.waitUntil(12000) { client.rows.any { it.body == "All done. $path" } }
                tapLink(path)
            } finally {
                file.delete()
            }
        }
        val markdownReport = buildString {
            repeat(23) { index ->
                append("# Section $index\n\n| Name | Count | Status |\n|---|---|---|\n")
                repeat(10) { append("| Example $index | $it | **OK** |\n") }
                append("\n")
            }
        }
        previewUpload("report.md", markdownReport)
        awaitText("Show source")
        awaitText("Example 0")
        ui.onAllNodesWithTag("table-scroll").onFirst().assertIsDisplayed()
        ui.onNodeWithTag("markdown-preview").performScrollToIndex(45)
        awaitText("Example 22")
        ui.onNodeWithText("Show source").performClick()
        awaitText(markdownReport)
        ui.onNodeWithText("Render Markdown").performClick()
        awaitText("Example 0")
        tap("Close preview")
        val html = "<h1>QiYan browser fixture</h1>"
        previewUpload("example.HTML", html)
        awaitText("Open HTML in browser?")
        ui.onNodeWithText("Copy path").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Open with…").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("View source").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithTag("file-code").fetchSemanticsNodes().isNotEmpty() }
        tap("Close preview")
        val handoff = context.htmlIntent(html.toByteArray())
        assertEquals(android.content.Intent.ACTION_VIEW, handoff.action)
        assertEquals(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION, handoff.flags)
        assertEquals("text/html", handoff.type)
        assertEquals("content", handoff.data?.scheme)
        assertEquals(context.packageName + ".html", handoff.data?.authority)
        assertNull(handoff.extras)
        val chooser = htmlChooser(handoff)
        assertEquals(android.content.Intent.ACTION_CHOOSER, chooser.action)
        assertEquals(handoff.data, chooser.clipData?.getItemAt(0)?.uri)
        assertTrue(chooser.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, chooser.flags and android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertFalse(handoff.dataString!!.contains("example.HTML"))
        assertEquals(html, context.contentResolver.openInputStream(handoff.data!!)!!.bufferedReader().use { it.readText() })
        val cached = java.io.File(context.cacheDir, "html-shares/" + handoff.data!!.lastPathSegment)
        assertTrue(cached.setLastModified(1))
        assertThrows(java.io.FileNotFoundException::class.java) {
            context.contentResolver.openInputStream(handoff.data!!)?.close()
        }
        repeat(5) { context.htmlIntent(html.toByteArray()) }
        assertFalse(cached.exists())
        assertTrue(cached.parentFile!!.listFiles()!!.size <= 4)
        // Launch external apps only on a disposable emulator configured for this test.
        val chrome = InstrumentationRegistry.getArguments().getString("chrome") == "1"
        if (chrome || InstrumentationRegistry.getArguments().getString("htmlViewer") == "1") {
            open("big-report.htm")
            awaitText("Open HTML in browser?")
            if (chrome) ui.onNodeWithText("Open browser").performClick()
            else ui.onNodeWithText("Open with…").performScrollTo().performClick()
            val automation = inst.uiAutomation
            // Android's viewer does not consistently expose WebView body text
            // through accessibility. Verify the complete file it opened instead.
            val share = cached.parentFile!!
            fun opened(node: android.view.accessibility.AccessibilityNodeInfo): Boolean {
                val title = node.text?.toString()
                if (title != null && title.startsWith("report-") && title.endsWith(".html") &&
                    java.io.File(share, title).length() > MEMORY_LIMIT) return true
                return (0 until node.childCount).any { node.getChild(it)?.let(::opened) == true }
            }
            ui.waitUntil(15000) {
                val window = automation.rootInActiveWindow
                if (chrome)
                    window?.packageName == "com.android.chrome" && showsText(window, "QiYan browser fixture")
                else if (window?.packageName?.toString() == "com.android.htmlviewer")
                    opened(window)
                else {
                    var choice = window?.findAccessibilityNodeInfosByText("HTML Viewer")?.firstOrNull()
                    while (choice != null && !choice.isClickable) choice = choice.parent
                    choice?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                    false
                }
            }
            val report = share.listFiles()!!.single { it.length() > MEMORY_LIMIT }
            java.io.RandomAccessFile(report, "r").use {
                assertEquals(5L * 1024 * 1024 + 7 + html.length, it.length())
                it.seek(it.length() - html.length)
                assertEquals(html, it.readLine())
            }
            automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            awaitText("Trace")
            ui.waitUntil(8000) { client.online }
        }
        val code = "val total = 42"
        previewUpload("sample.kt", code)
        ui.waitUntil(10000) { ui.onAllNodesWithTag("file-code").fetchSemanticsNodes().isNotEmpty() }
        val styled = highlightedSource(code, false)
        assertEquals(
            2,
            styled
                .getSpans(0, code.length, android.text.style.ForegroundColorSpan::class.java)
                .size,
        )
        tap("Close preview")
        previewUpload("notes.txt", "A plain text preview")
        awaitText("A plain text preview")
        tap("Close preview")
        // Cross both the renderer chunk boundary and the server preview limit.
        val large =
            "# Large document\n\n" + "Preview content with a full line of plain text. ".repeat(3200)
        previewUpload("large.md", large)
        awaitText("Show source")
        awaitText("Partial preview · beginning of file only")
        ui.onNodeWithText("Show source").performClick()
        awaitText(large.take(128 * 1024))
        tap("Close preview")
        assertTrue(client.previewStream)
        val transfers = context.downloadCache()
        open("big-report.pdf", disconnectBeforePreview = true)
        awaitText("Waiting for connection…")
        ui.runOnIdle { screen.start() }
        awaitText("Page 1 of 2")
        assertTrue(transfers.listFiles().orEmpty().any { it.length() > MEMORY_LIMIT })
        ui.onNodeWithText("Next").performClick()
        awaitText("Page 2 of 2")
        tap("Close preview")
        ui.waitUntil(4000) { transfers.listFiles().isNullOrEmpty() }
        open("big-archive.zip")
        awaitText("Save a copy")
        assertEquals(5L * 1024 * 1024, transfers.listFiles()!!.single().length())
        tap("Close preview")
        ui.waitUntil(4000) { transfers.listFiles().isNullOrEmpty() }
        open("big-notes.txt")
        awaitText("Save full file")
        assertTrue(transfers.listFiles().isNullOrEmpty())
        fun checkLargeSave(action: String) {
            if (android.os.Build.VERSION.SDK_INT < 29) return
            val resolver = context.contentResolver
            val uri = resolver.insert(
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "qiyan-${java.util.UUID.randomUUID()}.txt")
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                },
            )!!
            resolver.openOutputStream(uri, "wt")!!.close()
            val filter = android.content.IntentFilter(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
                addDataType("*/*")
                addCategory(android.content.Intent.CATEGORY_OPENABLE)
            }
            val answer = android.app.Instrumentation.ActivityResult(
                android.app.Activity.RESULT_OK, android.content.Intent().setData(uri),
            )
            val monitor = inst.addMonitor(filter, answer, true)
            try {
                ui.onNodeWithText(action).performClick()
                ui.waitUntil(10000) {
                    resolver.openFileDescriptor(uri, "r")?.use { it.statSize } == 5L * 1024 * 1024 + 3
                }
                resolver.openInputStream(uri)!!.use {
                    assertEquals(5L * 1024 * 1024, it.skip(5L * 1024 * 1024))
                    assertEquals("end", it.bufferedReader().readText())
                }
                assertTrue(transfers.listFiles().isNullOrEmpty())
            } finally {
                inst.removeMonitor(monitor)
                resolver.delete(uri, null, null)
            }
        }
        checkLargeSave("Save full file")
        tap("Close preview")
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            ui.onNodeWithTag("composer").performTextInput("[Large notes](big-notes.txt)")
            tap("Send")
            tapLink("Large notes", hold = true)
            awaitText("Download")
            ui.onNodeWithText("Save full file").assertDoesNotExist()
            checkLargeSave("Download")
            ui.onNodeWithText("Download").assertDoesNotExist()
            tap("Preview file")
            ui.onNodeWithTag("file-path").performTextReplacement("big-notes.txt")
            checkLargeSave("Download")
            ui.onNodeWithTag("file-path").assertDoesNotExist()
        }
        open("missing.txt")
        awaitText("Retry")
        tap("Close preview")

        // Check clipboard targets after previewing uploads. SystemUI's clipboard
        // overlay can cover the next uploaded file's path near the bottom edge.
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        fun copy(label: String, expected: String) {
            awaitText(label)
            ui.onNodeWithText(label).performClick()
            ui.waitUntil(4000) { clipboard.primaryClip?.getItemAt(0)?.text?.toString() == expected }
            ui.waitForIdle()
        }
        ui.onNodeWithTag("composer").performTextInput(
            "Links\n[Guide](docs/file%20name.md)[B](https://example.org/site?q=1#section)\nhttps://example.org/path"
        )
        tap("Send")
        tapLink("B", hold = true)
        copy("Copy address", "https://example.org/site?q=1#section")
        // Let Android's floating clipboard preview leave the touch region.
        if (android.os.Build.VERSION.SDK_INT >= 33) android.os.SystemClock.sleep(6500)
        tapLink("Guide", hold = true)
        copy("Copy path", "docs/file name.md")
        if (android.os.Build.VERSION.SDK_INT >= 33) android.os.SystemClock.sleep(6500)
        tapLink("https://example.org/path")
        copy("Copy address", "https://example.org/path")
        ui.runOnIdle { context.hosts.current!!.disconnect() }
        awaitText("Link to QiYan")
    }

    @Test
    fun recentChats() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 37)
            inst.uiAutomation.grantRuntimePermission(ctx.packageName, LOCAL)
        pair("control")
        val app = ctx.hosts
        val client = app.current!!
        ui.onNodeWithText("mobile").performClick()
        ui.waitUntil(8000) { client.rows.size == 6 }
        val initial = ui.runOnIdle { client.rows }
        assertTrue(initial.all { it.revision.isNotBlank() })
        ui.runOnIdle {
            val worker = client.selected!!
            client.select(null)
            assertFalse(client.streaming)
            client.select(worker)
            assertTrue(client.showingCache)
            assertEquals(initial, client.rows)
        }
        ui.waitUntil(8000) { client.online && !client.showingCache && !client.loading }
        ui.runOnIdle {
            assertSame(initial.first(), client.rows.first())
            val worker = client.selected!!
            client.select(null)
            @Suppress("DEPRECATION")
            app.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            client.select(worker)
            assertFalse(client.showingCache)
            assertTrue(client.rows.isEmpty())
        }
        ui.waitUntil(8000) { client.rows.isNotEmpty() }
        ui.runOnIdle {
            val worker = client.selected!!
            client.select(null)
            client.disconnect()
            assertTrue(app.recent.take(client.route, worker).isEmpty())
        }
        awaitText("Link to QiYan")
    }

    @Test
    fun blockedSendExplainsWhyAndNeverQueuesTheDraft() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 33)
            inst.uiAutomation.grantRuntimePermission(ctx.packageName, POST)
        if (android.os.Build.VERSION.SDK_INT >= 37)
            inst.uiAutomation.grantRuntimePermission(ctx.packageName, LOCAL)
        pair("control")
        val client = ctx.hosts.current!!
        val screen = ui.activity.screen
        ui.onNodeWithText("mobile").performClick()
        awaitText("Trace")
        tap("Send")
        ui.onNodeWithText("Type a message or attach an image.").assertIsDisplayed()
        val draft = "Send only after a second tap " + java.util.UUID.randomUUID()
        ui.onNodeWithTag("composer").performTextInput(draft)
        ui.onNodeWithText("Type a message or attach an image.").assertDoesNotExist()
        val pending = PastedImage(java.io.File(ctx.cacheDir, "pending-fixture"), null)
        ui.runOnIdle { client.editor!!.images.add(pending) }
        tap("Send")
        ui.onNodeWithText("Wait for the images to finish loading.").assertIsDisplayed()
        ui.runOnIdle {
            assertNull(client.editor!!.submission)
            client.editor!!.remove(pending)
        }
        ui.onNodeWithText("Wait for the images to finish loading.").assertDoesNotExist()
        // Invoke the rendered action in the same frame as a disconnect.
        val send = ui.onNodeWithContentDescription("Send").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!
        ui.runOnIdle {
            screen.stop()
            send()
        }
        ui.onNodeWithText("Offline. Check your connection or VPN.").assertIsDisplayed()
        ui.runOnIdle { screen.start() }
        ui.waitUntil(8000) { client.online && !client.loading }
        // Drop the live socket with a longer backoff than the test timeout. Only
        // the Reconnect button can now restore the connection within the deadline.
        ui.runOnIdle {
            val retries = client.hosts.retries.getValue(client.route)
            repeat(5) { retries.failed(android.os.SystemClock.elapsedRealtime()) }
            socket(client).cancel()
        }
        ui.waitUntil(5000) { !client.online }
        ui.runOnIdle {
            screen.stop()
            screen.start()
            assertTrue(client.hosts.retries.getValue(client.route).pending)
            assertFalse(client.retryPaused)
            val chat = client.selected!!
            assertFalse(ctx.hosts.viewing(client.route, chat.key))
            ctx.prefs("cloud", client.route).edit().putBoolean("optIn", true).apply()
            postCloudAlert(
                ctx.hosts, client.route, Credentials(ctx, client.route).identity()!!, null,
                java.util.UUID.randomUUID().toString(),
                Preview(chat.key, "turn-finished", "Offline reply", chat.mapping),
            )
        }
        val manager = ctx.getSystemService(android.app.NotificationManager::class.java)
        ui.waitUntil(5000) {
            manager.activeNotifications.any {
                it.id == CLOUD_ID && it.tag == "${client.route}/worker:mobile"
            }
        }
        tap("Send")
        ui.onNodeWithText("Offline. Check your connection or VPN.").assertIsDisplayed()
        ui.onNodeWithText("Reconnect").assertIsDisplayed().performClick()
        ui.runOnIdle {
            assertEquals(draft, client.draft)
            assertNull(client.editor!!.submission)
            assertFalse(client.sending)
        }
        ui.waitUntil(8000) { client.online && !client.loading }
        ui.onNodeWithText("Reconnect").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(draft, client.draft)
            assertNull(client.editor!!.submission)
            assertFalse(client.rows.any { it.body.contains(draft) })
        }
        tap("Send")
        ui.waitUntil(8000) { client.rows.any { it.body == "All done. " + draft } }
        ui.runOnIdle { client.disconnect() }
        awaitText("Link to QiYan")
    }

    @Test
    fun backgroundLifetime() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 33)
            inst.uiAutomation.grantRuntimePermission(ctx.packageName, POST)
        if (android.os.Build.VERSION.SDK_INT >= 37)
            inst.uiAutomation.grantRuntimePermission(ctx.packageName, LOCAL)
        pair("control")
        val app = ctx.hosts
        val client = app.current!!
        ui.onNodeWithText("mobile").performClick()
        awaitText("Trace")
        ui.onNodeWithTag("composer").performTextInput("Keep my draft")
        ui.waitUntil(8000) { client.rows.size == HISTORY_PAGE && !client.loading }
        assertTrue(client.streaming)
        val screen = ui.activity.screen
        ui.runOnIdle {
            val chat = client.selected!!
            screen.document = PendingDocument(client.route, chat.key, chat.mapping)
        }
        val scenario = ui.activityRule.scenario
        val stopped = androidx.lifecycle.Lifecycle.State.CREATED
        val resumed = androidx.lifecycle.Lifecycle.State.RESUMED
        scenario.moveToState(stopped)
        assertTrue("Keep the connected socket for a quick return", client.online)
        assertFalse("A hidden activity must stop streaming immediately", client.streaming)
        scenario.moveToState(resumed)
        assertTrue(client.online)
        ui.waitUntil(8000) { client.activeSubscription != null && !client.loading && client.history }
        scenario.moveToState(stopped)
        ui.waitUntil(20000) { !client.online }
        scenario.moveToState(resumed)
        ui.waitUntil(8000) { client.activeSubscription != null && !client.loading && client.history }
        ui.runOnIdle { client.older() }
        ui.waitUntil(8000) { client.rows.size > HISTORY_PAGE && !client.loading }
        val first = ui.runOnIdle { client.rows.first() }
        val subscription = ui.runOnIdle { requireNotNull(client.activeSubscription) }
        scenario.moveToState(stopped)
        assertFalse("Disconnect to preserve the server's history cursor", client.online)
        val paused = client.link
        scenario.moveToState(resumed)
        assertEquals(Link.Resuming, paused)
        ui.waitUntil(8000) { client.activeSubscription != null && !client.loading }
        assertEquals(subscription, ui.runOnIdle { client.activeSubscription })
        assertEquals(first, ui.runOnIdle { client.rows.first() })
        awaitText("Keep my draft")
        awaitText("Trace")
        ui.runOnIdle {
            val target = screen.document!!
            val content = android.net.Uri.parse("content://fixture/test")
            screen.documentResult(content)
            assertEquals(content, screen.document?.uri)
            screen.document = target
            screen.documentResult(android.net.Uri.parse("file:///test"))
            assertNull(screen.document)
            screen.document = target.copy(mapping = "obsolete-mapping")
            screen.documentResult(content)
            assertNull(screen.document)
            var posted = 0
            val last = client.alerts.live(client) { posted++ }
            client.alerts.live(client, last) { posted++ }
            assertEquals(1, posted)
            app.watch(true)
        }
        ui.waitUntil(5000) { app.monitor != null }
        scenario.moveToState(stopped)
        assertTrue("Monitor should still be online", client.online)
        inst.runOnMainSync {
            val chat = client.selected!!
            app.lock(true)
            val intent = android.content.Intent().putExtra("server", client.route)
                .putExtra("conversation", chat.key).putExtra("mapping", "old-worker")
            screen.open(intent, gated = true)
            assertSame(chat, client.selected)
            assertNull(client.error)
            // Model the successful authentication callback after a reassignment.
            screen.start()
            assertNull(client.selected)
            assertNotNull(client.error)
            screen.stop()
            app.lock(false)
            client.select(chat)
        }
        assertFalse("Monitoring must not stream a hidden chat", client.streaming)
        inst.runOnMainSync { app.watch(false) }
        inst.waitForIdleSync()
        assertFalse("Stop monitoring should release the last socket", client.online)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            // Start behind the unlock screen without launching a biometric prompt.
            scenario.moveToState(resumed)
            ui.waitUntil(8000) { client.streaming }
            ui.runOnIdle { app.lock(true) }
            scenario.moveToState(stopped)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            inst.runOnMainSync {
                assertFalse(app.needsConnection)
                assertFalse(client.streaming)
                assertFalse(client.online)
                assertEquals(Link.Resuming, client.link)
                // Model successful authentication. No server messages can
                // arrive on the main thread until this callback returns.
                screen.start()
                assertFalse(client.online)
                assertEquals(Link.Resuming, client.link)
                assertTrue(client.sendBlockReason!!.contains("Restoring"))
                app.lock(false)
            }
            scenario.moveToState(stopped)
        }
        scenario.moveToState(resumed)
        ui.waitUntil(8000) { client.online }
        awaitText("Keep my draft")
        ui.runOnIdle {
            assertTrue(client.streaming)
            val chat = client.selected!!
            client.openFromNotification(chat.key, "obsolete-mapping")
            assertNull(client.selected)
            assertNotNull(client.error)
            client.disconnect()
        }
        awaitText("Link to QiYan")
    }

    @Test
    fun pushRegistrationCannotConfirmAnOfflineDeliveryChange() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 37)
            inst.uiAutomation.grantRuntimePermission(ctx.packageName, LOCAL)
        val id = pair("control")
        val client = ctx.hosts.current!!
        val screen = ui.activity.screen
        ui.runOnIdle {
            screen.stop()
            client.alerts.delivery(Delivery.Phone)
            assertTrue(client.alerts.deliveryPending)
            assertFalse(client.push.needsSync(client.alerts.deliveryPending))
            // Model a completed offline installation update without contacting Google.
            val config = JSONObject()
                .put("projectId", "test-project")
                .put("senderId", "123")
                .put("appId", "1:123:android:abc")
                .put("apiKey", "A" + "x".repeat(38))
            val cloud = ctx.prefs("cloud", client.route)
            cloud.edit().putBoolean("optIn", true).putString("device", id)
                .putString("config", config.toString()).putBoolean("pending", true).apply()
            val enrolled = Push(ctx.hosts, client.route)
            assertTrue(enrolled.enabled)
            enrolled.report(true)
            assertFalse(enrolled.needsSync())
            assertTrue(enrolled.needsSync(client.alerts.deliveryPending))
            cloud.edit().clear().apply()
            screen.start()
        }
        ui.waitUntil(8000) { client.online && !client.alerts.deliveryPending }
        ui.runOnIdle { client.disconnect() }
        awaitText("Link to QiYan")
    }

    @Test
    fun cancelledChallengeClosesOnlyTheStalledLogin() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val app = ctx.hosts
        if (android.os.Build.VERSION.SDK_INT >= 37)
            inst.uiAutomation.grantRuntimePermission(ctx.packageName, LOCAL)
        val pairing = pair("control")
        val client = app.current!!
        val prefs = ctx.prefs("connection", client.route)
        val screen = ui.activity.screen
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            prefs.edit().putString("origin", "http://127.0.0.1:" + server.localPort).apply()
            ui.runOnIdle { client.connect() }
            server.accept().use { stalled ->
                stalled.soTimeout = 5000
                val source = stalled.getInputStream().bufferedReader()
                assertTrue(source.readLine().startsWith("POST /api/device/challenge "))
                val length = generateSequence { source.readLine() }.takeWhile { it.isNotEmpty() }
                    .toList().first { it.startsWith("Content-Length:", true) }
                    .substringAfter(':').trim().toInt()
                repeat(length) { assertNotEquals(-1, source.read()) }
                prefs.edit().putString("origin", base).apply()
                ui.runOnIdle {
                    screen.stop()
                    screen.start()
                }
                ui.waitUntil(8000) { client.online }
                // A canceled blocking request must release its TCP connection.
                assertEquals(-1, source.read())
                ui.runOnIdle {
                    assertTrue(client.online)
                    assertEquals(pairing, Credentials(ctx, client.route).identity()!!.id)
                    assertFalse(app.retries.getValue(client.route).pending)
                    client.disconnect()
                }
            }
        }
        awaitText("Link to QiYan")
    }

    @Test
    fun inactiveServerPausesWithoutInterruptingTheActiveWorker() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val app = ctx.hosts
        if (android.os.Build.VERSION.SDK_INT >= 37)
            inst.uiAutomation.grantRuntimePermission(ctx.packageName, LOCAL)
        pair("control", "Home")
        val home = app.current!!
        tap("Switch server")
        ui.onNodeWithText("Link another server").performClick()
        base = "http://127.0.0.1:18766"
        pair("control", "Office")
        val office = app.current!!
        ui.onNodeWithText("mobile").performClick()
        awaitText("Trace")
        val subscription = office.activeSubscription!!
        val originalSocket = ui.runOnIdle { socket(office) }
        val prefs = ctx.prefs("connection", home.route)
        val origin = home.server
        // Refuse the hidden server's logins while the other server is live.
        prefs.edit().putString("origin", "http://127.0.0.1:1").apply()
        ui.runOnIdle { home.connect() }
        ui.waitUntil(25000) { home.retryPaused }
        val network = ctx.getSystemService(android.net.ConnectivityManager::class.java)
            .activeNetwork?.networkHandle
        ui.runOnIdle {
            if (network != null) home.networkAvailable(network)
            app.reconcile()
            assertTrue(home.retryPaused)
            assertEquals(subscription, office.activeSubscription)
            assertSame(originalSocket, socket(office))
        }
        val draft = "Still working " + java.util.UUID.randomUUID()
        ui.onNodeWithTag("composer").performTextInput(draft)
        tap("Send")
        ui.waitUntil(8000) { office.rows.any { it.body == "All done. " + draft } }
        assertEquals(subscription, office.activeSubscription)
        val screen = ui.activity.screen
        ui.runOnIdle {
            screen.stop()
            screen.start()
            assertTrue(home.retryPaused)
        }
        ui.waitUntil(8000) { office.activeSubscription != null }
        prefs.edit().putString("origin", origin).apply()
        val restored = office.activeSubscription!!
        val restoredSocket = ui.runOnIdle { socket(office) }
        ui.runOnIdle {
            val changed = (network ?: 0L) + 1
            office.networkAvailable(changed)
            home.networkAvailable(changed)
            assertSame(restoredSocket, socket(office))
        }
        ui.waitUntil(8000) { home.online }
        ui.runOnIdle { assertSame(restoredSocket, socket(office)) }
        assertEquals(restored, office.activeSubscription)
        assertFalse(home.retryPaused)
        ui.runOnIdle {
            // Prepare another outage without waiting through the same delays again.
            val retries = app.retries.getValue(home.route)
            repeat(4) { retries.failed(android.os.SystemClock.elapsedRealtime()) }
            prefs.edit().putString("origin", "http://127.0.0.1:1").apply()
            home.connect()
        }
        ui.waitUntil(5000) { home.retryPaused }
        prefs.edit().putString("origin", origin).apply()
        tap("Back")
        tap("Switch server")
        awaitText("Offline · Tap to retry")
        ui.onNodeWithText("Home").performClick()
        ui.waitUntil(8000) { app.current === home && home.online }
        ui.runOnIdle {
            // An unconfirmed opt-out must wake a paused server. The fixture
            // accepts removals even though it has no Firebase sender.
            app.activate(office)
            val retries = app.retries.getValue(home.route)
            repeat(4) { retries.failed(android.os.SystemClock.elapsedRealtime()) }
            prefs.edit().putString("origin", "http://127.0.0.1:1").apply()
            home.connect()
        }
        ui.waitUntil(5000) { home.retryPaused }
        ui.runOnIdle {
            home.push.stop()
            home.syncPush()
            assertTrue(home.push.needsRemoval())
            assertFalse(home.retryPaused)
            assertTrue(app.retries.getValue(home.route).pending)
            prefs.edit().putString("origin", origin).apply()
        }
        ui.waitUntil(25000) { home.online && !home.push.needsSync() }
        ui.runOnIdle {
            assertSame(office, app.current)
            home.disconnect()
            assertFalse(home.route in app.retries)
            office.disconnect()
        }
        awaitText("Link to QiYan")
    }

    @Test
    fun twoServers() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val app = ctx.hosts
        if (android.os.Build.VERSION.SDK_INT >= 33)
            inst.uiAutomation.grantRuntimePermission(ctx.packageName, POST)
        if (android.os.Build.VERSION.SDK_INT >= 37)
            inst.uiAutomation.grantRuntimePermission(ctx.packageName, LOCAL)
        val a = pair("control", "Home")
        val home = app.current!!
        ui.onNodeWithText("mobile").performClick()
        ui.onNodeWithTag("composer").performTextInput("Draft on Home")
        tap("Back")
        tap("Switch server")
        ui.onNodeWithText("Link another server").performClick()
        base = "http://127.0.0.1:18766"
        val b = pair("read", "Office")
        val office = app.current!!
        assertNotEquals(home.route, office.route)
        assertEquals(2, app.routes.size)
        assertEquals(a, Credentials(ctx, home.route).identity()!!.id)
        assertEquals(b, Credentials(ctx, office.route).identity()!!.id)
        assertTrue(office.readOnly)
        assertFalse(home.readOnly)
        assertNull(resolvePushRoute(ctx, emptyMap()))
        assertNull(resolvePushRoute(ctx, mapOf("route" to "unknown")))
        assertEquals(home.route, resolvePushRoute(ctx, mapOf("route" to home.route)))
        // Unlocking a notification can change servers before the activity
        // starts. Both sign-ins should survive that change of selection.
        val screen = ui.activity.screen
        ui.runOnIdle {
            app.lock(true)
            app.foreground(false)
            screen.stop(quickReturn = true)
            screen.open(android.content.Intent().putExtra("server", home.route), gated = true)
            assertSame(office, app.current)
            screen.start()
            assertSame(home, app.current)
            assertTrue(home.resuming && office.resuming)
            app.lock(false)
            app.foreground(true)
        }
        ui.waitUntil(8000) { home.online && office.online }
        ui.runOnIdle { app.activate(office) }
        fun swipeTo(expected: Client, left: Boolean) {
            ui.onNodeWithTag("server-pages").performTouchInput {
                if (left) swipeLeft() else swipeRight()
            }
            ui.waitUntil(3000) { app.current === expected }
            ui.waitForIdle()
        }
        ui.onNodeWithTag("server-pages").performTouchInput {
            swipe(center, center.copy(x = center.x - width * .08f), durationMillis = 420)
        }
        ui.waitForIdle()
        assertSame(office, app.current)
        ui.onNodeWithTag("server-pages").performTouchInput { swipeUp() }
        ui.waitForIdle()
        assertSame(office, app.current)
        swipeTo(home, true)
        swipeTo(office, true)
        swipeTo(home, false)
        swipeTo(office, false)
        ui.onNodeWithText("Conversations").performTouchInput { doubleClick() }
        awaitText("Servers")
        tap("Edit Office")
        ui.onNodeWithTag("server-name").performTextReplacement("Work")
        tap("Violet")
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil(5000) { office.name == "Work" && office.color == 2 }
        ui.onNodeWithText("Home").performClick()
        awaitText("Conversations")
        ui.onNodeWithText("mobile").performClick()
        awaitText("Draft on Home")
        ui.onNodeWithTag("server-pages").assertDoesNotExist()
        ui.onNodeWithTag("timeline").performTouchInput { swipeLeft() }
        ui.waitForIdle()
        assertSame(home, app.current)
        ui.onNodeWithTag("chat-heading").assertHasClickAction()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        awaitText("Servers")
        ui.onNodeWithText("Home").performClick()
        ui.onNodeWithText("Servers").assertDoesNotExist()
        ui.onNodeWithTag("chat-heading").performTouchInput { doubleClick() }
        awaitText("Servers")
        ui.onNodeWithText("Work").performClick()
        awaitText("Conversations")
        assertSame(office, app.current)
        assertFalse(home.streaming)
        assertNull(home.activeSubscription)
        ui.onNodeWithTag("server-pages").performTouchInput {
            swipe(center, center.copy(x = center.x + width * .15f), durationMillis = 420)
        }
        ui.waitForIdle()
        assertSame(office, app.current)
        assertFalse(home.streaming)
        assertFalse(office.streaming)
        assertNull(home.activeSubscription)
        assertNull(office.activeSubscription)
        swipeTo(home, false)
        awaitText("Draft on Home")
        ui.waitUntil(5000) { home.activeSubscription != null }
        assertFalse(office.streaming)
        assertNull(office.activeSubscription)
        val manager = ctx.getSystemService(android.app.NotificationManager::class.java)
        // Two generic pushes with the same event ID must survive independently.
        ui.runOnIdle { app.lock(true) }
        val event = java.util.UUID.randomUUID().toString()
        for (client in listOf(home, office)) {
            ctx.prefs("cloud", client.route).edit().putBoolean("optIn", true).apply()
            showCloudAlert(ctx, mapOf("event" to event, "route" to client.route))
        }
        ui.waitUntil(5000) { manager.activeNotifications.count { it.id == CLOUD_ID } == 2 }
        // The same nickname on another server must not resolve to the conversation on screen.
        ui.runOnIdle {
            val worker = office.sessions.single { it.key == "worker:mobile" }
            postCloudAlert(
                app,
                office.route,
                Credentials(ctx, office.route).identity()!!,
                null,
                java.util.UUID.randomUUID().toString(),
                Preview(worker.key, "turn-finished", "Disabled preview", worker.mapping),
            )
        }
        val officeTag = "${office.route}/worker:mobile"
        ui.waitUntil(5000) { manager.activeNotifications.any { it.tag == officeTag } }
        val basic = manager.activeNotifications.first { it.tag == officeTag }.notification
        assertEquals("Work · mobile", basic.extras.getString(android.app.Notification.EXTRA_TITLE))
        assertEquals("Task finished", basic.extras.getString(android.app.Notification.EXTRA_TEXT))
        assertNull(basic.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT))
        assertTrue(basic.actions.isNullOrEmpty())
        assertEquals(basic.contentIntent, basic.publicVersion.contentIntent)
        ui.runOnIdle { office.push.stop() }
        ui.waitUntil(5000) {
            manager.activeNotifications.filter { it.id == CLOUD_ID }.singleOrNull()?.tag ==
                "${home.route}/"
        }
        ui.runOnIdle { home.push.stop() }
        val data =
            JSONObject(
                """{"kind":"turn-finished","conversation":{"kind":"worker","nickname":"mobile"}}"""
            )
        ui.runOnIdle {
            assertTrue(app.viewing(home.route, "worker:mobile"))
            home.alerts.receive(data, home.sessions)
        }
        assertFalse(manager.activeNotifications.any { it.tag == "${home.route}/worker:mobile" })
        tap("Back")
        ui.runOnIdle {
            home.alerts.receive(data, home.sessions)
            office.alerts.receive(data, office.sessions)
        }
        ui.waitUntil(5000) {
            manager.activeNotifications.count { it.tag?.endsWith("/worker:mobile") == true } == 2
        }
        val note =
            manager.activeNotifications
                .first { it.tag == "${office.route}/worker:mobile" }
                .notification
        assertEquals("Work · mobile", note.extras.getString(android.app.Notification.EXTRA_TITLE))
        assertEquals(
            "Task finished",
            note.extras.getString(android.app.Notification.EXTRA_TEXT),
        )
        assertTrue(note.actions.isNullOrEmpty())
        ui.onNodeWithText("mobile").performClick()
        awaitText("Draft on Home")
        assertEquals(note.contentIntent, basic.contentIntent)
        basic.publicVersion.contentIntent.send()
        awaitText("Read-only device")
        assertSame(office, app.current)
        ui.runOnIdle {
            app.lock(false)
            office.alerts.mute("worker:mobile", true)
        }
        assertTrue(home.alerts.muted.isEmpty())
        tap("Back")
        admin("revoke", b)
        ui.waitUntil(8000) { app.current === home && app.routes == listOf(home.route) }
        assertNull(Credentials(ctx, office.route).identity())
        assertTrue(home.online)
        awaitText("Draft on Home")
        tap("Back")
        tap("Connection settings")
        ui.onNodeWithText("Disconnect").performClick()
        awaitText("Link to QiYan")
    }

    @Test
    fun conversationFlow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 33)
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, POST)
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 37)
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                "android.permission.ACCESS_LOCAL_NETWORK",
            )
        val installed = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val version = "QiYan for Android · ${installed.versionName} (build ${installed.versionCode})"
        ui.onNodeWithText(version).assertIsDisplayed()
        val read = pair("read")
        ui.onNodeWithText("mobile").performClick()
        awaitText("Read-only device")
        ui.onNodeWithTag("composer").assertDoesNotExist()
        admin("revoke", read)
        awaitText("Link to QiYan")
        assertNull(Credentials(context).identity())
        val id = pair("control")
        val stored = Credentials(context).identity()!!
        assertEquals(id, stored.id)
        assertEquals(
            setOf("alias", "device", "origin", "read"),
            context.prefs("connection", context.hosts.active()).all.keys,
        )
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertNull(store.getKey(stored.alias, null).encoded)
        val active = (context.applicationContext as QiYanApp).current!!
        val prefs = context.prefs("alerts", active.route)
        prefs.edit().putBoolean("previews", true).apply()
        assertFalse(Alerts(context.hosts, active.route).previews)
        ui.runOnIdle { active.connect() }
        awaitText("Online")
        tap("Connection settings")
        ui.onNodeWithText(version).assertIsDisplayed()
        assertTrue(active.supportsPresence)
        ui.onNodeWithText("Automatic").performClick()
        ui.onNodeWithText("Phone session only").performClick()
        ui.waitUntil(10000) { active.online && active.alerts.delivery == Delivery.Phone }
        ui.onNodeWithText("Phone session only").performClick()
        ui.onNodeWithText("Automatic").performClick()
        ui.waitUntil(10000) { active.online && active.alerts.delivery == Delivery.Automatic }
        ui.onNodeWithText("Rich notifications").performScrollTo().performClick()
        ui.waitUntil(10000) { active.online && active.alerts.previews }
        ui.onNodeWithText("Background monitoring").performScrollTo().performClick()
        ui.waitUntil(5000) {
            manager.activeNotifications.any { it.notification.channelId == "monitor" }
        }
        ui.onNodeWithText("Quiet hours").performScrollTo().performClick()
        ui.onNodeWithText("From 22:00").assertExists()
        ui.onNodeWithText("Quiet hours").performScrollTo().performClick()
        ui.onNodeWithText("Done").performScrollTo().performClick()
        // Exercise the data-only receiver without contacting Google or enrolling a device.
        val registrationThread =
            registrationWorker.submit<Boolean> {
                android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
            }
        assertTrue(registrationThread.get(5, java.util.concurrent.TimeUnit.SECONDS))
        val cloud = context.prefs("cloud", active.route)
        assertFalse(cloud.getBoolean("optIn", false))
        assertTrue(com.google.firebase.FirebaseApp.getApps(context).isEmpty())
        assertNull(active.push.config)
        assertFalse(active.push.enabled)
        cloud.edit().putBoolean("optIn", true).apply()
        val event = java.util.UUID.randomUUID().toString()
        showCloudAlert(context, mapOf("event" to event, "body" to "ignored"))
        ui.waitUntil(5000) { manager.activeNotifications.any { it.id == 55 } }
        val generic = manager.activeNotifications.first { it.id == 55 }.notification
        assertEquals(
            "New activity · Open QiYan to review",
            generic.extras.getString(android.app.Notification.EXTRA_TEXT),
        )
        assertFalse(markFirst(context, event))
        val raw = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val encoder = java.util.Base64.getUrlEncoder().withoutPadding()
        stored.installAlertKey(encoder.encodeToString(raw))
        assertNull(store.getKey(stored.alertAlias(), null).encoded)
        fun packet(mapping: String? = "mapping"): Map<String, String> {
            val uuid = java.util.UUID.randomUUID().toString()
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                javax.crypto.Cipher.ENCRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(raw, "AES"),
            )
            cipher.updateAAD("qiyan-alert-v1\n$id\n$uuid".toByteArray())
            val json =
                JSONObject()
                    .put("key", "worker:mobile")
                    .put("mappingId", mapping)
                    .put("kind", "turn-finished")
                    .put("preview", "A".repeat(170))
                    .toString()
            val box =
                encoder.encodeToString(cipher.iv + cipher.doFinal(json.padEnd(1152).toByteArray()))
            return mapOf("box" to box, "event" to uuid)
        }
        val alert = packet()
        showCloudAlert(context, alert + ("box" to "corrupt"))
        assertFalse(cloud.getString("recent", "").orEmpty().contains(alert.getValue("event")))
        val legacy = packet(null)
        val detail = stored.preview(legacy.getValue("event"), legacy.getValue("box"))!!
        assertNull(detail.mapping)
        val oldAlert = conversationAlert(context.hosts, active.route, detail, true).build()
        assertEquals(generic.contentIntent, oldAlert.contentIntent)
        stored.installAlertKey(encoder.encodeToString(raw))
        store.deleteEntry(stored.alertAlias())
        stored.installAlertKey(encoder.encodeToString(raw))
        assertEquals("mapping", stored.preview(alert.getValue("event"), alert.getValue("box"))?.mapping)
        assertNull(stored.preview(java.util.UUID.randomUUID().toString(), alert.getValue("box")))
        showCloudAlert(context, alert)
        ui.waitUntil(5000) {
            manager.activeNotifications.any {
                it.tag == "${active.route}/worker:mobile" && it.id == 55
            }
        }
        val rich =
            manager.activeNotifications
                .first { it.tag == "${active.route}/worker:mobile" && it.id == 55 }
                .notification
        assertEquals(
            "${active.name} · mobile · Task finished",
            rich.extras.getString(android.app.Notification.EXTRA_TITLE),
        )
        assertEquals(
            "A".repeat(159) + "…",
            rich.extras.getString(android.app.Notification.EXTRA_TEXT),
        )
        assertEquals(
            "${active.name} · mobile",
            rich.publicVersion.extras.getString(android.app.Notification.EXTRA_TITLE),
        )
        assertTrue(
            rich.visibility == android.app.Notification.VISIBILITY_PRIVATE ||
                rich.visibility == android.app.Notification.VISIBILITY_SECRET
        )
        assertEquals(rich.contentIntent, rich.publicVersion.contentIntent)
        assertNull(rich.publicVersion.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT))
        assertEquals(
            "New activity · Open QiYan to review",
            rich.publicVersion.extras.getString(android.app.Notification.EXTRA_TEXT),
        )
        ui.runOnIdle { active.alerts.lock(true) }
        ui.waitUntil(5000) { manager.activeNotifications.none { it.id == CLOUD_ID } }
        showCloudAlert(context, packet())
        ui.waitUntil(5000) {
            val delivered = manager.activeNotifications.filter { it.id == CLOUD_ID }
            delivered.singleOrNull()?.tag == "${active.route}/worker:mobile"
        }
        val gated = manager.activeNotifications.first { it.id == CLOUD_ID }.notification
        assertEquals("A".repeat(159) + "…", gated.extras.getString(android.app.Notification.EXTRA_TEXT))
        assertTrue(gated.actions.isNullOrEmpty())
        assertTrue(gated.publicVersion.actions.isNullOrEmpty())
        assertEquals(rich.contentIntent, gated.contentIntent)
        ui.runOnIdle {
            active.alerts.receive(
                JSONObject(
                    """{"alertCursor":"test","kind":"turn-finished","preview":"Private reply",
                    "conversation":{"kind":"worker","nickname":"mobile"}}"""
                ),
                active.sessions,
            )
        }
        ui.waitUntil(5000) {
            manager.activeNotifications.any { it.id == 53 && it.tag == "${active.route}/worker:mobile" }
        }
        val live = manager.activeNotifications.first { it.id == 53 }.notification
        assertEquals("Private reply", live.extras.getString(android.app.Notification.EXTRA_TEXT))
        assertTrue(live.actions.isNullOrEmpty())
        assertEquals(gated.contentIntent, live.contentIntent)
        assertEquals(
            "New activity · Open QiYan to review",
            live.publicVersion.extras.getString(android.app.Notification.EXTRA_TEXT),
        )
        ui.runOnIdle {
            active.alerts.lock(false)
            active.alerts.mute("worker:mobile", true)
            active.alerts.cursor = ""
        }
        showCloudAlert(context, packet())
        assertFalse(manager.activeNotifications.any { it.id == 55 && it.tag != "${active.route}/" })
        ui.runOnIdle { active.alerts.mute("worker:mobile", false) }
        cloud.edit().clear().apply()
        manager.cancel("${active.route}/", 55)
        tap("Search")
        ui.onNodeWithText("Search projects or assistants").performTextInput("mobile")
        tap("Search")
        ui.onNodeWithText("mobile").performClick()
        awaitText("Trace")
        val initial = ui.runOnIdle { active.rows.map { it.id } }
        assertEquals(6, initial.size)
        ui.onNodeWithTag("timeline").performScrollToNode(hasText("Load older"))
        awaitText("Load older")
        ui.onNodeWithText("Load older").performClick()
        ui.waitUntil(10000) { active.rows.size == 12 }
        ui.runOnIdle {
            assertEquals(12, active.rows.distinctBy { it.id }.size)
            assertEquals(initial, active.rows.takeLast(6).map { it.id })
            active.openFromNotification("worker:mobile", active.selected!!.mapping)
            assertEquals(12, active.rows.size)
        }
        val marker = "Test " + java.util.UUID.randomUUID().toString().take(8)
        ui.onNodeWithTag("composer").performTextInput(marker)
        ui.activityRule.scenario.recreate()
        awaitText(marker)
        tap("Send")
        awaitText(marker)
        awaitText("All done. " + marker)
        Thread.sleep(5500)
        assertFalse(manager.activeNotifications.any { it.tag == "${active.route}/worker:mobile" })
        val next = "Away " + marker
        ui.onNodeWithTag("composer").performTextInput(next)
        tap("Send")
        awaitText("All done. " + next)
        tap("Back")
        ui.waitUntil(9000) {
            manager.activeNotifications.any { it.tag == "${active.route}/worker:mobile" }
        }
        val notification =
            manager.activeNotifications
                .first { it.tag == "${active.route}/worker:mobile" }
                .notification
        assertEquals(
            "All done. " + next,
            notification.extras.getString(android.app.Notification.EXTRA_TEXT),
        )
        ui.onNodeWithText("mobile").performClick()
        awaitText("Trace")
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val reply = notification.actions.single()
            assertTrue(reply.isAuthenticationRequired)
            val intent = android.content.Intent()
            val input = android.os.Bundle().apply { putCharSequence("reply", "Quick " + marker) }
            android.app.RemoteInput.addResultsToIntent(reply.remoteInputs, intent, input)
            reply.actionIntent.send(context, 0, intent)
            awaitText("All done. Quick " + marker)
        }
        ui.onAllNodesWithText("Trace").onFirst().assertIsDisplayed().performClick()
        awaitText("Checked the build output.")
        ui.onNodeWithText("Close").performClick()
        val client = (context.applicationContext as QiYanApp).current!!
        ui.runOnIdle {
            val uri =
                android.net.Uri.parse(
                    "android.resource://" + context.packageName + "/" + R.drawable.qiyan
                )
            client.upload(client.selected!!, uri, "icon.png")
        }
        ui.waitUntil(12000) { !client.uploading }
        // Read on the UI thread after the upload callback has committed the draft.
        ui.runOnIdle { assertTrue(client.draft.endsWith("-icon.png")) }
        ui.onNodeWithTag("composer").performTextClearance()
        ui.runOnIdle {
            client.alerts.mute("worker:mobile", true)
            client.alerts.receive(
                org.json.JSONObject(
                    """{"kind":"turn-failed","conversation":{"kind":"worker","nickname":"mobile"}}"""
                ),
                client.sessions,
            )
        }
        ui.waitUntil(5000) {
            manager.activeNotifications.none { it.tag == "${active.route}/worker:mobile" }
        }
        ui.runOnIdle { client.alerts.mute("worker:mobile", false) }
        tap("Goal")
        ui.onNodeWithTag("objective").performTextReplacement("Build for Android")
        ui.onNodeWithText("Set goal").performClick()
        awaitText("Build for Android")
        awaitText("Goal · Active")
        tap("Goal")
        ui.onNodeWithText("Pause").performClick()
        awaitText("Goal · Paused")
        tap("Back")
        ui.onNodeWithText("Goal · Paused").assertIsDisplayed().performClick()
        awaitText("Trace")
        tap("Goal")
        ui.onNodeWithText("Resume").performClick()
        awaitText("Goal · Active")
        tap("Goal")
        ui.onNodeWithText("Cancel goal").performClick()
        ui.waitUntil(5000) { client.selected?.goal == "" }
        tap("Back")
        ui.onNodeWithText("QiYan").performClick()
        ui.onNodeWithTag("composer").performTextInput(marker)
        tap("Send")
        awaitText("Ready to help. " + marker)
        tap("Back")
        tap("Connection settings")
        ui.onNodeWithText("Disconnect").performClick()
        awaitText("Link to QiYan")
        assertNull(Credentials(context).identity())
        assertFalse(store.containsAlias(stored.alias))
        assertFalse(store.containsAlias(stored.alertAlias()))
        ui.waitUntil(5000) {
            val devices = admin("list").getJSONArray("devices")
            (0 until devices.length()).none { devices.getJSONObject(it).getString("id") == id }
        }
        ui.waitUntil(5000) { manager.activeNotifications.isEmpty() }
        assertTrue(cloud.all.isEmpty())
        // Exercise default-app switching with synthetic local Android options.
        // Auto-init is disabled. No registration or service account is required.
        fun options(sender: String) =
            requireNotNull(
                PushConfig.parse(
                    JSONObject()
                        .put("projectId", "sample-$sender")
                        .put("senderId", sender)
                        .put("appId", "1:$sender:android:abc123")
                        .put("apiKey", "A" + "x".repeat(38))
                )
            )
        val first = options("111111")
        val second = options("222222")
        cloud
            .edit()
            .putBoolean("optIn", true)
            .putString("config", first.encode())
            .putString("device", id)
            .apply()
        assertEquals(first, cloud.config(id))
        assertNull(cloud.config("different"))
        val appA = first.initialize(context)
        assertSame(appA, first.initialize(context))
        assertTrue(runCatching { second.initialize(context) }.isFailure)
        appA.delete()
        val appB = second.initialize(context)
        assertEquals(second.senderId, appB.options.gcmSenderId)
        appB.delete()
        assertNull(cloud.config(Credentials(context).identity()?.id))
        assertTrue(com.google.firebase.FirebaseApp.getApps(context).isEmpty())
        cloud.edit().clear().apply()
    }
}
