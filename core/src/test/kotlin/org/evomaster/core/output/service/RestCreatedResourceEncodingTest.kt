package org.evomaster.core.output.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpServer
import org.evomaster.core.database.sql.SqlAction
import org.evomaster.core.output.EvaluatedIndividualBuilder
import org.evomaster.core.output.Lines
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.output.WriterTestBase
import org.evomaster.core.output.compiler.CompilerForTestGenerated
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.data.RestCallResult
import org.evomaster.core.problem.rest.data.RestPath
import org.evomaster.core.remote.HttpClientFactory
import org.evomaster.test.utils.EMTestUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.net.InetSocketAddress
import java.net.URLClassLoader
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.ws.rs.core.MediaType

class RestCreatedResourceEncodingTest : WriterTestBase() {

    @TempDir
    lateinit var directory: Path

    @ParameterizedTest
    @EnumSource(OutputFormat::class, names = ["JAVA_JUNIT_5", "KOTLIN_JUNIT_5"])
    fun inferredResourceIdUsesTheSameEncodingAsSearch(format: OutputFormat) {
        val received = LinkedBlockingQueue<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") {
            received.add(it.requestURI.rawPath)
            it.sendResponseHeaders(204, -1)
            it.close()
        }
        server.start()
        try {
            val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
            val call = RestCallAction("1", HttpVerb.POST, RestPath("/resources"), mutableListOf())
            EvaluatedIndividualBuilder.buildResourceEvaluatedIndividual(mutableListOf(),
                mutableListOf(mutableListOf<SqlAction>() to mutableListOf(call)), format)
            call.saveCreatedResourceLocation = true
            call.usePreviousLocationId = "parent"
            val result = RestCallResult(call.getLocalId()).apply {
                setBodyType(MediaType.APPLICATION_JSON_TYPE)
                setBody("""{"data":"example"}""")
                setHeuristicsForChainedLocation(true)
            }
            val lines = Lines(format)
            val method = RestTestCaseWriter::class.java.getDeclaredMethod("handleLocationHeader",
                RestCallAction::class.java, RestCallResult::class.java, String::class.java, Lines::class.java)
            method.isAccessible = true
            method.invoke(writer, call, result, "res_0", lines)
            val location = lines.toString().trim().removePrefix("String ").removePrefix("val ").substringBefore(" =")
            val url = "http://127.0.0.1:${server.address.port}"
            val request = """io.restassured.RestAssured.given().baseUri("$url").port(${server.address.port}).urlEncodingEnabled(false).get(org.evomaster.test.utils.EMTestUtils.resolveLocation($location, "$url/resources/916"))"""
            val code = if (format.isJava()) """
                public class LocationProbe {
                    public void run(String body) throws Exception {
                        String location_parent = "/resources";
                        io.restassured.response.ValidatableResponse res_0 = new io.restassured.builder.ResponseBuilder().setContentType("application/json").setBody(body).build().then();
                        $lines
                        $request;
                    }
                }
            """ else """
                class LocationProbe {
                    fun run(body: String) {
                        val location_parent = "/resources"
                        val res_0 = io.restassured.builder.ResponseBuilder().setContentType("application/json").setBody(body).build().then()
                        $lines
                        $request
                    }
                }
            """
            val source = directory.resolve(if (format.isJava()) "LocationProbe.java" else "LocationProbe.kt")
            Files.writeString(source, code)
            CompilerForTestGenerated.compile(format, source.toFile(), directory.toFile())
            URLClassLoader(arrayOf(directory.toUri().toURL()), javaClass.classLoader).use { loader ->
                val klass = loader.loadClass("LocationProbe")
                val instance = klass.getDeclaredConstructor().newInstance()
                val searchClient = HttpClientFactory.createTrustingJerseyClient(false, 5000)
                try {
                    for (id in listOf("916", "two words []", "a+b", "a/b", "%2F", "å !'()*~")) {
                        val body = ObjectMapper().writeValueAsString(mapOf("data" to id))
                        klass.getMethod("run", String::class.java).invoke(instance, body)
                        val replayed = received.poll(5, TimeUnit.SECONDS)
                        assertNotNull(replayed)
                        val encoded = URLEncoder.encode(id, "UTF-8").replace("+", "%20")
                        val searched = EMTestUtils.resolveLocation("/resources/$encoded", "$url/resources/916")
                        searchClient.target(searched).request().get().close()
                        assertEquals(received.poll(5, TimeUnit.SECONDS), replayed, id)
                    }
                } finally {
                    searchClient.close()
                }
            }
        } finally {
            server.stop(0)
        }
    }
}
