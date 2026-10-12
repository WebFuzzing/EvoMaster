package org.evomaster.core.search.service

import com.google.inject.Inject
import org.evomaster.core.EMConfig
import org.evomaster.core.logging.LoggingUtil
import org.evomaster.core.problem.enterprise.EnterpriseIndividual
import org.evomaster.core.problem.gui.GuiIndividual
import org.evomaster.core.problem.httpws.HttpWsAction
import org.evomaster.core.problem.httpws.HttpWsCallResult
import org.evomaster.core.problem.rest.data.RestIndividual
import org.evomaster.core.search.EvaluatedIndividual
import org.evomaster.core.search.GroupsOfChildren
import org.evomaster.core.search.Individual
import org.evomaster.core.search.service.time.ExecutionPhaseController
import org.evomaster.core.search.service.time.SearchStatusUpdater
import org.evomaster.core.search.service.time.TimeBoxedPhase
import org.evomaster.core.database.sql.SqlAction
import org.evomaster.core.problem.rest.service.RestIndividualBuilder
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import kotlin.math.min

/**
 * Reduce/simplify the final test outputs.
 *
 * WARN: currently minimization loses all history info from EvaluatedIndividual, eg impact of genes
 */
class Minimizer<T: Individual> : TimeBoxedPhase {

    companion object{
        private val log : Logger = LoggerFactory.getLogger(Minimizer::class.java)
    }

    @Inject
    private lateinit var archive: Archive<T>

    @Inject
    private lateinit var fitness : FitnessFunction<T>

    @Inject
    private lateinit var config: EMConfig

    @Inject
    private lateinit var idMapper: IdMapper

    @Inject
    private lateinit var epc: ExecutionPhaseController


    override fun applyPhase() {
        minimizeMainActionsPerCoveredTargetInArchive()
        pruneNonNeededDatabaseActions()
        simplifyActions()

        //TODO there could be more to do here
    }

    override fun hasPhaseTimedOut() : Boolean{
        return epc.hasPhaseTimedOut(ExecutionPhaseController.Phase.MINIMIZATION)
    }

    private fun pruneNonNeededDatabaseActions(){
        //TODO
    }

    /**
     * eg, removed un-needed optional parameters
     */
    private fun simplifyActions(){
        //TODO
    }

    /**
     * Based on the tests in the archive, update the archive by having, for each target T,
     * the minimum number of actions needed to cover it.
     *
     * Using the same/similar kind of algorithm as explained in:
     *
     * "EvoSuite: On The Challenges of Test Case Generation in the Real World"
     */
    private fun minimizeMainActionsPerCoveredTargetInArchive() {

        if(hasPhaseTimedOut()){
           return
        }

        recomputeArchiveWithFullCoverageInfo()

        val current = archive.getCopyOfUniqueCoveringIndividuals()
            .filter {
                it.size() > 1
            } //can't minimize below 1

        if(current.isEmpty()){
            LoggingUtil.getInfoLogger().info("No test to minimize")
            return
        }

        LoggingUtil.getInfoLogger().info("Analyzing ${current.size} tests with size greater than 1")

        val n = current.size
        var k = 0;

        if(config.showProgress){
            println()
            printProgress(k,n)
        }

        current.forEach{

            if(hasPhaseTimedOut()){
                return
            }

            k++

            if(it !is GuiIndividual) { //doesn't make sense for GUI sequences, as strongly dependent
                val singles = splitIntoSingleCalls(it)
                singles.forEach { s ->
                    fitness.computeWholeAchievedCoverageForPostProcessing(s)?.run { archive.addIfNeeded(this) }
                }
            }

            /*
                Above works well if each action is independent.
                To handle cases in which there is need of more than 1 action together, we need to remove each
                action one at a time, and see if there is any improvement. For example, having size N,
                remove from 0 to N, one at a time. If any of those is successful (ie addIfNeeded returns true), then
                re-apply recursively to all the successful copies with length N-1.
             */
            if (config.enableAdvancedMinimization) {
                minimizeMainActionsList(it)
            }

            printProgress(k,n)
        }
    }

