package org.evomaster.e2etests.spring.rest.bb.emptyarray

import com.foo.rest.examples.bb.emptyarray.BBEmptyArrayController
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.e2etests.spring.rest.bb.SpringTestBase
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class BBEmptyArrayEMTest : SpringTestBase() {

    companion object {
        init {
            shouldApplyInstrumentation = false
        }

        @BeforeAll
        @JvmStatic
        fun init() {
            initClass(BBEmptyArrayController())
        }
    }



    @ParameterizedTest
    @EnumSource
    fun testBlackBoxOutput(outputFormat: OutputFormat) {

        executeAndEvaluateBBTest(
            outputFormat,
            "emptyarray",
            100,
            3,
            listOf("FAIL","EMPTY","OK")
        ){ args: MutableList<String> ->

            val solution = initAndRun(args)

            assertTrue(solution.individuals.size >= 1)
            assertHasAtLeastOne(solution, HttpVerb.GET, 400, "/api/bbemptyarray", null)
            assertHasAtLeastOne(solution, HttpVerb.GET, 200, "/api/bbemptyarray", "[]")
            assertHasAtLeastOne(solution, HttpVerb.GET, 200, "/api/bbemptyarray", "Foo")
        }
    }
}
