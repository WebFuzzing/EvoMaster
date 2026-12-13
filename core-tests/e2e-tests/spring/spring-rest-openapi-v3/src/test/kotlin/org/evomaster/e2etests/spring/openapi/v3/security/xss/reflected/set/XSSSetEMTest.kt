package org.evomaster.e2etests.spring.openapi.v3.security.xss.reflected.set

import com.foo.rest.examples.spring.openapi.v3.security.xss.reflected.set.XSSSetController
import com.webfuzzing.commons.faults.DefinedFaultCategory
import org.evomaster.core.EMConfig
import org.evomaster.core.problem.enterprise.DetectedFaultUtils
import org.evomaster.e2etests.spring.openapi.v3.SpringTestBase
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

class XSSSetEMTest : SpringTestBase() {

    companion object {
        @BeforeAll
        @JvmStatic
        fun init() {
            val config = EMConfig()
            config.instrumentMR_NET = false
            initClass(XSSSetController(), config)
        }
    }

    @Test
    fun testXSSReflectedEM() {
        runTestHandlingFlakyAndCompilation(
            "XSSSetEMTest",
            50,
        ) { args: MutableList<String> ->

            setOption(args, "security", "true")
            setOption(args, "xss", "true")


            val solution = initAndRun(args)

            Assertions.assertTrue(solution.individuals.isNotEmpty())

            val faultsCategories = DetectedFaultUtils.getDetectedFaultCategories(solution)
            val faults = DetectedFaultUtils.getDetectedFaults(solution)

            Assertions.assertTrue(DefinedFaultCategory.SECURITY_XSS_INJECTION in faultsCategories)

            Assertions.assertTrue(faults.any {
                it.category == DefinedFaultCategory.SECURITY_XSS_INJECTION
                        && it.operationId == "POST:/api/xss/set/comment"
            })
        }
    }
}