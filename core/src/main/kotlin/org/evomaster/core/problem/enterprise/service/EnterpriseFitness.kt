package org.evomaster.core.problem.enterprise.service

import com.google.inject.Inject
import org.evomaster.client.java.controller.api.dto.ActionDto
import org.evomaster.client.java.controller.api.dto.ExtraHeuristicEntryDto
import org.evomaster.client.java.controller.api.dto.TestResultsDto
import org.evomaster.core.StaticCounter
import org.evomaster.core.database.cassandra.CassandraDbAction
import org.evomaster.core.database.cassandra.CassandraDbActionResult
import org.evomaster.core.database.cassandra.CassandraDbActionTransformer
import org.evomaster.core.database.cassandra.CassandraExecution
import org.evomaster.core.database.mongo.MongoDbAction
import org.evomaster.core.database.mongo.MongoDbActionResult
import org.evomaster.core.database.mongo.MongoDbActionTransformer
import org.evomaster.core.database.mongo.MongoExecution
import org.evomaster.core.database.redis.RedisDbAction
import org.evomaster.core.database.redis.RedisDbActionResult
import org.evomaster.core.database.redis.RedisDbActionTransformer
import org.evomaster.core.database.redis.RedisExecution
import org.evomaster.core.database.sql.*
import org.evomaster.core.database.dynamodb.DynamoDbAction
import org.evomaster.core.database.dynamodb.DynamoDbActionResult
import org.evomaster.core.database.dynamodb.DynamoDbActionTransformer
import org.evomaster.core.database.dynamodb.DynamoDbExecution
import org.evomaster.core.database.neo4j.Neo4jDbAction
import org.evomaster.core.database.neo4j.Neo4jDbActionResult
import org.evomaster.core.database.neo4j.Neo4jDbActionTransformer
import org.evomaster.core.database.neo4j.Neo4jExecution
import org.evomaster.core.extra.shared.AdditionalTargetCollector
import org.evomaster.core.extra.logcollector.LogCollector
import org.evomaster.core.logging.LoggingUtil
import org.evomaster.core.remote.service.RemoteController
import org.evomaster.core.search.FitnessValue
import org.evomaster.core.search.Individual
import org.evomaster.core.search.action.Action
import org.evomaster.core.search.action.ActionResult
import org.evomaster.core.search.gene.sql.SqlAutoIncrementGene
import org.evomaster.core.search.gene.sql.SqlForeignKeyGene
import org.evomaster.core.search.gene.sql.SqlPrimaryKeyGene
import org.evomaster.core.search.service.ExtraHeuristicsLogger
import org.evomaster.core.search.service.FitnessFunction
import org.evomaster.core.search.service.time.SearchTimeController
import org.evomaster.core.taint.TaintAnalysis
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import javax.annotation.PostConstruct

abstract class EnterpriseFitness<T> : FitnessFunction<T>() where T : Individual {

    companion object {
        private val log: Logger = LoggerFactory.getLogger(EnterpriseFitness::class.java)
    }

    @Inject(optional = true)
    protected lateinit var rc: RemoteController

    @Inject
    protected lateinit var extraHeuristicsLogger: ExtraHeuristicsLogger

    @Inject
    protected lateinit var searchTimeController: SearchTimeController

    @Inject
    protected lateinit var sampler: EnterpriseSampler<T>

    private val additionalTargetCollectors = mutableListOf<AdditionalTargetCollector>()

    @PostConstruct
    private fun initialize(){
        //TODO populate additionalTargetCollectors based on config
        if (config.enableLogCollector) {
            additionalTargetCollectors.add(LogCollector())
        }
    }

    fun goingToStartExecutingNewTest(){
        additionalTargetCollectors.forEach {it.goingToStartExecutingNewTest()}
    }

    fun reportActionIndex(actionIndex: Int){
        additionalTargetCollectors.forEach {it.reportActionIndex(actionIndex)}
    }

    fun handleFurtherFitnessFunctions(fv: FitnessValue){

        val targets = additionalTargetCollectors.flatMap { it.testFinishedCollectResult() }
        if (targets.isEmpty()){
            return
        }

        targets.forEach {
            val id = idMapper.handleLocalTarget(it.descriptiveId)
            fv.updateTarget(id, it.value, it.actionIndex)
        }
    }


