package org.evomaster.e2etests.spring.openapi.v3.undeclaredmultipart

import com.foo.rest.examples.spring.openapi.v3.undeclaredmultipart.UndeclaredMultipartController
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.e2etests.spring.openapi.v3.SpringTestBase
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * Endpoints whose schema does not declare multipart/form-data, so a 200 is only reached if
 * multipart is tried anyway:
 *
 *  - /json is declared as JSON, but with a `format: binary` property, so multipart is an option as well;
 *  - /noconsumes is like /json, but JSON gets a 500 instead of a 415;
 *  - /text is declared as JSON with no file, so multipart is only tried after learning from the 415s;
 *  - /any is declared as any type, which for an object is a choice between JSON and multipart;
 *  - /image is like /json, but its code also answers 415 to multipart when the file is not a PNG,
 *    which must not stop multipart from being used.
 */
class UndeclaredMultipartEMTest : SpringTestBase() {

    companion object {
        @BeforeAll
        @JvmStatic
        fun init() {
            initClass(UndeclaredMultipartController())
        }
    }

    @Test
    fun testRunEM() {
        runTestHandlingFlakyAndCompilation(
            "UndeclaredMultipartEM",
            "org.foo.UndeclaredMultipartEM",
            1000
        ) { args: MutableList<String> ->

            setOption(args, "enableMultipartFormDataSupport", "true")

            val solution = initAndRun(args)

            assertTrue(solution.individuals.size >= 1)

            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/undeclared/json", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 500, "/api/undeclared/noconsumes", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/undeclared/noconsumes", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 415, "/api/undeclared/text", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/undeclared/text", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/undeclared/any", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/undeclared/image", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 415, "/api/undeclared/image", "not a png")
        }
    }
}
