package org.evomaster.core.database.neo4j

import org.evomaster.client.java.controller.api.dto.database.neo4j.Neo4jEntityDto
import org.evomaster.client.java.controller.api.dto.database.neo4j.Neo4jEntityPropertyDto

/**
 * What the SUT's entity classes say about the nodes of each label: which properties they have and of
 * which type. Neo4j has no schema, so this is the closest thing to one, and it is what lets an inserted
 * node carry every property the SUT expects rather than only those the failed query mentioned. It also
 * knows which properties of each label hold unique values, so that inserted nodes do not repeat them.
 *
 * @param entities the entities of the SUT
 * @param uniqueKeys the properties whose values no two nodes of a label can share
 */
class Neo4jSchema(entities: List<Neo4jEntityDto>, uniqueKeys: List<Neo4jUniqueKey> = emptyList()) {

    /**
     * Key -> a label
     *
     * Value -> the entities whose nodes carry that label, in the order the driver reported them
     */
    private val entitiesByLabel: Map<String, List<Neo4jEntityDto>> =
        entities.flatMap { e -> e.labels.map { it to e } }
            .groupBy({ it.first }, { it.second })

    /** The unique keys without duplicates, as a constraint and an entity id may declare the same one. */
    private val uniqueKeys: List<Neo4jUniqueKey> = uniqueKeys.distinct()

    fun isEmpty() = entitiesByLabel.isEmpty() && uniqueKeys.isEmpty()

    /** The unique keys that bind a node with these labels. */
    fun uniqueKeysFor(labels: List<String>): List<Neo4jUniqueKey> = uniqueKeys.filter { it.label in labels }

    /**
     * The properties a node with these labels is expected to have, without duplicates and without the
     * ones whose value is generated, as the SUT never assigns those either.
     */
    fun propertiesFor(labels: List<String>): List<Neo4jEntityPropertyDto> =
        labels.flatMap { entitiesByLabel[it] ?: emptyList() }
            .distinct()
            .flatMap { it.properties }
            .filter { it.isGenerated != true }
            .distinctBy { it.name }
}
