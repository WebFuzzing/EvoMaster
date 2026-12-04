package org.evomaster.e2etests.spring.openapi.v3.sharedsut

import com.foo.rest.examples.spring.openapi.v3.sharedsut.SharedSutController
import org.evomaster.client.java.instrumentation.staticstate.ExecutionTracer
import org.evomaster.client.java.instrumentation.staticstate.MethodReplacementPreserveSemantics
import org.evomaster.core.output.OutputFormat
import org.evomaster.e2etests.spring.openapi.v3.SpringTestBase
import org.evomaster.e2etests.utils.E2ETestConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory
import org.junit.platform.launcher.listeners.SummaryGeneratingListener
import org.junit.runner.JUnitCore
import java.io.File

class SharedSutEMTest : SpringTestBase() {
    companion object {
        @BeforeAll
        @JvmStatic
        fun init() = initClass(SharedSutController())
    }

    @ParameterizedTest
    @EnumSource(names = ["JAVA_JUNIT_4", "KOTLIN_JUNIT_4", "JAVA_JUNIT_5", "KOTLIN_JUNIT_5"])
    fun generatedSuitesShareSut(outputFormat: OutputFormat) {
        val outputFolder = "SharedSut_$outputFormat"
        val pkg = "org.foo.sharedsut.${outputFormat.name.lowercase()}"
        val suiteName = "$pkg.GeneratedTest"
        val config = E2ETestConfig(outputFolder, suiteName, 100).withOutputFormat(outputFormat)

        runTestHandlingFlaky(config) { args ->
            setOption(args, "testSuiteLifecycle", "SHARED_SUT")
            setOption(args, "maxTestsPerTestSuite", "1")
            setOption(args, "dtoForRequestPayload", "false")
            val solution = initAndRun(args)
            assertTrue(solution.individuals.size >= 2, "At least two tests are needed to create separate suites")
        }

        val packageDir = File(outputFolderPath(outputFolder), pkg.replace('.', '/'))
        val extension = if (outputFormat.isJava()) "java" else "kt"
        val baseFile = File(packageDir, "GeneratedTest_SharedSutBase.$extension")
        val aggregateFile = File(packageDir, "GeneratedTest_SharedSutSuite.$extension")
        assertTrue(baseFile.isFile, "Shared base was not generated")
        val suiteFiles = packageDir.listFiles { file ->
            file.extension == extension && file.name != baseFile.name && file.name != aggregateFile.name
        }!!.sortedBy { it.name }
        assertTrue(suiteFiles.size >= 2, "Expected at least two generated suites")

        ExecutionTracer.setKillSwitch(false)
        MethodReplacementPreserveSemantics.shouldPreserveSemantics = true
        compile(outputFolder, outputFormat)
        SharedSutController.starts.set(0)
        SharedSutController.stops.set(0)
        SharedSutController.resets.set(0)
        val testCount = if (outputFormat.isJUnit4()) {
            assertTrue(aggregateFile.isFile, "JUnit 4 aggregate suite was not generated")
            val result = JUnitCore.runClasses(Class.forName("$pkg.GeneratedTest_SharedSutSuite"))
            assertEquals(0, result.failureCount, result.failures.toString())
            assertEquals(suiteFiles.size, result.runCount)
            result.runCount
        } else {
            val selected = suiteFiles.take(2).map { selectClass("$pkg.${it.nameWithoutExtension}") }
            val request = LauncherDiscoveryRequestBuilder.request().selectors(selected).build()
            val listener = SummaryGeneratingListener()
            LauncherFactory.create().execute(request, listener)
            val summary = listener.summary
            assertEquals(0L, summary.containersFailedCount, summary.failures.toString())
            assertEquals(0L, summary.testsFailedCount, summary.failures.toString())
            assertEquals(2L, summary.testsSucceededCount)
            summary.testsSucceededCount.toInt()
        }
        assertEquals(1, SharedSutController.starts.get())
        assertEquals(1, SharedSutController.stops.get())
        assertEquals(testCount, SharedSutController.resets.get())
    }
}
