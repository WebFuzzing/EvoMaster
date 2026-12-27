package org.evomaster.core.output

import org.evomaster.client.java.controller.api.dto.database.operations.InsertionDto
import org.evomaster.client.java.controller.api.dto.database.schema.DatabaseType
import org.evomaster.client.java.sql.SqlScriptRunner
import org.evomaster.core.output.compiler.CompilerForTestGenerated
import org.evomaster.core.search.action.EvaluatedDbAction
import org.evomaster.core.search.gene.numeric.IntegerGene
import org.evomaster.core.search.gene.placeholder.ImmutableDataHolderGene
import org.evomaster.core.search.gene.sql.SqlAutoIncrementGene
import org.evomaster.core.search.gene.sql.SqlForeignKeyGene
import org.evomaster.core.search.gene.sql.SqlPrimaryKeyGene
import org.evomaster.core.database.sql.SqlAction
import org.evomaster.core.database.sql.SqlActionResult
import org.evomaster.core.database.sql.SqlActionTransformer
import org.evomaster.core.database.sql.schema.Column
import org.evomaster.core.database.sql.schema.ColumnDataType
import org.evomaster.core.database.sql.schema.ForeignKey
import org.evomaster.core.database.sql.schema.Table
import org.evomaster.core.database.sql.schema.TableId
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.junit.jupiter.params.provider.EnumSource
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.util.UUID

class SqlWriterTest {

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun testHandleFKWithMultiColumnForeignKey(foreignKeyToAutoIncrement: Boolean) {
        val targetTableId = TableId("target")
        val pkCol1 = Column("pk1", ColumnDataType.INTEGER, databaseType = DatabaseType.H2,
            primaryKey = true, autoIncrement = foreignKeyToAutoIncrement)
        val pkCol2 = Column("pk2", ColumnDataType.INTEGER, databaseType = DatabaseType.H2, primaryKey = true)
        val targetTable = Table(targetTableId, setOf(pkCol1, pkCol2), emptySet())

        val sourceTableId = TableId("source")
        val fkCol1 = Column("fk1", ColumnDataType.INTEGER, databaseType = DatabaseType.H2,
            foreignKeyToAutoIncrement = foreignKeyToAutoIncrement)
        val fkCol2 = Column("fk2", ColumnDataType.INTEGER, databaseType = DatabaseType.H2)
        val foreignKey = ForeignKey(listOf(fkCol1, fkCol2), targetTableId, listOf(pkCol1, pkCol2))
        val sourceTable = Table(sourceTableId, setOf(fkCol1, fkCol2), setOf(foreignKey))

        val pkUniqueId = 100L
        val pkGene1 = SqlPrimaryKeyGene("pk1", targetTableId, IntegerGene("pk1", 10), pkUniqueId)
        val pkGene2 = SqlPrimaryKeyGene("pk2", targetTableId, IntegerGene("pk2", 20), pkUniqueId)
        val targetAction = SqlAction(targetTable, setOf(pkCol1, pkCol2), pkUniqueId, listOf(pkGene1, pkGene2))
        targetAction.setLocalId("0")

        val fkUniqueId = 101L
        val fkGene1 = SqlForeignKeyGene("fk1", fkUniqueId, targetTableId, "pk1", false,
            otherSourceColumnsInCompositeFK = setOf("fk2"), uniqueIdOfPrimaryKey = pkUniqueId)
        val fkGene2 = SqlForeignKeyGene("fk2", fkUniqueId, targetTableId, "pk2", false,
            otherSourceColumnsInCompositeFK = setOf("fk1"), uniqueIdOfPrimaryKey = pkUniqueId)
        val sourceAction = SqlAction(sourceTable, setOf(fkCol1, fkCol2), fkUniqueId, listOf(fkGene1, fkGene2))
        sourceAction.setLocalId("1")

        val format = OutputFormat.JAVA_JUNIT_5
        val lines = Lines(format)
        val dbInitialization = listOf(
            EvaluatedDbAction(targetAction, SqlActionResult("0").apply { setInsertExecutionResult(true) }),
            EvaluatedDbAction(sourceAction, SqlActionResult("1").apply { setInsertExecutionResult(true) })
        )

        SqlWriter.handleDbInitialization(
            format = format,
            dbInitialization = dbInitialization,
            lines = lines,
            sqlInsertionVars = mutableListOf(),
            skipFailure = false
        )

        val output = lines.toString()
        assertTrue(output.contains(".insertInto(\"source\", 101L)"))
        assertTrue(output.contains(".d(\"fk1\", \"10\")"))
        assertTrue(output.contains(".d(\"fk2\", \"20\")"))
    }

