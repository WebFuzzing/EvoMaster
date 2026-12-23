package org.evomaster.core.output.service

import com.google.inject.Inject
import junit.framework.TestSuite
import org.evomaster.client.java.controller.api.dto.database.operations.*
import org.evomaster.client.java.instrumentation.shared.ExternalServiceSharedUtils
import org.evomaster.core.EMConfig
import org.evomaster.core.database.sql.schema.TableId
import org.evomaster.core.llm.service.LlmService
import org.evomaster.core.output.*
import org.evomaster.core.output.asyncapi.KafkaTestClientEmitter
import org.evomaster.core.output.TestWriterUtils.getWireMockVariableName
import org.evomaster.core.output.TestWriterUtils.handleDefaultStubForAsJavaOrKotlin
import org.evomaster.core.output.dto.DtoWriter
import org.evomaster.core.problem.api.ApiWsIndividual
import org.evomaster.core.problem.enterprise.service.EnterpriseSampler
import org.evomaster.core.problem.externalservice.httpws.HttpExternalServiceAction
import org.evomaster.core.problem.externalservice.httpws.HttpWsExternalService
import org.evomaster.core.problem.externalservice.httpws.service.HttpWsExternalServiceHandler
import org.evomaster.core.problem.rest.BlackBoxUtils
import org.evomaster.core.problem.rest.data.RestIndividual
import org.evomaster.core.problem.security.service.HttpCallbackVerifier
import org.evomaster.core.remote.service.RemoteController
import org.evomaster.core.search.Solution
import org.evomaster.core.search.gene.interfaces.UserExamplesGene
import org.evomaster.core.search.service.Sampler
import org.evomaster.core.search.service.Statistics
import org.evomaster.core.search.service.time.SearchTimeController
import org.evomaster.core.utils.TimeUtils
import org.evomaster.test.utils.EMTestUtils
import org.evomaster.test.utils.SeleniumEMUtils
import org.evomaster.test.utils.js.JsLoader
import org.evomaster.test.utils.py.PyLoader
import org.junit.runners.Suite
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.ZonedDateTime


/**
 * Given a Solution as input, convert it to a string representation of
 * the tests that can be written to file and be compiled
 */
class TestSuiteWriter {

    companion object {

        const val jsImport = "EM"

        /**
         * variable name of Sut handler
         */
        const val controller = "controller"
        const val driver = "driver"

        private const val pythonUtilsFilenameNoExtension = "em_test_utils"
        const val pythonUtilsFilename = "$pythonUtilsFilenameNoExtension.py"
        const val javascriptUtilsFilename = "EMTestUtils.js"

        /**
         * Names of the variables, generated into each test suite, holding the per-HTTP-call
         * client timeout. Same source as the fuzzing 'tcpTimeoutMs' option. Two unit-specific
         * variants, as different output formats need different units.
         */
        const val httpTimeoutVarMs = "EM_HTTP_TIMEOUT_MS"     // milliseconds (JS/superagent)
        const val httpTimeoutVarSeconds = "EM_HTTP_TIMEOUT_S" // seconds (Python/requests)

        private val log: Logger = LoggerFactory.getLogger(TestSuiteWriter::class.java)

        const val baseUrlOfSut = "baseUrlOfSut"
        private const val fixtureClass = "ControllerFixture"
        private const val fixture = "_fixture"
        private const val browser = "browser"
        private var containsDtos = false

        private const val EXTRACT_JDK_PATH_ENV_VAR_METHOD = "extractJDKPathWithEnvVarName"
        private const val EXTRACT_SUT_PATH_ENV_VAR_METHOD = "extractSutJarNameWithEnvVarName"

    }

    @Inject
    private lateinit var config: EMConfig

    @Inject
    private lateinit var searchTimeController: SearchTimeController

    @Inject
    private lateinit var testCaseWriter: TestCaseWriter

    @Inject
    private lateinit var partialOracles: PartialOracles

    @Inject(optional = true)
    private lateinit var sampler: Sampler<*>

    @Inject(optional = true)
    private lateinit var remoteController: RemoteController

    @Inject
    private lateinit var externalServiceHandler: HttpWsExternalServiceHandler

    @Inject
    private lateinit var httpCallbackVerifier: HttpCallbackVerifier

    @Inject
    private lateinit var llmService: LlmService

    @Inject
    private lateinit var statistics: Statistics

    /**
     * write each test suite of [suites] to a separate, self-contained file, with its own SUT instance.
     */
    fun writeSuites(suites: List<TestSuiteCode>) {
        suites.forEach { suite -> writeTests(suite) }
    }

    /**
     * write test [suites] that share a single SUT instance to reduce the overhead
     * of starting and stopping the SUT.
     * Note that this option is currently supported only for JUnit 4 and JUnit 5.
     */
    fun writeSharedSutSuites(suites: List<TestSuiteCode>, solution: Solution<*>, controllerName: String?, controllerInput: String?, timestamp: String = ""){
        val format = config.outputFormat
        if (!format.isJUnit())
            throw IllegalArgumentException("Only JUnit suites can be written with shared sut settings.")

        if (format.isJUnit4()){
            writeSharedSutSuitesForJunit4(suites, solution, controllerName, controllerInput, timestamp)
        }else if (format.isJUnit5()){
            writeSharedSutSuitesForJunit5(suites, solution, controllerName, controllerInput, timestamp)
        }else{
            throw IllegalArgumentException("Shared suit settings for $format have not be supported yet.")
        }
    }

    fun writeTests(testSuiteCode: TestSuiteCode){
        saveToDisk(testSuiteCode.code, Paths.get(config.outputFolder, testSuiteCode.testSuitePath))
    }

    fun writeTests(
        solution: Solution<*>,
        controllerName: String?,
        controllerInput: String?,
        snapshotTimestamp: String = ""
    ) {

        val name = solution.getFileName()
        val content = convertToCompilableTestCode(solution, name, snapshotTimestamp, controllerName, controllerInput)
        saveToDisk(content.code, getTestSuitePath(name, config))
    }

    /**
     * write tests during seeding
     */
    fun writeTestsDuringSeeding(solution: Solution<*>,
                                controllerName: String?,
                                controllerInput: String?,
                                snapshotTimestamp: String = ""){

        if (!config.exportTestCasesDuringSeeding || solution.individualsDuringSeeding.isEmpty()) return

        val solutionDuringSeeding = solution.extractSolutionDuringSeeding()
        writeTests(solutionDuringSeeding, controllerName, controllerInput, snapshotTimestamp)

    }

    /**
     * Writes the test classes, a base that resets the SUT before each test, and an aggregate
     * suite that starts and stops the SUT once. [solution] covers all split test classes.
     *
     * Running an individual generated test class or test method directly fails because it
     * bypasses the aggregate suite, which is responsible for starting the shared SUT.
     * Select only the aggregate in Maven Surefire to run its lifecycle and avoid running
     * the test classes twice: `mvn -Dtest=Example_SharedSutSuite test`.
     */
    fun writeSharedSutSuitesForJunit4(suites: List<TestSuiteCode>, solution: Solution<*>, controllerName: String?, controllerInput: String?, timestamp: String = ""){
        if (suites.isEmpty()) return
        val base = sharedBaseName(solution)
        writeSharedBase(solution, base, timestamp, controllerName, controllerInput)
        writeSuites(suites)
        writeSharedJunit4Suite(solution, suites, base)
    }

