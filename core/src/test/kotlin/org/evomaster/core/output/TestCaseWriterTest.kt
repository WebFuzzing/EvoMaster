package org.evomaster.core.output

import org.evomaster.core.problem.util.HttpWsUtil
import com.webfuzzing.commons.faults.DefinedFaultCategory
import io.restassured.path.json.JsonPath
import org.evomaster.client.java.controller.api.dto.database.schema.DatabaseType
import org.evomaster.core.EMConfig
import org.evomaster.core.TestUtils
import org.evomaster.core.database.sql.SqlAction
import org.evomaster.core.database.sql.SqlActionGeneBuilder
import org.evomaster.core.database.sql.SqlActionResult
import org.evomaster.core.database.sql.schema.Column
import org.evomaster.core.database.sql.schema.ColumnDataType.*
import org.evomaster.core.database.sql.schema.ForeignKey
import org.evomaster.core.database.sql.schema.Table
import org.evomaster.core.output.EvaluatedIndividualBuilder.Companion.buildResourceEvaluatedIndividual
import org.evomaster.core.output.naming.RestActionTestCaseUtils
import org.evomaster.core.output.service.PartialOracles
import org.evomaster.core.output.service.RestTestCaseWriter
import org.evomaster.core.output.service.TestSuiteWriter
import org.evomaster.core.problem.enterprise.DetectedFault
import org.evomaster.core.problem.enterprise.SampleType
import org.evomaster.core.problem.rest.data.*
import org.evomaster.core.problem.rest.param.BodyParam
import org.evomaster.core.problem.rest.param.PartMeta
import org.evomaster.core.problem.rest.data.MinimalFiles
import org.evomaster.core.problem.rest.param.PathParam
import org.evomaster.core.search.EvaluatedIndividual
import org.evomaster.core.search.FitnessValue
import org.evomaster.core.search.gene.*
import org.evomaster.core.search.gene.datetime.DateGene
import org.evomaster.core.search.gene.sql.SqlAutoIncrementGene
import org.evomaster.core.search.gene.sql.SqlForeignKeyGene
import org.evomaster.core.search.gene.sql.SqlPrimaryKeyGene
import org.evomaster.core.search.gene.UUIDGene
import org.evomaster.core.search.gene.collection.EnumGene
import org.evomaster.core.search.gene.numeric.IntegerGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.output.dto.GeneToDto
import org.evomaster.core.search.gene.jsonpatch.JsonPatchDocumentGene
import org.evomaster.core.search.gene.utils.GeneUtils
import org.evomaster.core.search.gene.wrapper.CustomMutationRateGene
import org.evomaster.core.search.gene.wrapper.OptionalGene
import org.evomaster.core.search.service.Randomness
import org.evomaster.core.database.sql.schema.TableId
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.NullAndEmptySource
import org.junit.jupiter.params.provider.ValueSource
import javax.ws.rs.core.MediaType

class TestCaseWriterTest : WriterTestBase(){

    @ParameterizedTest
    @EnumSource(OutputFormat::class, names = ["JAVA_JUNIT_5", "KOTLIN_JUNIT_5", "JS_JEST", "JS_PLAYWRIGHT", "PYTHON_UNITTEST"])
    fun jsonLiteralPreservesNumberSpellingAndLineEndings(format: OutputFormat) {
        val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
        val lines = Lines(format)
        writer.printSendJsonBody("{\r\n  \"value\": 1e2\n}\r\n", lines)

        // Check the source literal before any client-side parsing or serialization.
        val literal = """"{\r\n  \"value\": 1e2\n}\r\n""""
        val expected = when (format) {
            OutputFormat.JS_JEST -> ".send($literal)"
            OutputFormat.JS_PLAYWRIGHT -> "data: JSON.parse($literal),"
            OutputFormat.PYTHON_UNITTEST -> "body = $literal"
            else -> ".body($literal)"
        }
        assertEquals(expected, lines.toString().trimEnd())
    }

    @Test
    fun testMultilineFaultDiagnosticStaysOnOneCommentLine() {
        val (header, source) = renderFaultDiagnostic("fault\rcontext", "first line\nsecond line\r\nthird line\rfourth line")
        assertEquals(
            listOf("$header fault context first line second line third line fourth line"),
            source.filter { it.startsWith(header) }
        )
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = [" \t", "\r\n"])
    fun testBlankFaultMessageIsOmitted(message: String?) {
        val (header, source) = renderFaultDiagnostic("fault context", message)
        assertEquals(
            listOf("$header fault context"),
            source.filter { it.startsWith(header) }
        )
    }

    private fun renderFaultDiagnostic(context: String, message: String?): Pair<String, List<String>> {
        val writer = RestTestCaseWriter(getConfig(OutputFormat.JAVA_JUNIT_5), PartialOracles())
        val action = RestActionTestCaseUtils.getRestCallAction()
        val category = DefinedFaultCategory.HTTP_STATUS_500
        val fault = DetectedFault(
            category,
            "GET:/items",
            context,
            localMessage = message
        )
        val individual = RestActionTestCaseUtils.getEvaluatedIndividualWithFaults(action, listOf(fault), 500)

        val test = TestCase(test = individual, name = "test")
        val source = writer.convertToCompilableTestCode(test, "baseUrlOfSut").toString()
            .lineSequence().map { it.trimStart() }.toList()
        return "// Fault${category.code}. ${category.descriptiveName}." to source
    }

    @Test
    fun testFlakyShortArraysCanBeWritten() {
        val format = OutputFormat.JAVA_JUNIT_5
        val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
        for (shortArray in listOf("[]", "[1]")) {
            val lines = Lines(format)
            writer.handleJsonStringAssertion("[1,2]", shortArray, lines, null, false)
            assertTrue(lines.toString().contains("Flaky size"))
            assertFalse(lines.toString().lineSequence().any { it.trim().startsWith(".body") && it.contains("size()") })
        }
    }

    @Test
    fun testFlakyLongArraysCanBeWritten() {
        val format = OutputFormat.JAVA_JUNIT_5
        val writer = RestTestCaseWriter(getConfig(format), PartialOracles())

        val emptyArrayLines = Lines(format)
        writer.handleJsonStringAssertion("[]", "[1]", emptyArrayLines, null, false)
        assertEquals(
            """
                // Flaky size of : 0 vs. 1
                // .body("size()", equalTo(0))
            """.trimIndent(),
            emptyArrayLines.toString().trimEnd()
        )

        val numberArrayLines = Lines(format)
        writer.handleJsonStringAssertion("[1,2]", "[1,2,3]", numberArrayLines, null, false)
        assertEquals(
            """
                // Flaky size of : 2 vs. 3
                // .body("size()", equalTo(2))
                .body("[0]", numberMatches(1))
                .body("[1]", numberMatches(2))
            """.trimIndent(),
            numberArrayLines.toString().trimEnd()
        )

        val stringArrayLines = Lines(format)
        writer.handleJsonStringAssertion("""["foo"]""", """["foo","bar"]""", stringArrayLines, null, false)
        assertEquals(
            """
                // Flaky size of : 1 vs. 2
                // .body("size()", equalTo(1))
                // Flaky Body: "foo" vs. "foo", "bar"
                // .body("", hasItems("foo"))
            """.trimIndent(),
            stringArrayLines.toString().trimEnd()
        )

        val nestedArrayLines = Lines(format)
        writer.handleJsonStringAssertion("""{"items":[1]}""", """{"items":[1,2]}""", nestedArrayLines, null, false)
        assertEquals(
            """
                // Flaky size of 'items': 1 vs. 2
                // .body("'items'.size()", equalTo(1))
                .body("'items'[0]", numberMatches(1))
            """.trimIndent(),
            nestedArrayLines.toString().trimEnd()
        )
    }

    @Test
    fun testChangedElementIsFilteredAfterArrayShrinks() {
        val format = OutputFormat.JAVA_JUNIT_5
        val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
        for (observations in listOf(listOf("[1]", "[9,2]"), listOf("[9,2]", "[1]"))) {
            val original = RestCallResult("action", false).apply { setBody("[1,2]") }
            observations.forEachIndexed { index, body ->
                original.recordFlakyObservation(RestCallResult("action", false).apply { setBody(body) }, index + 1)
            }
            val lines = Lines(format)
            writer.handleJsonStringAssertion("[1,2]", original.getMergedFlakyBody(), lines, null, false)
            assertTrue(lines.toString().contains("Flaky size"))
            assertFalse(lines.toString().lineSequence().any { it.trim().startsWith(".body") }, lines.toString())
        }
    }

