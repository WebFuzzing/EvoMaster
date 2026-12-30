package org.evomaster.core.database.dynamodb

import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbDtoUtils
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbValueTypeDto
import org.evomaster.core.search.gene.BooleanGene
import org.evomaster.core.search.gene.collection.HeterogeneousListGene
import org.evomaster.core.search.gene.numeric.BigDecimalGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.gene.wrapper.ChoiceGene
import org.evomaster.core.search.gene.wrapper.NullableGene
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/** Tests conversion of DynamoDB initialization actions to controller DTOs. */
class DynamoDbActionTransformerTest {

    @Test
    fun transformsAllSupportedScalarTypes() {
        val action = DynamoDbAction(
            "WorldCupPlayers",
            listOf(
                DynamoDbAttributeGene("country", DynamoDbValueType.STRING, StringGene("country", "Argentina")),
                DynamoDbAttributeGene("fifaId", DynamoDbValueType.NUMBER, BigDecimalGene("fifaId", BigDecimal("10.50"))),
                DynamoDbAttributeGene("captain", DynamoDbValueType.BOOLEAN, BooleanGene("captain", true))
            )
        )

        val insertion = DynamoDbActionTransformer.transform(listOf(action)).insertions.single()

        assertEquals("WorldCupPlayers", insertion.tableName)
        assertEquals("Argentina", insertion.attributes[0].value)
        assertEquals("10.50", insertion.attributes[1].value)
        assertEquals("true", insertion.attributes[2].value)
        assertEquals(
            listOf(DynamoDbValueTypeDto.STRING, DynamoDbValueTypeDto.NUMBER, DynamoDbValueTypeDto.BOOLEAN),
            insertion.attributes.map { it.type }
        )
    }

    @Test
    fun transformsDocumentSetAndNullAttributes() {
        val rolesDto = DynamoDbDtoUtils.fromPlainValue("roles", setOf("forward", "captain"))
        val scoresDto = DynamoDbDtoUtils.fromPlainValue("scores", setOf(BigDecimal("10.50"), BigDecimal("2")))
        val nestedDto = DynamoDbDtoUtils.fromPlainValue(
            "details",
            mapOf("tags" to setOf("world-cup", "mvp"), "coach" to null)
        )
        val nullDto = DynamoDbDtoUtils.fromPlainValue("retiredAt", null)

        val action = DynamoDbAction(
            "WorldCupPlayers",
            listOf(
                DynamoDbAttributeGene("roles", DynamoDbValueType.STRING_SET, DynamoDbInsertBuilder.buildDocumentGene("roles", rolesDto)),
                DynamoDbAttributeGene("scores", DynamoDbValueType.NUMBER_SET, DynamoDbInsertBuilder.buildDocumentGene("scores", scoresDto)),
                DynamoDbAttributeGene("details", DynamoDbValueType.MAP, DynamoDbInsertBuilder.buildDocumentGene("details", nestedDto)),
                DynamoDbAttributeGene("retiredAt", DynamoDbValueType.NULL, DynamoDbInsertBuilder.buildDocumentGene("retiredAt", nullDto))
            )
        )

        val attributes = DynamoDbActionTransformer.transform(listOf(action)).insertions.single().attributes
        assertEquals(DynamoDbValueTypeDto.STRING_SET, attributes[0].type)
        assertEquals(listOf("captain", "forward"), attributes[0].setValue)
        assertEquals(DynamoDbValueTypeDto.NUMBER_SET, attributes[1].type)
        assertEquals(listOf("2", "10.50"), attributes[1].setValue)
        assertEquals(DynamoDbValueTypeDto.MAP, attributes[2].type)
        assertEquals(DynamoDbValueTypeDto.STRING_SET, attributes[2].mapValue.getValue("tags").type)
        assertEquals(listOf("mvp", "world-cup"), attributes[2].mapValue.getValue("tags").setValue)
        assertEquals(DynamoDbValueTypeDto.NULL, attributes[2].mapValue.getValue("coach").type)
        assertEquals(DynamoDbValueTypeDto.NULL, attributes[3].type)

        val initialKey = action.insertionKey()
        val nullGene = action.attributes[3].gene as NullableGene
        val choice = nullGene.gene as ChoiceGene<*>
        nullGene.isActive = true
        for ((index, value) in listOf("null", BigDecimal("10.50"), true).withIndex()) {
            choice.selectActiveGene(index)
            when (val selected = choice.activeGene()) {
                is StringGene -> selected.value = value as String
                is BigDecimalGene -> selected.value = value as BigDecimal
                is BooleanGene -> selected.value = value as Boolean
            }
            val actual = DynamoDbActionTransformer.transform(listOf(action)).insertions.single().attributes[3]
            assertEquals(DynamoDbDtoUtils.fromPlainValue("retiredAt", value), actual)
            assertEquals(value, action.attributes[3].toPlainValue())
            assertNotEquals(initialKey, action.insertionKey())
            assertEquals(action.insertionKey(), (action.copy() as DynamoDbAction).insertionKey())
        }
        nullGene.isActive = false
        assertEquals(initialKey, action.insertionKey())
    }

