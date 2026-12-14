package com.foo.rest.examples.spring.openapi.v3.undeclaredmultipart

import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile

/**
 * Endpoints whose schema does not declare multipart/form-data (see openapi-undeclared-multipart.json),
 * as seen in real APIs. Only multipart requests can get a 200.
 */
@SpringBootApplication(exclude = [SecurityAutoConfiguration::class])
@RequestMapping(path = ["/api/undeclared"])
@RestController
open class UndeclaredMultipartApplication {

    companion object {
        @JvmStatic
        fun main(args: Array<String>) {
            SpringApplication.run(UndeclaredMultipartApplication::class.java, *args)
        }
    }

    /**
     * Declared as JSON: any other type than multipart gets a 415 from Spring
     */
    @PostMapping("/json", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    open fun json(@RequestParam("file") file: MultipartFile): ResponseEntity<String> {
        return ResponseEntity.ok("json ok: ${file.size} bytes")
    }

    /**
     * Declared as JSON, but with no `consumes`: a JSON gets a 500 from Spring, and not a 415
     */
    @PostMapping("/noconsumes")
    open fun noConsumes(@RequestParam("file") file: MultipartFile): ResponseEntity<String> {
        return ResponseEntity.ok("noconsumes ok: ${file.size} bytes")
    }

    /**
     * Declared as JSON with no file, so nothing in the schema suggests multipart: only the 415 does
     */
    @PostMapping("/text", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    open fun text(@RequestPart("name") name: String): ResponseEntity<String> {
        return ResponseEntity.ok("text ok: ${name.length}")
    }

    /**
     * Declared as any type: no 415 from Spring, as it does not restrict what it consumes
     */
    @PostMapping("/any")
    open fun any(@RequestParam("file") file: MultipartFile): ResponseEntity<String> {
        return ResponseEntity.ok("any ok: ${file.size} bytes")
    }

    /**
     * Declared as JSON, and the API code itself answers 415 when the file is not a PNG,
     * even if multipart is the right type
     */
    @PostMapping("/image", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    open fun image(@RequestParam("file") file: MultipartFile): ResponseEntity<String> {
        val png = intArrayOf(0x89, 0x50, 0x4E, 0x47)
        val bytes = file.bytes
        if (bytes.size < png.size || png.indices.any { (bytes[it].toInt() and 0xFF) != png[it] }) {
            return ResponseEntity.status(415).body("not a png")
        }
        return ResponseEntity.ok("image ok")
    }
}