    /**
     * @param allSqlActions specified the db actions to be executed.
     *        This requires that, if any is representExistingData, they should all be at beginning of list
     * @param sqlIdMap indicates the map id of pk to generated id
     * @param allSuccessBefore indicates whether all SQL before this [allSqlActions] are executed successfully
     * @param previous specified the previous db actions which have been executed
     * @return whether [allSqlActions] execute successfully
     */
    fun doDbCalls(allSqlActions : List<SqlAction>,
                  sqlIdMap : MutableMap<Long, Long> = mutableMapOf(),
                  allSuccessBefore : Boolean = true,
                  previous: MutableList<SqlAction> = mutableListOf(),
                  actionResults: MutableList<ActionResult>
    ) : Boolean {

        if (allSqlActions.isEmpty()) {
            return true
        }

        val startingIndex = allSqlActions.indexOfLast { it.representExistingData } + 1
        if(!SqlActionUtils.isValidExistingDataFirst(allSqlActions, true)){
            throw IllegalArgumentException("SQLAction representing existing data are not in order")
        }

        val dbresults = (allSqlActions).map { SqlActionResult(it.getLocalId()) }
        actionResults.addAll(dbresults)

        if (allSqlActions.none { !it.representExistingData }) {
            /*
                We are going to do an initialization of database only if there
                is data to add.
                Note that current data structure also keeps info on already
                existing data (which of course should not be re-inserted...)
             */
            // other dbactions might bind with the representExistingData, so we still need to record sqlId here.
            allSqlActions.filter { it.representExistingData }
                .flatMap { it.seeTopGenes() }
                .filterIsInstance<SqlPrimaryKeyGene>()
                .forEach {
                    sqlIdMap.putIfAbsent(it.uniqueId, it.uniqueId)
                }
            previous.addAll(allSqlActions)
            return true
        }


        val dto = try {
            SqlActionTransformer.transform(allSqlActions, sqlIdMap, previous)
        }catch (e : Exception){
            // the failure might be due to previous failure
            if (!allSuccessBefore){
                previous.addAll(allSqlActions)
            } else {
                log.warn("Failed to create SQL command from internal representation: ${e.message}",e)
                assert(false)
            /*
                shouldn't happen in tests... but don't crash EM either... as
                support for SQL is still not fully
                TODO check again once we fully support FKs
             */
            }
            return false
        }
        dto.idCounter = StaticCounter.getAndIncrease()

        /*
            Timed because this is where generated SQL rows are actually paid for. The insertions run
            against the SUT's database on every evaluation of an individual that carries them, so a
            single solver call can impose a cost repeated for the rest of the search — a cost that no
            solver-side counter observes, since it is incurred here rather than in solve().

            Only measured when the statistics that would report it are being collected, since the
            columns are emitted under the same flag.
         */
        val timeInsertions = config.collectSqlZ3Stats
        val insertionStart = if (timeInsertions) System.currentTimeMillis() else 0L
        val sqlResults = try {
            rc.executeDatabaseInsertionsAndGetIdMapping(dto)
        } finally {
            if (timeInsertions) {
                statistics.reportSqlInsertionExecution(System.currentTimeMillis() - insertionStart)
            }
        }
        val map = sqlResults?.idMapping
        val executedResults = sqlResults?.executionResults

        if ((executedResults?.size?:0) > allSqlActions.size)
            throw IllegalStateException("incorrect insertion execution results (${executedResults!!.size}) which is more than the size of insertions (${allSqlActions.size}).")
        if (executedResults != null){
            if (dbresults.size < startingIndex + executedResults.size)
                throw IllegalStateException("incorrect insertion execution results (${executedResults.size}) which is more than initialized db results (${dbresults.size}).")

        }
        executedResults?.forEachIndexed { index, b ->
            dbresults[startingIndex+index].setInsertExecutionResult(b)
        }
        previous.addAll(allSqlActions)


        if (map == null) {
            LoggingUtil.uniqueWarn(log, "Failed in executing database command")
            return false
        }else{
            val expected = allSqlActions.filter { !it.representExistingData }
                .flatMap { it.seeTopGenes() }.flatMap { it.flatView() }
                .filterIsInstance<SqlPrimaryKeyGene>()
                .filter { it.gene is SqlAutoIncrementGene }
                .filterNot { it.gene is SqlForeignKeyGene }
            val missing = expected.filterNot {
                map.containsKey(it.uniqueId)
            }
            sqlIdMap.putAll(map)
            if (missing.isNotEmpty()){
                log.warn("can not get sql ids for {} from sut", missing.map { "${it.uniqueId} of ${it.tableName}" }.toSet().joinToString(","))
                return false
            }
        }
        return true
    }