    /** JUnit 4 suites must be run through this aggregate to share one SUT lifecycle. */
    private fun writeSharedJunit4Suite(solution: Solution<*>, suites: List<TestSuiteCode>, base: TestSuiteFileName) {
        val name = TestSuiteFileName(solution.getFileName().name + "_SharedSutSuite")
        val lines = Lines(config.outputFormat)
        if (name.hasPackage()) {
            addStatement("package ${name.getPackage()}", lines)
            lines.addEmpty()
        }
        listOf("org.junit.BeforeClass", "org.junit.AfterClass", "org.junit.runner.RunWith", "org.junit.runners.Suite")
            .forEach { addImport(it, lines) }
        lines.addEmpty()
        lines.addSingleCommentLine("Run this suite to execute the generated tests with one shared SUT lifecycle.")
        val suiteClasses = suites.joinToString(", ") {
            if (config.outputFormat.isJava()) "${it.testSuiteName}.class" else "${it.testSuiteName}::class"
        }
        if (config.outputFormat.isJava()) {
            lines.add("@RunWith(Suite.class)")
            lines.add("@Suite.SuiteClasses({$suiteClasses})")
            lines.add("public class ${name.getClassName()} {")
            lines.indented {
                lines.add("@BeforeClass public static void startSharedSut() { ${base.name}.initClass(); }")
                lines.add("@AfterClass public static void stopSharedSut() { ${base.name}.tearDown(); }")
            }
            lines.add("}")
        } else {
            lines.add("@RunWith(Suite::class)")
            lines.add("@Suite.SuiteClasses($suiteClasses)")
            lines.add("class ${name.getClassName()} {")
            lines.indented {
                lines.add("companion object {")
                lines.indented {
                    lines.add("@BeforeClass @JvmStatic fun startSharedSut() { ${base.name}.initClass() }")
                    lines.add("@AfterClass @JvmStatic fun stopSharedSut() { ${base.name}.tearDown() }")
                }
                lines.add("}")
            }
            lines.add("}")
        }
        saveToDisk(lines.toString(), getTestSuitePath(name, config))
    }

    fun writeSharedSutSuitesForJunit5(suites: List<TestSuiteCode>, solution: Solution<*>, controllerName: String?, controllerInput: String?, timestamp: String = ""){
        if (suites.isEmpty()) return
        writeBaseTestForJunit5(solution, sharedBaseName(solution), timestamp, controllerName, controllerInput)
        writeSuites(suites)
    }

    fun sharedBaseName(solution: Solution<*>) = TestSuiteFileName(solution.getFileName().name + "_SharedSutBase")

    fun convertToCompilableTestCode(
        solution: Solution<*>,
        testSuiteFileName: TestSuiteFileName,
        timestamp: String = "",
        controllerName: String?,
        controllerInput: String?,
        sharedBase: TestSuiteFileName? = null
    ): TestSuiteCode {

        val lines = Lines(config.outputFormat)
        val testSuiteOrganizer = TestSuiteOrganizer(config, llmService)

        val shared = sharedBase != null
        header(solution, testSuiteFileName, lines, timestamp, controllerName, baseName = sharedBase)

        if (!config.outputFormat.isJavaScript()) {
            /*
                In Java/Kotlin/C# the tests are inside a class, but not in JS
             */
            lines.indent()
        }

        classFields(lines, config.outputFormat)

        if (!shared) {
            beforeAfterMethods(solution, controllerName, controllerInput, lines, config.outputFormat, testSuiteFileName)
        }

        val tests = TimeUtils.measureTimeMillis(
            {ms, _ -> statistics.reportTimeSpentInChoosingTestNames(ms)},
            {testSuiteOrganizer.createSortedTestCases(solution, testCaseWriter)}
        )

        val testSuitePath = getTestSuitePath(testSuiteFileName, config)

        val tc = tests.mapNotNull { test ->

            // catch writing problems on an individual test case basis
            val testLines = try {
                if (config.outputFormat.isCsharp())
                    testCaseWriter.convertToCompilableTestCode(test, "$fixture.$baseUrlOfSut", testSuitePath)
                else
                    testCaseWriter.convertToCompilableTestCode(test, baseUrlOfSut, testSuitePath)
            } catch (ex: Exception) {
                log.warn(
                    "A failure has occurred in writing test ${test.name}. \n "
                            + "Exception: ${ex.localizedMessage} \n"
                            + "At ${ex.stackTrace.joinToString(separator = " \n -> ")}. "
                )
                assert(false) // in our tests, this should not happen... but should not crash in production
                Lines(config.outputFormat)
            }

            if(testLines.isEmpty()){
                null
            } else {
                lines.addEmpty(2)

                val start = lines.nextLineNumber()
                lines.add(testLines)
                val end = lines.nextLineNumber() - 1

                val examples = test.test.individual.getAllActiveUsedExamples()
                    .filterIsInstance<UserExamplesGene>()
                    .mapNotNull { it.getValueName() }
                    .toSet()
                TestCaseCode(test.name,test.test,testLines.toString(), start, end, examples)
            }
        }

        if (!config.outputFormat.isJavaScript()) {
            lines.deindent()
        }

        footer(lines)

        // additional handling on generated tests
        testCaseWriter.additionalTestHandling(tests)

        return TestSuiteCode(
            testSuiteFileName.name,
            testSuiteFileName.getAsPath(config.outputFormat),
            lines.toString(),
            tc
        )
    }

    fun writeDtos(solution: Solution<*>) {
        val solutionFilename = solution.getFileName().name
        val testSuiteFileName = TestSuiteFileName(solutionFilename)
        val testSuitePath = getTestSuitePath(testSuiteFileName, config).parent
        val dtoWriter = DtoWriter(config.outputFormat)
        dtoWriter.write(testSuitePath, testSuiteFileName.getPackage(), solution)
        containsDtos = dtoWriter.containsDtos()
    }

    /**
     * Writes one shared base file and returns its generated code. The other files are the
     * generated suites, which extend this base. For Java the structure is:
     *
     * ```java
     * // Example_SharedSutBase.java (for a solution named Example)
     * @ExtendWith(Example_SharedSutBase.SharedSutExtension.class)
     * public class Example_SharedSutBase {
     *     // Shared controller, base URL, and other lifecycle state.
     *     public static void initClass() { ... } // Starts the SUT and supporting services.
     *     public static void tearDown() { ... }  // Stops them.
     *     @BeforeEach public void initTest() { ... } // Resets state before each test.
     *
     *     public static class SharedSutExtension implements BeforeAllCallback {
     *         // The root store creates one CloseableResource, which calls initClass()
     *         // when created and tearDown() when the root execution ends.
     *     }
     * }
     *
     * // Each generated suite is in its own file.
     * public class GeneratedSuite extends Example_SharedSutBase {
     *     // Generated test methods.
     * }
     * ```
     *
     * Kotlin output has the same structure in `.kt` files, with an open base class
     * and lifecycle state and methods in its companion object. The extension is nested
     * in the base file; it is not written as a separate file.
     */
    fun writeBaseTestForJunit5(
        solution: Solution<*>,
        name: TestSuiteFileName,
        timestamp: String = "",
        controllerName: String?,
        controllerInput: String?
    ): TestSuiteCode {
        require(config.outputFormat.isJUnit5()) { "The shared test base requires JUnit 5 output." }
        return writeSharedBase(solution, name, timestamp, controllerName, controllerInput)
    }

    private fun writeSharedBase(solution: Solution<*>, name: TestSuiteFileName, timestamp: String, controllerName: String?, controllerInput: String?): TestSuiteCode {
        val lines = Lines(config.outputFormat)
        header(solution, name, lines, timestamp, controllerName, isBaseClass = true)
        lines.indent()
        classFields(lines, config.outputFormat)
        beforeAfterMethods(solution, controllerName, controllerInput, lines, config.outputFormat, name, sharedBase = true)
        if (config.outputFormat.isJUnit5()) sharedSutExtension(lines, name)
        lines.deindent()
        footer(lines)

        val base = TestSuiteCode(name.name, name.getAsPath(config.outputFormat), lines.toString(), emptyList())
        writeTests(base)
        return base
    }

