package org.evomaster.core.database.neo4j

import org.evomaster.client.java.controller.api.dto.database.neo4j.Neo4jUniqueKeyDto
import org.evomaster.client.java.controller.api.dto.database.neo4j.Neo4jUniqueKeyExistingValueDto
import org.evomaster.client.java.controller.api.dto.database.operations.Neo4jInsertionEntryDto
import org.evomaster.client.java.controller.api.dto.database.operations.Neo4jPropertyTypeDto
import org.evomaster.core.problem.enterprise.SampleType
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.data.RestIndividual
import org.evomaster.core.problem.rest.data.RestPath
import org.evomaster.core.search.gene.BooleanGene
import org.evomaster.core.search.gene.Gene
import org.evomaster.core.search.gene.numeric.LongGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.service.Randomness
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class Neo4jActionUtilsTest {

    private val randomness = Randomness().apply { updateSeed(42) }

    private fun key(label: String, vararg properties: String, existing: List<List<Neo4jInsertionEntryDto>> = emptyList()) =
        Neo4jUniqueKeyDto().also {
            it.label = label
            it.properties = properties.toMutableList()
            it.existingValues = existing.map { values -> Neo4jUniqueKeyExistingValueDto(values) }.toMutableList()
        }

    /** The unique keys of a database, with the values it already holds for them, as the sampler reads them. */
    private class UniqueKeys(vararg keys: Neo4jUniqueKeyDto) {
        val schema = Neo4jSchema(emptyList(), keys.map { Neo4jUniqueKey.fromDto(it) })
        val existingData = Neo4jInsertBuilder.buildExistingDataActions(keys.toList())
    }

    private fun keys(vararg keys: Neo4jUniqueKeyDto) = UniqueKeys(*keys)

    private fun string(key: String, value: String) = Neo4jPropertyGene(key, Neo4jPropertyTypeDto.STRING, StringGene(key, value))

    private fun integer(key: String, value: Long) = Neo4jPropertyGene(key, Neo4jPropertyTypeDto.INTEGER, LongGene(key, value))

    private fun node(label: String, vararg properties: Neo4jPropertyGene) = Neo4jNodeTemplate(listOf(label), properties.toList())

    /** An insertion whose nodes get the keys of their labels, as the insert builder gives them. */
    private fun action(uniqueKeys: UniqueKeys?, vararg nodes: Neo4jNodeTemplate) = Neo4jDbAction(
        nodes.map { Neo4jNodeTemplate(it.labels, it.properties, uniqueKeys?.schema?.uniqueKeysFor(it.labels) ?: emptyList()) },
        emptyList(),
        "MATCH (n) RETURN n"
    )

    /** The data already in the database for every key, as it is placed before the insertions of a test. */
    private fun existing(uniqueKeys: UniqueKeys): List<Neo4jDbAction> =
        uniqueKeys.existingData.map { it.copy() as Neo4jDbAction }

    private fun repair(uniqueKeys: UniqueKeys, vararg insertions: Neo4jDbAction): List<Neo4jDbAction> =
        Neo4jActionUtils.repairUniqueKeys(existing(uniqueKeys) + insertions, randomness)

    private fun value(action: Neo4jDbAction, node: Int = 0, property: String = "id"): String =
        action.nodes[node].properties.first { it.key == property }.valueAsText()

    @Test
    fun anIdRepeatedInTheSameTestIsChangedOnTheLaterInsertion() {
        val uniqueKeys = keys(key("Adopter", "id"))
        val first = action(uniqueKeys, node("Adopter", string("id", "gQNkuJUNO_nF"), string("name", "Ana")))
        val second = action(uniqueKeys, node("Adopter", string("id", "gQNkuJUNO_nF"), string("name", "Ana")))

        val broken = repair(uniqueKeys, first, second)

        assertTrue(broken.isEmpty())
        assertEquals("gQNkuJUNO_nF", value(first))
        assertNotEquals("gQNkuJUNO_nF", value(second))
        assertEquals("Ana", value(second, property = "name"))
    }

    @Test
    fun anIdAlreadyInTheDatabaseIsChanged() {
        val uniqueKeys = keys(key("Player", "id",
            existing = listOf(listOf(Neo4jInsertionEntryDto("id", Neo4jPropertyTypeDto.INTEGER, "7")))))
        val insertion = action(uniqueKeys, node("Player", integer("id", 7)))

        assertTrue(repair(uniqueKeys, insertion).isEmpty())
        assertNotEquals("7", value(insertion))
    }

    @Test
    fun theSameTextWithAnotherTypeIsNotARepetition() {
        val uniqueKeys = keys(key("Player", "id",
            existing = listOf(listOf(Neo4jInsertionEntryDto("id", Neo4jPropertyTypeDto.INTEGER, "7")))))
        val insertion = action(uniqueKeys, node("Player", string("id", "7")))

        repair(uniqueKeys, insertion)

        assertEquals("7", value(insertion))
    }

    @Test
    fun onlyNodesWithTheLabelOfTheKeyAreBound() {
        val uniqueKeys = keys(key("Adopter", "id"))
        val first = action(uniqueKeys, node("Pet", string("id", "x")))
        val second = action(uniqueKeys, node("Pet", string("id", "x")))

        repair(uniqueKeys, first, second)

        assertEquals("x", value(first))
        assertEquals("x", value(second))
    }

    @Test
    fun aCompositeKeyOnlyClashesOnAllItsProperties() {
        val uniqueKeys = keys(key("Match", "white", "black"))
        val a = action(uniqueKeys, node("Match", string("white", "w"), string("black", "b1")))
        val b = action(uniqueKeys, node("Match", string("white", "w"), string("black", "b2")))
        val c = action(uniqueKeys, node("Match", string("white", "w")))
        val d = action(uniqueKeys, node("Match", string("white", "w"), string("black", "b1")))

        repair(uniqueKeys, a, b, c, d)

        assertEquals(listOf("w", "b1"), listOf(value(a, property = "white"), value(a, property = "black")))
        assertEquals(listOf("w", "b2"), listOf(value(b, property = "white"), value(b, property = "black")))
        assertEquals("w", value(c, property = "white"))
        assertNotEquals(listOf("w", "b1"), listOf(value(d, property = "white"), value(d, property = "black")))
    }

    @Test
    fun twoNodesOfTheSameInsertionCannotShareAnId() {
        val uniqueKeys = keys(key("Person", "id"))
        val insertion = action(uniqueKeys, node("Person", string("id", "p")), node("Person", string("id", "p")))

        repair(uniqueKeys, insertion)

        assertEquals("p", value(insertion, node = 0))
        assertNotEquals("p", value(insertion, node = 1))
    }

    @Test
    fun anInsertionThatCannotBeRepairedIsReportedAndFreesItsValues() {
        val taken = listOf(true, false).map { listOf(Neo4jInsertionEntryDto("flag", Neo4jPropertyTypeDto.BOOLEAN, it.toString())) }
        val uniqueKeys = keys(key("Person", "id"), key("Flag", "flag", existing = taken))
        val hopeless = action(uniqueKeys,
            node("Person", string("id", "p")),
            node("Flag", Neo4jPropertyGene("flag", Neo4jPropertyTypeDto.BOOLEAN, BooleanGene("flag", true))))
        val later = action(uniqueKeys, node("Person", string("id", "p")))

        val broken = repair(uniqueKeys, hopeless, later)

        assertEquals(listOf(hopeless), broken)
        // the removed insertion no longer holds "p", so the later one keeps it
        assertEquals("p", value(later))
    }

    @Test
    fun insertionsWithoutKeysAreLeftAlone() {
        val first = action(null, node("Adopter", string("id", "x")))
        val second = action(null, node("Adopter", string("id", "x")))

        assertTrue(Neo4jActionUtils.repairUniqueKeys(listOf(first, second), randomness).isEmpty())
        assertEquals("x", value(second))
    }

    @Test
    fun aKeyWithoutLabelOrPropertiesIsAnError() {
        assertThrows(IllegalArgumentException::class.java) { keys(key("", "id")) }
        assertThrows(IllegalArgumentException::class.java) { keys(key("Adopter")) }
    }

    @Test
    fun anExistingValueThatDoesNotMatchItsKeyIsAnError() {
        val untyped = listOf(Neo4jInsertionEntryDto("id", null, "2"))
        val otherProperty = listOf(Neo4jInsertionEntryDto("name", Neo4jPropertyTypeDto.STRING, "Ana"))
        for (value in listOf(untyped, otherProperty, emptyList())) {
            assertThrows(IllegalArgumentException::class.java) { keys(key("Player", "id", existing = listOf(value))) }
        }
    }

    @Test
    fun theOrderOfThePropertiesOfAKeyDoesNotMatter() {
        val taken = listOf(listOf(
            Neo4jInsertionEntryDto("number", Neo4jPropertyTypeDto.INTEGER, "1"),
            Neo4jInsertionEntryDto("season", Neo4jPropertyTypeDto.STRING, "2024")))
        val uniqueKeys = keys(key("Match", "season", "number", existing = taken), key("Match", "number", "season"))
        val insertion = action(uniqueKeys, node("Match", string("season", "2024"), integer("number", 1)))

        assertEquals(listOf(Neo4jUniqueKey("Match", setOf("number", "season"))), uniqueKeys.schema.uniqueKeysFor(listOf("Match")))
        assertTrue(repair(uniqueKeys, insertion).isEmpty())
        assertNotEquals(listOf("2024", "1"), listOf(value(insertion, property = "season"), value(insertion, property = "number")))
    }

    @Test
    fun repairingTheIndividualRemovesTheInsertionsThatCannotBeRepaired() {
        val taken = listOf(true, false).map { listOf(Neo4jInsertionEntryDto("flag", Neo4jPropertyTypeDto.BOOLEAN, it.toString())) }
        val uniqueKeys = keys(key("Adopter", "id"), key("Flag", "flag", existing = taken))
        val individual = RestIndividual(
            actions = mutableListOf(RestCallAction("get", HttpVerb.GET, RestPath("/adopters"), mutableListOf())),
            sampleType = SampleType.RANDOM
        )
        val first = action(uniqueKeys, node("Adopter", string("id", "x")))
        val second = action(uniqueKeys, node("Adopter", string("id", "x")))
        val hopeless = action(uniqueKeys, node("Flag", Neo4jPropertyGene("flag", Neo4jPropertyTypeDto.BOOLEAN, BooleanGene("flag", false))))
        val existing = existing(uniqueKeys)
        individual.addInitializingActions(existing + listOf(first, second, hopeless))
        individual.seeTopGenes().forEach(Gene::markAllAsInitialized)

        individual.repairInitializationActions(randomness)

        val kept = individual.seeNeo4jDbActions()
        assertEquals(existing, kept.filter { it.representExistingData })
        val insertions = kept.filter { !it.representExistingData }
        assertEquals(2, insertions.size)
        assertEquals(1, insertions.count { value(it) == "x" })
        assertTrue(insertions.none { it === hopeless })
    }

    @Test
    fun theDataAlreadyInTheDatabaseIsNeverRepaired() {
        val uniqueKeys = keys(key("Player", "id",
            existing = listOf(listOf(Neo4jInsertionEntryDto("id", Neo4jPropertyTypeDto.INTEGER, "7")))))
        val existing = existing(uniqueKeys)
        val insertion = action(uniqueKeys, node("Player", integer("id", 7)))

        val broken = Neo4jActionUtils.repairUniqueKeys(existing + insertion, randomness)

        assertTrue(broken.isEmpty())
        assertEquals("7", value(existing.single()))
        assertNotEquals("7", value(insertion))
    }

    @Test
    fun theExistingDataOfALabelHoldsOnlyTheValuesOfItsKeysAsImmutableGenes() {
        val uniqueKeys = keys(
            key("Player", "id", existing = listOf(
                listOf(Neo4jInsertionEntryDto("id", Neo4jPropertyTypeDto.INTEGER, "7")),
                listOf(Neo4jInsertionEntryDto("id", Neo4jPropertyTypeDto.INTEGER, "8")))),
            key("Move", "id", existing = listOf(
                listOf(Neo4jInsertionEntryDto("id", Neo4jPropertyTypeDto.INTEGER, "1"))))
        )

        val existing = uniqueKeys.existingData.filter { it.nodes.single().labels == listOf("Player") }

        assertEquals(2, existing.size)
        assertTrue(existing.all { it.representExistingData && it.edges.isEmpty() })
        assertEquals(setOf("7", "8"), existing.map { value(it) }.toSet())
        assertTrue(existing.flatMap { it.seeTopGenes() }.none { it.isMutable() })
        assertTrue(existing.all { it.nodes.single().keys == listOf(Neo4jUniqueKey("Player", setOf("id"))) })
        assertTrue((existing.first().copy() as Neo4jDbAction).representExistingData)
    }

    @Test
    fun onlyTheExistingDataOfTheLabelsTheInsertionsUseIsMissing() {
        val uniqueKeys = keys(
            key("Player", "id", existing = listOf(listOf(Neo4jInsertionEntryDto("id", Neo4jPropertyTypeDto.INTEGER, "7")))),
            key("Move", "id", existing = listOf(listOf(Neo4jInsertionEntryDto("id", Neo4jPropertyTypeDto.INTEGER, "1"))))
        )
        val insertion = action(uniqueKeys, node("Player", integer("id", 8)), node("Pet", string("id", "x")))

        val missing = Neo4jActionUtils.missingExistingData(listOf(insertion), uniqueKeys.existingData)

        assertEquals(listOf("Player"), missing.flatMap { it.nodes }.flatMap { it.labels })
        assertEquals("7", value(missing.single()))
    }

    @Test
    fun theExistingDataAlreadyInTheTestIsNotMissing() {
        val uniqueKeys = keys(key("Player", "id",
            existing = listOf(listOf(Neo4jInsertionEntryDto("id", Neo4jPropertyTypeDto.INTEGER, "7")))))
        val insertion = action(uniqueKeys, node("Player", integer("id", 8)))

        assertTrue(Neo4jActionUtils.missingExistingData(existing(uniqueKeys) + insertion, uniqueKeys.existingData).isEmpty())
        assertTrue(Neo4jActionUtils.missingExistingData(existing(uniqueKeys), uniqueKeys.existingData).isEmpty())
    }

    @Test
    fun theExistingDataCannotHoldMutableValues() {
        assertThrows(IllegalArgumentException::class.java) {
            Neo4jDbAction(listOf(node("Player", integer("id", 7))), emptyList(), "", representExistingData = true)
        }
    }
}
