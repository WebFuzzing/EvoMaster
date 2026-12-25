package com.foo.rest.examples.spring.openapi.v3.repeatedheader

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import javax.servlet.http.HttpServletRequest

@RestController
class RepeatedHeaderRest {

    @GetMapping("/repeated-header")
    fun get(request: HttpServletRequest): ResponseEntity<String> {
        // Reading raw fields distinguishes one combined value from two separate header lines.
        val values = request.getHeaders("X-Test").toList()
        return if (values == listOf("first,second")) ResponseEntity.ok("ordered")
        else ResponseEntity.badRequest().body("changed")
    }
}
