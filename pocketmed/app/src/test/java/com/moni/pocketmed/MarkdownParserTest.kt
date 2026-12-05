package com.moni.pocketmed

import com.moni.pocketmed.ui.components.MarkdownParser
import com.moni.pocketmed.ui.components.MdBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {
    @Test fun parsesMixedDocument() {
        val md = """
            ## Results
            Your **haemoglobin** is low.

            | Test | Value | Range |
            |---|---|---|
            | Hb | 10.2 g/dL | 13-17 |
            | WBC | 7.1 | 4-11 |

            - First point
            - Second point
            1. one
            2. two

            ```
            code here
            ```
            $$ BMI = kg/m^2 $$
        """.trimIndent()
        val b = MarkdownParser.parse(md)
        assertEquals(MdBlock.Heading(2, "Results"), b[0])
        assertTrue(b[1] is MdBlock.Paragraph)
        val t = b[2] as MdBlock.Table
        assertEquals(listOf("Test", "Value", "Range"), t.header)
        assertEquals(listOf("Hb", "10.2 g/dL", "13-17"), t.rows[0])
        assertEquals(MdBlock.Bullet(listOf("First point", "Second point"), false), b[3])
        assertEquals(MdBlock.Bullet(listOf("one", "two"), true), b[4])
        assertEquals(MdBlock.Code("", "code here"), b[5])
        assertEquals(MdBlock.Math("BMI = kg/m^2"), b[6])
    }

    @Test fun shortTableRowsArePadded() {
        val b = MarkdownParser.parse("| a | b | c |\n|---|---|---|\n| 1 |")
        assertEquals(listOf("1", "", ""), (b[0] as MdBlock.Table).rows[0])
    }
}
