package org.evomaster.core.database.neo4j

import org.evomaster.client.java.controller.api.dto.database.neo4j.Neo4jUniqueKeyDto
import org.evomaster.client.java.controller.api.dto.database.operations.Neo4jPropertyTypeDto

/**
 * Properties no two nodes with a label can share: a uniqueness or node key constraint of the database,
 * or the id of an entity of the SUT, which Spring Data assumes unique without the database enforcing it.
 *
 * @property label label of the nodes the key applies to
 * @property properties properties that together identify a node with [label]
 */
data class Neo4jUniqueKey(val label: String, val properties: Set<String>) {

    /**
     * @return the value [node] holds for this key, as the type and text of each property by its name, or
     * null when the node lacks one of the properties, which leaves it out of the key as Neo4j does. The
     * type is part of the value because Neo4j sees the integer 1 and the string "1" as different values
     */
    fun valueIn(node: Neo4jNodeTemplate): Map<String, Pair<Neo4jPropertyTypeDto, String>>? =
        properties.associateWith { name ->
            val property = node.properties.firstOrNull { it.key == name } ?: return null
            property.type to property.valueAsText()
        }

    companion object {

        /**
         * @throws IllegalArgumentException if [dto] lacks a label or properties, as the driver only sends
         * keys that have both
         */
        fun fromDto(dto: Neo4jUniqueKeyDto): Neo4jUniqueKey {
            if (dto.label.isNullOrEmpty() || dto.properties.isNullOrEmpty()) {
                throw IllegalArgumentException("Neo4j unique key without label or properties: $dto")
            }
            return Neo4jUniqueKey(dto.label, dto.properties.toSet())
        }
    }
}
