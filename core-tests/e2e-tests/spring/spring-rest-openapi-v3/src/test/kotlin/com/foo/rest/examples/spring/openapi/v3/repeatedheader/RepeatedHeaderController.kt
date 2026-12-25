package com.foo.rest.examples.spring.openapi.v3.repeatedheader

import com.foo.rest.examples.spring.openapi.v3.SpringController
import com.webfuzzing.commons.auth.Header
import org.evomaster.client.java.controller.api.dto.auth.AuthenticationDto

class RepeatedHeaderController : SpringController(RepeatedHeaderApplication::class.java) {

    override fun getInfoForAuthentication() = listOf(
        AuthenticationDto("repeated").apply {
            fixedHeaders.add(Header().apply { name = "X-Test"; value = "first" })
            fixedHeaders.add(Header().apply { name = "x-test"; value = "second" })
        }
    )
}
