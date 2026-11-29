package org.evomaster.core.output

import org.evomaster.core.output.compiler.GeneratedRegressionCompiler
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import org.junit.jupiter.api.Assertions.*
import java.nio.file.Path

internal class LinesTest {

    @TempDir
    lateinit var tempDir: Path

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

    @Test
    fun testMultilineDiagnosticsRemainJavaComments() {
        val format = OutputFormat.JAVA_JUNIT_5
        val lines = Lines(format)
        lines.add("public class CommentRegression {")
        lines.add("public static int value() {")
        lines.addSingleCommentLine("Fault200. Response mismatch\nfield not found\r\nexpected number\rreceived text")
        lines.add("int value = 7; ")
        lines.appendSingleCommentLine("Flaky Body: first line\r\nsecond line\rthird line\nlast line")
        lines.add("return value;")
        lines.add("}")
        lines.add("}")

        val source = lines.toString()
        assertTrue(source.contains("// Fault200. Response mismatch field not found expected number received text\n"))
        assertTrue(source.contains("// Flaky Body: first line second line third line last line\n"))
        GeneratedRegressionCompiler.withClass(tempDir, format, "CommentRegression", source) {
            assertEquals(7, it.getMethod("value").invoke(null))
        }
    }
}
