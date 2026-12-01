package org.evomaster.core.output.service

import org.evomaster.core.database.sql.SqlAction
import org.evomaster.core.output.EvaluatedIndividualBuilder
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.output.TestCase
import org.evomaster.core.output.WriterTestBase
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.data.RestCallResult
import org.evomaster.core.problem.rest.data.RestPath
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class RestResponseHeaderAssertionTest : WriterTestBase() {

    private fun emit(format: OutputFormat, original: RestCallResult, observations: List<RestCallResult>): String {
        val action = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())
        val (_, baseUrl, individual) = EvaluatedIndividualBuilder.buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(mutableListOf<SqlAction>() to mutableListOf(action)), format = format)
        val result = individual.seeResult(action.getLocalId()) as RestCallResult
        result.setTimedout(false)
        result.setStatusCode(original.getStatusCode()!!)
        original.getBody()?.let { result.setBody(it) }
        original.getBodyType()?.let { result.setBodyType(it) }
        for (header in listOf("www-authenticate", "upgrade")) {
            original.getHeader(header)?.let { result.setHeaders(mapOf(header to listOf(it))) }
        }
        observations.forEachIndexed { i, observed -> result.recordFlakyObservation(observed, i + 1) }
        return RestTestCaseWriter(getConfig(format).apply { handleFlakiness = true }, PartialOracles())
            .convertToCompilableTestCode(TestCase(individual, "test"), baseUrl).toString()
    }

    private fun active(text: String) = text.lineSequence().map { it.substringBefore("//").trim() }.joinToString("\n")

    @ParameterizedTest
    @EnumSource(OutputFormat::class, names = ["JAVA_JUNIT_5", "KOTLIN_JUNIT_5"])
    fun headerChangesAndAbsenceAreFilteredButStableHeadersRemain(format: OutputFormat) {
        for ((status, header) in listOf(401 to "www-authenticate", 426 to "upgrade")) {
            for ((before, after) in listOf("first" to "second", "first" to null, null to "second")) {
                fun result(value: String?) = RestCallResult("1").apply {
                    setStatusCode(status)
                    if (value != null) setHeaders(mapOf(header.uppercase() to listOf(value)))
                }
                val original = result(before)
                val stable = emit(format, original, listOf(result(before)))
                assertTrue(active(stable).contains(".header(\"$header\""), stable)
                val changed = emit(format, original, listOf(result(after), result(before)))
                assertFalse(active(changed).contains(".header(\"$header\""), changed)
                assertTrue(changed.contains("// .header(\"$header\""), changed)
                assertTrue(active(changed).contains(".statusCode($status)"), changed)
            }
        }
    }
}