    @Test
    fun testMergedFlakyNestedArraysCanBeWritten() {
        val format = OutputFormat.JAVA_JUNIT_5
        val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
        val body = """{"items":[{"values":[1,2]}],"stable":7}"""
        val original = RestCallResult("action", false).apply { setBody(body) }
        for ((index, value) in listOf("[]", "[1,3]").withIndex()) {
            val observed = RestCallResult("action", false).apply {
                setBody("""{"items":[{"values":$value}],"stable":7}""")
            }
            original.recordFlakyObservation(observed, index + 1)
        }
        val merged = original.getMergedFlakyBody()
        assertEquals("""{"items":[{"values":[]}],"stable":7}""", merged)
        val lines = Lines(format)
        writer.handleJsonStringAssertion(body, merged, lines, null, false)
        assertTrue(lines.toString().contains("Flaky size"))
        assertTrue(lines.toString().lineSequence().any { it.trim().startsWith(".body") && it.contains("stable") })
    }



    @Test
    fun testEmptyDbInitialization() {


        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(emptyList<SqlAction>().toMutableList())

        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode(test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }

    @Test
    fun testOneAction() {
        val aColumn = Column("aColumn", VARCHAR, 10, databaseType = DatabaseType.H2)

        val aTable = Table("myTable", setOf(aColumn), HashSet<ForeignKey>())

        val id = 0L

        val gene = StringGene(aColumn.name, "stringValue", 0, 12)

        val insertIntoTableAction = SqlAction(aTable, setOf(aColumn), id, mutableListOf(gene))

        val dbInitialization = mutableListOf(insertIntoTableAction)

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(dbInitialization)
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode(test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"myTable\", 0L)")
            indent()
            indent()
            add(".d(\"aColumn\", \"\\\"stringValue\\\"\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testTextAssertionWithHtmlEntityUsesStableFragment() {
        val format = OutputFormat.JAVA_JUNIT_4
        val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
        val lines = Lines(format)

        writer.handleTextPlainTextAssertion(
            "Unable to obtain a new access token for resource &#39;null&#39;.", // observed in the catwatch
            null,
            lines,
            null
        )

        assertTrue(lines.toString().contains("containsString(\"Unable to obtain a new access token for resource\")"))
        assertFalse(lines.toString().contains("&#39"))
    }

    @Test
    fun testJsonStringAssertionWithHtmlEntityUsesStableFragment() {
        val format = OutputFormat.JAVA_JUNIT_4
        val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
        val lines = Lines(format)

        writer.handleJsonStringAssertion(
            "{\"message\":\"Unable to obtain a new access token for resource &#39;null&#39;.\"}",
            null,
            lines,
            null,
            false
        )

        assertTrue(lines.toString().contains("containsString(\"Unable to obtain a new access token for resource\")"))
        assertFalse(lines.toString().contains("&#39"))
    }

    @Test
    fun testJvmResponseAssertionEscapesBackslashForSourceAndGPath() {
        val body = """{"\\g":{"name":"disabled"}}"""

        listOf(OutputFormat.JAVA_JUNIT_5, OutputFormat.KOTLIN_JUNIT_5).forEach { format ->
            val output = generateJsonResponseAssertions(format, body)

            assertTrue(
                output.contains(".body(\"'\\\\\\\\g'.'name'\", containsString(\"disabled\"))"),
                "Expected a backslash escaped for both the JVM source and Groovy GPath in $format, got:\n$output"
            )
            assertFalse(
                output.contains(".body(\"'\\g'.'name'\""),
                "An unescaped backslash would make the generated JVM test invalid in $format"
            )
        }
    }

    @Test
    fun testJvmResponseAssertionGPathResolvesBackslashAndSingleQuoteKeys() {
        val body = """{"\\g":{"single'quote":"disabled"}}"""
        val pathAsGroovySource = "'\\\\g'.'single\\'quote'"

        assertEquals("disabled", JsonPath.from(body).getString(pathAsGroovySource))

        listOf(OutputFormat.JAVA_JUNIT_5, OutputFormat.KOTLIN_JUNIT_5).forEach { format ->
            val output = generateJsonResponseAssertions(format, body)

            assertTrue(
                output.contains(".body(\"'\\\\\\\\g'.'single\\\\'quote'\", containsString(\"disabled\"))"),
                "Expected field names to be escaped for both JVM source and Groovy GPath in $format, got:\n$output"
            )
        }
    }

    @Test
    fun testKotlinResponseAssertionStillEscapesDollarInFieldName() {
        val output = generateJsonResponseAssertions(
            OutputFormat.KOTLIN_JUNIT_5,
            """{"dollar${'$'}key":"value"}"""
        )

        assertTrue(
            output.contains(".body(\"'dollar\\\$key'\", containsString(\"value\"))"),
            "Expected the dollar sign to remain escaped in generated Kotlin, got:\n$output"
        )
    }

    @Test
    fun testNonJvmResponseAssertionsEscapeBackslashInBracketAccess() {
        val body = """{"\\g":{"name":"disabled"}}"""

        val javaScriptOutput = generateJsonResponseAssertions(OutputFormat.JS_JEST, body)
        assertTrue(
            javaScriptOutput.contains("expect(res_0.body[\"\\\\g\"].name).toBe(\"disabled\");"),
            "Expected a JavaScript string-safe bracket access, got:\n$javaScriptOutput"
        )

        val pythonOutput = generateJsonResponseAssertions(OutputFormat.PYTHON_UNITTEST, body)
        assertTrue(
            pythonOutput.contains("assert res_0.json()[\"\\\\g\"][\"name\"] == \"disabled\""),
            "Expected a Python string-safe bracket access, got:\n$pythonOutput"
        )
    }

    private fun generateJsonResponseAssertions(format: OutputFormat, body: String): String {
        val action = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())
        val (_, baseUrlOfSut, evaluatedIndividual) = buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(mutableListOf<SqlAction>() to mutableListOf(action)),
            format = format
        )

        val result = evaluatedIndividual.seeResult(action.getLocalId()) as RestCallResult
        result.setTimedout(false)
        result.setStatusCode(200)
        result.setBody(body)
        result.setBodyType(MediaType.APPLICATION_JSON_TYPE)

        val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
        return writer.convertToCompilableTestCode(
            TestCase(test = evaluatedIndividual, name = "test"),
            baseUrlOfSut
        ).toString()
    }



    private fun buildEvaluatedIndividual(dbInitialization: MutableList<SqlAction>): Triple<OutputFormat, String, EvaluatedIndividual<RestIndividual>> {
        val format = OutputFormat.JAVA_JUNIT_4

        val baseUrlOfSut = "baseUrlOfSut"

        val sampleType = SampleType.RANDOM

        val restActions = emptyList<RestCallAction>().toMutableList()

        val individual = RestIndividual(restActions, sampleType, dbInitialization)
        TestUtils.doInitializeIndividualForTesting(individual)

        val fitnessVal = FitnessValue(0.0)

        val results = dbInitialization.map { SqlActionResult(it.getLocalId()).also { it.setInsertExecutionResult(true) } }

        val ei = EvaluatedIndividual(fitnessVal, individual, results)
        return Triple(format, baseUrlOfSut, ei)
    }

