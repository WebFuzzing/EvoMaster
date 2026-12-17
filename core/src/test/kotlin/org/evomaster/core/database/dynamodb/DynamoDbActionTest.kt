package org.evomaster.core.database.dynamodb

import org.evomaster.client.java.controller.api.dto.database.execution.DynamoDbExecutionsDto
import org.evomaster.client.java.controller.api.dto.database.execution.DynamoDbFailedQuery
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbAttributeValueDto
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbDtoUtils
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbKeyScalarTypeDto
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbValueTypeDto
import org.evomaster.core.search.gene.BooleanGene
import org.evomaster.core.search.gene.ObjectGene
import org.evomaster.core.search.gene.UUIDGene
import org.evomaster.core.search.gene.collection.ArrayGene
import org.evomaster.core.search.gene.collection.EnumGene
import org.evomaster.core.search.gene.collection.HeterogeneousListGene
import org.evomaster.core.search.gene.collection.ProtectedUniqueArrayGene
import org.evomaster.core.search.gene.datetime.DateGene
import org.evomaster.core.search.gene.datetime.DateTimeGene
import org.evomaster.core.search.gene.datetime.FormatForDatesAndTimes
import org.evomaster.core.search.gene.datetime.TimeGene
import org.evomaster.core.search.gene.numeric.BigDecimalGene
import org.evomaster.core.search.gene.numeric.IntegerGene
import org.evomaster.core.search.gene.numeric.LongGene
import org.evomaster.core.search.gene.placeholder.ImmutableDataHolderGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.gene.wrapper.ChoiceGene
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.UUID

/** Tests the DynamoDB initialization action and its execution result. */
class DynamoDbActionTest {

    @Test
    fun actionExposesStableMetadataAndCopiesGenesIndependently() {
        val original = DynamoDbAction(
            "WorldCupPlayers",
            listOf(StringGene("country", "Argentina"))
        )

        val copy = original.copy() as DynamoDbAction
        (copy.genes.single() as StringGene).value = "Brazil"

        assertEquals("DynamoDB_INSERT_WorldCupPlayers", original.getName())
        assertEquals(DynamoDbAction::class.java.name, original.getActionGroupKey())
        assertEquals("WorldCupPlayers|country:STRING=Argentina", original.insertionKey())
        assertSame(original.genes.single(), original.seeTopGenes().single())
        assertNotSame(original.genes.single(), copy.genes.single())
        assertEquals("Argentina", (original.genes.single() as StringGene).value)
        assertEquals("Brazil", (copy.genes.single() as StringGene).value)
    }

    @Test
    fun actionComputesInsertionKeyForDocumentAndSetAttributesWithoutThrowing() {
        val rolesDto = DynamoDbDtoUtils.fromPlainValue("roles", setOf("captain", "forward"))
        val scoresDto = DynamoDbDtoUtils.fromPlainValue("scores", setOf(BigDecimal("10.50"), BigDecimal("2")))
        val action = DynamoDbAction(
            "Users",
            listOf(
                StringGene("id", "user-1"),
                ObjectGene("details", listOf(StringGene("city", "Rome"))),
                DynamoDbInsertBuilder.buildDocumentGene("roles", rolesDto),
                DynamoDbInsertBuilder.buildDocumentGene("scores", scoresDto)
            )
        )
        val key = action.insertionKey()
        assertTrue(key.startsWith("Users|id:STRING=user-1|details:MAP={"))
        assertTrue(key.contains("|roles:STRING_SET={"))
        assertTrue(key.contains("|scores:NUMBER_SET={"))
    }

