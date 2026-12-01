package org.evomaster.core.output.service

import org.evomaster.core.output.OutputFormat
import org.evomaster.core.output.WriterTestBase
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.data.RestCallResult
import org.evomaster.core.problem.rest.data.RestPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import javax.ws.rs.core.MediaType

class RestAcceptHeaderTest : WriterTestBase() {

    @Test
    fun testAcceptUsesTheRequestMediaType() {
        val writer = RestTestCaseWriter(getConfig(OutputFormat.JAVA_JUNIT_5), PartialOracles())
        val request = RestCallAction("test", HttpVerb.GET, RestPath("/"), mutableListOf(),
            produces = listOf("application/json", "text/plain"))
        val response = RestCallResult("test")
        assertEquals(".accept(\"application/json\")", writer.getAcceptHeader(request, response))
        response.setBodyType(MediaType.TEXT_PLAIN_TYPE)
        assertEquals(".accept(\"application/json\")", writer.getAcceptHeader(request, response))
    }
}