    fun doMongoDbCalls(allDbActions: List<MongoDbAction>, actionResults: MutableList<ActionResult>) : Boolean {

        if (allDbActions.isEmpty()) {
            return true
        }

        val mongoDbResults = (allDbActions).map { MongoDbActionResult(it.getLocalId()) }
        actionResults.addAll(mongoDbResults)

        val dto = try {
            MongoDbActionTransformer.transform(allDbActions)
        }catch (e : IllegalArgumentException){
            throw e
        }

        val mongoResults = rc.executeMongoDatabaseInsertions(dto)
        val executedResults = mongoResults?.executionResults

        executedResults?.forEachIndexed { index, b ->
            mongoDbResults[index].setInsertExecutionResult(b)
        }

        return true
    }

    /** Transforms and executes a list of Redis [RedisDbAction] as insertion commands
     * against the remote Redis database via the SUT controller.
     *
     * @param allRedisActions Redis actions to be transformed into insertion commands and executed.
     * @param actionResults mutable list shared with the caller where the result of each
     *                      Redis action will be appended, preserving the same order as [allRedisActions].
     * @return whether [allRedisActions] execute successfully.
     */
    fun doRedisDbCalls(
        allRedisActions: List<RedisDbAction>,
        actionResults: MutableList<ActionResult>
    ): Boolean {
        if (allRedisActions.isEmpty()) return true

        val redisResults = allRedisActions.map { RedisDbActionResult(it.getLocalId()) }
        actionResults.addAll(redisResults)

        val dto = RedisDbActionTransformer.transform(allRedisActions)

        val results = rc.executeRedisDatabaseInsertions(dto)
        if (results?.executionResults != null) {
            var dtoIndex = 0
            allRedisActions.forEachIndexed { actionIndex, action ->
                // Now actions such as SaddFromSinter have multiple insertion dtos related.
                val count = action.insertionsCount()
                val success = (dtoIndex until dtoIndex + count).all {
                    results.executionResults[it]
                }
                if (!success) {
                    log.warn("FAILED insertion $actionIndex: ${action.getName()}")
                    assert(false)
                }
                redisResults[actionIndex].setInsertExecutionResult(success)
                dtoIndex += count
            }
        }

        return true
    }

    /**
     * Transforms and executes a list of [CassandraDbAction] as insertion commands against the
     * remote Cassandra database via the SUT controller.
     *
     * @param allCassandraActions Cassandra actions to be transformed into insertion commands and executed.
     * @param actionResults mutable list shared with the caller where the result of each Cassandra
     *                      action will be appended, preserving the same order as [allCassandraActions].
     * @return always true, as a failed insertion does not stop the evaluation of the individual: the
     * outcome of each insertion is instead recorded in the [CassandraDbActionResult] of its action
     * @throws IllegalStateException if the controller answers with a number of results different from
     * the number of insertions sent
     */
    fun doCassandraDbCalls(
        allCassandraActions: List<CassandraDbAction>,
        actionResults: MutableList<ActionResult>
    ): Boolean {

        if (allCassandraActions.isEmpty()) {
            return true
        }

        val cassandraResults = allCassandraActions.map { CassandraDbActionResult(it.getLocalId()) }
        actionResults.addAll(cassandraResults)

        val dto = CassandraDbActionTransformer.transform(allCassandraActions)

        // null when the controller could not be reached or rejected the command, leaving all the insertions as failed
        val executedResults = rc.executeCassandraDatabaseInsertions(dto)?.executionResults ?: return true

        /*
            The controller records one result per insertion, even for a failed one, and the transformer
            builds exactly one insertion per action, so any other number of results is a bug rather than
            a degraded answer.
         */
        if (executedResults.size != allCassandraActions.size) {
            throw IllegalStateException("Received ${executedResults.size} insertion results for" +
                    " ${allCassandraActions.size} Cassandra insertions")
        }

        executedResults.forEachIndexed { index, success ->
            cassandraResults[index].setInsertExecutionResult(success)
        }

        return true
    }

