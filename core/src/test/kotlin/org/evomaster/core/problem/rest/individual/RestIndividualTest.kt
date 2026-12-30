package org.evomaster.core.problem.rest.individual

import org.evomaster.client.java.controller.api.dto.database.execution.DynamoDbFailedQuery
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbAttributeValueDto
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbKeyScalarTypeDto
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbValueTypeDto
import org.evomaster.core.TestUtils
import org.evomaster.core.database.dynamodb.DynamoDbAction
import org.evomaster.core.database.dynamodb.DynamoDbInsertBuilder
import org.evomaster.core.problem.util.BindingBuilder
import org.evomaster.core.problem.enterprise.SampleType
import org.evomaster.core.problem.rest.data.RestIndividual
import org.evomaster.core.problem.rest.resource.RestResourceCalls
import org.evomaster.core.search.GroupsOfChildren
import org.evomaster.core.search.action.ActionFilter
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.service.Randomness
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * created by manzhang on 2024/1/30
 */
class RestIndividualTest {

    @Test
    fun testDynamoDbInsertionFollowsTheRestInput() {
        val rest = TestUtils.generateFakeQueryRestAction("1", "/players")
        val country = rest.seeTopGenes().filterIsInstance<StringGene>().single()
        country.value = "Argentina"
        val individual = RestIndividual(mutableListOf(rest), SampleType.RANDOM)
        individual.resetLocalIdRecursively()
        individual.doInitializeLocalId()
        individual.doInitialize()

        val insertion = TestUtils.generateFakeDynamoDbAction("WorldCupPlayers", "country", "Argentina")
        individual.addInitializingActions(listOf(insertion))
        BindingBuilder.bindDynamoDbInsertActionsToInputs(
            listOf(insertion), individual.seeFullTreeGenes(ActionFilter.NO_INIT)
        )
        assertTrue(individual.verifyBindingGenes())

        val copy = individual.copy() as RestIndividual
        val copiedCountry = copy.seeFullTreeGenes(ActionFilter.NO_INIT).filterIsInstance<StringGene>().single()
        val copiedInsertion = copy.seeDynamoDbActions().single() as DynamoDbAction
        copiedCountry.value = "Uruguay"
        copiedCountry.syncBindingGenesBasedOnThis()

        assertEquals("Uruguay", (copiedInsertion.attributes.single().gene as StringGene).value)
        assertEquals("Argentina", (insertion.attributes.single().gene as StringGene).value)
    }



    @Test
    fun testFlattenStructure(){
        val twoDbActions = TestUtils.generateTwoFakeDbActions(1001L, 1002L, 12345L, 10L, "Foo", "Bar", 0, 42)
        val fooAction = TestUtils.generateFakeQueryRestAction("1", "/foo")
        val barAction = TestUtils.generateFakeQueryRestAction("2", "/bar", true)
        val dynamoDbAction = TestUtils.generateFakeDynamoDbAction("WorldCupPlayers", "country", "Argentina")
        val fooResource = RestResourceCalls(
            actions = listOf(fooAction),
            sqlActions = listOf(twoDbActions[0])
        ).apply { addChild(dynamoDbAction) }
        assertEquals(listOf(dynamoDbAction), fooResource.seeActions(ActionFilter.ONLY_DYNAMODB))
        assertTrue(fooResource.seeActions(ActionFilter.INIT).contains(dynamoDbAction))
        assertTrue(fooResource.seeActions(ActionFilter.ONLY_DB).contains(dynamoDbAction))

        val fakeInd = RestIndividual(
            mutableListOf(
                fooResource,
                RestResourceCalls(actions = listOf(barAction), sqlActions = listOf(twoDbActions[1]))
            ),
            SampleType.RANDOM
        )

        assertTrue(fakeInd.getResourceCalls().isNotEmpty())
        assertEquals(2, fakeInd.getResourceCalls().size)
        assertTrue(fakeInd.seeInitializingActions().isEmpty())

        fakeInd.resetLocalIdRecursively()
        fakeInd.doInitializeLocalId()
        fakeInd.doInitialize()

        fakeInd.ensureFlattenedStructure()

        assertTrue(fakeInd.getResourceCalls().isEmpty())
        assertEquals(3, fakeInd.seeInitializingActions().size)
        assertEquals(listOf(dynamoDbAction), fakeInd.seeDynamoDbActions())
        assertEquals(2, fakeInd.seeMainExecutableActions().size)

    }

    @Test
    fun testDynamoDbSeedKeysSurviveCopyAndMutationAndDropOnRemoval() {
        val rest = TestUtils.generateFakeQueryRestAction("1", "/players")
        val individual = RestIndividual(mutableListOf(rest), SampleType.RANDOM)
        individual.resetLocalIdRecursively()
        individual.doInitializeLocalId()
        individual.doInitialize()

        val query = DynamoDbFailedQuery(
            "WorldCupPlayers",
            listOf(DynamoDbAttributeValueDto("country", DynamoDbValueTypeDto.STRING, "Argentina")),
            linkedMapOf("recordKey" to DynamoDbKeyScalarTypeDto.STRING)
        )
        val randomness = Randomness()
        val seeded = DynamoDbInsertBuilder.buildSeededInsertActions(listOf(query), randomness = randomness).single()
        individual.addInitializingActions(listOf(seeded.action))
        individual.dynamoDbSeedKeys.record(seeded.action, seeded.seedKey)

        val copy = individual.copy() as RestIndividual
        val copiedAction = copy.seeDynamoDbActions().single()
        (copiedAction.attributes.first { it.attributeName == "country" }.gene as StringGene).value = "Uruguay"

        val originalKeys = individual.dynamoDbSeedKeys.deduplicationKeys(individual.seeDynamoDbActions())
        val copiedKeys = copy.dynamoDbSeedKeys.deduplicationKeys(copy.seeDynamoDbActions())
        assertTrue(seeded.seedKey in originalKeys)
        assertTrue(seeded.seedKey in copiedKeys)
        assertTrue(copiedAction.insertionKey() in copiedKeys)
        assertFalse(copiedAction.insertionKey() in originalKeys)

        val repeated = DynamoDbInsertBuilder.buildSeededInsertActions(
            listOf(query),
            copiedKeys,
            randomness
        )
        assertTrue(repeated.isEmpty())

        copy.killAllInGroup(GroupsOfChildren.INITIALIZATION_DYNAMODB)
        val keysAfterRemoval = copy.dynamoDbSeedKeys.deduplicationKeys(copy.seeDynamoDbActions())
        assertTrue(keysAfterRemoval.isEmpty())
        assertTrue(seeded.seedKey in individual.dynamoDbSeedKeys.deduplicationKeys(individual.seeDynamoDbActions()))
        assertEquals(
            1,
            DynamoDbInsertBuilder.buildSeededInsertActions(
                listOf(query),
                keysAfterRemoval,
                randomness
            ).size
        )
    }
}
