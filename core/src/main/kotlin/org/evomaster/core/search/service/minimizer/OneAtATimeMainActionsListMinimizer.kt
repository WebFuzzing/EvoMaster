package org.evomaster.core.search.service.minimizer

import org.evomaster.core.search.Individual

class OneAtATimeMainActionsListMinimizer<T: Individual> (
    override val isAddedToTheArchive: (T) -> Boolean
) : MainActionsListMinimizer<T> {
    /**
     * Reduces the number of main actions a copy of [ind] has removing each main action one at a time, starting from 0
     * up to N, being N its size. If there is any improvement (i.e. [isAddedToTheArchive] returns true), then it applies
     * recursively to all its successful copies of length N-1.
     *
     * @param [ind] individual whose copy has its main actions' list reduced.
     */
    override fun minimize(ind: T) {
        val originalSize = ind.size()
        if (originalSize <= 2) { // these reductions were already analyzed when splitting into single calls
            return
        }

        (0 until originalSize).forEach { index ->
            val copy = ind.copy() as T
            removeSliceOfMainActions(copy, index, index + 1)

            if (isAddedToTheArchive(copy)) {
                minimize(copy)
            }
        }
    }
}