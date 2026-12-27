package org.evomaster.e2etests.spring.openapi.v3.repeatedheader

import com.foo.rest.examples.spring.openapi.v3.repeatedheader.RepeatedHeaderController
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.e2etests.spring.openapi.v3.SpringTestBase
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

class RepeatedHeaderEMTest : SpringTestBase() {
    companion object {
        @BeforeAll
        @JvmStatic
        fun init() = initClass(RepeatedHeaderController())
    }

    @Test
    fun generatedTestsPreserveTwoEmptyForwardedForValues() {
        runTestHandlingFlakyAndCompilation("RepeatedHeader", "org.foo.RepeatedHeader", 100) { args ->
            // Jersey sends a single comma. Separate RestAssured calls used to leave an
            // empty value instead. The harness compiles and replays the generated 200 assertion.
            val solution = initAndRun(args)
            assertHasAtLeastOne(solution, HttpVerb.GET, 200, "/v1/refunds", null)
        }
    }
}
