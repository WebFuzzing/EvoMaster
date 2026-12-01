package org.evomaster.core.output

import org.evomaster.core.database.sql.SqlAction
import org.evomaster.core.output.service.PartialOracles
import org.evomaster.core.output.service.RestTestCaseWriter
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.data.RestCallResult
import org.evomaster.core.problem.rest.data.RestPath
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import javax.ws.rs.core.MediaType

class CumulativeResponseEvidenceTest : WriterTestBase() {

    @ParameterizedTest
    @EnumSource(OutputFormat::class, names = ["JAVA_JUNIT_5", "KOTLIN_JUNIT_5"])
    fun missingResponseFieldsSuppressOnlyContradictedAssertions(format: OutputFormat) {
        val action = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())
        val (_, baseUrl, individual) = EvaluatedIndividualBuilder.buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(mutableListOf<SqlAction>() to mutableListOf(action)), format = format)
        val result = individual.seeResult(action.getLocalId()) as RestCallResult
        result.setTimedout(false)
        result.setStatusCode(200)
        result.setBodyType(MediaType.APPLICATION_JSON_TYPE)
        result.setBody("""{"items":[1]}""")
        val writer = RestTestCaseWriter(getConfig(format).apply { handleFlakiness = true }, PartialOracles())
        fun emit() = writer.convertToCompilableTestCode(TestCase(individual, "test"), baseUrl).toString()
        result.recordFlakyObservation(RestCallResult(action.getLocalId()).apply { setStatusCode(200) }, 1)
        val observed = emit()
        assertTrue(observed.lineSequence().any { it.trim().startsWith(".statusCode(200)") }, observed)
        assertFalse(observed.lineSequence().any { it.trim().startsWith(".contentType(") }, observed)
        assertTrue(active(observed).isEmpty(), observed)
        result.recordFlakyObservation(RestCallResult(action.getLocalId()), 2)
        val missing = emit()
        assertFalse(missing.lineSequence().any { it.trim().startsWith(".statusCode(") }, missing)
    }

    private fun active(text: String) = text.lineSequence().map { it.trim() }.filter { it.startsWith(".body(") }.toList()

    @ParameterizedTest
    @EnumSource(OutputFormat::class, names = ["JAVA_JUNIT_5", "KOTLIN_JUNIT_5"])
    fun completeHttpWriterUsesAllObservations(format: OutputFormat) {
        val action = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())
        val (_, baseUrl, individual) = EvaluatedIndividualBuilder.buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(mutableListOf<SqlAction>() to mutableListOf(action)), format = format)
        val result = individual.seeResult(action.getLocalId()) as RestCallResult
        result.setTimedout(false)
        result.setStatusCode(200)
        result.setBodyType(MediaType.APPLICATION_JSON_TYPE)
        result.setBody("""{"items":[1,2],"stable":7}""")
        listOf("""{"items":0,"stable":7}""", """{"items":[3,2],"stable":7}""").forEachIndexed { i, body ->
            result.recordFlakyObservation(RestCallResult(action.getLocalId()).apply {
                setStatusCode(200); setBodyType(MediaType.APPLICATION_JSON_TYPE); setBody(body)
            }, i + 1)
        }
        val writer = RestTestCaseWriter(getConfig(format).apply { handleFlakiness = true }, PartialOracles())
        val text = writer.convertToCompilableTestCode(TestCase(individual, "test"), baseUrl).toString()
        assertFalse(active(text).any { it.contains("items") }, text)
        assertTrue(active(text).any { it.contains("stable") }, text)
    }
}