    @ParameterizedTest
    @EnumSource(OutputFormat::class, names = ["JAVA_JUNIT_5", "KOTLIN_JUNIT_5"])
    fun testExplicitGeneratedAndExistingKeysMatchSearchAndExecute(format: OutputFormat, @TempDir directory: Path) {
        for (kind in listOf("explicit", "generated", "existing")) {
            val parentId = TableId("parent_row")
            val childId = TableId("child_row")
            val pk = Column("id", ColumnDataType.INTEGER, databaseType = DatabaseType.H2, primaryKey = true, autoIncrement = true)
            // The middle row shares its primary key with the parent. The leaf inherits the
            // auto-increment metadata even when the root key is already known.
            val fk = Column("parent_id", ColumnDataType.INTEGER, databaseType = DatabaseType.H2,
                primaryKey = true, foreignKeyToAutoIncrement = true)
            val leafFk = Column("child_id", ColumnDataType.INTEGER, databaseType = DatabaseType.H2,
                foreignKeyToAutoIncrement = true)
            val parent = Table(parentId, setOf(pk), emptySet())
            val child = Table(childId, setOf(fk), setOf(ForeignKey(listOf(fk), parentId, listOf(pk))))
            val leaf = Table(TableId("leaf_row"), setOf(leafFk), setOf(ForeignKey(listOf(leafFk), childId, listOf(fk))))
            val parentGene = SqlPrimaryKeyGene("id", parentId,
                when (kind) {
                    "generated" -> SqlAutoIncrementGene("id")
                    "existing" -> ImmutableDataHolderGene("id", "9", false)
                    else -> IntegerGene("id", 9)
                }, 100L)
            val parentAction = SqlAction(parent, setOf(pk), 100L, listOf(parentGene), representExistingData = kind == "existing")
            val parentRef = SqlForeignKeyGene("parent_id", 101L, parentId, "id", false, uniqueIdOfPrimaryKey = 100L)
            val childAction = SqlAction(child, setOf(fk), 101L, listOf(
                SqlPrimaryKeyGene("parent_id", childId, parentRef, 101L)))
            val leafAction = SqlAction(leaf, setOf(leafFk), 102L, listOf(
                SqlForeignKeyGene("child_id", 102L, childId, "parent_id", false, uniqueIdOfPrimaryKey = 101L)))
            val actions = listOf(parentAction, childAction, leafAction)
            actions.forEachIndexed { i, action -> action.setLocalId(i.toString()) }
            val lines = Lines(format)
            SqlWriter.handleDbInitialization(format, actions.map {
                EvaluatedDbAction(it, SqlActionResult(it.getLocalId()).apply { setInsertExecutionResult(true) })
            }, lines, sqlInsertionVars = mutableListOf(), skipFailure = false)
            val text = lines.toString()
            if (kind == "generated") {
                assertTrue(text.contains(""".r("parent_id", 100L)"""), text)
                assertTrue(text.contains(""".r("child_id", 101L)"""), text)
            } else {
                assertTrue(text.contains(""".d("parent_id", "9")"""), text)
                assertTrue(text.contains(""".d("child_id", "9")"""), text)
                assertFalse(text.contains(".r("), text)
            }
            // Compile the generated DSL. Execution through the real SQL runner is checked below.
            val dsl = text.lineSequence().takeWhile { !it.contains("controller.execInsertionsIntoDatabase") }.joinToString("\n")
            val code = if (format.isJava()) """
                import java.util.List;
                import org.evomaster.client.java.controller.api.dto.database.operations.InsertionDto;
                import static org.evomaster.client.java.sql.dsl.SqlDsl.sql;
                public class SqlProbe { public List<InsertionDto> build() { $dsl return insertions; } }
            """.trimIndent() else """
                import org.evomaster.client.java.controller.api.dto.database.operations.InsertionDto
                import org.evomaster.client.java.sql.dsl.SqlDsl.sql
                class SqlProbe { fun build(): List<InsertionDto> {
                    $dsl
                    return insertions
                } }
            """.trimIndent()
            val output = directory.resolve(kind)
            Files.createDirectories(output)
            val source = output.resolve(if (format.isJava()) "SqlProbe.java" else "SqlProbe.kt")
            Files.writeString(source, code)
            CompilerForTestGenerated.compile(format, source.toFile(), output.toFile())
            URLClassLoader(arrayOf(output.toUri().toURL()), javaClass.classLoader).use { loader ->
                val klass = loader.loadClass("SqlProbe")
                @Suppress("UNCHECKED_CAST")
                val generated = klass.getMethod("build").invoke(klass.getDeclaredConstructor().newInstance()) as List<InsertionDto>
                val searched = SqlActionTransformer.transform(actions).insertions
                assertEquals(searched.size, generated.size)
                for ((expected, actual) in searched.zip(generated)) {
                    if (expected.id != null) assertEquals(expected.id, actual.id)
                    assertEquals(expected.data.map { Triple(it.variableName, it.printableValue, it.foreignKeyToPreviouslyGeneratedRow) },
                        actual.data.map { Triple(it.variableName, it.printableValue, it.foreignKeyToPreviouslyGeneratedRow) })
                }
                DriverManager.getConnection("jdbc:h2:mem:${UUID.randomUUID()}").use { connection ->
                    connection.createStatement().use {
                        it.execute("CREATE TABLE parent_row(id INTEGER GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY)")
                        it.execute("CREATE TABLE child_row(parent_id INTEGER PRIMARY KEY REFERENCES parent_row(id))")
                        it.execute("CREATE TABLE leaf_row(child_id INTEGER NOT NULL REFERENCES child_row(parent_id))")
                        if (kind == "existing") it.execute("INSERT INTO parent_row(id) VALUES (9)")
                    }
                    val inserted = SqlScriptRunner.execInsert(connection, generated)
                    assertTrue(inserted.executionResults.all { it })
                    connection.createStatement().use { statement ->
                        statement.executeQuery("SELECT child_id FROM leaf_row").use {
                            assertTrue(it.next())
                            assertEquals(if (kind == "generated") 1 else 9, it.getInt(1))
                            assertFalse(it.next())
                        }
                    }
                }
            }
        }
    }
}
