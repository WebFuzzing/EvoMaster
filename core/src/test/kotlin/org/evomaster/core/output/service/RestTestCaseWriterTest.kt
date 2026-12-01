package org.evomaster.core.output.service

import org.evomaster.core.output.Lines
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.output.WriterTestBase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class RestTestCaseWriterTest : WriterTestBase() {

    @ParameterizedTest
    @EnumSource(OutputFormat::class, names = ["JAVA_JUNIT_5", "KOTLIN_JUNIT_5"])
    fun testJsonRequestBodyPreservesOriginalText(format: OutputFormat) {
        val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
        val scalarLines = Lines(format)
        writer.printSendJsonBody("741", scalarLines)
        assertEquals(".body(\"741\")", scalarLines.toString().trimEnd())

        val multiline = Lines(format)
        writer.printSendJsonBody("""{ "value": 1e2 }""" + "\r\n", multiline)
        assertEquals(
            """.body("{ \"value\": 1e2 }\r\n")""",
            multiline.toString().trimEnd()
        )
    }
}
