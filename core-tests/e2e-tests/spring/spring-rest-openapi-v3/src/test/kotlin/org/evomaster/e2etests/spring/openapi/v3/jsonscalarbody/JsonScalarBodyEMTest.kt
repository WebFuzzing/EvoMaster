package org.evomaster.e2etests.spring.openapi.v3.jsonscalarbody

import com.foo.rest.examples.spring.openapi.v3.jsonscalarbody.JsonScalarBodyController
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.e2etests.spring.openapi.v3.SpringTestBase
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

class JsonScalarBodyEMTest : SpringTestBase() {
    companion object {
        @BeforeAll
        @JvmStatic
        fun init() = initClass(JsonScalarBodyController())
    }

    @Test
    fun generatedTestsDoNotPadScalarBody() {
        runTestHandlingFlakyAndCompilation(
            "JsonScalarBody",
            "org.foo.JsonScalarBody",
            100
        ) { args ->
            setOption(args, "dtoForRequestPayload", "false")
            val solution = initAndRun(args)
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/json-scalar-body", "exact")
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/json-scalar-body/string", "exact string")
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/json-scalar-body/echo", null)
        }
    }
}