    private fun splitIntoSingleCalls(ind: T) : List<T>{

        val n = ind.size()

        if(n <= 1){
            throw IllegalArgumentException("Need at least 2 actions to apply split")
        }

        val copy =  ind.copy()

        return (0 until n)
            .map {index ->  (copy.copy() as T)
                                .apply {
                                    removeAllMainActionsButIndex(this,index)
                                }
            }
    }

    private fun removeAllMainActionsButIndex(ind: T, index: Int){

        val n = ind.size()

        /*
         * This is done because ind might not be flattened. in this case, in REST, there can be SQL actions for
         * resource handling in the main action group-trees
         */
        val sqlActions = if (ind is EnterpriseIndividual) ind.seeSQLActionBeforeIndex(index).map { it.copy() as SqlAction} else null

        for(i in n-1 downTo index+1){
            ind.removeMainExecutableAction(i)
        }
        for(i in 0 until index){
            ind.removeMainExecutableAction(0)
        }

        if (!sqlActions.isNullOrEmpty()){
            ind.addChildrenToGroup(sqlActions, GroupsOfChildren.INITIALIZATION_SQL)
        }

        ind.fixGeneBindingsIfNeeded()

        if(ind is RestIndividual){
            ind.removeAllLinks()
        }
    }

    /**
     * Reduces the number of main actions [ind] has by applying the minimization strategy option defined in
     * [EMConfig.AdvancedMinimizationStrategy].
     */
    private fun minimizeMainActionsList(ind: T) {
        when (config.advancedMinimizationStrategy) {
            EMConfig.AdvancedMinimizationStrategy.ONE_AT_A_TIME -> removeEachMainAction(ind)
            EMConfig.AdvancedMinimizationStrategy.ADAPTIVE_DDMIN -> removeMainActionsWithAdaptiveDeltaDebugging(ind)
        }
    }

    /**
     * Removes each main action from a copy of [ind] one at a time, starting from 0 up to N, being N its size.
     * If there is any improvement (i.e. archive.addIfNeeded returns true), then it applies recursively to all its
     * successful copies of length N-1.
     */
    private fun removeEachMainAction(ind: T) {
        val originalSize = ind.size()
        if (originalSize <= 2) { // these reductions were already analyzed when splitting into single calls
            return
        }

        (0 until originalSize).forEach { index ->
            val copy = ind.copy() as T

            if (copy is RestIndividual) {
                // TODO: code here will need to be refactored when having updated code for deleting actions
                RestIndividualBuilder.removeReferencesToResourceIfCreated(copy, index)
                removeBackwardLinksToAction(copy, index)
            }

            copy.removeMainExecutableAction(index)
            copy.fixGeneBindingsIfNeeded()

            if (copy is RestIndividual) {
                copy.fixResourceForwardLinks()
            }

            fitness.computeWholeAchievedCoverageForPostProcessing(copy)?.run {
                if (archive.addIfNeeded(this)) {
                    removeEachMainAction(this.individual)
                }
            }
        }
    }

    /**
     * Reduces the number of main actions a copy of [ind] has by applying the adaptive delta debugging minimization
     * algorithm, removing those main action considered unneeded (according to [Archive.addIfNeeded]).
     *
     * @param [ind] Individual whose copy list of main actions is reduced.
     */
    private fun removeMainActionsWithAdaptiveDeltaDebugging(ind: T){
        var copy = ind.copy() as T

        do {
            val previousCopy = copy.copy() as T // TODO: replace with previousSize
            var index = 0
            while (index < copy.size() && 2 < copy.size()) {
                val previousSize = copy.size() // TODO: Remove
                copy = removeUnneededConsecutiveMainActions(copy, index)
                println("Copy was reduced from $previousSize to ${copy.size()} on action index $index") // TODO: Remove
                index++
            }
        } while (copy.size() != previousCopy.size())

        if (ind.size() != copy.size()) { // TODO: Remove
            println("Individual of size ${ind.size()} was reduced to size ${copy.size()}")
        }
    }

