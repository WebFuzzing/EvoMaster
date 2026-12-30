package org.evomaster.core.database.dynamodb

/**
 * Tracks originating failed-query seedKeys per mounted [DynamoDbAction] localId so search-time
 * deduplication metadata stays outside [DynamoDbAction].
 */
class DynamoDbSeedKeyTracker {

    private val keysByActionLocalId: MutableMap<String, String> = mutableMapOf()

    /** Records the originating failed-query [seedKey] for a mounted [action]. */
    fun record(action: DynamoDbAction, seedKey: String) {
        require(action.hasLocalId()) { "DynamoDbAction must be mounted with a localId before recording its seedKey" }
        keysByActionLocalId[action.getLocalId()] = seedKey
    }

    /**
     * Returns both current [DynamoDbAction.insertionKey] values and recorded originating
     * failed-query seedKeys for the given mounted [actions].
     */
    fun deduplicationKeys(actions: List<DynamoDbAction>): Set<String> = actions
        .flatMap { action ->
            val seedKey = if (action.hasLocalId()) keysByActionLocalId[action.getLocalId()] else null
            if (seedKey != null) listOf(action.insertionKey(), seedKey) else listOf(action.insertionKey())
        }
        .toSet()

    /** Copies entries from [other] for currently mounted [activeActions], pruning removed actions. */
    fun copyFrom(other: DynamoDbSeedKeyTracker, activeActions: List<DynamoDbAction>) {
        val activeIds = activeActions
            .filter { it.hasLocalId() }
            .map { it.getLocalId() }
            .toSet()
        keysByActionLocalId.clear()
        other.keysByActionLocalId.forEach { (id, key) ->
            if (id in activeIds) {
                keysByActionLocalId[id] = key
            }
        }
    }
}
