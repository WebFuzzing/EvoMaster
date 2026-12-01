package org.evomaster.core.search.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import org.evomaster.client.java.controller.api.dto.SutInfoDto
import org.evomaster.core.EMConfig
import org.evomaster.core.problem.rest.service.fitness.RestFitness
import org.evomaster.core.remote.service.RemoteController
import org.evomaster.core.output.EvaluatedIndividualBuilder
import org.evomaster.core.database.sql.SqlAction
import org.evomaster.core.problem.rest.data.*
import org.evomaster.core.search.Solution
import org.evomaster.core.search.service.time.ExecutionPhaseController
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Verify that one lifecycle restart precedes the entire repeated-detection batch. */
class FlakinessDetectorTest {

    private class TestFitness(controller: RemoteController, blackBox: Boolean) : RestFitness() {
        init {
            rc = controller
            config = EMConfig().apply { this.blackBox = blackBox }
        }

        fun closeClient() {
            runCatching { client.close() }
        }
    }

    private fun inject(target: Any, name: String, value: Any) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun restartOnceBeforeRepeatedDetectionPreservesTheHistoricalBaseline(blackBox: Boolean) {
        val action = RestCallAction("1", HttpVerb.GET, RestPath("/contacts/28"), mutableListOf())
        val (_, _, original) = EvaluatedIndividualBuilder.buildResourceEvaluatedIndividual(
            mutableListOf(), mutableListOf(mutableListOf<SqlAction>() to mutableListOf(action)))
        val baseline = original.seeResult(action.getLocalId()) as RestCallResult
        baseline.setTimedout(false)
        baseline.setStatusCode(204)
        val fresh = original.copy()
        (fresh.seeResult(action.getLocalId()) as RestCallResult).setStatusCode(404)
        val archive = mockk<Archive<RestIndividual>>()
        val solution = mockk<Solution<RestIndividual>>()
        every { solution.individuals } returns mutableListOf(original)
        every { archive.extractSolution() } returns solution
        val controller = mockk<RemoteController>()
        var restarted = false
        every { controller.stopSUT() } returns true
        every { controller.checkConnection() } returns Unit
        every { controller.startSUT() } answers { restarted = true; true }
        every { controller.getSutInfo() } returns SutInfoDto().apply { baseUrlOfSUT = "http://localhost:12345" }
        val fitness = spyk(TestFitness(controller, blackBox))
        every { fitness.computeWholeAchievedCoverageForPostProcessing(any()) } answers {
            assertEquals(!blackBox, restarted)
            fresh
        }
        val epc = mockk<ExecutionPhaseController>()
        every { epc.hasPhaseTimedOut(any()) } returns false
        val detector = FlakinessDetector<RestIndividual>()
        inject(detector, "archive", archive)
        inject(detector, "fitness", fitness)
        inject(detector, "epc", epc)
        inject(detector, "statistics", mockk<Statistics>(relaxed = true))
        try {
            detector.reexecuteToDetectFlakiness(0)
            verify(exactly = 0) { controller.stopSUT() }
            detector.reexecuteToDetectFlakiness(5)
            val expectedRestarts = if (blackBox) 0 else 1
            verify(exactly = expectedRestarts) { controller.stopSUT() }
            verify(exactly = expectedRestarts) { controller.startSUT() }
            verify(exactly = 5) { fitness.computeWholeAchievedCoverageForPostProcessing(original.individual) }
            assertEquals(204, baseline.getStatusCode())
            assertEquals(5, baseline.getFlakyObservations().size)
        } finally {
            fitness.closeClient()
        }
    }
}
