package com.foo.rest.examples.spring.openapi.v3.jsonscalarbody

import com.foo.rest.examples.spring.openapi.v3.SpringController
import org.evomaster.client.java.controller.problem.ProblemInfo
import org.evomaster.client.java.controller.problem.RestProblem

class JsonScalarBodyController : SpringController(JsonScalarBodyApplication::class.java) {
    override fun getProblemInfo(): ProblemInfo = RestProblem("http://localhost:$sutPort/v3/api-docs", null)
}
