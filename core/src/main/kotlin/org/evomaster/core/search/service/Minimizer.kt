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
import org.evomaster.core.search.FitnessValue
import org.evomaster.core.search.GroupsOfChildren
import org.evomaster.core.search.Individual
import org.evomaster.core.search.StructuralElement
import org.evomaster.core.search.service.time.ExecutionPhaseController
import org.evomaster.core.search.service.time.SearchStatusUpdater
import org.evomaster.core.search.service.time.TimeBoxedPhase
import org.evomaster.core.database.sql.SqlAction
import org.evomaster.core.problem.rest.service.RestIndividualBuilder
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Reduce/simplify the final test outputs.
 *
 * WARN: currently minimization loses all history info from EvaluatedIndividual, eg impact of genes
 */
class Minimizer<T: Individual> : TimeBoxedPhase {

    companion object{
        private val log : Logger = LoggerFactory.getLogger(Minimizer::class.java)

        private val PRUNABLE_DB_INIT_GROUPS = listOf(
            GroupsOfChildren.INITIALIZATION_DYNAMODB
        )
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

    private fun prunableDatabaseInitActions(individual: Individual): List<StructuralElement> {
        if (individual !is EnterpriseIndividual) {
            return emptyList()
        }
        val view = individual.groupsView() ?: return emptyList()
        return PRUNABLE_DB_INIT_GROUPS.flatMap { view.getAllInGroup(it) }
    }

    private fun pruneNonNeededDatabaseActions(){
        if (hasPhaseTimedOut()) {
            return
        }
        archive.updateUniqueCoveredIndividuals { ei ->
            if (hasPhaseTimedOut()) {
                return@updateUniqueCoveredIndividuals null
            }
            val dbCount = prunableDatabaseInitActions(ei.individual).size
            if (dbCount == 0) {
                return@updateUniqueCoveredIndividuals null
            }
            val requiredTargets = ei.fitness.getViewOfData()
                .filter { FitnessValue.isMaxValue(it.value.score) }
                .keys
            var bestEi = ei
            for (i in dbCount - 1 downTo 0) {
                if (hasPhaseTimedOut()) {
                    break
                }
                @Suppress("UNCHECKED_CAST")
                val candidate = bestEi.individual.copy() as T
                val candidateActions = prunableDatabaseInitActions(candidate)
                if (i !in candidateActions.indices) {
                    continue
                }
                candidate.killChild(candidateActions[i])
                candidate.cleanBrokenBindingReference()
                if (!candidate.isValidInitializationActions()) {
                    continue
                }
                val reevaluated = fitness.computeWholeAchievedCoverageForPostProcessing(candidate)
                if (reevaluated != null && requiredTargets.all { reevaluated.fitness.doesCover(it) }) {
                    bestEi = reevaluated
                }
            }
            if (bestEi !== ei) bestEi else null
        }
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
                removeEachMainAction(it)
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
