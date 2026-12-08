package org.evomaster.e2etests.spring.rest.bb.multipart

import com.foo.rest.examples.bb.multipart.BBMultipartController
import org.evomaster.core.EMConfig
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.e2etests.spring.rest.bb.SpringTestBase
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/**
 * Black-box e2e for multipart/form-data support.
 *
 * The @EnumSource over OutputFormat is what makes this cover the whole writer side: for every output
 * format, the suite is generated, COMPILED and RUN. That is the half of the feature the unit tests
 * cannot reach — in particular whether the envelope, which contains CRLFs and double quotes, survives
 * being embedded as a string literal in each dialect.
 */
class BBMultipartEMTest : SpringTestBase() {

    companion object {

        @BeforeAll
        @JvmStatic
        fun init() {
            val config = EMConfig()
            initClass(BBMultipartController(), config)
        }
    }

    @ParameterizedTest
    @EnumSource
    fun testBlackBoxOutput(outputFormat: OutputFormat) {

        executeAndEvaluateBBTest(
            outputFormat,
            "BBMultipartEM",
            1000,
            3,
            /*
                The harness asserts this is EXACTLY the set of targets the generated tests cover, so it
                doubles as a statement of what the feature can and cannot reach.
             */
            listOf(
                "MP_TEXT_ONLY",
                "MP_STORE_ONLY",
                "MP_EXTENSION_ACCEPTED",
                //no encoding on /validate: any minimal file, the images decode and the others (eg PDF) do not
                "MP_CONTENT_INVALID",
                "MP_CONTENT_VALID",
                "MP_ONLY"
                //TODO MP_EXTENSION_REJECTED and MP_NO_EXTENSION, to be added in next iteration, when the filename is mutated (now it always has the extension of the file sent)
            )
        ) { args: MutableList<String> ->

            setOption(args, "enableMultipartFormDataSupport", "true")

            val solution = initAndRun(args)

            assertTrue(solution.individuals.size >= 1)

            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/bbmp/text", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/bbmp/store", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 400, "/api/bbmp/validate", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/bbmp/validate", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/bbmp/multipart-only", null)
            assertHasAtLeastOne(solution, HttpVerb.POST, 200, "/api/bbmp/whitelist", null)
        }
    }

    //with support disabled, multipart endpoints must not make the search crash
    @Test
    fun testBlackBoxWithoutMultipartSupport() {

        runBlackBoxEM(OutputFormat.KOTLIN_JUNIT_5, "BBMultipartEM_NoSupport", 20, 3, false) { args ->

            setOption(args, "enableMultipartFormDataSupport", "false")

            val solution = initAndRun(args)
            assertTrue(solution.individuals.size >= 1)
        }
    }
}