    private fun sharedSutExtension(lines: Lines, name: TestSuiteFileName) {
        val base = name.getClassName()
        lines.addEmpty(2)
        lines.addSingleCommentLine("Each test class invokes this extension, but the root store holds one shared resource.")
        lines.addSingleCommentLine("That resource starts one SUT instance and stops it when the root store closes.")
        if (config.outputFormat.isJava()) {
            lines.add("public static class SharedSutExtension implements BeforeAllCallback {")
            lines.indented {
                lines.add("private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(SharedSutExtension.class);")
                lines.add("@Override")
                lines.add("public void beforeAll(ExtensionContext context) {")
                lines.indented {
                    lines.add("""context.getRoot().getStore(NAMESPACE).getOrComputeIfAbsent("SUT", key -> new SharedSut(), SharedSut.class);""")
                }
                lines.add("}")
                lines.add("private static class SharedSut implements ExtensionContext.Store.CloseableResource {")
                lines.indented {
                    lines.add("SharedSut() { $base.initClass(); }")
                    lines.add("@Override public void close() { $base.tearDown(); }")
                }
                lines.add("}")
            }
            lines.add("}")
        } else {
            lines.add("class SharedSutExtension : BeforeAllCallback {")
            lines.indented {
                lines.add("companion object {")
                lines.indented {
                    lines.add("private val namespace = ExtensionContext.Namespace.create(SharedSutExtension::class.java)")
                }
                lines.add("}")
                lines.add("override fun beforeAll(context: ExtensionContext) {")
                lines.indented {
                    lines.add("""context.root.getStore(namespace).getOrComputeIfAbsent("SUT", { SharedSut() }, SharedSut::class.java)""")
                }
                lines.add("}")
                lines.add("private class SharedSut : ExtensionContext.Store.CloseableResource {")
                lines.indented {
                    lines.add("init { $base.initClass() }")
                    lines.add("override fun close() { $base.tearDown() }")
                }
                lines.add("}")
            }
            lines.add("}")
        }
    }

    /**
     * Whether the driver has the Neo4j graph put back as it was at startup before each test, which the
     * generated tests then have to do too, as they do not go through the driver's controller.
     *
     * TODO in future, this should also be based on `config.employSmartDbClean`
     */
    private fun employsSmartNeo4jClean(): Boolean =
        ::remoteController.isInitialized && remoteController.getCachedSutInfo()?.employSmartNeo4jClean == true

    private fun handleResetDatabaseInput(solution: Solution<*>): String {
        if(sampler !is EnterpriseSampler<*>){
            throw IllegalArgumentException("Not dealing with an enterprise application")
        }
        if (!config.outputFormat.isJavaOrKotlin())
            throw IllegalStateException("DO NOT SUPPORT resetDatabased for " + config.outputFormat)

        val accessedTable = mutableSetOf<TableId>()
        solution.individuals.forEach { e ->
            //TODO will need to be refactored when supporting Web Frontend
            if (e.individual is ApiWsIndividual) {
                accessedTable.addAll(e.individual.getInsertTableNames())
            }
            e.fitness.databaseExecutions.values.forEach { de ->
                accessedTable.addAll(de.insertedData.map { it.key })
                accessedTable.addAll(de.updatedData.map { it.key })
                accessedTable.addAll(de.deletedData)
            }
        }
        val all = (sampler as EnterpriseSampler).extractFkTables(accessedTable)

        val schema = remoteController.getCachedSutInfo()?.sqlSchemaDto

        val tableNamesInSchema = schema
            ?.tables
            ?.map { TableId.fromDto(schema.databaseType, it.id) }
            ?.toSet()
            ?: setOf()

        val missingTables = all.filter { x ->  tableNamesInSchema.none { y -> y == x } }.sortedBy { it.name }
        if(missingTables.isNotEmpty()){
            /*
                Weird case... but actually seen it in familie-ba-sak, regarding table "task", which is in the migration
                files (V9) but then somehow doesn't show up in the database...
                TODO should investigate what the heck is happening there
             */
            log.warn("Some SQL commands have referred to tables that do not seem to appear in the database schema: " +
                    "${missingTables.joinToString(", ")}")
        }

        val input = if(all.isEmpty()) ""
            else all.filter { x -> tableNamesInSchema.any{y -> y == x} }
                .map{it.getFullQualifyingTableName()}
                .sorted()
                .joinToString(",") { "\"$it\"" }

        return when {
            config.outputFormat.isJava() -> "Arrays.asList($input)"
            config.outputFormat.isKotlin() -> "listOf($input)"
            else -> throw IllegalStateException("DO NOT SUPPORT resetDatabased for " + config.outputFormat)
        }
    }


    private fun saveToDisk(
        testFileContent: String,
        path: Path
    ) {
        Files.createDirectories(path.parent)
        Files.deleteIfExists(path)
        Files.createFile(path)

        path.toFile().appendText(testFileContent)
    }

    private fun getTestSuitePath(testSuiteFileName: TestSuiteFileName, config: EMConfig) : Path{
        return Paths.get(config.outputFolder, testSuiteFileName.getAsPath(config.outputFormat));
    }

    private fun removeFromDisk(
        config: EMConfig,
        testSuiteFileName: TestSuiteFileName
    ) {

        val path = Paths.get(config.outputFolder, testSuiteFileName.getAsPath(config.outputFormat))

        Files.deleteIfExists(path)
    }

    private fun classDescriptionEmptyLine(lines: Lines) {
        if (config.outputFormat.isJava()) {
            lines.add(" * <br>")
        } else {
            lines.addBlockCommentLine(" ")
        }
    }

    private fun escapeDocs(s: String): String {
        return if (config.outputFormat.isKotlin()) {
            //in Kotlin Docs, [] has special meaning
            s.replace("[", "\\[").replace("]", "\\]")
        } else {
            s
        }
    }

    private fun classDescriptionComment(solution: Solution<*>, lines: Lines, timestamp: String = "", isBaseClass: Boolean = false) {
        lines.startCommentBlock()
        lines.addBlockCommentLine(
            " This file was automatically generated by EvoMaster on ${
                escapeDocs(
                    ZonedDateTime.now().toString()
                )
            }"
        )
        classDescriptionEmptyLine(lines)

        if (timestamp != "") {
            lines.addBlockCommentLine(" ************************************ WARNING ************************************ ")
            lines.addBlockCommentLine(" * This is an snapshot of the generated tests after $timestamp seconds elapsed. *")
            lines.addBlockCommentLine(" * The execution of Evomaster has not finished. *")
            lines.addBlockCommentLine(" ********************************************************************************* ")
        }

        lines.addBlockCommentLine(" The generated test suite contains ${solution.individuals.size} tests")
        classDescriptionEmptyLine(lines)
        lines.addBlockCommentLine(" Covered targets: ${solution.overall.numberOfCoveredTargets()}")
        classDescriptionEmptyLine(lines)
        lines.addBlockCommentLine(" Used time: ${searchTimeController.getElapsedTime()}")
        classDescriptionEmptyLine(lines)
        lines.addBlockCommentLine(" Needed budget for current results: ${searchTimeController.neededBudget()}")
        classDescriptionEmptyLine(lines)
        lines.addBlockCommentLine(" ${solution.termination.comment}")
        classDescriptionEmptyLine(lines)

        if(config.couldSupportDtoForPayload() && !config.dtoForRequestPayload){
            lines.addBlockCommentLine(" ******************************** IMPORTANT ********************************")
            lines.addBlockCommentLine(" * If you are planning to modify these test cases manually, you might")
            lines.addBlockCommentLine(" * want to consider using the '--dtoForRequestPayload true' option to")
            lines.addBlockCommentLine(" * generate statically typed DTOs instead of payloads defined with strings.")
            lines.addBlockCommentLine(" ***************************************************************************")
            classDescriptionEmptyLine(lines)
        }