    fun doDynamoDbCalls(
        allDynamoDbActions: List<DynamoDbAction>,
        actionResults: MutableList<ActionResult>
    ): Boolean {
        if (allDynamoDbActions.isEmpty()) return true
        val results = allDynamoDbActions.map { DynamoDbActionResult(it.getLocalId()) }
        actionResults.addAll(results)
        val execution = rc.executeDynamoDbInsertions(DynamoDbActionTransformer.transform(allDynamoDbActions))
        execution?.executionResults?.forEachIndexed { index, success ->
            results.getOrNull(index)?.setInsertExecutionResult(success)
        }
        return execution?.executionResults?.all { it } ?: false
    }

    /**
     * Transforms and executes the Neo4j actions as one batch of node and relationship insertions
     * against the SUT's database via the controller. An action succeeds when every node and
     * relationship it holds was inserted. The actions representing data already in the database are
     * not sent.
     *
     * @param allNeo4jActions Neo4j actions to insert
     * @param actionResults mutable list shared with the caller where the result of each
     *                      Neo4j action is appended, in the same order as [allNeo4jActions]
     * @return whether [allNeo4jActions] execute successfully
     */
    fun doNeo4jDbCalls(
        allNeo4jActions: List<Neo4jDbAction>,
        actionResults: MutableList<ActionResult>
    ): Boolean {
        if (allNeo4jActions.isEmpty()) return true

        val neo4jResults = allNeo4jActions.map { Neo4jDbActionResult(it.getLocalId()) }
        actionResults.addAll(neo4jResults)

        val insertions = allNeo4jActions.withIndex().filter { !it.value.representExistingData }
        if (insertions.isEmpty()) return true

        val dto = Neo4jDbActionTransformer.transform(insertions.map { it.value })

        val results = rc.executeNeo4jInsertions(dto)
        if (results != null) {
            var nodeIndex = 0
            var edgeIndex = 0
            insertions.forEach { (actionIndex, action) ->
                val nodesOk = (nodeIndex until nodeIndex + action.nodes.size).all { results.nodeExecutionResults[it] }
                val edgesOk = (edgeIndex until edgeIndex + action.edges.size).all { results.edgeExecutionResults[it] }
                nodeIndex += action.nodes.size
                edgeIndex += action.edges.size
                val success = nodesOk && edgesOk
                if (!success) {
                    log.warn("FAILED insertion $actionIndex: ${action.getName()}")
                }
                neo4jResults[actionIndex].setInsertExecutionResult(success)
            }
        }

        return true
    }

    protected fun registerNewAction(action: Action, index: Int){
        rc.registerNewAction(getActionDto(action, index))
    }

    /**
     * @return dto of an action based on specified [action] and [index]
     */
    protected open fun getActionDto(action: Action, index: Int): ActionDto {
        return ActionDto().apply {
            this.index = index
            //for now, we only include specialized regex
            this.inputVariables = TaintAnalysis.getRegexTaintedValues(action)
            this.name = action.getName()
        }
    }

