package dev.qiyan.app

import org.junit.Assert.*
import org.junit.Test

class MessageBlocksTest {
    @Test
    fun expressionsAndFences() {
        val input = "Inline \$x^2\$ and \\(y_1\\) but `\$code\$` and \$10 or \$12"
        assertEquals(listOf("x^2", "y_1"), inlineFormulas(input).map { it.text })
        val parts =
            blocks("start\n\$\$\n\\frac{1}{2}\n\$\$\n```text\n\$\$math\$\$\n```\n\\[x^2\\]\nend")
        assertEquals(5, parts.size)
        assertEquals("\\frac{1}{2}", (parts[1] as Block.Equation).tex)
        assertTrue(parts[2] is Block.Code)
        assertEquals("x^2", (parts[3] as Block.Equation).tex)
        assertFalse(renderable("\\newcommand{x}"))
        assertFalse(renderable("{".repeat(40) + "}".repeat(40)))
    }

    @Test
    fun displayWithinProse() {
        val input = "See \\[x^2\\] and \$\$y\$\$ or `\$\$z\$\$`"
        assertEquals(
            listOf("x^2", "y"),
            blocks(input).filterIsInstance<Block.Equation>().map { it.tex },
        )
        assertEquals(
            listOf(Block.Prose("See "), Block.Equation("x"), Block.Prose(" now")),
            blocks("See \$\$x\$\$ now"),
        )
    }

    @Test
    fun tableBoundaries() {
        val parts = blocks("intro\n| One | Two |\n|:--|--:|\n| A | B\\|C |\n\nmore")
        assertEquals(3, parts.size)
        assertEquals(listOf("A", "B|C"), (parts[1] as Block.Table).rows[1])
        assertEquals(listOf(Block.Prose("one | two")), blocks("one | two"))
    }

    @Test
    fun excessiveWorkFallsBackToSource() {
        val table = "| A | B |\n|---|---|\n" + "| x | y |\n".repeat(90) + "\n"
        for (text in
            listOf(
                table.repeat(3),
                "| X |\n|---|\n" + "|\$x\$|\n".repeat(40),
                "> ".repeat(90) + "x",
                "x".repeat(65537),
            )) assertEquals(listOf(Block.Source(text)), blocks(text))
    }

    @Test
    fun linksAndCodeStayLiteral() {
        assertTrue(inlineFormulas("[doc](https://example.org/foo/\$id\$/test)").isEmpty())
        assertTrue(inlineFormulas("    echo \$HOME:\$PATH").isEmpty())
        assertTrue(renderable("\\left\\{x \\mid x>0 \\right."))
        assertTrue(blocks("\$\$\n```text\n\$\$\n```").any { it is Block.Code })
    }
}
