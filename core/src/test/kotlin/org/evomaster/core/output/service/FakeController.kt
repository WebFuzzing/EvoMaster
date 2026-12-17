package org.evomaster.core.output.service

import org.evomaster.client.java.controller.SutHandler
import org.evomaster.client.java.controller.api.dto.database.operations.*
import org.evomaster.client.java.sql.DbSpecification


class FakeController : SutHandler {
    companion object {
        var starts = 0
        var stops = 0
        var resets = 0
    }

    override fun startSut(): String {
        starts++
        return ""
    }

    override fun stopSut() {
        stops++
    }

    override fun resetStateOfSUT() {
        resets++
    }

    override fun execInsertionsIntoDatabase(insertions: MutableList<InsertionDto>?, previous: Array<InsertionResultsDto>): InsertionResultsDto? {
        return null
    }

    override fun execInsertionsIntoMongoDatabase(insertions: MutableList<MongoInsertionDto>?): MongoInsertionResultsDto? {
        return null
    }

    override fun execInsertionsIntoRedisDatabase(insertions: MutableList<RedisInsertionDto>?): RedisInsertionResultsDto? {
        return null
    }

    override fun execInsertionsIntoDynamoDb(insertions: List<DynamoDbInsertionDto?>?): DynamoDbInsertionResultsDto? {
        return null
    }

    override fun execInsertionsIntoCassandraDatabase(insertions: MutableList<CassandraInsertionDto>?): CassandraInsertionResultsDto? {
        return null
    }

    override fun execInsertionsIntoNeo4jDatabase(commands: Neo4jDatabaseCommandsDto?): Neo4jInsertionResultsDto? {
        return null
    }

    override fun getDbSpecifications(): MutableList<DbSpecification>? {
        return null
    }
}
