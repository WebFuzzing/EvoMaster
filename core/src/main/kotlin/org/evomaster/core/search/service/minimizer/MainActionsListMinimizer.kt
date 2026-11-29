package org.evomaster.core.search.service.minimizer

import org.evomaster.core.problem.rest.data.RestIndividual
import org.evomaster.core.problem.rest.service.RestIndividualBuilder
import org.evomaster.core.search.Individual

interface MainActionsListMinimizer<T : Individual> {
    /**
     * Computes the target coverage achieved by the individual and tries to add it to the archive. Returns true if the
     * individual was added to the archive.
     */
    val isAddedToTheArchive: (T) -> Boolean

    /**
     * Reduces the number of main actions a copy of [ind] has by applying a minimization algorithm, removing those main
     * actions considered unneeded (according to [isAddedToTheArchive]).
     *
     * @param [ind] individual whose copy has its main actions' list reduced.
     */
    fun minimize(ind: T)

    /**
     * Removes [ind]'s main actions between indices [fromIndex] (inclusive) and [toIndex] (exclusive). The necessary
     * cleanup is applied before and after a main action is removed.
     *
     * @param ind individual from which the main actions are removed.
     * @param fromIndex main action index where the removal starts (inclusive).
     * @param toIndex main action index where the removal stops (exclusive).
     */
    fun removeSliceOfMainActions(ind: T, fromIndex: Int, toIndex: Int) {
        if (fromIndex !in ind.seeMainExecutableActions().indices) {
            throw IllegalArgumentException("fromIndex $fromIndex is out of main actions list bounds.")
        } else if (toIndex !in (0..ind.seeMainExecutableActions().size)) {
            throw IllegalArgumentException("toIndex $toIndex is out of main actions list bounds.")
        }

        (toIndex - 1 downTo fromIndex).forEach { index ->
            if (ind is RestIndividual) {
                // TODO: code here will need to be refactored when having updated code for deleting actions
                RestIndividualBuilder.removeReferencesToResourceIfCreated(ind, index)
                removeBackwardLinksToAction(ind, index)
            }
            ind.removeMainExecutableAction(index)
        }
        ind.fixGeneBindingsIfNeeded()

        if (ind is RestIndividual) {
            ind.fixResourceForwardLinks()
        }
    }

    /**
     *  Remove references to the links of [ind]'s main action at [index] made by the backward links of subsequent
     *  actions.
     *
     *  @param [ind] RestIndividual whose actions backwardLinkReference's are modified.
     *  @param [index] index of a main action. All backward link references to this action's links will be removed.
     */
    fun removeBackwardLinksToAction(ind: RestIndividual, index: Int) {
        val actions = ind.seeMainExecutableActions()

        if (index !in actions.indices) {
            throw IllegalArgumentException("Index is out of main actions list bounds")
        }

        if (index == actions.indices.last || actions[index].links.isEmpty()) {
            return
        }

        for (i in index + 1 until actions.size) {
            if (actions[i].backwardLinkReference?.actualSourceActionLocalId == actions[index].getLocalId()) {
                actions[i].backwardLinkReference = null
            }
        }
    }
}