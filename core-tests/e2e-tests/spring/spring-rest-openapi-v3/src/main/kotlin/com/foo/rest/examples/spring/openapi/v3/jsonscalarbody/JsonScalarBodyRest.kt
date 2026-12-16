package com.foo.rest.examples.spring.openapi.v3.jsonscalarbody

import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping(path = ["/json-scalar-body"])
class JsonScalarBodyRest {

    @PostMapping(consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun post(@RequestBody body: String): ResponseEntity<String> {
        return if (body == "741") ResponseEntity.ok("exact") else ResponseEntity.badRequest().body("changed")
    }
}
