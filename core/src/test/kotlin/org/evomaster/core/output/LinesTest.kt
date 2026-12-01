package org.evomaster.core.output

import org.junit.jupiter.api.Test

import org.junit.jupiter.api.Assertions.*

internal class LinesTest {

    @Test
    fun multilineTextStaysInsideSingleLineComments() {
        val lines = Lines(OutputFormat.JAVA_JUNIT_5)
        lines.addSingleCommentLine("first\nsecond\r\nthird\rfourth")
        lines.add("int value = 7; ")
        lines.appendSingleCommentLine("fifth\rsixth")
        lines.add("return value;")

        assertEquals(
            listOf(
                "// first",
                "// second",
                "// third",
                "// fourth",
                "int value = 7; // fifth",
                "// sixth",
                "return value;"
            ),
            lines.toString().trimEnd().lines()
        )
    }

    @Test
    fun isCurrentACommentLine() {

        val lines = Lines(OutputFormat.JAVA_JUNIT_4)
        lines.add("foo")
        assertFalse(lines.isCurrentACommentLine())

        lines.add("bar // bar")
        assertFalse(lines.isCurrentACommentLine())

        lines.add("   // Hello There!!! ...  ")
        assertTrue(lines.isCurrentACommentLine())
    }

    @Test
    fun testPythonCommentLineUsesHashSymbol() {
        val lines = Lines(OutputFormat.PYTHON_UNITTEST)
        lines.addBlockCommentLine("this is a python comment")
        assertTrue(lines.toString().startsWith("# this"))
        assertTrue(lines.isCurrentACommentLine())
    }
}
