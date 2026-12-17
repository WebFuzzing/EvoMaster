package org.evomaster.core.output.service

import com.sun.net.httpserver.HttpServer
import org.evomaster.core.database.sql.SqlAction
import org.evomaster.core.output.EvaluatedIndividualBuilder
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.output.TestCase
import org.evomaster.core.output.WriterTestBase
import org.evomaster.core.output.compiler.GeneratedRegressionCompiler
import org.evomaster.core.problem.httpws.auth.AuthenticationHeader
import org.evomaster.core.problem.httpws.auth.HttpWsAuthenticationInfo
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.data.RestCallResult
import org.evomaster.core.problem.rest.data.RestPath
import org.evomaster.core.problem.rest.param.HeaderParam
import org.evomaster.core.remote.HttpClientFactory
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.gene.wrapper.OptionalGene
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Compare actual searched and generated requests, not just generated source strings. */
class HttpWsRequestHeadersTest : WriterTestBase() {

    @TempDir
    lateinit var directory: Path

    @ParameterizedTest
    @EnumSource(OutputFormat::class, names = ["JAVA_JUNIT_4", "JAVA_JUNIT_5", "KOTLIN_JUNIT_4", "KOTLIN_JUNIT_5"])
    fun generatedRequestsPreserveRepeatedHeaderValuesAndOrder(format: OutputFormat) {
        val cases = listOf(
            listOf("X-Test" to "first", "X-Test" to "second"),
            listOf("x-request-id" to "Hk3sVRok3Ir26n2", "X-Request-Id" to "9"),
            listOf("X-Forwarded-For" to "", "x-forwarded-for" to ""),
            listOf("X-Test" to "", "x-test" to "middle", "X-TEST" to ""),
            listOf("X-Test" to "left,right", "x-test" to " tail"),
            listOf("X-Test" to "quoted\"value", "x-test" to "back\\slash"),
            listOf("X-Single" to "unchanged")
        ).map { headers ->
            RestCallAction("1", HttpVerb.GET, RestPath("/"), headers.map {
                HeaderParam(it.first, StringGene(it.first, it.second))
            }.toMutableList())
        }
        verifyRequests(format, cases)
    }

    @ParameterizedTest
    @EnumSource(OutputFormat::class, names = ["JAVA_JUNIT_5", "KOTLIN_JUNIT_5"])
    fun fixedAuthenticationAndInactiveHeadersKeepSearchSemantics(format: OutputFormat) {
        val cases = listOf(
            RestCallAction("1", HttpVerb.GET, RestPath("/"), mutableListOf(
                HeaderParam("authorization", StringGene("authorization", "schema")),
                HeaderParam("Authorization", StringGene("Authorization", "ignored")),
                HeaderParam("x-test", StringGene("x-test", "schema-value")),
                HeaderParam("X-Test", OptionalGene("optional", StringGene("inactive", "unused"), false))
            )).apply {
                auth = HttpWsAuthenticationInfo("fixed", listOf(
                    AuthenticationHeader("Authorization", "Bearer fixed"),
                    AuthenticationHeader("X-Test", "auth-value"),
                    AuthenticationHeader("x-test", "second-auth-value")
                ), null, false, null)
            },
            RestCallAction("1", HttpVerb.GET, RestPath("/"), mutableListOf(
                HeaderParam("X-Test", StringGene("X-Test", "active")),
                HeaderParam("x-test", OptionalGene("optional", StringGene("inactive", "unused"), false))
            )),
            RestCallAction("1", HttpVerb.GET, RestPath("/"), mutableListOf()).apply {
                auth = HttpWsAuthenticationInfo("fixed", listOf(
                    AuthenticationHeader("X-Test", "first\"value"),
                    AuthenticationHeader("x-test", "second\\value")
                ), null, false, null)
            }
        )
        verifyRequests(format, cases)
    }

    private fun verifyRequests(format: OutputFormat, actions: List<RestCallAction>) {
        val captured = LinkedBlockingQueue<Map<String, List<String>>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            captured.add(exchange.requestHeaders.entries.associate { it.key.lowercase() to it.value.toList() })
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.start()
        val client = HttpClientFactory.createTrustingJerseyClient(false, 5000)
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
            val expected = mutableListOf<Map<String, List<String>>>()
            val methods = actions.mapIndexed { index, action ->
                val (_, baseUrl, individual) = EvaluatedIndividualBuilder.buildResourceEvaluatedIndividual(
                    mutableListOf(), mutableListOf(mutableListOf<SqlAction>() to mutableListOf(action)), format)
                val names = (action.parameters.filterIsInstance<HeaderParam>().map { it.name }
                        + action.auth.headers.map { it.name }).map { it.lowercase() }.toSet()
                val builder = client.target(url).request("*/*")
                // HttpWsFitness sends active schema headers first, then fixed auth headers.
                action.parameters.filterIsInstance<HeaderParam>()
                    .filter { parameter -> action.auth.headers.none { it.name == parameter.name } }
                    .filter { it.isInUse() }
                    .forEach { builder.header(it.name, it.getRawValue()) }
                action.auth.headers.forEach { builder.header(it.name, it.value) }
                builder.get().close()
                val searched = captured.poll(5, TimeUnit.SECONDS)
                assertNotNull(searched)
                expected.add(searched!!.filterKeys { it in names })

                val result = individual.seeResult(action.getLocalId()) as RestCallResult
                result.setTimedout(false)
                result.setStatusCode(204)
                writer.convertToCompilableTestCode(TestCase(individual, "test_$index"), baseUrl).toString()
            }.joinToString("\n")
            val testImport = if (format.isJUnit4()) "org.junit.Test" else "org.junit.jupiter.api.Test"
            val code = if (format.isJava()) """
                import $testImport;
                import static io.restassured.RestAssured.given;
                import static org.hamcrest.Matchers.*;
                public class HeaderProbe {
                    private String baseUrlOfSut = "$url";
                    $methods
                }
            """.trimIndent() else """
                import $testImport
                import io.restassured.RestAssured.given
                import org.hamcrest.Matchers.*
                class HeaderProbe {
                    private val baseUrlOfSut = "$url"
                    $methods
                }
            """.trimIndent()
            GeneratedRegressionCompiler.withClass(directory, format, "HeaderProbe", code) { klass ->
                val instance = klass.getDeclaredConstructor().newInstance()
                actions.indices.forEach { index ->
                    klass.getMethod("test_$index").invoke(instance)
                    val replayed = captured.poll(5, TimeUnit.SECONDS)
                    assertNotNull(replayed)
                    assertEquals(expected[index], replayed!!.filterKeys { it in expected[index] },
                        "Header values/order differ for fixture $index in $format\n$methods")
                    // An inactive header must not appear as an additional request value.
                    assertFalse(replayed.values.flatten().any { it == "unused" })
                }
            }
        } finally {
            client.close()
            server.stop(0)
        }
    }
}
