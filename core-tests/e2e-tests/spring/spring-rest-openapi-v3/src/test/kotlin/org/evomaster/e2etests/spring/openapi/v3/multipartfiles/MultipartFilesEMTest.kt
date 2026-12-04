package org.evomaster.e2etests.spring.openapi.v3.multipartfiles

import com.foo.rest.examples.spring.openapi.v3.multipartfiles.MultipartFilesController
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.e2etests.spring.openapi.v3.SpringTestBase
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * White-box e2e for the minimal valid files of multipart file parts:
 * a 200 on /image and /picture requires a minimal valid file sent as bytes (magic bytes check).
 */
class MultipartFilesEMTest : SpringTestBase() {

    companion object {
        @BeforeAll
        @JvmStatic
        fun init() {
            initClass(MultipartFilesController())
        }
    }

    @Test
    fun testRunEM() {
        runTestHandlingFlakyAndCompilation(
            "MultipartFilesEM",
            "org.foo.MultipartFilesEM",
            200
        ) { args: MutableList<String> ->

            setOption(args, "enableMultipartFormDataSupport", "true")
            //minimal files are offered as examples, as often as random strings
            setOption(args, "probRestExamples", "0.5")

            val solution = initAndRun(args)

            assertTrue(solution.individuals.size >= 1)

            assertHasAtLeastOne(solution, HttpVerb.POST, 422, "/api/multipartfiles/image", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/multipartfiles/image", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 415, "/api/multipartfiles/picture", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/multipartfiles/picture", null)
        }
    }
}