    @Test
    fun setGenesPreserveTypesAndCopyIndependently() {
        val ssGene = ProtectedUniqueArrayGene(
            name = "positions",
            template = StringGene("positions_elem"),
            protectedCount = 2,
            elements = mutableListOf(StringGene("positions_0", "forward"), StringGene("positions_1", "captain"))
        )
        val nsGene = ProtectedUniqueArrayGene(
            name = "numbers",
            template = BigDecimalGene("numbers_elem"),
            protectedCount = 2,
            elements = mutableListOf(BigDecimalGene("numbers_0", BigDecimal("10.50")), BigDecimalGene("numbers_1", BigDecimal("2")))
        )
        val action = DynamoDbAction(
            "WorldCupPlayers",
            listOf(ssGene, nsGene)
        )

        val copy = action.copy() as DynamoDbAction
        ((copy.genes[0] as ProtectedUniqueArrayGene<*>).getViewOfElements()[0] as StringGene).value = "goalkeeper"
        ((copy.genes[1] as ProtectedUniqueArrayGene<*>).getViewOfElements()[0] as BigDecimalGene).value = BigDecimal("99")

        assertEquals(setOf("captain", "forward"), DynamoDbAction.toPlainValue(action.genes[0]))
        assertEquals(setOf("captain", "goalkeeper"), DynamoDbAction.toPlainValue(copy.genes[0]))
        assertEquals(listOf("captain", "forward"), DynamoDbAction.toDto(action.genes[0]).setValue)
        assertEquals(DynamoDbValueTypeDto.STRING_SET, DynamoDbAction.toDto(action.genes[0]).type)
        assertEquals(listOf("2", "10.50"), DynamoDbAction.toDto(action.genes[1]).setValue)
        assertEquals(listOf("2", "99"), DynamoDbAction.toDto(copy.genes[1]).setValue)
    }

    @Test
    fun unifiedGeneConversionHandlesAllSupportedTopLevelAndNestedGeneTypes() {
        val uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
        val uniqueStrings = ArrayGene(
            name = "uniqueStrings",
            template = StringGene("elem"),
            uniqueElements = true,
            elements = mutableListOf(StringGene("e0", "b"), StringGene("e1", "a"))
        )
        val uniqueNumbers = ArrayGene(
            name = "uniqueNumbers",
            template = BigDecimalGene("elem"),
            uniqueElements = true,
            elements = mutableListOf(BigDecimalGene("e0", BigDecimal("1E+3")), BigDecimalGene("e1", BigDecimal("2")))
        )
        val choice = ChoiceGene(
            name = "chosen",
            geneChoices = listOf(StringGene("s", "alpha"), BigDecimalGene("n", BigDecimal("42"))),
            activeChoice = 1
        )
        val genes = listOf(
            StringGene("str", "hello"),
            DateTimeGene(
                "dt",
                date = DateGene("d", year = IntegerGene("y", 2026), month = IntegerGene("m", 6), day = IntegerGene("day", 11), format = FormatForDatesAndTimes.ISO_LOCAL),
                time = TimeGene("t", hour = IntegerGene("h", 19), minute = IntegerGene("min", 0), second = IntegerGene("s", 0), format = FormatForDatesAndTimes.ISO_LOCAL),
                format = FormatForDatesAndTimes.ISO_LOCAL
            ),
            DateGene("date", year = IntegerGene("y", 2026), month = IntegerGene("m", 6), day = IntegerGene("day", 11), format = FormatForDatesAndTimes.ISO_LOCAL),
            TimeGene("time", hour = IntegerGene("h", 19), minute = IntegerGene("min", 30), second = IntegerGene("s", 0), format = FormatForDatesAndTimes.ISO_LOCAL),
            UUIDGene("uuid", mostSigBits = LongGene("m", uuid.mostSignificantBits), leastSigBits = LongGene("l", uuid.leastSignificantBits)),
            EnumGene("status", listOf("CLOSED", "OPEN"), index = 1),
            BigDecimalGene("bigNum", BigDecimal("1E+10")),
            BooleanGene("flag", true),
            uniqueStrings,
            uniqueNumbers,
            ImmutableDataHolderGene("missing", "null", inQuotes = false),
            choice
        )

        val action = DynamoDbAction("Events", genes)
        val dtos = action.toAttributeDtos().associateBy { it.attributeName }

        assertEquals(DynamoDbValueTypeDto.STRING, dtos.getValue("str").type)
        assertEquals("hello", dtos.getValue("str").value)
        assertEquals(DynamoDbValueTypeDto.STRING, dtos.getValue("dt").type)
        assertEquals("2026-06-11T19:00:00", dtos.getValue("dt").value)
        assertEquals(DynamoDbValueTypeDto.STRING, dtos.getValue("date").type)
        assertEquals("2026-06-11", dtos.getValue("date").value)
        assertEquals(DynamoDbValueTypeDto.STRING, dtos.getValue("time").type)
        assertEquals("19:30:00", dtos.getValue("time").value)
        assertEquals(DynamoDbValueTypeDto.STRING, dtos.getValue("uuid").type)
        assertEquals(uuid.toString(), dtos.getValue("uuid").value)
        assertEquals(DynamoDbValueTypeDto.STRING, dtos.getValue("status").type)
        assertEquals("OPEN", dtos.getValue("status").value)
        assertEquals(DynamoDbValueTypeDto.NUMBER, dtos.getValue("bigNum").type)
        assertEquals("10000000000", dtos.getValue("bigNum").value)
        assertEquals(DynamoDbValueTypeDto.BOOLEAN, dtos.getValue("flag").type)
        assertEquals("true", dtos.getValue("flag").value)
        assertEquals(DynamoDbValueTypeDto.STRING_SET, dtos.getValue("uniqueStrings").type)
        assertEquals(listOf("a", "b"), dtos.getValue("uniqueStrings").setValue)
        assertEquals(DynamoDbValueTypeDto.NUMBER_SET, dtos.getValue("uniqueNumbers").type)
        assertEquals(listOf("2", "1000"), dtos.getValue("uniqueNumbers").setValue)
        assertEquals(DynamoDbValueTypeDto.NULL, dtos.getValue("missing").type)
        assertNull(DynamoDbAction.toPlainValue(genes[10]))
        assertEquals(DynamoDbValueTypeDto.NUMBER, dtos.getValue("chosen").type)
        assertEquals("42", dtos.getValue("chosen").value)
    }

