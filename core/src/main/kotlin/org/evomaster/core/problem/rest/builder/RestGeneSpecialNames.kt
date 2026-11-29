package org.evomaster.core.problem.rest.builder

enum class RestGeneSpecialNames {
    /**
     * Name given to enum genes representing data examples coming from OpenAPI schema
     */
    SCHEMA_EXAMPLES,

    /**
     * Name representing a "default" entry value, as declared in OpenAPI schema
     */
    DEFAULT,
    /**
     * Name given to enum genes with the minimal valid files of a multipart file part
     */
    MINIMAL_FILES,
    CONTENT_TYPE
}