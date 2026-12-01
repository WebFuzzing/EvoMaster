package org.evomaster.core.output.service

import com.sun.net.httpserver.HttpServer
import org.evomaster.core.output.Lines
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.output.WriterTestBase
import org.evomaster.core.output.compiler.CompilerForTestGenerated
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.net.InetSocketAddress
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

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

    @ParameterizedTest
    @EnumSource(OutputFormat::class, names = ["JAVA_JUNIT_5", "KOTLIN_JUNIT_5"])
    fun testGeneratedRequestPreservesActualUtf8Bytes(format: OutputFormat, @TempDir directory: Path) {
        val payloads = listOf("741", " 741 ", "1e2", "true", "null", "\"a b\"",
            "{ \"name\" : \"å\", \"n\": 1e2 }\r\n", "{\n \"a\": 1,\n \"b\": 2\n}")
        val received = LinkedBlockingQueue<ByteArray>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") {
            received.add(it.requestBody.readBytes())
            it.sendResponseHeaders(204, -1)
            it.close()
        }
        server.start()
        try {
            val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
            val methods = payloads.mapIndexed { index, payload ->
                val lines = Lines(format)
                writer.printSendJsonBody(payload, lines)
                val request = "io.restassured.RestAssured.given().contentType(\"application/json; charset=UTF-8\")$lines.post(\"http://127.0.0.1:${server.address.port}/\")"
                if (format.isJava()) "public void run$index() { $request; }"
                else "fun run$index() { $request }"
            }.joinToString("\n")
            val code = if (format.isJava()) "public class BodyProbe { $methods }"
                else "class BodyProbe { $methods }"
            val source = directory.resolve(if (format.isJava()) "BodyProbe.java" else "BodyProbe.kt")
            Files.writeString(source, code)
            CompilerForTestGenerated.compile(format, source.toFile(), directory.toFile())
            URLClassLoader(arrayOf(directory.toUri().toURL()), javaClass.classLoader).use { loader ->
                val klass = loader.loadClass("BodyProbe")
                val instance = klass.getDeclaredConstructor().newInstance()
                payloads.forEachIndexed { index, payload ->
                    klass.getMethod("run$index").invoke(instance)
                    assertArrayEquals(payload.toByteArray(Charsets.UTF_8), received.poll(5, TimeUnit.SECONDS))
                }
            }
        } finally {
            server.stop(0)
        }
    }
}
