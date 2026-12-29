package dev.qiyan.app

import org.junit.Assert.*
import org.junit.Test

class FileLinksTest {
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
}