        if (isBaseClass) {
            lines.addBlockCommentLine(" Generated test classes extend this base to share one SUT and its lifecycle state.")
            lines.addBlockCommentLine(" The SUT is started once to avoid restarting it for every generated test class;")
            lines.addBlockCommentLine(" the inherited per-test setup still resets its state between tests.")
            if (config.outputFormat.isJUnit4()) {
                lines.addBlockCommentLine(" Run the generated _SharedSutSuite to start and stop the SUT around all classes.")
            } else {
                lines.addBlockCommentLine(" The inherited JUnit extension manages the SUT for the root test execution.")
            }
            classDescriptionEmptyLine(lines)
        }

        lines.endCommentBlock()
    }

    /**
     * This is needed for C#, in particular XUnit
     */
    private fun defineFixture(lines: Lines, controllerName: String?) {
        lines.add("public class $fixtureClass : IDisposable")

        lines.block {
            lines.addEmpty(2)
            lines.add("public ISutHandler $controller { get; private set; }")
            lines.add("public string $baseUrlOfSut { get; private set; }")

            lines.addEmpty()

            lines.add("public $fixtureClass()")
            lines.block {

                lines.addEmpty(1)
                addStatement("$controller = new $controllerName()", lines)
                addStatement("$controller.SetupForGeneratedTest()", lines)
                addStatement("$baseUrlOfSut = $controller.StartSut ()", lines)
                addStatement("Assert.NotNull($baseUrlOfSut)", lines)

            }

            lines.addEmpty()

            lines.add("public void Dispose()")
            lines.block {
                addStatement("$controller.StopSut ()", lines)
            }
        }
        lines.addEmpty()
    }

    private fun header(
        solution: Solution<*>,
        name: TestSuiteFileName,
        lines: Lines,
        timestamp: String = "",
        controllerName: String?,
        isBaseClass: Boolean = false,
        baseName: TestSuiteFileName? = null
    ) {

        val format = config.outputFormat

        if(format.isPython()){
            lines.add("#!/usr/bin/env python")
            lines.addEmpty(1)
        }

        lines.addMultiLineComment(listOf(
            "LICENSE DISCLAIMER",
            "This file has been generated by EvoMaster.",
            "The content of this file is not subject to the license of EvoMaster itself, i.e., LGPL.",
            "This generated software (i.e., the test suite in this file) can be freely used, modified, ",
            "and distributed as you see fit without any restrictions."
        ))

        if (name.hasPackage() && format.isJavaOrKotlin()) {
            addStatement("package ${name.getPackage()}", lines)
            lines.addEmpty(2)
        }

        if (format.isJUnit5()) {
            addImport("org.junit.jupiter.api.AfterAll", lines)
            addImport("org.junit.jupiter.api.BeforeAll", lines)
            addImport("org.junit.jupiter.api.BeforeEach", lines)
            addImport("org.junit.jupiter.api.Test", lines)
            addImport("org.junit.jupiter.api.Timeout", lines)
            addImport("org.junit.jupiter.api.Assertions.*", lines, true)
            if (isBaseClass) {
                addImport("org.junit.jupiter.api.extension.ExtendWith", lines)
                addImport("org.junit.jupiter.api.extension.BeforeAllCallback", lines)
                addImport("org.junit.jupiter.api.extension.ExtensionContext", lines)
            }
            if (config.useTestMethodOrder) {
                addImport("org.junit.jupiter.api.MethodOrderer", lines)
                addImport("org.junit.jupiter.api.TestMethodOrder", lines)
            }
        }
        if (format.isJUnit4()) {
            addImport("org.junit.AfterClass", lines)
            addImport("org.junit.BeforeClass", lines)
            addImport("org.junit.Before", lines)
            addImport("org.junit.Test", lines)
            addImport("org.junit.Assert.*", lines, true)
        }
        if (baseName != null && format.isKotlin()) {
            val declarations = Lines(format)
            staticVariables(null, null, declarations, solution)
            /*
             * Shared SUT suites use state and helpers declared in the base class's companion object.
             * Kotlin subclasses cannot access those companion members by inheritance, so import their
             * generated names explicitly to let the test code reference them without qualification.
             * In multiline mode, match the start of a line, optional whitespace and `private`,
             * an optional `lateinit` or `const`, then `val`, `var`, or `fun` and capture its name.
             */
            Regex("(?m)^\\s*(?:private\\s+)?(?:lateinit\\s+|const\\s+)?(?:val|var|fun)\\s+(\\w+)")
                .findAll(declarations.toString()).map { it.groupValues[1] }.distinct()
                .forEach { addImport("${baseName.name}.Companion.$it", lines) }
        }

        if (format.isJava()) {
            //in Kotlin this should not be imported
            addImport("java.util.Map", lines)
            addImport("java.util.Arrays", lines)
        }

        if (format.isJavaOrKotlin()) {

            if (config.dtoSupportedForPayload() && containsDtos) {
                val pkgPrefix = if (name.getPackage().isNotEmpty()) "${name.getPackage()}." else ""
                addImport("${pkgPrefix}dto.*", lines)
                addImport("java.util.ArrayList", lines)
            }

            addImport("java.util.List", lines)
            addImport(EMTestUtils::class.java.name +".*", lines, true)
            addImport("org.evomaster.client.java.controller.SutHandler", lines)

            if (config.problemType == EMConfig.ProblemType.ASYNCAPI
                    && KafkaTestClientEmitter.resultsIn(solution).isNotEmpty()) {
                addImport(KafkaTestClientEmitter.UTILS_CLASS + ".*", lines, true)
            }

            // BigInteger and BigDecimal
            addImport("java.math.BigDecimal", lines)
            addImport("java.math.BigInteger", lines)

            if (useRestAssured()) {
                addImport("io.restassured.RestAssured", lines)
                addImport("io.restassured.RestAssured.given", lines, true)
                addImport("io.restassured.response.ValidatableResponse", lines)
                addImport("io.restassured.config.HttpClientConfig", lines)
            }

            if ((config.isEnabledExternalServiceMocking() && solution.needWireMockServers())
                || (config.ssrf && solution.hasSsrfFaults())) {
                addImport("com.github.tomakehurst.wiremock.client.WireMock.*", lines, true)
                addImport("com.github.tomakehurst.wiremock.WireMockServer", lines)
                addImport("com.github.tomakehurst.wiremock.common.Metadata", lines)
                addImport("com.github.tomakehurst.wiremock.core.WireMockConfiguration", lines)
                addImport(
                    "com.github.tomakehurst.wiremock.extension.responsetemplating.ResponseTemplateTransformer",
                    lines
                )
            }

            if(config.isEnabledExternalServiceMocking() && solution.needsHostnameReplacement() ){
                addImport("com.alibaba.dcm.DnsCacheManipulator", lines)
            }


            if(solution.hasAnySqlAction()) {
                addImport("org.evomaster.client.java.sql.dsl.SqlDsl.sql", lines, true)
                addImport("org.evomaster.client.java.controller.api.dto.database.operations.InsertionResultsDto", lines)
                addImport(InsertionDto::class.qualifiedName!!, lines)
            }

            if(solution.hasAnyMongoAction()) {
                addImport("org.evomaster.client.java.controller.mongo.dsl.MongoDsl.mongo", lines, true)
                addImport("org.evomaster.client.java.controller.api.dto.database.operations.MongoInsertionResultsDto", lines)
                addImport(MongoInsertionDto::class.qualifiedName!!, lines)
            }

            if (solution.hasAnyRedisAction()) {
                addImport("org.evomaster.client.java.controller.redis.dsl.RedisDsl.redis", lines, true)
                addImport("org.evomaster.client.java.controller.api.dto.database.operations.RedisInsertionResultsDto", lines)
                addImport(RedisInsertionDto::class.qualifiedName!!, lines)
            }

            if (solution.hasAnyDynamoDbAction()) {
                addImport("org.evomaster.client.java.controller.dynamodb.dsl.DynamoDbDsl.dynamoDb", lines, true)
                addImport("org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbInsertionResultsDto", lines)
                addImport(DynamoDbInsertionDto::class.qualifiedName!!, lines)
            }

            if (solution.hasAnyCassandraAction()) {
                addImport("org.evomaster.client.java.controller.cassandra.dsl.CassandraDsl.cassandra", lines, true)
                addImport("org.evomaster.client.java.controller.api.dto.database.operations.CassandraInsertionResultsDto", lines)
                addImport(CassandraInsertionDto::class.qualifiedName!!, lines)
            }

            if (solution.hasAnyNeo4jAction()) {
                addImport("org.evomaster.client.java.controller.neo4j.dsl.Neo4jDsl.neo4j", lines, true)
                addImport("org.evomaster.client.java.controller.api.dto.database.operations.Neo4jInsertionResultsDto", lines)
                addImport(Neo4jDatabaseCommandsDto::class.qualifiedName!!, lines)
            }

            if (useRestAssured()) {
                addImport("io.restassured.config.JsonConfig", lines)
                addImport("io.restassured.path.json.config.JsonPathConfig", lines)
                addImport("io.restassured.config.RedirectConfig.redirectConfig", lines, true)
                addImport("io.restassured.config.EncoderConfig", lines)
                addImport("io.restassured.http.ContentType", lines)
            }

            if (config.enableBasicAssertions) {

                if(useHamcrest()) {
                    addImport("org.hamcrest.Matchers", lines, false)
                    addImport("org.hamcrest.Matchers.*", lines, true)
                }

                addImport("org.evomaster.client.java.controller.contentMatchers.NumberMatcher.*", lines, true)
                addImport("org.evomaster.client.java.controller.contentMatchers.StringMatcher.*", lines, true)
                addImport("org.evomaster.client.java.controller.contentMatchers.SubStringMatcher.*", lines, true)
            }

            if (config.problemType == EMConfig.ProblemType.WEBFRONTEND){
                addImport("org.testcontainers.containers.BrowserWebDriverContainer", lines)
                addImport("org.openqa.selenium.chrome.ChromeOptions", lines)
                addImport("org.openqa.selenium.remote.RemoteWebDriver", lines)
                addImport(SeleniumEMUtils::class.java.name + ".*", lines, true)
            }
        }

        if (format.isJavaScript()) {
            lines.add("process.env['NODE_TLS_REJECT_UNAUTHORIZED'] = '0';")
            if (format.isPlaywright()) {
                lines.add("const { test, expect } = require(\"@playwright/test\");")
            } else {
            lines.add("const superagent = require(\"superagent\");")
            // HTTP client timeout (ms)
            lines.add("const $httpTimeoutVarMs = ${config.tcpTimeoutMs};")
            }

            val jsUtils = JsLoader::class.java.getResource("/$javascriptUtilsFilename").readText()
            saveToDisk(jsUtils, Paths.get(config.outputFolder, javascriptUtilsFilename))
            lines.add("const $jsImport = require(\"./$javascriptUtilsFilename\");")

            if (controllerName != null) {
                lines.add("const $controllerName = require(\"${config.jsControllerPath}\");")
            }
            // Playwright has its own test runner and does not use Jest
            if (config.testTimeout > 0 && !format.isPlaywright()) {
                lines.add("jest.setTimeout(${config.testTimeout * 1000});")
            }
        }

        if (format.isCsharp()) {
            addUsing("System", lines)
            addUsing("System.Text", lines)
            addUsing("System.Linq", lines)
            addUsing("Xunit", lines)
            addUsing("System.Net.Http", lines)
            addUsing("System.Net.Http.Headers", lines)
            addUsing("System.Threading.Tasks", lines)
            addUsing("Newtonsoft.Json", lines)
            addUsing("EvoMaster.Controller", lines)
        }

        if (format.isPython()) {
            lines.add("import json")
            lines.add("import unittest")
            lines.add("import requests")

            if(config.sqli){
                lines.add("import time")
            }

            if (config.testTimeout > 0) {
                //see https://stackoverflow.com/questions/32309683/timeout-decorator-is-it-possible-to-disable-or-make-it-work-on-windows
                lines.add("import os")
                lines.add("if os.name == 'nt':")
                lines.indented {
                    lines.add("class timeout_decorator:")
                    lines.indented {
                        lines.add("@staticmethod")
                        lines.add("def timeout(*args, **kwargs):")
                        lines.indented {
                            lines.add("return lambda f: f # return a no-op decorator")
                        }
                    }
                }
                lines.add("else:")
                lines.indented {
                    lines.add("import timeout_decorator")
                }
            }
            lines.add("from $pythonUtilsFilenameNoExtension import *")
            // HTTP client timeout (seconds)
            lines.add("$httpTimeoutVarSeconds = ${config.tcpTimeoutMs / 1000.0}")
            val pythonUtils = PyLoader::class.java.getResource("/$pythonUtilsFilename").readText()
            saveToDisk(pythonUtils, Paths.get(config.outputFolder, pythonUtilsFilename))
        }

        when {
            format.isPython() -> lines.addEmpty(2)
            else -> lines.addEmpty(4)
        }

        classDescriptionComment(solution, lines, timestamp, isBaseClass)

        if (format.isCsharp()) {

            //TODO configured from EMConfig. possibly with termination rather in the fixture class name
            lines.add("namespace EvoMasterTests${solution.termination.suffix}{")

            lines.indent()

            defineFixture(lines, controllerName)
        }

        if (format.isJavaOrKotlin() || format.isCsharp() || format.isPython()) {
            defineClass(name, lines, isBaseClass, baseName)
            lines.addEmpty()
        }
    }

    private fun classFields(lines: Lines, format: OutputFormat) {
        if (format.isCsharp()) {
            lines.addEmpty()
            addStatement("private $fixtureClass $fixture", lines)
            lines.addEmpty()
        }
    }

    private fun getJaCoCoInit(): String {
        if (config.jaCoCoAgentLocation.isNotBlank()) {
            val agent = config.jaCoCoAgentLocation.replace("\\", "\\\\")
            val cli = config.jaCoCoCliLocation.replace("\\", "\\\\")
            val exec = config.jaCoCoOutputFile.replace("\\", "\\\\")
            val port = config.jaCoCoPort
            return ".setJaCoCo(\"$agent\",\"$cli\",\"${exec}\",$port)"
        }
        return ""
    }

    private fun getJavaCommand(): String {
        if (config.useEnvVarsForPathInTests){
            return ".setJavaCommand($EXTRACT_JDK_PATH_ENV_VAR_METHOD(\"${config.jdkEnvVarName}\"))"
        }

        if (config.javaCommand != "java") {
            val java = config.javaCommand.replace("\\", "\\\\")
            return ".setJavaCommand(\"$java\")"
        }
        return ""
    }

    private fun staticVariables(
        controllerName: String?,
        controllerInput: String?,
        lines: Lines,
        solution: Solution<*>,
        sharedBase: Boolean = false
    ) {

        if (sharedBase) {
            val declarations = Lines(config.outputFormat)
            staticVariables(controllerName, controllerInput, declarations, solution)
            val visibility = if (config.outputFormat.isJava()) "protected" else "internal"
            declarations.toString().trimEnd('\n').split('\n').forEach {
                lines.add(it.replace(Regex("^(\\s*)private\\b"), "\$1$visibility"))
            }
            return
        }

        val wireMockServers = getActiveWireMockServers()

        val executable = if (config.useEnvVarsForPathInTests){
            "$EXTRACT_SUT_PATH_ENV_VAR_METHOD(\"${config.sutDistEnvVarName}\", \"${config.sutJarEnvVarName}\")"
        }else{
            if (controllerInput.isNullOrBlank()) ""
            else "\"$controllerInput\"".replace("\\", "\\\\")
        }

        if (config.outputFormat.isJava()) {
            if (!config.blackBox) {
                lines.add("private static final SutHandler $controller = new $controllerName($executable)")
                lines.append(getJaCoCoInit())
                lines.append(getJavaCommand())
                lines.append(";")
                lines.add("private static String $baseUrlOfSut;")
            } else {
                lines.add("private static String $baseUrlOfSut = \"${BlackBoxUtils.targetUrl(config, sampler)}\";")
            }
            if (config.isEnabledExternalServiceMocking() && solution.needWireMockServers()) {
                wireMockServers
                    .forEach { externalService ->
                        addStatement("private static WireMockServer ${getWireMockVariableName(externalService)}", lines)
                    }
            }

            if (config.ssrf && solution.hasSsrfFaults()) {
                httpCallbackVerifier.getActionVerifierMappings().forEach { v ->
                    addStatement("private static WireMockServer ${v.getVerifierName()}", lines)
                    addStatement("private static final String SSRF_METADATA_TAG = \"SSRF\"", lines)
                }
            }

            if(config.problemType == EMConfig.ProblemType.WEBFRONTEND){
                lines.add("private static final BrowserWebDriverContainer $browser = new BrowserWebDriverContainer()")
                lines.indented {
                    lines.add(".withCapabilities(ChromeOptions())")
                    lines.add(".withAccessToHost(true)")
                    lines.append(";")
                }
                lines.add("private static RemoteWebDriver $driver;")
            }
        } else if (config.outputFormat.isKotlin()) {
            if (!config.blackBox) {
                lines.add("private val $controller : SutHandler = $controllerName($executable)")
                lines.append(getJaCoCoInit())
                lines.append(getJavaCommand())
                lines.add("private lateinit var $baseUrlOfSut: String")
            } else {
                lines.add("private val $baseUrlOfSut = \"${BlackBoxUtils.targetUrl(config, sampler)}\"")
            }
            if (config.isEnabledExternalServiceMocking() && solution.needWireMockServers()) {
                wireMockServers
                    .forEach { action ->
                        addStatement("private lateinit var ${getWireMockVariableName(action)}: WireMockServer", lines)
                    }
            }

            if (config.ssrf && solution.hasSsrfFaults()) {
                httpCallbackVerifier.getActionVerifierMappings().forEach { v ->
                    addStatement("private lateinit var ${v.getVerifierName()}: WireMockServer", lines)
                    addStatement("private const val SSRF_METADATA_TAG: String = \"SSRF\" ", lines)
                }
                assertionUtilFunctionForSSRF(lines, config.outputFormat)
            }

            if(config.problemType == EMConfig.ProblemType.WEBFRONTEND){
                lines.add("private val $browser : BrowserWebDriverContainer<*> =  BrowserWebDriverContainer()")
                lines.indented {
                    lines.add(".withCapabilities(ChromeOptions())")
                    lines.add(".withAccessToHost(true)")
                }
                lines.add("private lateinit var $driver : RemoteWebDriver")
            }

        } else if (config.outputFormat.isJavaScript()) {

            if (!config.blackBox) {
                lines.add("const $controller = new $controllerName();")
                lines.add("let $baseUrlOfSut;")
            } else {
                lines.add("const $baseUrlOfSut = \"${BlackBoxUtils.targetUrl(config, sampler)}\";")
            }
        } else if (config.outputFormat.isCsharp()) {
            lines.add("private static readonly HttpClient Client = new HttpClient ();")
        } else if (config.outputFormat.isPython()) {
            if (config.blackBox) {
                lines.add("$baseUrlOfSut = \"${BlackBoxUtils.targetUrl(config, sampler)}\"")
            }
        }

        testCaseWriter.addExtraStaticVariables(lines)

//        if (config.expectationsActive) {
//            if (config.outputFormat.isJavaOrKotlin()) {
//                //TODO JS and C#
//                if (activePartialOracles.any { it.value }) {
//                    lines.add(
//                        "/** [$expectationsMasterSwitch] - expectations master switch - is the variable that activates/deactivates expectations " +
//                                "individual test cases"
//                    )
//                    lines.add(("* by default, expectations are turned off. The variable needs to be set to [true] to enable expectations"))
//                    lines.add("*/")
//                    if (config.outputFormat.isJava()) {
//                        lines.add("private static boolean $expectationsMasterSwitch = false;")
//                    } else if (config.outputFormat.isKotlin()) {
//                        lines.add("private val $expectationsMasterSwitch = false")
//                    }
//                }
//                partialOracles?.variableDeclaration(lines, config.outputFormat, activePartialOracles)
//            }
//        }
        //Note: ${config.expectationsActive} can be used to get the active setting, but the default
        // for generated code should be false.
    }

    private fun initClassMethod(solution: Solution<*>, lines: Lines, sharedBase: Boolean = false) {

        // Note: for C#, this is done in the Fixture class

        val format = config.outputFormat

        // For Playwright, avoid emitting a top-level test.beforeAll hook to prevent
        // Playwright runner errors when files are imported indirectly. Also, for
        // black-box scenarios the hook would be empty anyway.
        if (format.isPlaywright()) {
            return
        }

        if (!sharedBase) when {
            format.isJUnit4() -> lines.add("@BeforeClass")
            format.isJUnit5() -> lines.add("@BeforeAll")
        }
        when {
            format.isJava() -> lines.add("public static void initClass()")
            format.isKotlin() -> {
                lines.add("@JvmStatic")
                lines.add("fun initClass()")
            }
            format.isJavaScript() -> {
                lines.add("beforeAll( async () =>")
            }
        }

        lines.block {
            if (!config.blackBox) {
                when {
                    config.outputFormat.isJavaScript() -> {
                        addStatement("await $controller.setupForGeneratedTest()", lines)
                        addStatement("$baseUrlOfSut = await $controller.startSut()", lines)
                    }
                    config.outputFormat.isJavaOrKotlin() -> {
                        addStatement("$controller.setupForGeneratedTest()", lines)
                        addStatement("$baseUrlOfSut = $controller.startSut()", lines)
                        //registerOrExecuteInitSqlCommands
                        addStatement("$controller.registerOrExecuteInitSqlCommandsIfNeeded()", lines)

                        if(config.problemType == EMConfig.ProblemType.WEBFRONTEND){
                            val infoDto = remoteController.getCachedSutInfo()!!
                            addStatement("$baseUrlOfSut = validateAndGetUrlOfStartingPageForDocker($baseUrlOfSut,\"${infoDto.webProblem.urlPathOfStartingPage}\", true)", lines)
                        }
                        /*
                            now only support white-box
                            TODO remove this later if we do not use test generation with driver
                         */
                        if (config.problemType == EMConfig.ProblemType.RPC) {
                            addStatement("$controller.extractRPCSchema()", lines)
                        }
                    }
                }

                when {
                    format.isJavaOrKotlin() -> addStatement("assertNotNull(baseUrlOfSut)", lines)
                    format.isJavaScript() -> addStatement("expect(baseUrlOfSut).toBeTruthy()", lines)
                }
            }

            if(config.problemType == EMConfig.ProblemType.WEBFRONTEND){
                if(format.isJavaOrKotlin()){
                    addStatement("$browser.start()", lines)

                    if(format.isJava()) {
                        addStatement("$driver = new RemoteWebDriver($browser.seleniumAddress, new ChromeOptions())", lines)
                    }
                    if(format.isKotlin()){
                        addStatement("$driver = RemoteWebDriver($browser.seleniumAddress, ChromeOptions())", lines)
                    }
                }
            }

            if (config.problemType == EMConfig.ProblemType.REST || config.problemType == EMConfig.ProblemType.GRAPHQL) {
                if (format.isJavaOrKotlin()) {
                    addStatement("RestAssured.enableLoggingOfRequestAndResponseIfValidationFails()", lines)
                    addStatement("RestAssured.useRelaxedHTTPSValidation()", lines)
                    addStatement("RestAssured.urlEncodingEnabled = false", lines)
                }

                if (format.isJavaOrKotlin()) {
                    // global HTTP client config. The socket timeout MUST match the one used during
                    // fuzzing (tcpTimeoutMs), so that timeout faults are reproduced consistently
                    lines.add("RestAssured.config = RestAssured.config()")
                    lines.indented {
                        if (config.enableBasicAssertions) {
                            lines.add(".jsonConfig(JsonConfig.jsonConfig().numberReturnType(JsonPathConfig.NumberReturnType.DOUBLE))")
                            lines.add(".redirect(redirectConfig().followRedirects(false))")
                        }
                        lines.add(".httpClient(HttpClientConfig.httpClientConfig()")
                        lines.indented {
                            lines.add(".setParam(\"http.socket.timeout\", ${config.tcpTimeoutMs})")
                            lines.add(".setParam(\"http.connection.timeout\", ${config.tcpTimeoutMs}))")
                        }
                        lines.add(".jsonConfig(JsonConfig.jsonConfig().numberReturnType(JsonPathConfig.NumberReturnType.DOUBLE))")
                        lines.add(".redirect(redirectConfig().followRedirects(false))")
                        // with appendDefaultContentCharsetToContentTypeIfUndefined(false)
                        // to avoid RestAssured appending a charset to the content header, e.g., application/json becomes application/json; charset=UTF-8
                        // as the server may treat them as different content types.
                        lines.add(".encoderConfig(EncoderConfig.encoderConfig().appendDefaultContentCharsetToContentTypeIfUndefined(false).encodeContentTypeAs(\"application/octet-stream\", ContentType.TEXT))")
                    }
                    lines.appendSemicolon()
                }
            }

            val wireMockServers = getActiveWireMockServers()
            if (config.isEnabledExternalServiceMocking() && wireMockServers.isNotEmpty() && solution.needWireMockServers()) {
                if (format.isJavaOrKotlin()) {
                    wireMockServers
                        .forEach { externalService ->
                            val address = externalService.getWireMockAddress()
                            val name = getWireMockVariableName(externalService)

                            if (format.isJava()) {
                                lines.add("$name = new WireMockServer(new WireMockConfiguration()")
                            }

                            if (format.isKotlin()) {
                                lines.add("$name = WireMockServer(WireMockConfiguration()")
                            }

                            lines.indented {
                                lines.add(".bindAddress(\"$address\")")
                                if (externalService.isHttps()) {
                                    lines.add(".httpsPort(${externalService.getWireMockPort()})")
                                } else {
                                    lines.add(".port(${externalService.getWireMockPort()})")
                                }
                                if (format.isJava()) {
                                    addStatement(".extensions(new ResponseTemplateTransformer(false)))", lines)
                                }

                                if (format.isKotlin()) {
                                    addStatement(".extensions(ResponseTemplateTransformer(false)))", lines)
                                }
                            }
                            addStatement("${name}.start()", lines)
                        }
                } else {
                    log.warn("In mocking of external services, we do NOT support for other format ($format) except JavaOrKotlin")
                }
            }

            if (config.ssrf && solution.hasSsrfFaults()) {
                httpCallbackVerifier.getActionVerifierMappings().forEach { v ->
                    if (format.isJava()) {
                        lines.add("${v.getVerifierName()} = new WireMockServer(new WireMockConfiguration()")
                    }
                    if (format.isKotlin()) {
                        lines.add("${v.getVerifierName()} = WireMockServer(WireMockConfiguration()")
                    }

                    lines.indented {
                        lines.add(".port(${v.port})")
                        if (format.isJava()) {
                            addStatement(".extensions(new ResponseTemplateTransformer(false)))", lines)
                        }
                        if (format.isKotlin()) {
                            addStatement(".extensions(ResponseTemplateTransformer(false)))", lines)
                        }
                    }
                    addStatement("${v.getVerifierName()}.start()", lines)
                    addStatement("assertNotNull(${v.getVerifierName()})", lines)

                    lines.addEmpty(1)
                }
            }

            testCaseWriter.addExtraInitStatement(lines)
        }

        if (format.isJavaScript()) {
            lines.append(");")
        }
    }

    private fun tearDownMethod(lines: Lines, solution: Solution<*>, sharedBase: Boolean = false) {

        if (config.blackBox) {
            return
        }

        val format = config.outputFormat

        if (!sharedBase) when {
            format.isJUnit4() -> lines.add("@AfterClass")
            format.isJUnit5() -> lines.add("@AfterAll")
        }
        when {
            format.isJava() -> lines.add("public static void tearDown()")
            format.isKotlin() -> {
                lines.add("@JvmStatic")
                lines.add("fun tearDown()")
            }
            format.isJavaScript() -> {
                if (format.isPlaywright()) {
                    lines.add("test.afterAll( async () =>")
                } else {
                    lines.add("afterAll( async () =>")
                }
            }
        }

        if (!format.isCsharp()) {
            lines.block {
                when {
                    format.isJavaScript() -> {
                        addStatement("await $controller.stopSut()", lines)
                    }
                    else -> {
                        addStatement("$controller.stopSut()", lines)
                        if (format.isJavaOrKotlin()
                            && config.isEnabledExternalServiceMocking()
                        ) {
                            if(solution.needWireMockServers()) {
                                getActiveWireMockServers().forEach { action ->
                                        addStatement("${getWireMockVariableName(action)}.stop()", lines)
                                }
                            }
                            if(solution.needsHostnameReplacement()) {
                                addStatement("DnsCacheManipulator.clearDnsCache()", lines)
                            }
                        }
                        if(config.problemType == EMConfig.ProblemType.WEBFRONTEND){
                            addStatement("$browser.stop()", lines)
                        }
                    }
                }
            }
        }

        if (format.isJavaScript()) {
            lines.append(");")
        }
    }

    private fun initTestMethod(solution: Solution<*>, lines: Lines, name: TestSuiteFileName) {

        if (config.blackBox) {
            return
        }

        val format = config.outputFormat

        when {
            format.isJUnit4() -> lines.add("@Before")
            format.isJUnit5() -> lines.add("@BeforeEach")
        }
        when {
            format.isJava() -> lines.add("public void initTest()")
            format.isKotlin() -> {
                lines.add("fun initTest()")
            }
            format.isJavaScript() -> {
                if (format.isPlaywright()) {
                    lines.add("test.beforeEach(async () => ")
                } else {
                    lines.add("beforeEach(async () => ")
                }
            }
            //for C# we are actually setting up the constructor for the test class
            format.isCsharp() -> lines.add("public ${name.getClassName()} ($fixtureClass fixture)")
        }


        lines.block {

            if (format.isJavaScript()) {
                //TODO add resetDatabase
                addStatement("await $controller.resetStateOfSUT()", lines)
            } else if (format.isJavaOrKotlin()) {
                if (config.employSmartDbClean == true) {
                    addStatement("$controller.resetDatabase(${handleResetDatabaseInput(solution)})", lines)
                }
                if (employsSmartNeo4jClean()) {
                    addStatement("$controller.resetNeo4jDatabase()", lines)
                }
                addStatement("$controller.resetStateOfSUT()", lines)

                if (format.isJavaOrKotlin() && config.isEnabledExternalServiceMocking() && solution.needWireMockServers()) {
                    getActiveWireMockServers()
                        .forEach { es ->
                            addStatement("${getWireMockVariableName(es)}.resetAll()", lines)
                            // set the default responses for all wm
                            handleDefaultStubForAsJavaOrKotlin(lines, es, format)
                            lines.appendSemicolon()
                        }
                }

                if (config.enableCustomizedMethodForMockObjectHandling && testCaseWriter is RPCTestCaseWriter){
                    lines.add((testCaseWriter as RPCTestCaseWriter).resetExternalServicesWithCustomizedMethod())
                    lines.add((testCaseWriter as RPCTestCaseWriter).resetMockDatabaseObjectWithCustomizedMethod())
                }


            } else if (format.isCsharp()) {
                addStatement("$fixture = fixture", lines)
                //TODO add resetDatabase
                addStatement("$fixture.controller.ResetStateOfSut()", lines)
            }

            if (format.isJavaOrKotlin()
                && config.isEnabledExternalServiceMocking()
                && solution.needsHostnameReplacement()
            ) {
                addStatement("DnsCacheManipulator.clearDnsCache()", lines)
            }
        }

        if (format.isJavaScript()) {
            lines.append(");")
        }
    }

    private fun beforeAfterMethods(
        solution: Solution<*>,
        controllerName: String?,
        controllerInput: String?,
        lines: Lines,
        format: OutputFormat,
        testSuiteFileName: TestSuiteFileName,
        sharedBase: Boolean = false
    ) {

        lines.addEmpty()

        val staticInit = {
            staticVariables(controllerName, controllerInput, lines, solution, sharedBase)

            if (!format.isCsharp()) {
                lines.addEmpty(2)
                initClassMethod(solution, lines, sharedBase)
                lines.addEmpty(2)

                tearDownMethod(lines, solution, sharedBase)
            }
        }

        if (config.outputFormat.isKotlin()) {
            lines.add("companion object")
            lines.block(1, staticInit)
        } else {
            staticInit.invoke()
        }
        lines.addEmpty(2)

        initTestMethod(solution, lines, testSuiteFileName)
        lines.addEmpty(2)

        if (config.ssrf && solution.hasSsrfFaults() && config.outputFormat.isJavaOrKotlin()) {
            assertionUtilFunctionForSSRF(lines, config.outputFormat)
        }
    }


    private fun footer(lines: Lines) {
        if (config.outputFormat.isJavaOrKotlin() || config.outputFormat.isCsharp()) {
            //due to opening of class
            lines.addEmpty(2)
            lines.add("}")
        }

        if (config.outputFormat.isCsharp()) {
            //due to opening of namespace
            lines.deindent()
            lines.addEmpty(2)
            lines.add("}")
        }

        if (config.outputFormat.isPython()) {
            lines.addEmpty(2)
            lines.add("if __name__ == '__main__':")
            lines.indent()
            lines.add("unittest.main()")
        }
    }

    private fun defineClass(name: TestSuiteFileName, lines: Lines, isBaseClass: Boolean = false, baseName: TestSuiteFileName? = null) {

        lines.addEmpty()

        val format = config.outputFormat

        if (isBaseClass && format.isJUnit5()) {
            if (format.isJava()) lines.add("@ExtendWith(${name.getClassName()}.SharedSutExtension.class)")
            else lines.add("@ExtendWith(${name.getClassName()}.SharedSutExtension::class)")
            lines.addEmpty()
        }

        if (format.isKotlin() && format.isJUnit5() && config.useTestMethodOrder) {
            lines.add("@TestMethodOrder(MethodOrderer.MethodName::class)")
        }

        when {
            format.isJava() -> lines.append("public ")
            format.isKotlin() -> lines.append(if (isBaseClass) "internal open " else "internal ")
            format.isCsharp() -> lines.append("public ")
        }

        when {
            format.isCsharp() -> lines.append("class ${name.getClassName()} : IClassFixture<$fixtureClass> {")
            format.isPython() -> lines.append("class ${name.getClassName()}(unittest.TestCase):")
            baseName != null && format.isJava() -> lines.append("class ${name.getClassName()} extends ${baseName.name} {")
            baseName != null && format.isKotlin() -> lines.append("class ${name.getClassName()} : ${baseName.name}() {")
            else -> lines.append("class ${name.getClassName()} {")
        }
    }

    private fun addImport(klass: String, lines: Lines, static: Boolean = false) {

        //Kotlin for example does not use "static" in the imports
        val s = if (static && config.outputFormat.isJava()) "static" else ""

        addStatement("import $s $klass", lines)
    }

    private fun addUsing(library: String, lines: Lines, static: Boolean = false) {

        val s = if (static) "static" else ""

        addStatement("using $s $library", lines)
    }

    private fun addStatement(statement: String, lines: Lines) {
        lines.addStatement(statement)
    }


    /**
     *  FIXME replace with direct injection
     */
    @Deprecated("replace with direct injection")
    fun getPartialOracles(): PartialOracles {
        return partialOracles
    }


    private fun useRestAssured() = config.problemType == EMConfig.ProblemType.REST || config.problemType == EMConfig.ProblemType.GRAPHQL

    //TODO better check. need to review use in RPC and GraphQL
    private fun useHamcrest() = config.problemType != EMConfig.ProblemType.WEBFRONTEND

    /**
     * Returns a distinct List of [HttpExternalServiceAction] from the given solution
     */
    private fun getWireMockServerActions(solution: Solution<*>): List<HttpWsExternalService> {
        return solution.individuals
            .map{ it.individual}
            .filterIsInstance<RestIndividual>()
            .flatMap {
                it.seeExternalServiceActions()
                    .filterIsInstance<HttpExternalServiceAction>()
                    .filter { it.active }
                    .map { it.externalService }
                    //.plus( it.fitness.getViewEmployedDefaultWM())
            }
            .distinctBy { it.getSignature() }.toList()
    }

    private fun getActiveWireMockServers(): List<HttpWsExternalService> {
        return externalServiceHandler.getExternalServices()
            .filter { it.value.getIP() != ExternalServiceSharedUtils.DEFAULT_WM_LOCAL_IP }
            .filter { it.value.isActive() }
            .map { it.value }
            .distinctBy { it.getSignature() }
            .toList()
    }

    private fun assertionUtilFunctionForSSRF(lines: Lines, format: OutputFormat) {
        lines.addEmpty(1)

        val methodComment = "Method to verify whether the HttpCallbackVerifier has received any requests."
        when {
            format.isKotlin() -> {
                lines.addSingleCommentLine(methodComment)
                lines.add("fun verifierHasReceivedRequests(verifier: WireMockServer, actionName: String) : Boolean")
            }
            format.isJava() -> {
                lines.startCommentBlock()
                lines.addBlockCommentLine(methodComment)
                lines.endCommentBlock()
                lines.add("public static boolean verifierHasReceivedRequests(WireMockServer verifier, String actionName)")
            }
        }
        lines.block {
            lines.add("return verifier")
            lines.indented {
                if (format.isKotlin()) {
                    lines.add(".allServeEvents")
                    lines.add(".filter { it.wasMatched && it.stubMapping.metadata != null }")
                    lines.add(".any { it.stubMapping.metadata.getString(SSRF_METADATA_TAG) == actionName }")
                }
                if (format.isJava()) {
                    lines.add(".getAllServeEvents()")
                    lines.add(".stream().filter( r -> r.getWasMatched() && r.getStubMapping().getMetadata() != null)")
                    lines.add(".anyMatch( r -> r.getStubMapping().getMetadata().getString(SSRF_METADATA_TAG).equals(actionName));")
                }
            }
        }
    }

}
