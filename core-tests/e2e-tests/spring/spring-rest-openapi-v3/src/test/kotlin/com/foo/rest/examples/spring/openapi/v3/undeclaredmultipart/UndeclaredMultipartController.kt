package com.foo.rest.examples.spring.openapi.v3.undeclaredmultipart

import com.foo.rest.examples.spring.openapi.v3.SpringController
import org.evomaster.client.java.controller.problem.ProblemInfo
import org.evomaster.client.java.controller.problem.RestProblem
import org.springframework.boot.SpringApplication

class UndeclaredMultipartController : SpringController(UndeclaredMultipartApplication::class.java) {

    //as in MultipartController, to keep file parts in memory and not on disk
    override fun startSut(): String {
        ctx = SpringApplication.run(
            applicationClass,
            "--server.port=0",
            "--spring.servlet.multipart.file-size-threshold=1MB",
            "--spring.servlet.multipart.max-file-size=1MB",
            "--spring.servlet.multipart.max-request-size=2MB"
        )
        return "http://localhost:$sutPort"
    }

    //static schema, as the point is a schema that does not declare multipart
    override fun getProblemInfo(): ProblemInfo {
        return RestProblem(
            "http://localhost:$sutPort/openapi-undeclared-multipart.json",
            null
        )
    }
}
