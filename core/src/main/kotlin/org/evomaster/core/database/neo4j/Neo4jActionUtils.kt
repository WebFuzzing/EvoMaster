package org.evomaster.core.database.neo4j

import org.evomaster.client.java.controller.api.dto.database.operations.Neo4jPropertyTypeDto
import org.evomaster.core.search.service.Randomness

/**
 * Keeps the Neo4j insertions of an individual from repeating the values of unique keys.
 */
object Neo4jActionUtils {

    /** How many times a node gets one of its key properties randomized before its insertion is given up. */
    const val DEFAULT_MAX_NUMBER_OF_ATTEMPTS_TO_REPAIR_A_NODE = 5

    /**
     * The value a node holds for a unique key.
     *
     * @property key the key
     * @property value type and text of each property of [key], by its name
     */
    private data class KeyValue(val key: Neo4jUniqueKey, val value: Map<String, Pair<Neo4jPropertyTypeDto, String>>)

    /**
     * The actions of [existingData] that [actions] lack: those of the labels whose keys the insertions use,
     * and that no action representing existing data already covers. The data of a label no insertion
     * uses is left out, as it cannot clash with anything, and a database may hold thousands of nodes.
     *
     * @param actions the Neo4j actions of an individual
     * @param existingData the data already in the database, as built when the search started
     */
    fun missingExistingData(actions: List<Neo4jDbAction>, existingData: List<Neo4jDbAction>): List<Neo4jDbAction> {
        val (present, insertions) = actions.partition { it.representExistingData }
        val covered = present.flatMap { it.nodes }.flatMap { it.labels }.toSet()
        val missing = insertions.flatMap { it.nodes }.flatMap { it.keys }.map { it.label }.toSet() - covered
        return existingData.filter { action -> action.nodes.flatMap { it.labels }.any { it in missing } }
    }

    /**
     * Makes the nodes of [actions] stop repeating a unique key, either among themselves or with a value
     * already in the database. The values in the database come from the actions that represent existing
     * data, which are never repaired. The actions are visited in order: the first node holding a value
     * keeps it, and on a later node that repeats it one of the key's properties is randomized, until the
     * value is free or [maxNumberOfAttempts] tries are spent.
     *
     * Without this, Neo4j rejects the insertion when it enforces the key, and when it does not (eg, an
     * id that only Spring Data assumes unique) the SUT ends up reading two nodes where it expects one
     * and fails in a way no call to its API could reach.
     *
     * @return the actions that still repeat a key after all attempts, which have to be removed
     */
    fun repairUniqueKeys(
        actions: List<Neo4jDbAction>,
        randomness: Randomness,
        maxNumberOfAttempts: Int = DEFAULT_MAX_NUMBER_OF_ATTEMPTS_TO_REPAIR_A_NODE
    ): List<Neo4jDbAction> {

        if (maxNumberOfAttempts < 0) {
            throw IllegalArgumentException("Maximum number of attempts should be non negative but it is: $maxNumberOfAttempts")
        }

        val (existingData, insertions) = actions.partition { it.representExistingData }

        val taken = existingData
            .flatMap { it.nodes }
            .flatMap { valuesOf(it, it.keys) }
            .toMutableSet()

        val broken = mutableListOf<Neo4jDbAction>()

        for (action in insertions) {
            val added = mutableListOf<KeyValue>()
            var repaired = true
            for (node in action.nodes) {
                val values = repairNode(node, node.keys, taken, randomness, maxNumberOfAttempts)
                if (values == null) {
                    repaired = false
                    break
                }
                taken.addAll(values)
                added.addAll(values)
            }
            if (!repaired) {
                // the action is going away, so the values of its earlier nodes are free again
                taken.removeAll(added.toSet())
                broken.add(action)
            }
        }

        return broken
    }

    /**
     * @return the values [node] ends up holding for [keys], or null if one of them is still taken
     */
    private fun repairNode(
        node: Neo4jNodeTemplate,
        keys: List<Neo4jUniqueKey>,
        taken: Set<KeyValue>,
        randomness: Randomness,
        maxNumberOfAttempts: Int
    ): List<KeyValue>? {

        var attempts = 0
        var clash = findFirstTakenValue(node, keys, taken)

        while (clash != null && attempts < maxNumberOfAttempts) {
            val genes = node.properties
                .filter { it.key in clash.key.properties }
                .map { it.gene }
                .filter { it.isMutable() }
            if (genes.isEmpty()) return null

            randomness.choose(genes).randomize(randomness, true)
            attempts++
            // looked up again over every key, since a property shared by two keys changes both
            clash = findFirstTakenValue(node, keys, taken)
        }

        return if (clash == null) valuesOf(node, keys) else null
    }

    private fun valuesOf(node: Neo4jNodeTemplate, keys: List<Neo4jUniqueKey>): List<KeyValue> =
        keys.mapNotNull { key -> key.valueIn(node)?.let { KeyValue(key, it) } }

    private fun findFirstTakenValue(
        node: Neo4jNodeTemplate,
        keys: List<Neo4jUniqueKey>,
        taken: Set<KeyValue>
    ): KeyValue? = valuesOf(node, keys).firstOrNull { it in taken }
}