    protected fun updateFitnessAfterEvaluation(
        targets: Set<Int>,
        allTargets: Boolean,
        fullyCovered: Boolean,
        descriptiveIds: Boolean,
        individual: T,
        fv: FitnessValue
    ) : TestResultsDto?{

        if(allTargets && targets.isNotEmpty()){
            throw IllegalArgumentException("Cannot specify all targets and a specific subset at same time")
        }
        val dto = if(allTargets){
                rc.getTestResults(ids = setOf(), fullyCovered = fullyCovered, descriptiveIds = descriptiveIds)
        } else {
            val ids = targetsToEvaluate(targets, individual)
            rc.getTestResults(ids, fullyCovered = fullyCovered, descriptiveIds = descriptiveIds)
        }

        if (dto == null) {
            log.warn("Cannot retrieve coverage")
            return null
        }

        val problems = dto.targets.filter { it.descriptiveId == null && !idMapper.hasMappingFor(it.id) }
        if(problems.isNotEmpty()){
            val update = rc.getTestResults(ids = dto.targets.map { it.id }.toSet(), descriptiveIds = true)
            if (update == null) {
                log.warn("Cannot retrieve coverage with full descriptive ids")
                return null
            }
            val np = problems.size
            val nu = update.targets.size
            if(nu != np){
                log.warn("Asked for $np updates but got $nu")
            }
            val list = update.targets.joinToString("\n") { it.descriptiveId }
            log.warn("There were ${problems.size} targets with no descriptive ids:\n$list")

            //assert(false)// FIXME should understand why happens in the tests. likely a bug somewhere... :(
            update.targets.forEach { idMapper.addMapping(it.id, it.descriptiveId) }
        }

        dto.targets.forEach { t ->

            if (t.descriptiveId != null) {

                //outdated code, now wrong
//                val noMethodReplacement = !config.useMethodReplacement && t.descriptiveId.startsWith(ObjectiveNaming.METHOD_REPLACEMENT)
//                val noNonIntegerReplacement = !config.useNonIntegerReplacement && t.descriptiveId.startsWith(
//                    ObjectiveNaming.NUMERIC_COMPARISON)
//
//                if (noMethodReplacement || noNonIntegerReplacement) {
//                    return@forEach
//                }

                idMapper.addMapping(t.id, t.descriptiveId)
            } else if(!idMapper.hasMappingFor(t.id)){
                // shouldn't really no longer happen after check above
                log.warn("No descriptive id for unknown code: ${t.id}")
                assert(false)
            }

            fv.updateTarget(t.id, t.value, t.actionIndex)
        }

        return dto
    }

    protected fun handleExtra(dto: TestResultsDto, fv: FitnessValue) {

        if (!config.isUsingAdvancedTechniques()) {
            return
        }

        if (configuration.heuristicsForSQL) {
            handleSqlHeuristics(dto, fv)
        }

        if (configuration.extractSqlExecutionInfo) {
            for (i in 0 until dto.extraHeuristics.size) {
                val extra = dto.extraHeuristics[i]
                val sdto = extra.sqlSqlExecutionsDto
                if(sampler.sqlInsertBuilder != null && sdto != null) {
                    val databaseExecution = DatabaseExecution.fromDto(sdto, sampler.sqlInsertBuilder!!.getTableNames())
                    fv.setDatabaseExecution(i, databaseExecution)
                    if (databaseExecution.sqlParseFailureCount > 0) {
                        statistics.reportSqlParsingFailures(databaseExecution.sqlParseFailureCount)
                    }
                }
            }
            fv.aggregateDatabaseData()
            if (fv.getViewOfAggregatedFailedWhere().isNotEmpty()) {
                searchTimeController.newIndividualsWithSqlFailedWhere()
            }

        }

        if (configuration.heuristicsForMongo) {
            handleMongoHeuristics(dto, fv)
        }

        if (configuration.extractMongoExecutionInfo) {
            for (i in 0 until dto.extraHeuristics.size) {
                val extra = dto.extraHeuristics[i]
                fv.setMongoExecution(i, MongoExecution.fromDto(extra.mongoExecutionsDto))
            }
            fv.aggregateMongoDatabaseData()
        }

        if (configuration.heuristicsForRedis) {
            handleRedisHeuristics(dto, fv)
        }

        if (configuration.heuristicsForDynamoDb) {
            handleDynamoDbHeuristics(dto, fv)
        }

        if (configuration.heuristicsForNeo4j) {
            handleNeo4jHeuristics(dto, fv)
        }

        if (configuration.extractRedisExecutionInfo) {
            for (i in 0 until dto.extraHeuristics.size) {
                val extra = dto.extraHeuristics[i]
                fv.setRedisExecution(i, RedisExecution.fromDto(extra.redisExecutionsDto))
            }
            fv.aggregateRedisDatabaseData()
        }

        if (configuration.extractDynamoDbExecutionInfo) {
            for (i in 0 until dto.extraHeuristics.size) {
                fv.setDynamoDbExecution(i, DynamoDbExecution.fromDto(dto.extraHeuristics[i].dynamoDbExecutionsDto))
            }
            fv.aggregateDynamoDbData()
        }

        if (configuration.extractNeo4jExecutionInfo) {
            for (i in 0 until dto.extraHeuristics.size) {
                val extra = dto.extraHeuristics[i]
                fv.setNeo4jExecution(i, Neo4jExecution.fromDto(extra.neo4jExecutionsDto))
            }
            fv.aggregateNeo4jDatabaseData()
        }

        if (configuration.heuristicsForCassandra) {
            handleCassandraHeuristics(dto, fv)
        }

        if (configuration.extractCassandraExecutionInfo) {
            for (i in 0 until dto.extraHeuristics.size) {
                val extra = dto.extraHeuristics[i]
                fv.setCassandraExecution(i, CassandraExecution.fromDto(extra.cassandraExecutionsDto))
            }
            fv.aggregateCassandraDatabaseData()
        }
    }