    /**
     * Searches for the first needed main action (according to [Archive.addIfNeeded]) of [ind] starting from the main
     * action at index [fromIndex]. Removes all the unneeded main actions between indices [fromIndex] (inclusive) and
     * the one obtained from the search (exclusive), i.e. the largest block of unneeded main actions that starts on
     * index [fromIndex].
     *
     * @param ind Individual on which the search is done.
     * @param fromIndex Main action index from which the search starts (inclusive).
     * @return A copy of [ind] without the maximum slice of contiguous unneeded main actions starting from main action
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

            fitness.computeWholeAchievedCoverageForPostProcessing(copy)?.run {
                if (!archive.addIfNeeded(this)) { // The last main action removed was needed
                    return previousCopy
                }
            }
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
     * Searches [ind]'s main actions looking for the first needed main action (according to [Archive.addIfNeeded])
     * within the bounds given by [fromIndex] (inclusive) and [toIndex] (exclusive). Removes all the unneeded main
     * actions between the lower search bound (inclusive) and the index found (exclusive).
     *
     * @param ind Individual on which the search is done.
     * @param fromIndex Main action index that defines the initial search lower bound (inclusive).
     * @param toIndex Main action index that defines the initial search upper bound (exclusive).
     * @return A copy of [ind] without the unneeded main actions between the lower search bound and the index found by
     * the binary search.
     */
    private fun binarySearchForNeededMainAction(ind: T, fromIndex: Int, toIndex: Int): T {
        println("Entered binary search") // TODO: Remove
        val searchLowerBound = fromIndex
        var searchUpperBound = toIndex
        var copy = ind.copy() as T

        /* Check if there is at least one needed action in the initial search bounds before decreasing it. */
        var previousCopy = copy.copy() as T
        removeSliceOfMainActions(copy, searchLowerBound, searchUpperBound)

        fitness.computeWholeAchievedCoverageForPostProcessing(copy)?.run {
            if (archive.addIfNeeded(this)) { // All actions in the initial search bounds weren't needed
                return copy
            }
        }
        copy = previousCopy

        while (searchLowerBound + 1 < searchUpperBound) {
            val mid = (searchLowerBound + searchUpperBound) / 2
            val actionsToRemove = mid - searchLowerBound
            removeSliceOfMainActions(copy, searchLowerBound, mid)

            fitness.computeWholeAchievedCoverageForPostProcessing(copy)?.run {
                if (archive.addIfNeeded(this)) { // All removed main actions weren't needed
                    // The upper bound is lowered to reflect the number of main actions removed
                    searchUpperBound -= actionsToRemove
                } else { // At least one needed action was removed
                    copy = previousCopy
                    searchUpperBound = mid
                }
            }
            previousCopy = copy.copy() as T
        }
        return copy
    }

