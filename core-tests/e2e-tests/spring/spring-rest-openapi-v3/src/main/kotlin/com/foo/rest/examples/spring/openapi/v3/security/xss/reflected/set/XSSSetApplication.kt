package com.foo.rest.examples.spring.openapi.v3.security.xss.reflected.set

import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

data class CommentDto(
    //NOTE: can't put malicious payload on all inputs, otherwise set unique constraint would not be satisfied
    val comments: Set<String>? = null,
)

@SpringBootApplication(exclude = [SecurityAutoConfiguration::class])
@RequestMapping(path = ["/api/xss/set"])
@RestController
open class XSSSetApplication {

    companion object {
        @JvmStatic
        fun main(args: Array<String>) {
            SpringApplication.run(XSSSetApplication::class.java, *args)
        }
    }

    @PostMapping(path = ["/comment"], produces = [MediaType.TEXT_HTML_VALUE])
    open fun reflectComment(@RequestBody commentDto: CommentDto): ResponseEntity<String> {
        // VULNERABLE: Reflects user input without sanitization
        val comments = commentDto.comments
        if(comments == null || comments.size <=1) {
            //let's force at least 2 elements
            return ResponseEntity.status(400).build()
        }

        val body = """
            <!DOCTYPE html>
            <html>
            <head>
                <title>Comment Reflected</title>
            </head>
            <body>
                <h2>Comment Received!</h2>
                <div class="comment">
                    ${comments.joinToString{"<p><strong>Comment:</strong>$it</p>\n"}}
                </div>
            </body>
            </html>
        """.trimIndent()

        return ResponseEntity.ok(body)
    }
}
