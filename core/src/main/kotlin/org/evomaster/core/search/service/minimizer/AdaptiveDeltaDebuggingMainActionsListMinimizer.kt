package org.evomaster.core.search.service.minimizer

import org.evomaster.core.search.Individual
import kotlin.math.min

class AdaptiveDeltaDebuggingMainActionsListMinimizer<T: Individual>(
    override val isAddedToTheArchive: (T) -> Boolean
) : MainActionsListMinimizer<T> {

    /**
     * Reduces the number of main actions a copy of [ind] has by applying the adaptive delta debugging minimization
     * algorithm, removing those main action considered unneeded (according to [isAddedToTheArchive]).
     *
     * @param [ind] individual whose copy has its main actions' list reduced.
     */
    override fun minimize(ind: T){
        var copy = ind.copy() as T

        do {
            val previousSize = copy.size()
            var index = 0
            while (index < copy.size() && 2 < copy.size()) {
                copy = removeUnneededConsecutiveMainActions(copy, index)
                index++
            }
        } while (copy.size() != previousSize)
    }

    /**
     * Searches for the first needed main action (according to [isAddedToTheArchive]) of [ind] starting from the main
     * action at index [fromIndex]. Removes all the unneeded main actions between indices [fromIndex] (inclusive) and
     * the one obtained from the search (exclusive), i.e. the largest slice of unneeded main actions that starts on
     * index [fromIndex].
     *
     * @param ind individual on which the search is done.
     * @param fromIndex main action index from which the search starts (inclusive).
     * @return a copy of [ind] without the maximum slice of contiguous unneeded main actions starting from main action
     * at index [fromIndex].
     */
    private fun removeUnneededConsecutiveMainActions(ind: T, fromIndex: Int): T {
        val copy = ind.copy() as T

        /*
        Apply a linear probe looking for the first needed main action starting from [fromIndex]. The algorithm caps
        this search for up to six elements, after that it is preferable to move to an exponential probe and binary
        search.
        */
        val maximumNumberOfSearches = 6
        val remainingActions = copy.size() - fromIndex
        val linearProbeCap = min(maximumNumberOfSearches, remainingActions)
        repeat(linearProbeCap) {
            val previousCopy = copy.copy() as T
            removeSliceOfMainActions(copy, fromIndex, fromIndex + 1)

            if (!isAddedToTheArchive(copy)) {
                return previousCopy
            }
        }

        if (fromIndex == copy.size()) { // The linear probe removed all the remaining actions
            return copy
        }

        /*
        The linear probe ended successfully as all the removed actions by it weren't needed. Proceed to apply the
        exponential probe and binary search on the individual resulting from the linear probe.
        */
        var (searchLowerBound, searchUpperBound) = exponentialProbeForNeededMainAction(copy, fromIndex)

        /*
        Remove the actions between fromIndex and the lower bound found by the exponential probe, as these weren't
        needed. This ensures the binary search starts on an individual with the same main actions as the one where
        the exponential probe ended.
        */
        val actionsToRemove = searchLowerBound - fromIndex
        if (actionsToRemove > 0) {
            removeSliceOfMainActions(copy, fromIndex, fromIndex + actionsToRemove)
            searchLowerBound -= actionsToRemove
            searchUpperBound -= actionsToRemove
        }

        return binarySearchForNeededMainAction(copy, searchLowerBound, searchUpperBound)
    }

    /**
     * Searches [ind]'s main actions looking for the first needed main action (according to [isAddedToTheArchive])
     * within the bounds given by [fromIndex] (inclusive) and [toIndex] (exclusive). Removes all the unneeded main
     * actions between the lower search bound (inclusive) and the index found (exclusive).
     *
     * @param ind individual on which the search is done.
     * @param fromIndex main action index that defines the initial search lower bound (inclusive).
     * @param toIndex main action index that defines the initial search upper bound (exclusive).
     * @return a copy of [ind] without the unneeded main actions between the lower search bound and the index found by
     * the binary search.
     */
    private fun binarySearchForNeededMainAction(ind: T, fromIndex: Int, toIndex: Int): T {
        val searchLowerBound = fromIndex
        var searchUpperBound = toIndex
        var copy = ind.copy() as T

        /* Check if there is at least one needed action in the initial search bounds before decreasing it. */
        var previousCopy = copy.copy() as T
        if (0 < searchLowerBound || searchUpperBound < copy.size()) {
            removeSliceOfMainActions(copy, searchLowerBound, searchUpperBound)

            if (isAddedToTheArchive(copy)) {
                return copy
            }
            copy = previousCopy.copy() as T
        }

        while (searchLowerBound + 1 < searchUpperBound) {
            val mid = (searchLowerBound + searchUpperBound) / 2
            val actionsToRemove = mid - searchLowerBound
            removeSliceOfMainActions(copy, searchLowerBound, mid)

            if (isAddedToTheArchive(copy)) { // All removed main actions weren't needed
                // The upper bound is lowered to reflect the number of main actions removed
                searchUpperBound -= actionsToRemove
            } else { // At least one needed action was removed
                copy = previousCopy
                searchUpperBound = mid
            }
            previousCopy = copy.copy() as T
        }
        return copy
    }

    /**
     * Does an exponential probe on [ind]'s main actions starting from action at [fromIndex]. Searches for a range of
     * main action indices that contains the first needed main action (according to [isAddedToTheArchive]) after
     * [fromIndex].
     *
     * @param ind individual on which the exponential probe is done.
     * @param fromIndex main action index where the exponential probe starts (inclusive).
     * @return a pair of main action indices in which to apply binary search.
     */
    private fun exponentialProbeForNeededMainAction(ind: T, fromIndex: Int): Pair<Int, Int> {
        var actionsToRemove = 1
        var lowerBound = fromIndex
        val upperBound = ind.size()
        val copy = ind.copy() as T

        while (lowerBound + actionsToRemove < upperBound) {
            removeSliceOfMainActions(copy, fromIndex, fromIndex + actionsToRemove)

            if (isAddedToTheArchive(copy)) {
                lowerBound += actionsToRemove
                if (lowerBound - actionsToRemove != fromIndex) {
                    actionsToRemove *= 2
                }
            } else { // A range was found with at least one needed main actions
                return Pair(lowerBound, lowerBound + actionsToRemove)
            }
        }
        return Pair(lowerBound, upperBound)
    }
}