package com.foo.rest.examples.spring.openapi.v3.sharedsut

import com.foo.rest.examples.spring.openapi.v3.SpringController
import com.foo.rest.examples.spring.openapi.v3.dto.DtoApplication
import org.evomaster.client.java.controller.problem.ProblemInfo
import org.evomaster.client.java.controller.problem.RestProblem
import java.util.concurrent.atomic.AtomicInteger

class SharedSutController : SpringController(DtoApplication::class.java) {

    companion object {
        val starts = AtomicInteger()
        val stops = AtomicInteger()
        val resets = AtomicInteger()
    }

    override fun getProblemInfo(): ProblemInfo = RestProblem("http://localhost:$sutPort/openapi-dto.yml", null)

    override fun startSut(): String {
        starts.incrementAndGet()
        return super.startSut()
    }

    override fun stopSut() {
        try {
            super.stopSut()
        } finally {
            stops.incrementAndGet()
        }
    }

    override fun resetStateOfSUT() {
        resets.incrementAndGet()
        super.resetStateOfSUT()
    }
}
