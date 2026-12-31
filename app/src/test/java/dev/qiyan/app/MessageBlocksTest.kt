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
    fun previewRendersHundredsOfCellsAcrossIndependentTables() {
        val report = buildString {
            repeat(23) { index ->
                append("## Section $index\n\n")
                append("| Name | Count | Status |\n|---|---|---|\n")
                repeat(10) { append("| Example $index | $it | **OK** |\n") }
                append("\n")
            }
        }
        assertEquals(listOf(Block.Source(report)), blocks(report))
        val parts = previewBlocks(report)
        assertEquals(23, parts.filterIsInstance<Block.Table>().size)
        assertEquals(23, parts.filterIsInstance<Block.Prose>().size)
        assertEquals("Example 22", (parts.last() as Block.Table).rows.last().first())
    }

    @Test
    fun longTableKeepsEveryRowAndRepeatsItsHeaders() {
        val table = "| Name | Count |\n|---|---|\n" +
            (0..300).joinToString("") { "| Row $it | $it |\n" }
        val parts = previewBlocks("Intro\n\n$table\nNext")
        assertEquals(Block.Prose("Intro"), parts.first())
        assertEquals(Block.Prose("Next"), parts.last())
        val groups = parts.filterIsInstance<Block.Table>()
        assertTrue(groups.size > 1)
        assertTrue(groups.all { it.rows.first() == listOf("Name", "Count") && it.rows.size * 2 <= 96 })
        assertEquals((0..300).toList(), groups.flatMap { part ->
            part.rows.drop(1).map { it[1].toInt() }
        })
    }

    @Test
    fun complexTableFallbackIsLocalAndFencedTablesStayLiteral() {
        val excessive = "| X |\n|---|\n" + "|\$x\$|\n".repeat(40)
        val normal = "| One | Two |\n|---|---|\n| A | B |"
        val parts = previewBlocks("## Heading\n\n$excessive\n$normal\n\n```\n$normal\n```")
        assertEquals(Block.Prose("## Heading"), parts.first())
        assertEquals(Block.Source(excessive.trimEnd()), parts[1])
        assertTrue(parts[2] is Block.Table)
        assertEquals(Block.Code("```\n$normal\n```"), parts.last())
    }

    @Test
    fun oversizedPreviewBlocksStayBoundedWithoutLosingSource() {
        val huge = "x".repeat(100_000)
        for (raw in listOf("| Name |\n|---|\n| $huge |", "\$\$$huge\$\$", "```\n$huge\n```")) {
            val parts = previewBlocks(raw)
            assertTrue(parts.all { it is Block.Source && it.text.length <= 65536 })
            assertEquals(raw, parts.joinToString("") { (it as Block.Source).text })
        }
        val header = "| H ".repeat(24) + "|\n" + "|---".repeat(24) + "|\n"
        val parts = previewBlocks(header + "|\n".repeat(12000) + "\nend")
        assertTrue(parts.size <= 2050)
        assertTrue((parts.last() as Block.Source).text.endsWith("end"))
    }

    @Test
    fun linksAndCodeStayLiteral() {
        assertTrue(inlineFormulas("[doc](https://example.org/foo/\$id\$/test)").isEmpty())
        assertTrue(inlineFormulas("    echo \$HOME:\$PATH").isEmpty())
        assertTrue(renderable("\\left\\{x \\mid x>0 \\right."))
        assertTrue(blocks("\$\$\n```text\n\$\$\n```").any { it is Block.Code })
    }
}
