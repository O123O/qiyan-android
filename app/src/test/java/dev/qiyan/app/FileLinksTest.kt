package dev.qiyan.app

import org.junit.Assert.*
import org.junit.Test

class FileLinksTest {
    @Test
    fun balancedParenthesesBelongToTheTarget() {
        val url = "https://example.org/wiki/Foo_(bar)"
        assertEquals(listOf(destination(url), Destination.File("docs/a(1).md")),
            destinations("($url). [Doc](docs/a(1).md)"))
        assertEquals(listOf(destination(url)), destinations("[Wiki]($url)"))
        assertEquals(listOf(Destination.File("docs/a(1).md")), destinations("(docs/a(1).md)"))
        assertEquals(listOf(Destination.File("docs/a.md"), destination(url)),
            destinations("see(docs/a.md) see($url)"))
        assertEquals(listOf(Destination.File("one.md"), Destination.File("two.md")),
            destinations("(one.md),(two.md)"))
    }

    @Test
    fun rejectedNestedPrefixesStillAllowFollowingLinks() {
        val invalid = "a(".repeat(1022) + ".z"
        val text = (invalid + " ").repeat(32) + "Notes.md"
        assertEquals(listOf(Destination.File("Notes.md")), destinations(text))
    }

    @Test
    fun filesAndLinksAreDistinct() {
        val items =
            destinations(
                "![chart](out/chart%201.PNG) [report](doc/a.pdf) `src/app.kt:32:4` ./figure.gif /tmp/figure.jpg https://example.org/track.png"
            )
        assertEquals(
            listOf("out/chart 1.PNG", "doc/a.pdf", "src/app.kt", "figure.gif", "/tmp/figure.jpg"),
            items.filterIsInstance<Destination.File>().map { it.path },
        )
        assertEquals(3, items.filterIsInstance<Destination.File>().count { it.isImage })
        assertEquals("example.org", (items.last() as Destination.Web).host)
        assertEquals(
            listOf(Destination.File("a.png")),
            destinations("![a.png](a.png) [file](a.png) a.png"),
        )
        assertEquals("a+b.txt", (destination("a+b.txt") as Destination.File).name)
    }

    @Test
    fun htmlDocumentsUseTheBrowserOnlyForLocalHtmlExtensions() {
        val links = destinations("report.HTM [report](docs/index.Html#part) archive.html.txt https://example.org/index.html")
        assertEquals(listOf(true, true, false), links.filterIsInstance<Destination.File>().map { it.isHtml })
        assertTrue(links.last() is Destination.Web)
    }

    @Test
    fun projectPathsAcceptUnusualExtensionsButIgnoreBareDomains() {
        val files = destinations("results/raw.feather ./weights.onnx [data](artifact.blob) example.org")
        assertEquals(listOf("results/raw.feather", "weights.onnx", "artifact.blob"),
            files.map { (it as Destination.File).path })
        assertTrue(destinations("../private/raw.feather .secrets/weights.onnx").isEmpty())
    }

    @Test
    fun uploadStoreCanHaveAHiddenParent() {
        val path = "/home/example/.qiyan-bot/data/web-uploads/1700000000000-abc123-sample.png"
        assertEquals(listOf(Destination.File(path)), destinations(path))
        assertNull(destination("/home/example/.hidden"))
        assertNull(destination("/home/example/../image.png"))
    }

    @Test
    fun invalidSchemesAndTraversalStayInert() {
        for (raw in
            listOf(
                "file:///tmp/x.jpg",
                "data:abc",
                "javascript:alert(1)",
                "//host/a.png",
                "content://arbitrary",
                "../outside.png",
                "%2e%2e/a.pdf",
                "https://user:pass@example.org/a",
                "foo%0abar",
                "intent://example.org",
                "private/.env",
            )) assertNull(raw, destination(raw))
        assertTrue(destinations("![x](https://example.org/track.jpg)").single() is Destination.Web)
        assertTrue(destinations("a".repeat(50000)).isEmpty())
    }

    @Test
    fun inlineRangesPreservePunctuationAndEveryOccurrence() {
        val body = "See `docs/a.md:32:4`, Notes.txt and [guide](docs/file%20name.md). Notes.txt。"
        val hits = inlineReferences(body)
        assertEquals(
            listOf("docs/a.md:32:4", "Notes.txt", "guide", "Notes.txt"),
            hits.map { body.substring(it.start, it.end) },
        )
        assertEquals(
            listOf("docs/a.md", "Notes.txt", "docs/file name.md", "Notes.txt"),
            hits.map { (it.target as Destination.File).path },
        )
        assertEquals(listOf(Destination.File("src/Makefile")), destinations("src/Makefile"))
        assertTrue(inlineReferences("[file.txt](javascript:bad) ../blocked.md").isEmpty())
    }

    @Test
    fun imageReferencesKeepTheirLabelsAndStayNearTheText() {
        val body = "first.png\nBetween\n![x](chart.png)\nAfter"
        val parts = messagePieces(body)
        assertEquals(
            listOf("first.png", "Between\n![x](chart.png)", "After"),
            parts.map { it.text },
        )
        assertEquals(listOf("first.png", "chart.png"), parts.flatMap { it.images }.map { it.path })
        assertEquals("[x](chart.png)", imageLabels("![x](chart.png)"))
        val remote = "![](https://example.org/x.png)"
        assertEquals("[Image](https://example.org/x.png)", imageLabels(remote))
        assertTrue(messagePieces(remote).single().images.isEmpty())
        assertTrue(messagePieces("```\nexample.png\n```").single().images.isEmpty())
        val table = "| a.png |\n|---|\n| b.png |\n\nNext c.png"
        assertEquals(listOf(2, 1), messagePieces(table).map { it.images.size })
        assertEquals(listOf(Destination.File("Notes.md")), destinations("Notes.md:4:2"))
    }

    @Test
    fun longMarkdownPreviewPreservesAllText() {
        val text = "a".repeat(65535) + "😀" + "another paragraph\n\n".repeat(3500)
        val parts = markdownChunks(text)
        assertTrue(parts.all { it.length <= 65536 && !it.last().isHighSurrogate() })
        assertEquals(text, parts.joinToString(""))
    }
}