    @Test
    fun actionResultTracksInsertionOutcomeAndMatchesDynamoDbActions() {
        val action = DynamoDbAction(
            "WorldCupPlayers",
            listOf(StringGene("country", "Argentina"))
        )
        val result = DynamoDbActionResult("source")

        assertFalse(result.getInsertExecutionResult())
        result.setInsertExecutionResult(true)

        assertTrue(result.getInsertExecutionResult())
        assertTrue(result.matchedType(action))
        assertTrue(result.copy().getInsertExecutionResult())
    }

    @Test
    fun executionPreservesFailedQueriesAndAcceptsMissingDto() {
        val query = DynamoDbFailedQuery(
            "WorldCupPlayers",
            listOf(DynamoDbAttributeValueDto("country", DynamoDbKeyScalarTypeDto.STRING, "Argentina"))
        )
        val dto = DynamoDbExecutionsDto()
        dto.failedQueries.add(query)

        assertSame(query, DynamoDbExecution.fromDto(dto).failedQueries.single())
        assertTrue(DynamoDbExecution.fromDto(null).failedQueries.isEmpty())
    }

    @Test
    fun playerProfilesExhaustiveItemRoundTripsThroughActionToDto() {
        val profile = linkedMapOf<String, Any?>(
            "playerId" to "ARG-10",
            "country" to "Argentina",
            "jerseyNumber" to BigDecimal("10"),
            "captain" to true,
            "roles" to setOf("captain", "forward", "playmaker"),
            "tournamentYears" to setOf(BigDecimal("2006"), BigDecimal("2014"), BigDecimal("2022")),
            "emptyAwards" to emptyList<Any?>(),
            "emptyMetadata" to emptyMap<String, Any?>(),
            "matchTimeline" to listOf(
                "Final",
                BigDecimal("120"),
                true,
                null,
                mapOf("opponent" to "France", "goals" to BigDecimal("2"))
            ),
            "retiredAt" to null
        )
        val dto = DynamoDbDtoUtils.fromPlainValue("profile", profile)
        val gene = DynamoDbInsertBuilder.buildDocumentGene("profile", dto)
        val action = DynamoDbAction(
            "PlayerProfiles",
            listOf(gene)
        )

        assertEquals(dto, action.toAttributeDtos().single())
        assertTrue((gene as ObjectGene).fixedFields.first { it.name == "emptyAwards" } is HeterogeneousListGene)
        assertTrue(gene.fixedFields.first { it.name == "roles" } is ProtectedUniqueArrayGene<*>)
    }
}
