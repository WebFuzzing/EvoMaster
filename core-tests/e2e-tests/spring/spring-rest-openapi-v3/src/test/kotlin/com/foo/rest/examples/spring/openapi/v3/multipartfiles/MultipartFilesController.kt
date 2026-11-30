package com.foo.rest.examples.spring.openapi.v3.multipartfiles

import com.foo.rest.examples.spring.openapi.v3.SpringController
import org.springframework.boot.SpringApplication

class MultipartFilesController : SpringController(MultipartFilesApplication::class.java) {

    //same multipart settings as MultipartController, to keep uploads in memory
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
}
