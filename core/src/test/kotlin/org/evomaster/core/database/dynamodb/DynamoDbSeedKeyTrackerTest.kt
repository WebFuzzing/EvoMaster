package org.evomaster.core.database.dynamodb

import org.evomaster.core.search.gene.string.StringGene
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class DynamoDbSeedKeyTrackerTest {

    private fun action(value: String, localId: String? = null): DynamoDbAction =
        DynamoDbAction(
            "WorldCupPlayers",
            listOf(DynamoDbAttributeGene("country", DynamoDbValueType.STRING, StringGene("country", value)))
        ).also { if (localId != null) it.setLocalId(localId) }

    @Test
    fun recordRequiresActionWithLocalId() {
        val tracker = DynamoDbSeedKeyTracker()
        val unmounted = action("Argentina")

        assertThrows(IllegalArgumentException::class.java) {
            tracker.record(unmounted, "WorldCupPlayers|country:STRING=Argentina")
        }
    }

    @Test
    fun deduplicationKeysIncludesCurrentInsertionKeyAndRecordedSeedKeyAfterMutation() {
        val tracker = DynamoDbSeedKeyTracker()
        val a = action("Argentina", localId = "ACTION_1")
        val seedKey = "WorldCupPlayers|country:STRING=Argentina"
        tracker.record(a, seedKey)

        (a.attributes.single().gene as StringGene).value = "Uruguay"

        assertEquals(
            setOf("WorldCupPlayers|country:STRING=Uruguay", seedKey),
            tracker.deduplicationKeys(listOf(a))
        )
    }

    @Test
    fun deduplicationKeysFallsBackToInsertionKeyWhenUnrecordedOrWithoutLocalId() {
        val tracker = DynamoDbSeedKeyTracker()
        val unrecorded = action("Argentina", localId = "ACTION_1")
        val withoutLocalId = action("Brazil")

        assertEquals(
            setOf(
                "WorldCupPlayers|country:STRING=Argentina",
                "WorldCupPlayers|country:STRING=Brazil"
            ),
            tracker.deduplicationKeys(listOf(unrecorded, withoutLocalId))
        )
    }

    @Test
    fun copyFromCopiesActiveEntriesPrunesRemovedActionsAndStaysIndependent() {
        val source = DynamoDbSeedKeyTracker()
        val kept = action("Argentina", localId = "ACTION_1")
        val removed = action("Brazil", localId = "ACTION_2")
        val preexisting = action("Chile", localId = "ACTION_3")
        source.record(kept, "seed-kept")
        source.record(removed, "seed-removed")

        val copy = DynamoDbSeedKeyTracker()
        copy.record(preexisting, "seed-stale")
        copy.copyFrom(source, listOf(kept))

        assertEquals(
            setOf(kept.insertionKey(), "seed-kept"),
            copy.deduplicationKeys(listOf(kept))
        )
        // Removed action's seedKey was pruned and preexisting target entry was cleared
        assertEquals(setOf(removed.insertionKey()), copy.deduplicationKeys(listOf(removed)))
        assertEquals(setOf(preexisting.insertionKey()), copy.deduplicationKeys(listOf(preexisting)))

        // Recording on the copy does not affect the source
        val addedOnCopy = action("Peru", localId = "ACTION_4")
        copy.record(addedOnCopy, "seed-added")
        assertEquals(setOf(addedOnCopy.insertionKey()), source.deduplicationKeys(listOf(addedOnCopy)))
        assertEquals(setOf(addedOnCopy.insertionKey(), "seed-added"), copy.deduplicationKeys(listOf(addedOnCopy)))
    }
}
