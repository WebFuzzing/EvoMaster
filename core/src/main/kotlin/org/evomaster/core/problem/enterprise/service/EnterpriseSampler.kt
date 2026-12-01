package org.evomaster.core.problem.enterprise.service

import com.google.inject.Inject
import org.evomaster.client.java.controller.api.dto.SutInfoDto
import org.evomaster.client.java.controller.api.dto.problem.param.DerivedParamChangeReqDto
import org.evomaster.client.java.controller.api.dto.problem.param.RestDerivedParamDto
import org.evomaster.client.java.controller.api.dto.database.cassandra.CassandraTableSchemaDto
import org.evomaster.core.database.cassandra.CassandraDbAction
import org.evomaster.core.database.cassandra.CassandraInsertBuilder
import org.evomaster.core.database.mongo.MongoDbAction
import org.evomaster.core.database.mongo.MongoInsertBuilder
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.problem.enterprise.param.DerivedParamHandler
import org.evomaster.core.remote.SutProblemException
import org.evomaster.core.remote.service.RemoteController
import org.evomaster.core.search.Individual
import org.evomaster.core.search.service.Sampler
import org.evomaster.core.search.service.WarningsAggregator
import org.evomaster.core.database.neo4j.Neo4jSchema
import org.evomaster.core.database.neo4j.Neo4jDbAction
import org.evomaster.core.database.neo4j.Neo4jInsertBuilder
import org.evomaster.core.database.neo4j.Neo4jUniqueKey
import org.evomaster.core.database.sql.SqlAction
import org.evomaster.core.database.sql.SqlInsertBuilder
import org.evomaster.core.database.sql.schema.TableId
import org.slf4j.Logger
import org.slf4j.LoggerFactory

abstract class EnterpriseSampler<T> : Sampler<T>() where T : Individual {

    companion object {
        private val log: Logger = LoggerFactory.getLogger(EnterpriseSampler::class.java)
    }

    @Inject(optional = true)
    protected lateinit var rc: RemoteController

    @Inject
    protected lateinit var warningsAggregator: WarningsAggregator


    protected val derivedParamHandler = DerivedParamHandler()

    var sqlInsertBuilder: SqlInsertBuilder? = null

    /**
     * What the SUT's entity classes declare about its Neo4j nodes, and the unique keys of their labels, if
     * there is any of the two. Null before the SUT info is read.
     */
    var neo4jSchema: Neo4jSchema? = null
        protected set

    /**
     * The values the Neo4j database already holds for its unique keys, as actions that represent existing
     * data. They are read from the graph the reset restores before every test, so they are the ones each
     * test starts with. Empty if no Neo4j data is generated.
     */
    var existingNeo4jData: List<Neo4jDbAction> = listOf()
        protected set

    var existingSqlData : List<SqlAction> = listOf()
        protected set


    fun isSUTUsingASQLDatabase() : Boolean{
        return sqlInsertBuilder != null
    }

    override fun applyDerivedParamModifications(ind: T) {

        val levels = derivedParamHandler.getOrderLevels()

        for(level in levels) {
            val req = derivedParamHandler.prepareRequest(ind, level)
            if (req.isEmpty()) {
                continue
            }
            val dto = req.map {
                DerivedParamChangeReqDto()
                    .apply {
                        paramName = it.paramName
                        jsonData = it.jsonData
                        entryPoint = it.entryPoint
                        actionIndex = it.actionIndex
                    }
            }

            val response = rc.deriveParams(dto)
            if (response.size != req.size) {
                log.warn("Retrieved only ${response.size} derived params from ${req.size} requested")
            }

            for (res in response) {
                derivedParamHandler.modifyParam(ind, res.paramName, res.paramValue, res.actionIndex)
            }
        }
    }

    fun initializeDerivedParamRules(derivedParams: List<RestDerivedParamDto>){

        derivedParamHandler.initialize(derivedParams)
    }


