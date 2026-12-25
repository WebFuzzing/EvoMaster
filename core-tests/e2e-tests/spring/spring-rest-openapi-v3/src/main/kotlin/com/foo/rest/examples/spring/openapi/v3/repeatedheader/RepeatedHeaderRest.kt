package com.foo.rest.examples.spring.openapi.v3.repeatedheader

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.util.regex.Pattern
import javax.servlet.http.HttpServletRequest

@RestController
class RepeatedHeaderRest {

    private val comma = Pattern.compile(",")

    @GetMapping("/v1/refunds")
    fun refunds(request: HttpServletRequest): ResponseEntity<Void> {
        val forwardedFor = request.getHeader("X-Forwarded-For")
            ?: return ResponseEntity.badRequest().build()

        // pay-publicapi read getHeader(...).split(",")[0] in Java. Pattern.split has the
        // same trailing-empty behavior as Java String.split, unlike Kotlin's split.
        // "," yields no elements, whereas "" yields one empty element.
        val addresses = comma.split(forwardedFor)

        // Model the observed outcomes without throwing or calling an external auth service.
        // The missing first element led to an empty 200 during search. An empty first
        // element reached the downstream call that failed with 500 during replay.
        return if (addresses.isEmpty()) ResponseEntity.ok().build()
        else ResponseEntity.internalServerError().build()
    }
}