    @Test
    fun transformsAnEmptyActionList() {
        assertTrue(DynamoDbActionTransformer.transform(emptyList()).insertions.isEmpty())
    }

    /** Copies of individuals and insertion DTOs must not share document payloads. */
    @Test
    fun isolatesNestedWorldCupTemplates() {
        val source = DynamoDbDtoUtils.fromPlainValue("squad", mapOf("players" to listOf("Lionel Messi")))
        val docGene = DynamoDbInsertBuilder.buildDocumentGene("squad", source)
        val action = DynamoDbAction("WorldCupPlayers", listOf(DynamoDbAttributeGene("squad", DynamoDbValueType.MAP, docGene)))
        source.mapValue.clear()
        val copied = action.copy() as DynamoDbAction
        val transported = DynamoDbActionTransformer.transform(listOf(action)).insertions.single().attributes.single()
        transported.mapValue.clear()
        val independent = DynamoDbActionTransformer.transform(listOf(copied)).insertions.single().attributes.single()
        assertEquals("Lionel Messi", independent.mapValue.getValue("players").listValue.single().value)
    }

    @Test
    fun transformsExhaustivePlayerProfilesItemIncludingEmptyListAndSets() {
        val profile = linkedMapOf<String, Any?>(
            "country" to "Argentina",
            "roles" to setOf("captain", "forward"),
            "jerseyNumbers" to setOf(BigDecimal("10"), BigDecimal("19")),
            "emptyAwards" to emptyList<Any?>(),
            "matchTimeline" to listOf("Final", BigDecimal("120"), true, null, mapOf("opponent" to "France")),
            "coach" to null
        )
        val profileDto = DynamoDbDtoUtils.fromPlainValue("profile", profile)
        val action = DynamoDbAction(
            "PlayerProfiles",
            listOf(
                DynamoDbAttributeGene(
                    "profile",
                    DynamoDbValueType.MAP,
                    DynamoDbInsertBuilder.buildDocumentGene("profile", profileDto)
                )
            )
        )

        val transported = DynamoDbActionTransformer.transform(listOf(action)).insertions.single().attributes.single()
        assertEquals(profileDto, transported)
    }

    @Test
    fun transformsAnActivatedNullListElement() {
        val dto = DynamoDbDtoUtils.fromPlainValue("matchTimeline", listOf("Final", null))
        val list = DynamoDbInsertBuilder.buildDocumentGene("matchTimeline", dto) as HeterogeneousListGene
        val gene = list.elements[1] as NullableGene
        val choice = gene.gene as ChoiceGene<*>
        choice.selectActiveGene(2)
        (choice.activeGene() as BooleanGene).value = true
        gene.isActive = true

        val attribute = DynamoDbAttributeGene("matchTimeline", DynamoDbValueType.LIST, list)
        assertEquals(listOf("Final", true), attribute.toPlainValue())
        assertEquals(DynamoDbDtoUtils.fromPlainValue("matchTimeline", listOf("Final", true)), attribute.toDto())
    }
}