    private fun handleSqlHeuristics(
        dto: TestResultsDto,
        fv: FitnessValue,
    ) {
        for (i in 0 until dto.extraHeuristics.size) {

            val extra = dto.extraHeuristics[i]

            //TODO handling of toMaximize as well
            //TODO refactoring when will have other heuristics besides for SQL

            extraHeuristicsLogger.writeHeuristics(extra.heuristics, i)

            val toMinimize = extra.heuristics
                .filter {
                    it != null
                            && it.objective == ExtraHeuristicEntryDto.Objective.MINIMIZE_TO_ZERO
                            && it.type == ExtraHeuristicEntryDto.Type.SQL
                }.map { it.value }
                .toList()

            if (!toMinimize.isEmpty()) {
                fv.addExtraObjectivesToMinimize(i, toMinimize)
            }

            extra.heuristics
                .filterNotNull().forEach {
                    if (it.type == ExtraHeuristicEntryDto.Type.SQL) {

                        statistics.reportNumberOfEvaluatedRowsForSqlHeuristic(it.numberOfEvaluatedRecords)
                        if (it.extraHeuristicEvaluationFailure) {
                            statistics.reportSqlHeuristicEvaluationFailure()
                        } else {
                            statistics.reportSqlHeuristicEvaluationSuccess()
                        }
                    }
                }
        }

    }

    private fun handleMongoHeuristics(dto: TestResultsDto, fv: FitnessValue) {
        for (i in 0 until dto.extraHeuristics.size) {

            val extra = dto.extraHeuristics[i]

            extraHeuristicsLogger.writeHeuristics(extra.heuristics, i)

            val toMinimize = extra.heuristics
                .filter {
                    it != null
                            && it.objective == ExtraHeuristicEntryDto.Objective.MINIMIZE_TO_ZERO
                            && it.type == ExtraHeuristicEntryDto.Type.MONGO
                }.map { it.value }
                .toList()

            if (toMinimize.isNotEmpty()) {
                fv.addExtraObjectivesToMinimize(i, toMinimize)
            }

            extra.heuristics
                .filterNotNull().forEach {
                    if (it.type == ExtraHeuristicEntryDto.Type.MONGO) {
                        statistics.reportNumberOfEvaluatedDocumentsForMongoHeuristic(it.numberOfEvaluatedRecords)
                        if (it.extraHeuristicEvaluationFailure) {
                            statistics.reportMongoHeuristicEvaluationFailure()
                        } else {
                            statistics.reportMongoHeuristicEvaluationSuccess()
                        }
                    }
                }
        }
    }

    private fun handleRedisHeuristics(dto: TestResultsDto, fv: FitnessValue) {
        for (i in 0 until dto.extraHeuristics.size) {

            val extra = dto.extraHeuristics[i]

            extraHeuristicsLogger.writeHeuristics(extra.heuristics, i)

            val toMinimize = extra.heuristics
                .filter {
                    it != null
                            && it.objective == ExtraHeuristicEntryDto.Objective.MINIMIZE_TO_ZERO
                            && it.type == ExtraHeuristicEntryDto.Type.REDIS
                }.map { it.value }
                .toList()

            if (toMinimize.isNotEmpty()) {
                fv.addExtraObjectivesToMinimize(i, toMinimize)
            }

            extra.heuristics
                .filterNotNull().forEach {
                    if (it.type == ExtraHeuristicEntryDto.Type.REDIS) {
                        statistics.reportNumberOfEvaluatedKeysForRedisHeuristic(it.numberOfEvaluatedRecords)
                        if (it.extraHeuristicEvaluationFailure) {
                            statistics.reportRedisHeuristicEvaluationFailure()
                        } else {
                            statistics.reportRedisHeuristicEvaluationSuccess()
                        }
                    }
                }
        }
    }