    /**
     * Removes [ind]'s main actions between indices [fromIndex] (inclusive) and [toIndex] (exclusive). The necessary
     * cleanup is applied before and after a main action is removed.
     *
     * @param ind Individual from which the main actions are removed.
     * @param fromIndex Main action index where the removal starts (inclusive).
     * @param toIndex Main action index where the removal stops (exclusive).
     */
    private fun removeSliceOfMainActions(ind: T, fromIndex: Int, toIndex: Int) {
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
     * Does an exponential probe on [ind]'s main actions starting from action at [fromIndex]. Searches for a range of
     * main action indices that contains the first needed main action (according to [Archive.addIfNeeded]) after
     * [fromIndex].
     *
     * @param ind Individual on which the exponential probe is done.
     * @param fromIndex Main action index that serves as the starting point for the exponential probe (inclusive).
     * @return A pair of main action indices in which to apply binary search.
     */
    private fun exponentialProbeForNeededMainAction(ind: T, fromIndex: Int): Pair<Int, Int> {
        var actionsToRemove = 1
        var lowerBound = fromIndex
        val upperBound = ind.size()
        val copy = ind.copy() as T

        while (lowerBound + actionsToRemove < upperBound) {
            removeSliceOfMainActions(copy, fromIndex, fromIndex + actionsToRemove)

            fitness.computeWholeAchievedCoverageForPostProcessing(copy)?.run {
                if (archive.addIfNeeded(this)) { // All removed main actions weren't needed
                    lowerBound += actionsToRemove
                    if (lowerBound - actionsToRemove != fromIndex) {
                        actionsToRemove *= 2
                    }
                } else { // A range was found with at least one needed main actions
                    return Pair(lowerBound, lowerBound + actionsToRemove)
                }
            }
        }
        return Pair(lowerBound, upperBound)
    }

    private fun printProgress(k: Int, n: Int){
        if(! config.showProgress){
            return
        }

        //TODO check if need a time-delta for updates, as in SearchStatusUpdater

        SearchStatusUpdater.upLineAndErase()
        println("* Minimization progress: $k/$n")
    }

    private fun recomputeArchiveWithFullCoverageInfo(){

        val beforeCovered = archive.coveredTargets()

        val currentEvaluated = archive.getCopyOfUniqueCoveringEvaluatedIndividuals()

        LoggingUtil.getInfoLogger().info("Recomputing full coverage for ${currentEvaluated.size} tests")


        /*
            Previously evaluated individual only had partial info, due to performance issues.
            Need to make sure to fetch all coverage info.
         */
        val population = currentEvaluated.mapNotNull {

            val possibleIssues = if(it.individual is EnterpriseIndividual)
                //must flatten to simplify minimization... but it can introduce issues
                it.individual.ensureFlattenedStructure()
            else
                false


            val ei = fitness.computeWholeAchievedCoverageForPostProcessing(it.individual)
            if(ei == null){
                log.warn("Failed to re-evaluate individual during minimization")
            } else if(!possibleIssues){
                //don't check mismatch if possible issues, as then mismatches would be expected
                checkResultMismatches(it, ei)
            }
            ei
        }

        archive.clearPopulations()

        population.forEach{archive.addIfNeeded(it)}

        val afterCovered = archive.coveredTargets()
        val diff = beforeCovered.size-afterCovered.size

        if(diff > config.minimizeThresholdForLoss *  beforeCovered.size){
            //could happen if background threads, for example, as well as constructors of singletons
            LoggingUtil.getInfoLogger().warn("Recomputing coverage did lose many targets," +
                    " more than the threshold ${config.minimizeThresholdForLoss*100}%:" +
                    " from ${beforeCovered.size} to ${afterCovered.size}" +
                    ", i.e., lost $diff")

            if(config.minimizeShowLostTargets){
                LoggingUtil.getInfoLogger().warn("Missing targets:");
                for(target in beforeCovered){
                    if(! afterCovered.contains(target)){
                        LoggingUtil.getInfoLogger().warn(idMapper.getDescriptiveId(target));
                    }
                }
            }

            assert(false)//shouldn't really happen in the E2E...
        }
    }

    private fun checkResultMismatches(x: EvaluatedIndividual<T>, y: EvaluatedIndividual<T>){

        val original = x.evaluatedMainActions()
        val other = y.evaluatedMainActions()

        if(original.size != other.size){
            log.warn("Mismatch between number of actions in re-evaluated individual." +
                    " Original=${original.size}, Re-evaluated=${other.size}")
            assert(false)
            return
        }

        original.forEachIndexed { index, it ->
            val action = it.action
            if(action is HttpWsAction){
                val a = it.result.getResultValue(HttpWsCallResult.STATUS_CODE)
                val b = other[index].result.getResultValue(HttpWsCallResult.STATUS_CODE)

                if(a != b){
                    log.warn("Different status code $b returned from original $a, ie, $a != $b for endpoint: ${action.getName()}")
                    assert(false)
                }
            }
        }
    }

    /**
     *  Remove references to the links of [ind]'s main action at [index] made by the backward links of subsequent
     *  actions.
     */
    private fun removeBackwardLinksToAction(ind: RestIndividual, index: Int) {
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