    protected fun updateConfigBasedOnSutInfoDto(infoDto: SutInfoDto) {
        if (config.outputFormat == OutputFormat.DEFAULT) {
            try {
                val format = OutputFormat.valueOf(infoDto.defaultOutputFormat?.toString()!!)
                config.outputFormat = format
            } catch (e: Exception) {
                throw SutProblemException("Failed to use test output format: " + infoDto.defaultOutputFormat)
            }
            //what the driver asked for still has to be a format a test can be written in
            config.checkAsyncApiOutputFormat()
        }

        // only check this configuration if DB exists
        if (infoDto.sqlSchemaDto != null){
            val employSDB = infoDto.sqlSchemaDto?.employSmartDbClean == true
            if (config.employSmartDbClean == null){
                config.employSmartDbClean = employSDB
            } else if (config.employSmartDbClean != employSDB){
                throw SutProblemException("Mismatched EmploySmartDbClean configuration between EvoMaster(${config.employSmartDbClean}) and EM Driver ($employSDB)")
            }
        }
    }

    fun sampleSqlInsertion(tableName: TableId, columns: Set<String>): List<SqlAction> {

        val extraConstraints = randomness.nextBoolean(apc.getExtraSqlDbConstraintsProbability())
        val enableSingleInsertionForTable = randomness.nextBoolean(config.probOfEnablingSingleInsertionForTable)

        val chosenColumns = if(config.forceSqlAllColumnInsertion){
            setOf("*")
        } else {
            columns
        }

        val actions = sqlInsertBuilder?.createSqlInsertionAction(tableName, chosenColumns, mutableListOf(),false, extraConstraints, enableSingleInsertionForTable=enableSingleInsertionForTable)
            ?: throw IllegalStateException("No DB schema is available")
        actions.flatMap{it.seeTopGenes()}.forEach{it.doInitialize(randomness)}

        if (log.isTraceEnabled){
            log.trace("at sampleSqlInsertion, {} insertions are added, and they are {}", actions.size,
                actions.joinToString(",") {
                    if (it is SqlAction) it.getResolvedName() else it.getName()
                })
        }

        return actions
    }

    fun sampleMongoInsertion(database: String, collection: String, documentsType: String): MongoDbAction {
        val action = MongoInsertBuilder().createMongoInsertionAction(database, collection, documentsType)
        action.seeTopGenes().forEach{it.doInitialize(randomness)}
        return action
    }

    fun sampleCassandraInsertion(tableSchema: CassandraTableSchemaDto): CassandraDbAction {
        val action = CassandraInsertBuilder().createCassandraInsertionAction(tableSchema)
        action.seeTopGenes().forEach{it.doInitialize(randomness)}
        return action
    }

    fun canInsertInto(tableName: TableId) : Boolean {
        //TODO might need to refactor/remove once we deal with VIEWs
        return sqlInsertBuilder?.isTable(tableName) ?: false
    }

    open fun initSqlInfo(infoDto: SutInfoDto) {
        if (infoDto.sqlSchemaDto != null
            //&& config.shouldGenerateSqlData() //might need even if no insertion, eg, for table names
            ) {
            sqlInsertBuilder = SqlInsertBuilder(infoDto.sqlSchemaDto, rc)
            existingSqlData = sqlInsertBuilder!!.extractExistingPKs()
        }
    }

    open fun initNeo4jInfo(infoDto: SutInfoDto) {
        val entities = infoDto.unitsInfoDto?.neo4jEntities ?: emptyList()
        // the unique keys only matter when data is inserted, and reading them reads the whole graph
        val uniqueKeys = if (config.shouldGenerateNeo4jData()) {
            rc.getNeo4jExistingData()?.uniqueKeys ?: emptyList()
        } else {
            emptyList()
        }
        val schema = Neo4jSchema(entities, uniqueKeys.mapNotNull { Neo4jUniqueKey.fromDto(it) })
        neo4jSchema = if (schema.isEmpty()) null else schema
        existingNeo4jData = Neo4jInsertBuilder.buildExistingDataActions(uniqueKeys)
    }

    fun extractFkTables(tables: Set<TableId>): Set<TableId> {
        if(sqlInsertBuilder == null || tables.isEmpty()) return tables

        return sqlInsertBuilder!!.extractFkTable(tables)
    }
}