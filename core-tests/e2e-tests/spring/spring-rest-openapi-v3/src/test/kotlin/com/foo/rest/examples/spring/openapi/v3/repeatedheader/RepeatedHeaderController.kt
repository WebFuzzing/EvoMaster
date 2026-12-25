package com.foo.rest.examples.spring.openapi.v3.repeatedheader

import com.foo.rest.examples.spring.openapi.v3.SpringController
import com.webfuzzing.commons.auth.Header
import org.evomaster.client.java.controller.api.dto.auth.AuthenticationDto

class RepeatedHeaderController : SpringController(RepeatedHeaderApplication::class.java) {

    // Use fixed headers to reproduce the two empty values from pay-publicapi on every
    // authenticated call. The spelling differs, but both entries belong to the same field.
    override fun getInfoForAuthentication() = listOf(
        AuthenticationDto("repeated").apply {
            for (field in listOf("X-Forwarded-For", "x-forwarded-for")) {
                fixedHeaders.add(Header().apply {
                    name = field
                    value = ""
                })
            }
        }
    )
}
