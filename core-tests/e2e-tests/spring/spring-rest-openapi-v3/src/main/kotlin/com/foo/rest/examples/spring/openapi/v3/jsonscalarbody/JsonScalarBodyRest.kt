package com.foo.rest.examples.spring.openapi.v3.jsonscalarbody

import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema

@RestController
@RequestMapping(path = ["/json-scalar-body"])
class JsonScalarBodyRest {

    @PostMapping(consumes = [MediaType.APPLICATION_JSON_VALUE])
    @io.swagger.v3.oas.annotations.parameters.RequestBody(content = [Content(schema = Schema(type = "integer", minimum = "741", maximum = "741"))])
    fun post(@RequestBody body: String): ResponseEntity<String> {
        return if (body == "741") ResponseEntity.ok("exact") else ResponseEntity.badRequest().body("changed")
    }

    @PostMapping(path = ["/string"], consumes = [MediaType.APPLICATION_JSON_VALUE])
    @io.swagger.v3.oas.annotations.parameters.RequestBody(content = [Content(schema = Schema(type = "string", allowableValues = [" 741 "]))])
    fun postString(@RequestBody body: String): ResponseEntity<String> {
        return if (body == "\" 741 \"") ResponseEntity.ok("exact string") else ResponseEntity.badRequest().body("changed")
    }
}