    @Test
    fun testTwoAction() {
        val aColumn = Column("aColumn", VARCHAR, 10, databaseType = DatabaseType.H2)

        val aTable = Table("myTable", setOf(aColumn), HashSet<ForeignKey>())


        val gene0 = StringGene(aColumn.name, "stringValue0", 0, 16)

        val insertIntoTableAction0 = SqlAction(aTable, setOf(aColumn), 0L, mutableListOf(gene0))

        val gene1 = StringGene(aColumn.name, "stringValue1", 0, 16)

        val insertIntoTableAction1 = SqlAction(aTable, setOf(aColumn), 1L, mutableListOf(gene1))


        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insertIntoTableAction0, insertIntoTableAction1))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode(test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"myTable\", 0L)")
            indent()
            indent()
            add(".d(\"aColumn\", \"\\\"stringValue0\\\"\")")
            deindent()
            add(".and().insertInto(\"myTable\", 1L)")
            indent()
            add(".d(\"aColumn\", \"\\\"stringValue1\\\"\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testTwoColumns() {
        val column0 = Column("Column0", VARCHAR, 10, databaseType = DatabaseType.H2)
        val column1 = Column("Column1", VARCHAR, 10, databaseType = DatabaseType.H2)

        val aTable = Table("myTable", setOf(column0, column1), HashSet<ForeignKey>())

        val id = 0L

        val gene0 = StringGene(column0.name, "stringValue0", 0, 16)
        val gene1 = StringGene(column1.name, "stringValue1", 0, 16)

        val insertIntoTableAction = SqlAction(aTable, setOf(column0, column1), id, mutableListOf(gene0, gene1))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insertIntoTableAction))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode(test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"myTable\", 0L)")
            indent()
            indent()
            add(".d(\"Column0\", \"\\\"stringValue0\\\"\")")
            add(".d(\"Column1\", \"\\\"stringValue1\\\"\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testIntegerColumn() {
        val idColumn = Column("Id", INTEGER, 10, primaryKey = false, databaseType = DatabaseType.H2)
        val nameColumn = Column("Name", VARCHAR, 10, primaryKey = false, databaseType = DatabaseType.H2)

        val aTable = Table("myTable", setOf(idColumn, nameColumn), HashSet<ForeignKey>())

        val id = 0L

        val integerGene = IntegerGene(idColumn.name, 42, 0, 50)
        val stringGene = StringGene(nameColumn.name, "nameValue", 0, 10)

        val insertIntoTableAction = SqlAction(aTable, setOf(idColumn, nameColumn), id, listOf(integerGene, stringGene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insertIntoTableAction))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode(test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"myTable\", 0L)")
            indent()
            indent()
            add(".d(\"Id\", \"42\")")
            add(".d(\"Name\", \"\\\"nameValue\\\"\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testPrimaryKeyColumn() {
        val idColumn = Column("Id", INTEGER, 10, primaryKey = true, databaseType = DatabaseType.H2)
        val nameColumn = Column("Name", VARCHAR, 10, primaryKey = false, databaseType = DatabaseType.H2)

        val aTable = Table("myTable", setOf(idColumn, nameColumn), HashSet<ForeignKey>())


        val id = 0L

        val integerGene = IntegerGene(idColumn.name, 42, 0, 100)
        val primaryKeyGene = SqlPrimaryKeyGene(idColumn.name, TableId("myTable"), integerGene, 10)
        val stringGene = StringGene(nameColumn.name, "nameValue", 0, 10)

        val insertIntoTableAction = SqlAction(aTable, setOf(idColumn, nameColumn), id, listOf(primaryKeyGene, stringGene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insertIntoTableAction))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode(test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"myTable\", 0L)")
            indent()
            indent()
            add(".d(\"Id\", \"42\")")
            add(".d(\"Name\", \"\\\"nameValue\\\"\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testForeignKeyColumn() {
        val idColumn = Column("Id", INTEGER, 10, primaryKey = true, databaseType = DatabaseType.H2)
        val table0 = Table("Table0", setOf(idColumn), HashSet<ForeignKey>())

        val fkColumn = Column("fkId", INTEGER, 10, primaryKey = false, databaseType = DatabaseType.H2)
        val table1 = Table("Table1", setOf(idColumn, fkColumn), HashSet<ForeignKey>())


        val pkGeneUniqueId = 12345L

        val integerGene = IntegerGene(idColumn.name, 42, 0, 100)
        val primaryKeyTable0Gene = SqlPrimaryKeyGene(idColumn.name, TableId("Table0"), integerGene, pkGeneUniqueId)
        val primaryKeyTable1Gene = SqlPrimaryKeyGene(idColumn.name, TableId("Table1"), integerGene, 10)


        val firstInsertionId = 1001L
        val insertIntoTable0 = SqlAction(table0, setOf(idColumn), firstInsertionId, listOf(primaryKeyTable0Gene))
        val secondInsertionId = 1002L
        val foreignKeyGene = SqlForeignKeyGene(fkColumn.name, secondInsertionId, TableId("Table0"), idColumn.name, false, uniqueIdOfPrimaryKey = pkGeneUniqueId)

        val insertIntoTable1 = SqlAction(table1, setOf(idColumn, fkColumn), secondInsertionId, listOf(primaryKeyTable1Gene, foreignKeyGene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insertIntoTable0.copy() as SqlAction, insertIntoTable1.copy() as SqlAction))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode(test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"Table0\", 1001L)")
            indent()
            indent()
            add(".d(\"Id\", \"42\")")
            deindent()
            add(".and().insertInto(\"Table1\", 1002L)")
            indent()
            add(".d(\"Id\", \"42\")")
            add(".d(\"fkId\", \"42\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testMultipleForeignKeyColumns() {
        val idColumn = Column("Id", INTEGER, 10, primaryKey = true, databaseType = DatabaseType.H2)
        val table0 = Table("Table0", setOf(idColumn), HashSet<ForeignKey>())
        val table1 = Table("Table1", setOf(idColumn), HashSet<ForeignKey>())

        val fk0Column = Column("fkId0", INTEGER, 10, primaryKey = false, databaseType = DatabaseType.H2)
        val fk1Column = Column("fkId1", INTEGER, 10, primaryKey = false, databaseType = DatabaseType.H2)
        val table2 = Table("Table2", setOf(idColumn, fk0Column, fk1Column), HashSet<ForeignKey>())


        val pk0UniqueId = 12345L
        val pk1UniqueId = 54321L

        val integerGene0 = IntegerGene(idColumn.name, 42, 0, 100)
        val primaryKeyTable0Gene = SqlPrimaryKeyGene(idColumn.name, TableId("Table0"), integerGene0, pk0UniqueId)

        val integerGene1 = IntegerGene(idColumn.name, 84, 0, 100)
        val primaryKeyTable1Gene = SqlPrimaryKeyGene(idColumn.name, TableId("Table1"), integerGene1, pk1UniqueId)

        val integerGene2 = IntegerGene(idColumn.name, 10, 0, 100)
        val primaryKeyTable2Gene = SqlPrimaryKeyGene(idColumn.name, TableId("Table2"), integerGene2, 20)


        val firstInsertionId = 1001L
        val insertIntoTable0 = SqlAction(table0, setOf(idColumn), firstInsertionId, listOf(primaryKeyTable0Gene))

        val secondInsertionId = 1002L
        val insertIntoTable1 = SqlAction(table1, setOf(idColumn), secondInsertionId, listOf(primaryKeyTable1Gene))

        val thirdInsertionId = 1003L
        val foreignKey0Gene = SqlForeignKeyGene(fk0Column.name, thirdInsertionId, TableId("Table0"), idColumn.name, false, uniqueIdOfPrimaryKey = pk0UniqueId)
        val foreignKey1Gene = SqlForeignKeyGene(fk1Column.name, thirdInsertionId, TableId("Table1"), idColumn.name, false, uniqueIdOfPrimaryKey = pk1UniqueId)

        val insertIntoTable2 = SqlAction(table2, setOf(idColumn, fk0Column, fk1Column), thirdInsertionId, listOf(primaryKeyTable2Gene, foreignKey0Gene, foreignKey1Gene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(
                insertIntoTable0.copy() as SqlAction,
                insertIntoTable1.copy() as SqlAction,
                insertIntoTable2.copy() as SqlAction))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode(test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"Table0\", 1001L)")
            indent()
            indent()
            add(".d(\"Id\", \"42\")")
            deindent()
            add(".and().insertInto(\"Table1\", 1002L)")
            indent()
            add(".d(\"Id\", \"84\")")
            deindent()
            add(".and().insertInto(\"Table2\", 1003L)")
            indent()
            add(".d(\"Id\", \"10\")")
            add(".d(\"fkId0\", \"42\")")
            add(".d(\"fkId1\", \"84\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testBooleanColumn() {
        val aColumn = Column("aColumn", BOOLEAN, 10, databaseType = DatabaseType.H2)

        val aTable = Table("myTable", setOf(aColumn), HashSet<ForeignKey>())


        val id = 0L

        val gene = BooleanGene(aColumn.name, false)

        val insertIntoTableAction = SqlAction(aTable, setOf(aColumn), id, mutableListOf(gene))

        val dbInitialization = mutableListOf(insertIntoTableAction)

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(dbInitialization)
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode(test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"myTable\", 0L)")
            indent()
            indent()
            add(".d(\"aColumn\", \"false\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testNullableForeignKeyColumn() {
        val idColumn = Column("Id", INTEGER, 10, primaryKey = true, databaseType = DatabaseType.H2)
        val table0 = Table("Table0", setOf(idColumn), HashSet<ForeignKey>())

        val fkColumn = Column("fkId", INTEGER, 10, primaryKey = false, nullable = true, databaseType = DatabaseType.H2)
        val table1 = Table("Table1", setOf(idColumn, fkColumn), HashSet<ForeignKey>())


        val integerGene = IntegerGene(idColumn.name, 42, 0, 100)
        val primaryKeyTable0Gene = SqlPrimaryKeyGene(idColumn.name, "Table0", integerGene, 10)
        val primaryKeyTable1Gene = SqlPrimaryKeyGene(idColumn.name, "Table1", integerGene, 10)


        val firstInsertionId = 1001L
        val insertIntoTable0 = SqlAction(table0, setOf(idColumn), firstInsertionId, listOf(primaryKeyTable0Gene))
        val secondInsertionId = 1002L
        val foreignKeyGene = SqlForeignKeyGene(fkColumn.name, secondInsertionId, TableId("Table0"), idColumn.name, true, -1L)

        val insertIntoTable1 = SqlAction(table1, setOf(idColumn, fkColumn), secondInsertionId, listOf(primaryKeyTable1Gene, foreignKeyGene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insertIntoTable0.copy() as SqlAction, insertIntoTable1.copy() as SqlAction))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"Table0\", 1001L)")
            indent()
            indent()
            add(".d(\"Id\", \"42\")")
            deindent()
            deindent()
            indent()
            add(".and().insertInto(\"Table1\", 1002L)")
            indent()
            add(".d(\"Id\", \"42\")")
            add(".d(\"fkId\", \"NULL\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testTimeStampColumn() {
        val aColumn = Column("aColumn", TIMESTAMP, 10, databaseType = DatabaseType.H2)

        val aTable = Table("myTable", setOf(aColumn), HashSet<ForeignKey>())


        val id = 0L

        val gene = SqlActionGeneBuilder().buildSqlTimestampGene(aColumn.name)

        val insertIntoTableAction = SqlAction(aTable, setOf(aColumn), id, mutableListOf(gene))

        val dbInitialization = mutableListOf(insertIntoTableAction)

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(dbInitialization)
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"myTable\", 0L)")
            indent()
            indent()
            add(".d(\"aColumn\", \"\\\"2016-03-12 00:00:00\\\"\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testThreeAction() {
        val aColumn = Column("aColumn", VARCHAR, 10, databaseType = DatabaseType.H2)

        val aTable = Table("myTable", setOf(aColumn), HashSet<ForeignKey>())


        val gene0 = StringGene(aColumn.name, "stringValue0", 0, 16)

        val insertIntoTableAction0 = SqlAction(aTable, setOf(aColumn), 0L, mutableListOf(gene0))

        val gene1 = StringGene(aColumn.name, "stringValue1", 0, 16)

        val insertIntoTableAction1 = SqlAction(aTable, setOf(aColumn), 1L, mutableListOf(gene1))

        val gene2 = StringGene(aColumn.name, "stringValue2", 0, 16)

        val insertIntoTableAction2 = SqlAction(aTable, setOf(aColumn), 2L, mutableListOf(gene2))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insertIntoTableAction0, insertIntoTableAction1, insertIntoTableAction2))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"myTable\", 0L)")
            indent()
            indent()
            add(".d(\"aColumn\", \"\\\"stringValue0\\\"\")")
            deindent()
            add(".and().insertInto(\"myTable\", 1L)")
            indent()
            add(".d(\"aColumn\", \"\\\"stringValue1\\\"\")")
            deindent()
            add(".and().insertInto(\"myTable\", 2L)")
            indent()
            add(".d(\"aColumn\", \"\\\"stringValue2\\\"\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testTimeStampForeignKeyColumn() {
        val idColumn = Column("Id", TIMESTAMP, 10, primaryKey = true, databaseType = DatabaseType.H2)
        val table0 = Table("Table0", setOf(idColumn), HashSet<ForeignKey>())

        val fkColumn = Column("fkId", TIMESTAMP, 10, primaryKey = false, databaseType = DatabaseType.H2)
        val table1 = Table("Table1", setOf(idColumn, fkColumn), HashSet<ForeignKey>())

        val pkGeneUniqueId = 12345L

        val timeStampGene = SqlActionGeneBuilder().buildSqlTimestampGene(idColumn.name)
        val primaryKeyTable0Gene = SqlPrimaryKeyGene(idColumn.name, "Table0", timeStampGene, pkGeneUniqueId)
        val primaryKeyTable1Gene = SqlPrimaryKeyGene(idColumn.name, "Table1", timeStampGene, 10)


        val firstInsertionId = 1001L
        val insertIntoTable0 = SqlAction(table0, setOf(idColumn), firstInsertionId, listOf(primaryKeyTable0Gene))
        val secondInsertionId = 1002L
        val foreignKeyGene = SqlForeignKeyGene(fkColumn.name, secondInsertionId, TableId("Table0"), idColumn.name, false, pkGeneUniqueId)

        val insertIntoTable1 = SqlAction(table1, setOf(idColumn, fkColumn), secondInsertionId, listOf(primaryKeyTable1Gene, foreignKeyGene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insertIntoTable0.copy() as SqlAction, insertIntoTable1.copy() as SqlAction))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode(test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"Table0\", 1001L)")
            indent()
            indent()
            add(".d(\"Id\", \"\\\"2016-03-12 00:00:00\\\"\")")
            deindent()
            add(".and().insertInto(\"Table1\", 1002L)")
            indent()
            add(".d(\"Id\", \"\\\"2016-03-12 00:00:00\\\"\")")
            add(".d(\"fkId\", \"\\\"2016-03-12 00:00:00\\\"\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }

    @Test
    fun testIndirectForeignKeyColumn() {
        val table0_Id = Column("Id", INTEGER, 10, primaryKey = true, autoIncrement = true, databaseType = DatabaseType.H2)
        val table0 = Table("Table0", setOf(table0_Id), HashSet<ForeignKey>())

        val table1_Id = Column("Id", INTEGER, 10, primaryKey = true, foreignKeyToAutoIncrement = true, databaseType = DatabaseType.H2)
        val table1 = Table("Table1", setOf(table1_Id), HashSet<ForeignKey>())

        val table2_Id = Column("Id", INTEGER, 10, primaryKey = true, foreignKeyToAutoIncrement = true, databaseType = DatabaseType.H2)
        val table2 = Table("Table2", setOf(table2_Id), HashSet<ForeignKey>())

        val insertId0 = 1001L
        val autoGene = SqlAutoIncrementGene(table0_Id.name)
        val pkGene0 = SqlPrimaryKeyGene(table0_Id.name, "Table0", autoGene, insertId0)
        val insert0 = SqlAction(table0, setOf(table0_Id), insertId0, listOf(pkGene0))


        val insertId1 = 1002L
        val fkGene0 = SqlForeignKeyGene(table1_Id.name, insertId1, TableId("Table0"), table0_Id.name, false, insertId0)
        val pkGene1 = SqlPrimaryKeyGene(table1_Id.name, "Table1", fkGene0, insertId1)
        val insert1 = SqlAction(table1, setOf(table1_Id), insertId1, listOf(pkGene1))


        val insertId2 = 1003L
        val fkGene1 = SqlForeignKeyGene(table2_Id.name, insertId2, TableId("Table1"), table1_Id.name, false, insertId1)
        val pkGene2 = SqlPrimaryKeyGene(table2_Id.name, "Table2", fkGene1, insertId2)
        val insert2 = SqlAction(table2, setOf(table2_Id), insertId2, listOf(pkGene2))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insert0, insert1, insert2))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"Table0\", 1001L)")
            indent()
            add(".and().insertInto(\"Table1\", 1002L)")
            indent()
            add(".r(\"Id\", 1001L)")
            deindent()
            add(".and().insertInto(\"Table2\", 1003L)")
            indent()
            add(".r(\"Id\", 1002L)")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }

    @Test
    fun testInsertDateColumnType() {
        val idColumn = Column("Id", INTEGER, 10, primaryKey = true, autoIncrement = true, databaseType = DatabaseType.H2)
        val dateColumn = Column("birthDate", DATE, 10, primaryKey = false, autoIncrement = false, databaseType = DatabaseType.H2)

        val table = Table("Table0", setOf(idColumn, dateColumn), HashSet<ForeignKey>())


        val autoGene = SqlAutoIncrementGene(table.name)
        val pkGene0 = SqlPrimaryKeyGene(idColumn.name, "Table0", autoGene, 10)
        val dateGene = DateGene(dateColumn.name)
        val insert = SqlAction(table, setOf(idColumn, dateColumn), 0L, listOf(pkGene0, dateGene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insert))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"Table0\", 0L)")
            indent()
            indent()
            add(".d(\"birthDate\", \"\\\"2016-03-12\\\"\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }

    @Test
    fun testUUIDColumnType() {
        val idColumn = Column("Id", INTEGER, 10, primaryKey = true, autoIncrement = true,
                databaseType = DatabaseType.H2)
        val uuidColumn = Column("uuidCode", UUID, 10, primaryKey = false, autoIncrement = false,
                databaseType = DatabaseType.H2)

        val table = Table("Table0", setOf(idColumn, uuidColumn), HashSet<ForeignKey>())


        val autoGene = SqlAutoIncrementGene(table.name)
        val pkGene0 = SqlPrimaryKeyGene(idColumn.name, "Table0", autoGene, 10)
        val uuidGene = UUIDGene(uuidColumn.name)
        val insert = SqlAction(table, setOf(idColumn, uuidColumn), 0L, listOf(pkGene0, uuidGene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insert))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"Table0\", 0L)")
            indent()
            indent()
            add(".d(\"uuidCode\", \"\\\"00000000-0000-0000-0000-000000000000\\\"\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }

    @Test
    fun testJSONBEmpty() {


        val idColumn = Column("Id", INTEGER, 10, primaryKey = true, autoIncrement = true, databaseType = DatabaseType.POSTGRES)
        val jsonbColumn = Column("jsonbColumn", JSONB, 10, primaryKey = false, autoIncrement = false, databaseType = DatabaseType.POSTGRES)

        val table = Table("Table0", setOf(idColumn, jsonbColumn), HashSet<ForeignKey>())


        val autoGene = SqlAutoIncrementGene(table.name)
        val pkGene0 = SqlPrimaryKeyGene(idColumn.name, "Table0", autoGene, 10)
        val objectGene = ObjectGene(jsonbColumn.name, listOf())
        val insert = SqlAction(table, setOf(idColumn, jsonbColumn), 0L, listOf(pkGene0, objectGene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insert))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"Table0\", 0L)")
            indent()
            indent()
            add(".d(\"jsonbColumn\", \"'{}'\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testJSONBColumnType() {


        val idColumn = Column("Id", INTEGER, 10, primaryKey = true, autoIncrement = true, databaseType = DatabaseType.POSTGRES)
        val jsonbColumn = Column("jsonbColumn", JSONB, 10, primaryKey = false, autoIncrement = false, databaseType = DatabaseType.POSTGRES)

        val table = Table("Table0", setOf(idColumn, jsonbColumn), HashSet<ForeignKey>())


        val autoGene = SqlAutoIncrementGene(table.name)
        val pkGene0 = SqlPrimaryKeyGene(idColumn.name, "Table0", autoGene, 10)
        val objectGene = ObjectGene(jsonbColumn.name, listOf(IntegerGene("integerField")))
        val insert = SqlAction(table, setOf(idColumn, jsonbColumn), 0L, listOf(pkGene0, objectGene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insert))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"Table0\", 0L)")
            indent()
            indent()
            add(".d(\"jsonbColumn\", \"'{\\\"integerField\\\":0}'\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testJSONBoolean() {
        val idColumn = Column("Id", INTEGER, 10, primaryKey = true, autoIncrement = true, databaseType = DatabaseType.POSTGRES)
        val jsonbColumn = Column("jsonbColumn", JSONB, 10, primaryKey = false, autoIncrement = false, databaseType = DatabaseType.POSTGRES)

        val table = Table("Table0", setOf(idColumn, jsonbColumn), HashSet<ForeignKey>())


        val autoGene = SqlAutoIncrementGene(table.name)
        val pkGene0 = SqlPrimaryKeyGene(idColumn.name, "Table0", autoGene, 10)
        val objectGene = ObjectGene(jsonbColumn.name, listOf(BooleanGene("booleanField")))
        val insert = SqlAction(table, setOf(idColumn, jsonbColumn), 0L, listOf(pkGene0, objectGene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insert))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"Table0\", 0L)")
            indent()
            indent()
            add(".d(\"jsonbColumn\", \"'{\\\"booleanField\\\":true}'\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }


    @Test
    fun testJSONString() {
        val idColumn = Column("Id", INTEGER, 10, primaryKey = true, autoIncrement = true, databaseType = DatabaseType.POSTGRES)
        val jsonbColumn = Column("jsonbColumn", JSONB, 10, primaryKey = false, autoIncrement = false, databaseType = DatabaseType.POSTGRES)

        val table = Table("Table0", setOf(idColumn, jsonbColumn), HashSet<ForeignKey>())


        val autoGene = SqlAutoIncrementGene(table.name)
        val pkGene0 = SqlPrimaryKeyGene(idColumn.name, "Table0", autoGene, 10)
        val objectGene = ObjectGene(jsonbColumn.name, listOf(StringGene("stringField")))
        val insert = SqlAction(table, setOf(idColumn, jsonbColumn), 0L, listOf(pkGene0, objectGene))

        val (format, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insert))
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("List<InsertionDto> insertions = sql().insertInto(\"Table0\", 0L)")
            indent()
            indent()
            add(".d(\"jsonbColumn\", \"'{\\\"stringField\\\":\\\"foo\\\"}'\")")
            deindent()
            add(".dtos();")
            deindent()
            add("InsertionResultsDto insertionsresult = controller.execInsertionsIntoDatabase(insertions);")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }

    @Test
    fun testRootTryCatchTimedout(){
        val format = OutputFormat.JAVA_JUNIT_4

        val baseUrlOfSut = "baseUrlOfSut"
        val action = RestCallAction("1", HttpVerb.GET, RestPath("/"), mutableListOf())
        val restActions = listOf(action).toMutableList()
        val individual = RestIndividual(restActions, SampleType.RANDOM)
        TestUtils.doInitializeIndividualForTesting(individual)

        val fitnessVal = FitnessValue(0.0)
        val result = RestCallResult(action.getLocalId())
        result.setTimedout(timedout = true)
        val results = listOf(result)
        val ei = EvaluatedIndividual(fitnessVal, individual, results)
        val config = getConfig(format)
        //config.expectationsActive = true

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("public void test() throws Exception {")
            indent()
            add("")
            add("try{")
            indent()
            add("given().accept(\"*/*\")")
            indent()
            indent()
            add(".get(baseUrlOfSut + \"/\");")
            deindent()
            deindent()
            deindent()
            add("} catch(Exception e){")
            add("}")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }

    /*


    fun testResultValue(){
        val objectGene = ObjectGene("Object", listOf(StringGene("stringField")))
        val format = OutputFormat.JAVA_JUNIT_4

        val baseUrlOfSut = "baseUrlOfSut"

        val sampleType = SampleType.RANDOM

        val restActions = emptyList<RestAction>().toMutableList()


        val individual = RestIndividual(restActions, sampleType, dbInitialization)

        val fitnessVal = FitnessValue(0.0)

        val results = emptyList<ActionResult>().toMutableList()

        val ei = EvaluatedIndividual<RestIndividual>(fitnessVal, individual, results)
    }

     */


    @Test
    fun testDbInBetween() {
        val fooId = Column("Id", INTEGER, 10, primaryKey = true, databaseType = DatabaseType.H2)
        val foo = Table("Foo", setOf(fooId), setOf())

        val fkId = Column("fkId", INTEGER, 10, primaryKey = false, databaseType = DatabaseType.H2)
        val bar = Table("Bar", setOf(fooId, fkId), setOf())

        val pkGeneUniqueId = 12345L

        val integerGene = IntegerGene(fooId.name, 42, 0, 100)
        val pkFoo = SqlPrimaryKeyGene(fooId.name, "Foo", integerGene, pkGeneUniqueId)
        val pkBar = SqlPrimaryKeyGene(fooId.name, "Bar", integerGene, 10)
        val fooInsertionId = 1001L
        val fooInsertion = SqlAction(foo, setOf(fooId), fooInsertionId, listOf(pkFoo))
        val barInsertionId = 1002L
        val foreignKeyGene = SqlForeignKeyGene(fkId.name, barInsertionId, TableId("Foo"), fooId.name, false, uniqueIdOfPrimaryKey = pkGeneUniqueId)
        val barInsertion = SqlAction(bar, setOf(fooId, fkId), barInsertionId, listOf(pkBar, foreignKeyGene))

        val fooAction = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())
        val barAction = RestCallAction("2", HttpVerb.GET, RestPath("/bar"), mutableListOf())

        val (format, baseUrlOfSut, ei) = buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(
                (mutableListOf(fooInsertion.copy() as SqlAction) to mutableListOf(fooAction.copy() as RestCallAction)),
                (mutableListOf(barInsertion.copy() as SqlAction) to mutableListOf(barAction.copy() as RestCallAction))
            )
        )

        val config = getConfig(format)
        //config.expectationsActive = false
        config.resourceSampleStrategy = EMConfig.ResourceSamplingStrategy.ConArchive
        config.probOfApplySQLActionToCreateResources=0.1

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())
        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = """
@Test
public void test() throws Exception {
    List<InsertionDto> insertions0 = sql().insertInto("Foo", 1001L)
            .d("Id", "42")
        .dtos();
    InsertionResultsDto insertions0result = controller.execInsertionsIntoDatabase(insertions0);
    
    try{
        given().accept("*/*")
                .get(baseUrlOfSut + "/foo");
    } catch(Exception e){
    }
    List<InsertionDto> insertions1 = sql(insertions0).insertInto("Bar", 1002L)
            .d("Id", "42")
            .d("fkId", "42")
        .dtos();
    InsertionResultsDto insertions1result = controller.execInsertionsIntoDatabase(insertions1, insertions0result);
    
    try{
        given().accept("*/*")
                .get(baseUrlOfSut + "/bar");
    } catch(Exception e){
    }
}

""".trimIndent()

        assertEquals(expectedLines, lines.toString())
    }


    @Test
    fun testDbInBetweenSkipFailure() {
        val fooId = Column("Id", INTEGER, 10, primaryKey = true, databaseType = DatabaseType.H2)
        val foo = Table("Foo", setOf(fooId), setOf())

        val fkId = Column("fkId", INTEGER, 10, primaryKey = false, databaseType = DatabaseType.H2)
        val bar = Table("Bar", setOf(fooId, fkId), setOf())

        val pkGeneUniqueId = 12345L

        val integerGene = IntegerGene(fooId.name, 42, 0, 100)
        val pkFoo = SqlPrimaryKeyGene(fooId.name, "Foo", integerGene, pkGeneUniqueId)
        val pkBar = SqlPrimaryKeyGene(fooId.name, "Bar", integerGene, 10)
        val fooInsertionId = 1001L
        val fooInsertion = SqlAction(foo, setOf(fooId), fooInsertionId, listOf(pkFoo))
        val barInsertionId = 1002L
        val foreignKeyGene = SqlForeignKeyGene(fkId.name, barInsertionId, TableId("Foo"), fooId.name, false, uniqueIdOfPrimaryKey = pkGeneUniqueId)
        val barInsertion = SqlAction(bar, setOf(fooId, fkId), barInsertionId, listOf(pkBar, foreignKeyGene))

        val fooAction = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())
        val barAction = RestCallAction("2", HttpVerb.GET, RestPath("/bar"), mutableListOf())

        val groups =  mutableListOf(
            (mutableListOf(fooInsertion.copy() as SqlAction) to mutableListOf(fooAction.copy() as RestCallAction)),
            (mutableListOf(barInsertion.copy() as SqlAction) to mutableListOf(barAction.copy() as RestCallAction))
        )

        val (format, baseUrlOfSut, ei) = buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = groups
        )

        val fooInsertionResult = ei.seeResults(groups[0].first)
        assertEquals(1, fooInsertionResult.size)
        assertTrue(fooInsertionResult[0] is SqlActionResult)
        (fooInsertionResult[0] as SqlActionResult).setInsertExecutionResult(false)

        val config = getConfig(format)
        config.resourceSampleStrategy = EMConfig.ResourceSamplingStrategy.ConArchive
        config.probOfApplySQLActionToCreateResources=0.1
        config.skipFailureSQLInTestFile = true

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())
        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = """
@Test
public void test() throws Exception {
    
    try{
        given().accept("*/*")
                .get(baseUrlOfSut + "/foo");
    } catch(Exception e){
    }
    List<InsertionDto> insertions1 = sql().insertInto("Bar", 1002L)
            .d("Id", "42")
            .d("fkId", "42")
        .dtos();
    InsertionResultsDto insertions1result = controller.execInsertionsIntoDatabase(insertions1);
    
    try{
        given().accept("*/*")
                .get(baseUrlOfSut + "/bar");
    } catch(Exception e){
    }
}

""".trimIndent()

        assertEquals(expectedLines, lines.toString())
    }

    @Test
    fun testDbInBetweenWithEmptyDb() {

        val fooAction = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())
        val barAction = RestCallAction("2", HttpVerb.GET, RestPath("/bar"), mutableListOf())

        val (format, baseUrlOfSut, ei) = buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(
                (mutableListOf<SqlAction>() to mutableListOf(fooAction)),
                (mutableListOf<SqlAction>() to mutableListOf(barAction))
            )
        )

        val config = getConfig(format)
        config.resourceSampleStrategy = EMConfig.ResourceSamplingStrategy.ConArchive
        config.probOfApplySQLActionToCreateResources=0.1

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())
        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = """
@Test
public void test() throws Exception {
    
    try{
        given().accept("*/*")
                .get(baseUrlOfSut + "/foo");
    } catch(Exception e){
    }
    
    try{
        given().accept("*/*")
                .get(baseUrlOfSut + "/bar");
    } catch(Exception e){
    }
}

""".trimIndent()

        assertEquals(expectedLines, lines.toString())
    }


    @Test
    fun testJavaObjectAssertionInArrayUsesGPathIndex() {
        val fooAction = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())

        val (format, baseUrlOfSut, ei) = buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(
                (mutableListOf<SqlAction>() to mutableListOf(fooAction))
            ),
            format = OutputFormat.JAVA_JUNIT_4
        )

        val fooResult = ei.seeResult(fooAction.getLocalId()) as RestCallResult
        fooResult.setTimedout(false)
        fooResult.setStatusCode(200)
        fooResult.setBody("[{}]") // example in restcountries
        fooResult.setBodyType(MediaType.APPLICATION_JSON_TYPE)

        val config = getConfig(format)
        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())
        val lines = writer.convertToCompilableTestCode(test, baseUrlOfSut)

        assertTrue(lines.toString().contains(".body(\"[0].isEmpty()\", is(true))"))
        assertFalse(lines.toString().contains(".body(\"'[0]'.isEmpty()\", is(true))"))
    }


    @Test
    fun testTestWithObjectAssertion(){
        val fooAction = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())

        val (format, baseUrlOfSut, ei) = buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(
                (mutableListOf<SqlAction>() to mutableListOf(fooAction))
            ),
            format = OutputFormat.JS_JEST
        )

        val fooResult = ei.seeResult(fooAction.getLocalId()) as RestCallResult
        fooResult.setTimedout(false)
        fooResult.setStatusCode(200)
        fooResult.setBody("""
           [
                {},
                {
                    "id":"foo",
                    "properties":[
                        {},
                        {
                          "name":"mapProperty1",
                          "type":"string",
                          "value":"one"
                        },
                        {
                          "name":"mapProperty2",
                          "type":"string",
                          "value":"two"
                        }],
                    "empty":{}
                }
           ]
        """.trimIndent())
        fooResult.setBodyType(MediaType.APPLICATION_JSON_TYPE)


        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())
        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = """
            test("test", async () => {
                
                const res_0 = await superagent
                        .get(baseUrlOfSut + "/foo")
                        .timeout({response: ${TestSuiteWriter.httpTimeoutVarMs}, deadline: ${TestSuiteWriter.httpTimeoutVarMs}}).set('Accept', "*/*")
                        .ok(res => res.status);
                
                expect(res_0.status).toBe(200);
                expect(res_0.header["content-type"].startsWith("application/json")).toBe(true);
                expect(res_0.body.length).toBe(2);
                expect(Object.keys(res_0.body[0]).length).toBe(0);
                expect(res_0.body[1].properties.length).toBe(3);
                expect(Object.keys(res_0.body[1].properties[0]).length).toBe(0);
                expect(res_0.body[1].properties[1].name).toBe("mapProperty1");
                expect(res_0.body[1].properties[1].type).toBe("string");
                expect(res_0.body[1].properties[1].value).toBe("one");
                expect(res_0.body[1].properties[2].name).toBe("mapProperty2");
                expect(res_0.body[1].properties[2].type).toBe("string");
                expect(res_0.body[1].properties[2].value).toBe("two");
                expect(Object.keys(res_0.body[1].empty).length).toBe(0);
            });

""".trimIndent()

        assertEquals(expectedLines, lines.toString())
    }


    @Test
    fun testTestWithObjectLengthAssertion(){
        val fooAction = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())

        val (format, baseUrlOfSut, ei) = buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(
                (mutableListOf<SqlAction>() to mutableListOf(fooAction))
            ),
            format = OutputFormat.JS_JEST
        )

        val fooResult = ei.seeResult(fooAction.getLocalId()) as RestCallResult
        fooResult.setTimedout(false)
        fooResult.setStatusCode(200)
        fooResult.setBody("""
           {
                "p1":{},
                "p2":{
                    "id":"foo",
                    "properties":[
                        {},
                        {
                          "name":"mapProperty1",
                          "type":"string",
                          "value":"one"
                        },
                        {
                          "name":"mapProperty2",
                          "type":"string",
                          "value":"two"
                        }],
                    "empty":{}
                }
           }
        """.trimIndent())
        fooResult.setBodyType(MediaType.APPLICATION_JSON_TYPE)

        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())
        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = """
            test("test", async () => {
                
                const res_0 = await superagent
                        .get(baseUrlOfSut + "/foo")
                        .timeout({response: ${TestSuiteWriter.httpTimeoutVarMs}, deadline: ${TestSuiteWriter.httpTimeoutVarMs}}).set('Accept', "*/*")
                        .ok(res => res.status);
                
                expect(res_0.status).toBe(200);
                expect(res_0.header["content-type"].startsWith("application/json")).toBe(true);
                expect(Object.keys(res_0.body.p1).length).toBe(0);
                expect(res_0.body.p2.properties.length).toBe(3);
                expect(Object.keys(res_0.body.p2.properties[0]).length).toBe(0);
                expect(res_0.body.p2.properties[1].name).toBe("mapProperty1");
                expect(res_0.body.p2.properties[1].type).toBe("string");
                expect(res_0.body.p2.properties[1].value).toBe("one");
                expect(res_0.body.p2.properties[2].name).toBe("mapProperty2");
                expect(res_0.body.p2.properties[2].type).toBe("string");
                expect(res_0.body.p2.properties[2].value).toBe("two");
                expect(Object.keys(res_0.body.p2.empty).length).toBe(0);
            });
            
""".trimIndent()
        assertEquals(expectedLines, lines.toString())
    }


    @Test
    fun testApplyAssertionEscapes(){
        val fooAction = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())

        val (format, baseUrlOfSut, ei) = buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(
                (mutableListOf<SqlAction>() to mutableListOf(fooAction))
            ),
            format = OutputFormat.JS_JEST
        )

        val fooResult = ei.seeResult(fooAction.getLocalId()) as RestCallResult
        val email = "foo@foo.foo"
        fooResult.setTimedout(false)
        fooResult.setStatusCode(200)
        fooResult.setBody("""
           {
                "email":"$email"
           }
        """.trimIndent())
        fooResult.setBodyType(MediaType.APPLICATION_JSON_TYPE)



        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())
        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        val expectedLines = """
            test("test", async () => {
                
                const res_0 = await superagent
                        .get(baseUrlOfSut + "/foo")
                        .timeout({response: ${TestSuiteWriter.httpTimeoutVarMs}, deadline: ${TestSuiteWriter.httpTimeoutVarMs}}).set('Accept', "*/*")
                        .ok(res => res.status);
                
                expect(res_0.status).toBe(200);
                expect(res_0.header["content-type"].startsWith("application/json")).toBe(true);
                expect(res_0.body.email).toBe("$email");
            });
            
""".trimIndent()
        assertEquals(expectedLines, lines.toString())
    }


    @Test
    fun testTestFlakyBodyForRestCallResponses(){
        val fooAction = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())

        val (format, baseUrlOfSut, ei) = buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(
                (mutableListOf<SqlAction>() to mutableListOf(fooAction))
            ),
            format = OutputFormat.JAVA_JUNIT_5
        )

        val fooResult = ei.seeResult(fooAction.getLocalId()) as RestCallResult
        fooResult.setTimedout(false)
        fooResult.setStatusCode(200)
        fooResult.setBody("""
           {
                "p0":[1,2],
                "p1":{},
                "p2":{
                    "id":"foo",
                    "properties":[
                        {},
                        {
                          "name":"mapProperty1",
                          "type":"string",
                          "value":"one"
                        },
                        {
                          "name":"mapProperty2",
                          "type":"string",
                          "value":"two"
                        }],
                    "empty":{}
                }
           }
        """.trimIndent())
        fooResult.setBodyType(MediaType.APPLICATION_JSON_TYPE)


        val barResult = RestCallResult(fooAction.getLocalId())
        barResult.setTimedout(false)
        barResult.setStatusCode(500)
        barResult.setBody("""
           {
                "p0":[1],
                "p1":{},
                "p2":{
                    "id":"foo",
                    "properties":[
                        {},
                        {
                          "name":"flaky1",
                          "type":"string",
                          "value":"flaky2"
                        }],
                    "empty":{
                        "flakyField4": 42
                    }
                }
           }
        """.trimIndent())
        barResult.setBodyType(MediaType.APPLICATION_JSON_TYPE)

        fooResult.setFlakiness(barResult)

        val config = getConfig(format)
        config.handleFlakiness = true

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())
        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        assertEquals(6, getNumberOfFlakyComment(config,lines.toString()))
    }

    @Test
    fun testTestFlakyListForRestCallResponses(){
        val fooAction = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())

        val (format, baseUrlOfSut, ei) = buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(
                (mutableListOf<SqlAction>() to mutableListOf(fooAction))
            ),
            format = OutputFormat.JAVA_JUNIT_5
        )

        val fooResult = ei.seeResult(fooAction.getLocalId()) as RestCallResult
        fooResult.setTimedout(false)
        fooResult.setStatusCode(200)
        fooResult.setBody("""
           ["foo", "bar", "baz"]
        """.trimIndent())
        fooResult.setBodyType(MediaType.APPLICATION_JSON_TYPE)


        val barResult = RestCallResult(fooAction.getLocalId())
        barResult.setTimedout(false)
        barResult.setStatusCode(500)
        barResult.setBody("""
           ["foo", "abc"]
        """.trimIndent())
        barResult.setBodyType(MediaType.APPLICATION_JSON_TYPE)

        fooResult.setFlakiness(barResult)

        val config = getConfig(format)
        config.handleFlakiness = true

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())
        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        assertEquals(3, getNumberOfFlakyComment(config,lines.toString()))
    }

    @Test
    fun testNumberMatchesForLong(){
        val fooAction = RestCallAction("1", HttpVerb.GET, RestPath("/foo"), mutableListOf())

        val (format, baseUrlOfSut, ei) = buildResourceEvaluatedIndividual(
            dbInitialization = mutableListOf(),
            groups = mutableListOf(
                (mutableListOf<SqlAction>() to mutableListOf(fooAction))
            ),
            format = OutputFormat.JAVA_JUNIT_5
        )

        val fooResult = ei.seeResult(fooAction.getLocalId()) as RestCallResult
        fooResult.setTimedout(false)
        fooResult.setStatusCode(200)
        fooResult.setBody(
            """
            {
              "p0": [3000000000, 3000000001, 3000000002]
            }
            """.trimIndent()
        )
        fooResult.setBodyType(MediaType.APPLICATION_JSON_TYPE)

        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())
        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)
        lines.toString().apply {
            assertTrue(contains("numberMatches(3000000000L)"))
            assertTrue(contains("numberMatches(3000000001L)"))
            assertTrue(contains("numberMatches(3000000002L)"))
        }
    }

    @Test
    fun testJsonPatchBodyRenderedAsDto() {
        val format = OutputFormat.KOTLIN_JUNIT_5
        val baseUrlOfSut = "baseUrlOfSut"

        val schema = ObjectGene("body", listOf(StringGene("name"), IntegerGene("age")))
        val typeGene = EnumGene("contentType", listOf("application/json-patch+json")).apply { index = 0 }
        val bodyParam = BodyParam(gene = JsonPatchDocumentGene("patch", schema), typeGene = typeGene)

        val action = RestCallAction("1", HttpVerb.PATCH, RestPath("/items/1"), mutableListOf(bodyParam))
        val individual = RestIndividual(mutableListOf(action), SampleType.RANDOM)
        TestUtils.doInitializeIndividualForTesting(individual, Randomness().apply { updateSeed(42L) })

        val fitnessVal = FitnessValue(0.0)
        val result = RestCallResult(action.getLocalId()).apply { setStatusCode(200) }
        val ei = EvaluatedIndividual(fitnessVal, individual, listOf(result))

        val config = getConfig(format)
        config.dtoForRequestPayload = true
        config.problemType = EMConfig.ProblemType.REST

        val test = TestCase(test = ei, name = "test")
        val writer = RestTestCaseWriter(config, PartialOracles())
        val output = writer.convertToCompilableTestCode(test, baseUrlOfSut).toString()

        // The JSON Patch body must be rendered as a DTO list, not as a raw JSON string.
        assertTrue(output.contains("list_${GeneToDto.JSON_PATCH_OPERATION_DTO}_"),
            "Expected DTO list variable in generated output")
        assertTrue(output.contains(".body(list_${GeneToDto.JSON_PATCH_OPERATION_DTO}_"),
            "Expected DTO variable passed as body argument")
        assertFalse(output.contains("{\"op\":"),
            "Body must not contain raw JSON string representation of a patch operation")
    }

    @Test
    fun testMultipartBodyEscapesDollarInKotlin() {
        val caption = StringGene("caption")
        val typeGene = EnumGene("contentType", listOf("multipart/form-data"))
        val bodyParam = BodyParam(ObjectGene("body", listOf(caption)), typeGene, null, mapOf("caption" to PartMeta(isFile = false)))

        val action = RestCallAction("1", HttpVerb.POST, RestPath("/upload"), mutableListOf(bodyParam))
        val individual = RestIndividual(mutableListOf(action), SampleType.RANDOM)
        TestUtils.doInitializeIndividualForTesting(individual, Randomness().apply { updateSeed(42L) })

        //set after initialization, which randomizes the values
        caption.value = "a\$bc"
        bodyParam.contentTypeGene.index = bodyParam.contentTypeGene.values.indexOf("multipart/form-data")

        val result = RestCallResult(action.getLocalId()).apply { setStatusCode(200) }
        val ei = EvaluatedIndividual(FitnessValue(0.0), individual, listOf(result))

        listOf(OutputFormat.KOTLIN_JUNIT_5, OutputFormat.JAVA_JUNIT_5).forEach { format ->
            val config = getConfig(format)
            config.problemType = EMConfig.ProblemType.REST
            val writer = RestTestCaseWriter(config, PartialOracles())
            val output = writer.convertToCompilableTestCode(TestCase(test = ei, name = "test"), "baseUrlOfSut").toString()

            if (format.isKotlin()) {
                assertTrue(output.contains("\\r\\na\\\$bc\\r\\n"), output)
            } else {
                assertTrue(output.contains("\\r\\na\$bc\\r\\n"), output)
            }
        }
    }

    @Test
    fun testMultipartBinaryFileIsWrittenAsBytes() {
        val png = MinimalFiles.files[HttpWsUtil.CONTENT_TYPE_PNG]!!
        val file = EnumGene("file", listOf(png))
        val typeGene = EnumGene("contentType", listOf("multipart/form-data"))
        val bodyParam = BodyParam(ObjectGene("body", listOf(file)), typeGene, null, mapOf("file" to PartMeta(isFile = true)))

        val action = RestCallAction("1", HttpVerb.POST, RestPath("/upload"), mutableListOf(bodyParam))
        val individual = RestIndividual(mutableListOf(action), SampleType.RANDOM)
        TestUtils.doInitializeIndividualForTesting(individual, Randomness().apply { updateSeed(42L) })

        //set after initialization, which randomizes the values
        bodyParam.contentTypeGene.index = bodyParam.contentTypeGene.values.indexOf("multipart/form-data")

        val result = RestCallResult(action.getLocalId()).apply { setStatusCode(200) }
        val ei = EvaluatedIndividual(FitnessValue(0.0), individual, listOf(result))

        mapOf(
            OutputFormat.KOTLIN_JUNIT_5 to listOf("\\u0089PNG", ".toByteArray(Charsets.ISO_8859_1))"),
            OutputFormat.JAVA_JUNIT_5 to listOf("\\u0089PNG", ".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))"),
            OutputFormat.PYTHON_UNITTEST to listOf("\\x89PNG", ".encode(\"latin-1\")"),
            OutputFormat.JS_JEST to listOf("\\x89PNG", "Buffer.from(\"", "\", \"latin1\")")
        ).forEach { (format, expected) ->
            val config = getConfig(format)
            config.problemType = EMConfig.ProblemType.REST
            val writer = RestTestCaseWriter(config, PartialOracles())
            val output = writer.convertToCompilableTestCode(TestCase(test = ei, name = "test"), "baseUrlOfSut").toString()

            expected.forEach { assertTrue(output.contains(it), "$format: $it in $output") }
            assertTrue(output.contains("filename=\\\"file.png\\\""), output)
            //no raw non-printable byte in the generated code
            assertTrue(output.none { it.code in 0x80..0xFF || it.code == 0 }, output)
        }
    }

    @Test
    fun testInActiveBodyParamInTest(){
        val stringGene = StringGene("stringGene")
        val optionalGene = OptionalGene(stringGene.name, stringGene)
        optionalGene.isActive = false
        val enumGene = EnumGene("contentType", listOf("text/plain"))
        stringGene.value = "EX_123"
        enumGene.index = 0
        val bodyParam = BodyParam(gene = optionalGene, typeGene = enumGene)
        bodyParam.contentRemoveQuotesGene.gene.value = false

        val format = OutputFormat.JAVA_JUNIT_5

        val textBody = bodyParam.getValueAsPrintableString(mode = GeneUtils.EscapeMode.TEXT, targetFormat = format)
        assertEquals("", textBody)

        val baseUrlOfSut = "baseUrlOfSut"
        val action = RestCallAction("1", HttpVerb.PUT, RestPath("/"), mutableListOf(bodyParam))
        val restActions = listOf(action).toMutableList()
        val individual = RestIndividual(restActions, SampleType.RANDOM)
        TestUtils.doInitializeIndividualForTesting(individual)

        val fitnessVal = FitnessValue(0.0)
        val result = RestCallResult(action.getLocalId())
        result.setTimedout(timedout = true)
        val results = listOf(result)
        val ei = EvaluatedIndividual(fitnessVal, individual, results)
        val config = getConfig(format)

        val test = TestCase(test = ei, name = "test")

        val writer = RestTestCaseWriter(config, PartialOracles())

        val lines = writer.convertToCompilableTestCode( test, baseUrlOfSut)

        assertFalse(lines.toString().contains(".body()"))

    }

    @Test
    fun testNonAsciiInPathParamIsEncoded() {
        // non-ASCII characters in path parameter values must be percent-encoded in generated test output.
        val format = OutputFormat.KOTLIN_JUNIT_5

        val pathParam = PathParam("key", CustomMutationRateGene("key", StringGene("key", "聚"), 1.0))
        val action = RestCallAction("1", HttpVerb.GET, RestPath("/api/{key}"), mutableListOf(pathParam))
        val individual = RestIndividual(mutableListOf(action), SampleType.RANDOM)
        TestUtils.doInitializeIndividualForTesting(individual)

        val result = RestCallResult(action.getLocalId())
        result.setTimedout(false)
        result.setStatusCode(200)
        val ei = EvaluatedIndividual(FitnessValue(0.0), individual, listOf(result))

        val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
        val lines = writer.convertToCompilableTestCode(TestCase(test = ei, name = "test"), "baseUrlOfSut")
        val output = lines.toString()

        assertFalse(output.contains("聚"),
            "Non-ASCII character must not appear raw in generated test output, got:\n$output")

        assertTrue(output.contains("%E8%81%9A"),
            "Non-ASCII character must be percent-encoded as %E8%81%9A in generated test output, got:\n$output")
    }

    @Test
    fun testStringWithDollarKotlin() {
        // A StringGene value containing '$' must be escaped as '\$' in generated Kotlin source. Currently,
        // SqlWriter.getPrintableValue applies StringEscapeUtils.escapeJava() after GeneUtils.applyEscapes(),
        // which doubles the backslash and leaves '$' bare, causing a Kotlin string template compile error.
        val aColumn = Column("name", VARCHAR, 10, databaseType = DatabaseType.H2)
        val aTable = Table("myTable", setOf(aColumn), HashSet<ForeignKey>())

        val gene = StringGene("name", "v\$t")
        val insertAction = SqlAction(aTable, setOf(aColumn), 0L, mutableListOf(gene))

        val (_, baseUrlOfSut, ei) = buildEvaluatedIndividual(mutableListOf(insertAction))

        val format = OutputFormat.KOTLIN_JUNIT_5
        val writer = RestTestCaseWriter(getConfig(format), PartialOracles())
        val lines = writer.convertToCompilableTestCode(TestCase(test = ei, name = "test"), baseUrlOfSut)

        val expectedLines = Lines(format).apply {
            add("@Test")
            add("fun test()  {")
            indent()
            add("val insertions = sql().insertInto(\"myTable\", 0L)")
            indent()
            indent()
            add(".d(\"name\", \"\\\"v\\\$t\\\"\")")
            deindent()
            add(".dtos()")
            deindent()
            add("val insertionsresult = controller.execInsertionsIntoDatabase(insertions)")
            deindent()
            add("}")
        }

        assertEquals(expectedLines.toString(), lines.toString())
    }
}
