package org.evomaster.core.output.service

import com.google.inject.AbstractModule
import com.google.inject.Guice
import com.google.inject.Injector
import com.google.inject.Provider
import com.netflix.governator.guice.LifecycleInjector
import com.sun.net.httpserver.HttpServer
import io.restassured.RestAssured
import org.evomaster.core.BaseModule
import org.evomaster.core.EMConfig
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.output.Termination
import org.evomaster.core.output.TestSuiteFileName
import org.evomaster.core.output.compiler.CompilerForTestGenerated
import org.evomaster.core.problem.rest.data.RestIndividual
import org.evomaster.core.problem.rest.service.CallGraphService
import org.evomaster.core.search.Solution
import org.evomaster.test.utils.py.PyLoader
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class TestSuiteWriterTest{

    @Test
    fun testSharedSutBaseAndSuitesCompile() {
        for (format in listOf(OutputFormat.JAVA_JUNIT_5, OutputFormat.KOTLIN_JUNIT_5)) {
            val injector = getInjector()
            val config = injector.getInstance(EMConfig::class.java)
            config.outputFormat = format
            config.outputFolder = "$baseTargetFolder/shared_$format"
            val pkg = if (format.isJava()) "sharedjava" else "sharedkotlin"
            config.outputFilePrefix = "$pkg.SharedTest"
            config.outputFileSuffix = ""
            config.testSuiteLifecycle = EMConfig.TestSuiteLifecycle.SHARED_SUT
            val solution = getEmptySolution(config)
            val writer = injector.getInstance(TestSuiteWriter::class.java)
            val baseName = writer.sharedBaseName(solution)
            val suites = listOf("First", "Second").map { suffix ->
                writer.convertToCompilableTestCode(
                    solution, TestSuiteFileName("$pkg.$suffix"), "", FakeController::class.qualifiedName, null, baseName
                )
            }
            val folder = File(config.outputFolder)
            folder.deleteRecursively()
            writer.writeSharedSutSuites(suites, solution, FakeController::class.qualifiedName, null)

            suites.forEach { suite ->
                val file = File(folder, suite.testSuitePath)
                val test = if (format.isJava())
                    "@Test public void generatedTest() { assertNotNull(controller); assertNotNull(baseUrlOfSut); }"
                else
                    "@Test fun generatedTest() { assertNotNull(controller); assertNotNull(baseUrlOfSut) }"
                val source = file.readText()
                val end = source.lastIndexOf('}')
                file.writeText(source.substring(0, end) + "    $test\n" + source.substring(end))
            }

            val base = File(folder, baseName.getAsPath(format)).readText()
            assertTrue(base.contains("getOrComputeIfAbsent"))
            assertTrue(base.contains("resetStateOfSUT()"))
            assertTrue(base.contains("@BeforeEach"))
            assertTrue(base.contains("initClass()"))
            assertTrue(base.contains("tearDown()"))
            assertTrue(suites.all { !it.code.contains("startSut()") && !it.code.contains("stopSut()") })
            CompilerForTestGenerated.compile(format, folder, File("target/test-classes"))
        }
    }

    /*
        Generated files during the tests should always be somewhere
        under the "target" folder. Reason:
        - it is under .gitignore
        - "mvn clean" will remove them
     */
    private val baseTargetFolder = "target/TestSuiteWriterTest"

    private class ReducedModule : AbstractModule(){
        override fun configure() {
            //point here is to avoid connections to SUT...
            bind(TestCaseWriter::class.java)
                    .to(RestTestCaseWriter::class.java)
                    .asEagerSingleton()

            bind(PartialOracles::class.java)
                    .asEagerSingleton()

            //will crash if methods called on it
            bind(CallGraphService::class.java)
                // avoid dependency injection on the instance, as it would require Sampler and 30+ other dependencies
                .toProvider(object : Provider<CallGraphService> {
                    override fun get(): CallGraphService {
                        return CallGraphService() // Created without Guice injection
                    }
                })
        }
    }

    private fun getInjector() : Injector {
        //Issue with @PostConstruct in CallGraphService
        //        val injector = LifecycleInjector.builder()
//                .withModules(BaseModule(), ReducedModule())
//                .build().createInjector()
        val injector = Guice.createInjector(BaseModule(arrayOf("--blackBox","false")), ReducedModule())
        return injector
    }

    @Test
    fun testEmptySuite(){

        val injector = getInjector()

        val config = injector.getInstance(EMConfig::class.java)
        config.createTests = true
        config.outputFormat = OutputFormat.KOTLIN_JUNIT_5
        config.outputFolder = "$baseTargetFolder/empty_suite"
        config.outputFilePrefix = "Foo_testEmptySuite"
        config.outputFileSuffix = ""

        val solution = getEmptySolution(config)


        //make sure we delete any existing folder from previous test runs
        val srcFolder = File(config.outputFolder)
        srcFolder.deleteRecursively()

        //this is what used by Maven and IntelliJ
        val testClassFolder = File("target/test-classes")
        val expectedCompiledFile = testClassFolder.toPath()
                .resolve("${config.outputFilePrefix}.class")
                .toFile()
        expectedCompiledFile.delete()
        assertFalse(expectedCompiledFile.exists())


        val writer = injector.getInstance(TestSuiteWriter::class.java)


        //write the test suite
        writer.writeTests(solution, FakeController::class.qualifiedName!!, null)

        //the .kt file should exist, but .class not yet
        assertFalse(expectedCompiledFile.exists())

        CompilerForTestGenerated.compile(
                OutputFormat.KOTLIN_JUNIT_5,
                srcFolder,
                testClassFolder
                )

        //now the compiled file should exist
        assertTrue(expectedCompiledFile.exists())

        /*
            as compiled directly into a folder of the classpath, current
            classloader should be able to load it
         */
        val testSuiteClass = this.javaClass.classLoader.loadClass(config.outputFilePrefix)

        val methods = testSuiteClass.declaredMethods
        assertTrue(methods.any { it.name == "initClass" })
        assertTrue(methods.any { it.name == "tearDown" })
        assertTrue(methods.any { it.name == "initTest" })
    }

    @Test
    fun testGeneratedSuiteDoesNotAddAnImplicitContentTypeCharset(@TempDir directory: Path) {
        val injector = getInjector()
        val config = injector.getInstance(EMConfig::class.java)
        config.createTests = true
        config.problemType = EMConfig.ProblemType.REST
        config.outputFormat = OutputFormat.JAVA_JUNIT_5
        config.outputFolder = directory.resolve("src").toString()
        config.outputFilePrefix = "ContentTypeProbe"
        config.outputFileSuffix = ""
        val writer = injector.getInstance(TestSuiteWriter::class.java)
        writer.writeTests(getEmptySolution(config), FakeController::class.qualifiedName!!, null)

        val classes = directory.resolve("compiled")
        CompilerForTestGenerated.compile(config.outputFormat, File(config.outputFolder), classes.toFile())
        val received = LinkedBlockingQueue<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") {
            received.add(it.requestHeaders.getFirst("Content-Type"))
            it.requestBody.close()
            it.sendResponseHeaders(204, -1)
            it.close()
        }
        val previousConfig = RestAssured.config
        val previousEncoding = RestAssured.urlEncodingEnabled
        server.start()
        try {
            URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
                loader.loadClass(config.outputFilePrefix).getMethod("initClass").invoke(null)
                val url = "http://127.0.0.1:${server.address.port}/"
                for (contentType in listOf("application/json", "application/json; charset=UTF-8", "application/octet-stream")) {
                    RestAssured.given().contentType(contentType).body("{}").post(url).then().statusCode(204)
                    assertEquals(contentType.lowercase().replace(" ", ""),
                        received.poll(5, TimeUnit.SECONDS)?.lowercase()?.replace(" ", ""))
                }
            }
        } finally {
            RestAssured.config = previousConfig
            RestAssured.urlEncodingEnabled = previousEncoding
            server.stop(0)
        }
    }

    @Test
    fun testPythonCreatesPythonUtilsFile(){

        val injector = getInjector()

        val config = injector.getInstance(EMConfig::class.java)
        config.createTests = true
        config.outputFormat = OutputFormat.PYTHON_UNITTEST
        config.outputFolder = "$baseTargetFolder/python_utils"
        config.outputFilePrefix = "Foo_testPythonUtils"
        config.outputFileSuffix = ""

        val solution = getEmptySolution(config)

        //make sure we delete any existing folder from previous test runs
        val srcFolder = File(config.outputFolder)
        srcFolder.deleteRecursively()

        val writer = injector.getInstance(TestSuiteWriter::class.java)
        //write the test suite
        writer.writeTests(solution, FakeController::class.qualifiedName!!, null)

        // the requirements file should exist
        val requirementsFile = Paths.get("${config.outputFolder}/${TestSuiteWriter.pythonUtilsFilename}")
        assertTrue(Files.exists(requirementsFile))

        val generatedUtils = String(Files.readAllBytes(requirementsFile))
        assertTrue(generatedUtils == PyLoader::class.java.getResource("/${TestSuiteWriter.pythonUtilsFilename}").readText())
    }

    @Test
    fun testEmptySuiteWithEnabledEnvVar(){

        val injector = getInjector()

        val config = injector.getInstance(EMConfig::class.java)
        config.createTests = true
        config.outputFormat = OutputFormat.KOTLIN_JUNIT_5
        config.outputFolder = "$baseTargetFolder/empty_suite_use_env_var"
        config.outputFilePrefix = "Foo_testEmptySuiteUseEnvVar"
        config.outputFileSuffix = ""
        config.useEnvVarsForPathInTests = true
        config.jdkEnvVarName = "JAVA_HOME_FAKE"
        config.sutDistEnvVarName = "WFC_HOME_FAKE"
        config.sutJarEnvVarName = "fake-sut.jar"

        val solution = getEmptySolution(config)


        //make sure we delete any existing folder from previous test runs
        val srcFolder = File(config.outputFolder)
        srcFolder.deleteRecursively()

        //this is what used by Maven and IntelliJ
        val testClassFolder = File("target/test-classes")
        val expectedCompiledFile = testClassFolder.toPath()
            .resolve("${config.outputFilePrefix}.class")
            .toFile()
        expectedCompiledFile.delete()
        assertFalse(expectedCompiledFile.exists())


        val writer = injector.getInstance(TestSuiteWriter::class.java)


        //write the test suite
        writer.writeTests(solution, FakeController::class.qualifiedName!!, null)

        val generatedTest = Paths.get("${config.outputFolder}/${config.outputFilePrefix}.kt")
        assertTrue(Files.exists(generatedTest))

        /*
            here, we only check the generated in text
            as it requires to use method in SutHandler
         */
        val testContent = String(Files.readAllBytes(generatedTest))
        val expectedJdkPath = "org.evomaster.core.output.service.FakeController(extractSutJarNameWithEnvVarName(\"${config.sutDistEnvVarName}\", \"${config.sutJarEnvVarName}\"))"
        val expectedSutPath = ".setJavaCommand(extractJDKPathWithEnvVarName(\"${config.jdkEnvVarName}\"))"

        assertTrue(testContent.contains(expectedJdkPath))
        assertTrue(testContent.contains(expectedSutPath))
    }

    private fun getEmptySolution(config: EMConfig): Solution<RestIndividual> {
        return Solution<RestIndividual>(
            mutableListOf(),
            config.outputFilePrefix,
            config.outputFileSuffix,
            Termination.NONE,
            listOf(),
            listOf()
        )
    }

}
