package org.evomaster.core.problem.rest.builder

import io.swagger.parser.OpenAPIParser
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.param.BodyParam
import org.evomaster.core.problem.rest.schema.RestSchema
import org.evomaster.core.problem.rest.schema.SchemaLocation
import org.evomaster.core.problem.rest.schema.SchemaOpenAPI
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_FORM
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_JSON
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_MULTIPART
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_TEXT_PLAIN
import org.evomaster.core.search.action.Action
import org.evomaster.core.search.gene.ObjectGene
import org.evomaster.core.search.gene.collection.EnumGene
import org.evomaster.core.search.gene.string.StringGene
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/**
 * File uploads whose schema does not declare multipart/form-data
 */
class UndeclaredMultipartBuilderTest {

    private val schemaText = """
        openapi: 3.0.0
        info:
          title: undeclared multipart
          version: "1.0"
        paths:
          /api/any:
            post:
              requestBody:
                content:
                  "*/*":
                    schema:
                      type: object
                      properties:
                        file:
                          type: string
                          format: binary
              responses:
                "200":
                  description: ok
          /api/json:
            post:
              requestBody:
                content:
                  application/json:
                    schema:
                      ${'$'}ref: '#/components/schemas/Upload'
              responses:
                "200":
                  description: ok
          /api/plain:
            post:
              requestBody:
                content:
                  application/json:
                    schema:
                      type: object
                      properties:
                        name:
                          type: string
              responses:
                "200":
                  description: ok
          /api/text:
            post:
              requestBody:
                content:
                  text/plain:
                    schema:
                      type: string
              responses:
                "200":
                  description: ok
        components:
          schemas:
            Upload:
              type: object
              properties:
                file:
                  type: string
                  format: binary
        """.trimIndent()

    private fun buildBody(path: String, flag: Boolean = true): BodyParam {
        val swagger = OpenAPIParser().readContents(schemaText, null, null).openAPI
        val actions: MutableMap<String, Action> = mutableMapOf()
        RestActionBuilderV3.addActionsFromSwagger(
            RestSchema(SchemaOpenAPI("", swagger, SchemaLocation.MEMORY)),
            actions,
            options = RestActionBuilderV3.Options(
                enableConstraintHandling = false,
                enableMultipartFormDataSupport = flag
            )
        )
        val action = actions["POST:$path"]
        assertTrue(action is RestCallAction, "action not built: ${actions.keys}")
        return (action as RestCallAction).parameters.filterIsInstance<BodyParam>().first()
    }

    private fun fileGene(body: BodyParam) =
        body.primaryGene().getWrappedGene(ObjectGene::class.java)!!.fixedFields.first { it.name == "file" }.getLeafGene()

    @Test
    fun testAnyTypeObjectIsJsonOrMultipart() {
        val body = buildBody("/api/any")

        assertEquals(listOf(CONTENT_TYPE_JSON, CONTENT_TYPE_MULTIPART), body.contentTypeGene.values)
        assertTrue(body.notSupportedContentTypes.isEmpty(), "${body.notSupportedContentTypes}")
        assertTrue(body.parts["file"]!!.isFile)
        assertTrue(fileGene(body) is EnumGene<*>, "file part should get minimal files")
    }

    @Test
    fun testJsonWithBinaryIsJsonOrMultipart() {
        val body = buildBody("/api/json")

        //no need of a 415 to try multipart
        assertEquals(listOf(CONTENT_TYPE_JSON, CONTENT_TYPE_MULTIPART), body.contentTypeGene.values)
        //from the $ref
        assertTrue(body.parts["file"]!!.isFile)
        assertTrue(fileGene(body) is EnumGene<*>, "file part should get minimal files")
        //no extra types in copies
        assertEquals(body.contentTypeGene.values, (body.copy() as BodyParam).contentTypeGene.values)
    }

    @Test
    fun testJsonWithoutBinaryHasMultipartOnlyAsFallback() {
        val body = buildBody("/api/plain")

        assertEquals(listOf(CONTENT_TYPE_JSON), body.contentTypeGene.values)
        assertEquals(
            listOf(CONTENT_TYPE_JSON, CONTENT_TYPE_FORM, CONTENT_TYPE_MULTIPART),
            body.possibleFallbackContentTypes()
        )
        assertFalse(body.parts["name"]!!.isFile)
        val name = body.primaryGene().getWrappedGene(ObjectGene::class.java)!!.fixedFields.first { it.name == "name" }
        assertTrue(name.getLeafGene() is StringGene)
    }

    @Test
    fun testNotObjectOnlyJsonAsFallback() {
        val body = buildBody("/api/text")

        assertEquals(listOf(CONTENT_TYPE_TEXT_PLAIN), body.contentTypeGene.values)
        assertEquals(listOf(CONTENT_TYPE_JSON), body.possibleFallbackContentTypes())
        assertTrue(body.parts.isEmpty())
    }

    @Test
    fun testFlagOffNoMultipart() {
        val body = buildBody("/api/json", flag = false)

        assertTrue(body.parts.isEmpty())
        assertEquals(listOf(CONTENT_TYPE_JSON), body.contentTypeGene.values)
        assertEquals(listOf(CONTENT_TYPE_JSON, CONTENT_TYPE_FORM), body.possibleFallbackContentTypes())
        assertTrue(fileGene(body) is StringGene)
    }
}
