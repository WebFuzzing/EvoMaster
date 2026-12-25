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
        return url
    }

    override fun getDbSpecifications() = mutableListOf(DbSpecification(DatabaseType.H2, connection))

    override fun stopSut() {
        connection.close()
        super.stopSut()
    }
}