    /** Applies CQL WHERE distances and records their evaluation metrics. */
    private fun handleCassandraHeuristics(dto: TestResultsDto, fv: FitnessValue) {
        for (i in 0 until dto.extraHeuristics.size) {

            val extra = dto.extraHeuristics[i]

            extraHeuristicsLogger.writeHeuristics(extra.heuristics, i)

            val toMinimize = extra.heuristics
                .filter {
                    it != null
                            && it.objective == ExtraHeuristicEntryDto.Objective.MINIMIZE_TO_ZERO
                            && it.type == ExtraHeuristicEntryDto.Type.CASSANDRA
                }.map { it.value }
                .toList()

            if (toMinimize.isNotEmpty()) {
                fv.addExtraObjectivesToMinimize(i, toMinimize)
            }

            extra.heuristics
                .filterNotNull().forEach {
                    if (it.type == ExtraHeuristicEntryDto.Type.CASSANDRA) {
                        statistics.reportNumberOfEvaluatedRowsForCassandraHeuristic(it.numberOfEvaluatedRecords)
                        if (it.extraHeuristicEvaluationFailure) {
                            statistics.reportCassandraHeuristicEvaluationFailure()
                        } else {
                            statistics.reportCassandraHeuristicEvaluationSuccess()
                        }
                    }
                }
        }
    }

    /** Applies DynamoDB predicate distances and records their evaluation metrics. */
    private fun handleDynamoDbHeuristics(dto: TestResultsDto, fv: FitnessValue) {
        for (i in 0 until dto.extraHeuristics.size) {
            val extra = dto.extraHeuristics[i]

            extraHeuristicsLogger.writeHeuristics(extra.heuristics, i)

            val toMinimize = extra.heuristics
                .filter {
                    it != null
                            && it.objective == ExtraHeuristicEntryDto.Objective.MINIMIZE_TO_ZERO
                            && it.type == ExtraHeuristicEntryDto.Type.DYNAMODB
                }.map { it.value }
                .toList()

            if (toMinimize.isNotEmpty()) {
                fv.addExtraObjectivesToMinimize(i, toMinimize)
            }

            extra.heuristics
                .filterNotNull().forEach {
                    if (it.type == ExtraHeuristicEntryDto.Type.DYNAMODB) {
                        statistics.reportNumberOfEvaluatedItemsForDynamoDbHeuristic(it.numberOfEvaluatedRecords)
                        if (it.extraHeuristicEvaluationFailure) {
                            statistics.reportDynamoDbHeuristicEvaluationFailure()
                        } else {
                            statistics.reportDynamoDbHeuristicEvaluationSuccess()
                        }
                    }
                }
        }
    }

    /** Applies Cypher pattern distances and records their evaluation metrics. */
    private fun handleNeo4jHeuristics(dto: TestResultsDto, fv: FitnessValue) {
        for (i in 0 until dto.extraHeuristics.size) {
            val extra = dto.extraHeuristics[i]

            extraHeuristicsLogger.writeHeuristics(extra.heuristics, i)

            val toMinimize = extra.heuristics
                .filter {
                    it != null
                            && it.objective == ExtraHeuristicEntryDto.Objective.MINIMIZE_TO_ZERO
                            && it.type == ExtraHeuristicEntryDto.Type.NEO4J
                }.map { it.value }
                .toList()

            if (toMinimize.isNotEmpty()) {
                fv.addExtraObjectivesToMinimize(i, toMinimize)
            }

            extra.heuristics
                .filterNotNull().forEach {
                    if (it.type == ExtraHeuristicEntryDto.Type.NEO4J) {
                        statistics.reportNumberOfEvaluatedNodesForNeo4jHeuristic(it.numberOfEvaluatedRecords)
                        if (it.extraHeuristicEvaluationFailure) {
                            statistics.reportNeo4jHeuristicEvaluationFailure()
                        } else {
                            statistics.reportNeo4jHeuristicEvaluationSuccess()
                        }
                    }
                }
        }
    }
}
