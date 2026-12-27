package com.foo.rest.examples.spring.openapi.v3.explicitforeignkey

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration

@SpringBootApplication(exclude = [SecurityAutoConfiguration::class])
open class ExplicitForeignKeyApplication
