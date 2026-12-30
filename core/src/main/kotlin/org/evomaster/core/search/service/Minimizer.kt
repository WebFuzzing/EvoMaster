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
import org.evomaster.core.search.service.minimizer.AdaptiveDeltaDebuggingMainActionsListMinimizer
import org.evomaster.core.search.service.minimizer.MainActionsListMinimizer
import org.evomaster.core.search.service.minimizer.DepthFirstMainActionsListMinimizer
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
        minimizeMainActionsListIntoSingleMainAction()
        if (config.isEnabledAdvancedMinimization()) {
            minimizeMainActionsListIntoMultipleMainActions()
        }
    }

    /**
     * Minimizes every individual's main actions list into a list with one main action. This reduction can be achieved
     * if a test case has independent main actions.
     */
    private fun minimizeMainActionsListIntoSingleMainAction() {
        if (hasPhaseTimedOut()) {
            return
        }

        recomputeArchiveWithFullCoverageInfo()

        val current = archive.getCopyOfUniqueCoveringIndividuals()
            .filter {
                it.size() > 1
            } //can't minimize below 1

        if (current.isEmpty()) {
            LoggingUtil.getInfoLogger().info("No test to minimize")
            return
        }

        LoggingUtil.getInfoLogger().info("Analyzing ${current.size} tests with size greater than 1")

        val n = current.size
        var k = 0;

        if (config.showProgress) {
            println()
            printProgress(k, n)
        }

        current.forEach {

            if (hasPhaseTimedOut()) {
                return
            }

            k++

            if (it !is GuiIndividual) { //doesn't make sense for GUI sequences, as strongly dependent
                val singles = splitIntoSingleCalls(it)
                singles.forEach { s ->
                    fitness.computeWholeAchievedCoverageForPostProcessing(s)?.run { archive.addIfNeeded(this) }
                }
            }

            printProgress(k, n)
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
     * Reduces every individual's main actions list into a list with more than one main action.
     *
     * [minimizeMainActionsListIntoSingleMainAction] works well if each action is independent. However, there are cases
     * where more than one main action is needed. This minimization is applied on those individuals that couldn't be
     * reduced to a single main action, i.e. that have dependent main actions.
     *
     * This reduction is only done when [EMConfig.isEnabledAdvancedMinimization] is true.
     */
    private fun minimizeMainActionsListIntoMultipleMainActions() {

        if (hasPhaseTimedOut()) {
            return
        }

        val current = archive.getCopyOfUniqueCoveringIndividuals()
            .filter {
                it.size() > 2
            } // Minimize only those individuals that couldn't be reduced to a single main action

        if (current.isEmpty()) {
            LoggingUtil.getInfoLogger().info("No test to minimize into multiple main actions")
            return
        }

        LoggingUtil.getInfoLogger().info("Analyzing ${current.size} tests with size greater than 2")

        val n = current.size
        var k = 0

        if (config.showProgress) {
            println()
            printProgress(k, n)
        }

        // Used by the minimization algorithms to evaluate whether a reduction is useful.
        val isAddedToTheArchive = { ind: T ->
            fitness.computeWholeAchievedCoverageForPostProcessing(ind)?.run {
                archive.addIfNeeded(this)
            } ?: false
        }

        val mainActionsListMinimizer: MainActionsListMinimizer<T> =
            when (config.advancedMinimizationStrategy) {
                EMConfig.AdvancedMinimizationStrategy.DEPTH_FIRST -> {
                    DepthFirstMainActionsListMinimizer(isAddedToTheArchive)
                }

                EMConfig.AdvancedMinimizationStrategy.ADAPTIVE_DELTA_DEBUGGING -> {
                    AdaptiveDeltaDebuggingMainActionsListMinimizer(isAddedToTheArchive)
                }

                else -> throw IllegalStateException("Advanced minimization is disabled")
            }

        current.forEach {

            if (hasPhaseTimedOut()) {
                return
            }

            k++
            mainActionsListMinimizer.minimize(it)
            printProgress(k, n)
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
}
