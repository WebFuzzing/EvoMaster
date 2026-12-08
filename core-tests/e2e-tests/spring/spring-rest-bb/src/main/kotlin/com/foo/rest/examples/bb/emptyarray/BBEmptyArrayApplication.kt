package com.foo.rest.examples.bb.emptyarray

import org.evomaster.e2etests.utils.CoveredTargets
import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*


@SpringBootApplication(exclude = [SecurityAutoConfiguration::class])
@RequestMapping(path = ["/api/bbemptyarray"])
@RestController
open class BBEmptyArrayApplication {

    companion object {
        @JvmStatic
        fun main(args: Array<String>) {
            SpringApplication.run(BBEmptyArrayApplication::class.java, *args)
        }
    }


    @GetMapping
    fun get(@RequestParam x: Int?) : ResponseEntity<List<String>> {

        if(x == null || x <= 0){
            CoveredTargets.cover("FAIL")
            return ResponseEntity.status(400).build()
        }

        if(x < 500){
            CoveredTargets.cover("EMPTY")
            return ResponseEntity.ok().body(listOf())
        }

        CoveredTargets.cover("OK")
        return ResponseEntity.ok().body(listOf("Foo", "Bar", "Baz"))
    }
}