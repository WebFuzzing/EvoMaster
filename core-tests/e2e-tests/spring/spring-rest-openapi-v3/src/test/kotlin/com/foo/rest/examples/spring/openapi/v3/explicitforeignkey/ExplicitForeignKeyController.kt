package com.foo.rest.examples.spring.openapi.v3.explicitforeignkey

import com.foo.rest.examples.spring.openapi.v3.SpringController
import org.evomaster.client.java.controller.api.dto.database.schema.DatabaseType
import org.evomaster.client.java.sql.DbSpecification
import java.sql.Connection
import javax.sql.DataSource

class ExplicitForeignKeyController : SpringController(ExplicitForeignKeyApplication::class.java) {
    private lateinit var connection: Connection

    override fun startSut(): String {
        val url = super.startSut()
        connection = ctx!!.getBean(DataSource::class.java).connection
        resetStateOfSUT()
        return url
    }

    override fun getDbSpecifications() = mutableListOf(DbSpecification(DatabaseType.H2, connection))

    override fun resetStateOfSUT() {
        // Restore the same baseline before search and replay, including after a failed attempt.
        connection.createStatement().use {
            it.executeUpdate("DELETE FROM print_requests")
            it.executeUpdate("DELETE FROM consumers")
            it.executeUpdate("DELETE FROM users")
            it.executeUpdate("ALTER TABLE users ALTER COLUMN id RESTART WITH 1")
            it.executeUpdate("INSERT INTO users(id) VALUES (9)")
        }
    }

    override fun stopSut() {
        connection.close()
        super.stopSut()
    }
}
