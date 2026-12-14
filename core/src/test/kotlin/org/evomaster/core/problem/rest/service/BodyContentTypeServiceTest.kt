package org.evomaster.core.problem.rest.service

import com.google.inject.AbstractModule
import com.google.inject.Guice
import org.evomaster.core.EMConfig
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.data.RestPath
import org.evomaster.core.problem.rest.param.BodyParam
import org.evomaster.core.problem.rest.param.PartMeta
import org.evomaster.core.search.gene.ObjectGene
import org.evomaster.core.search.gene.collection.EnumGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.service.Randomness
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class BodyContentTypeServiceTest {

    private val json = "application/json"
    private val form = "application/x-www-form-urlencoded"
    private val multipart = "multipart/form-data"

    private lateinit var service: BodyContentTypeService

    @BeforeEach
    fun init() {
        val injector = Guice.createInjector(object : AbstractModule() {
            override fun configure() {
                bind(EMConfig::class.java).toInstance(EMConfig())
                bind(Randomness::class.java).asEagerSingleton()
                bind(BodyContentTypeService::class.java).asEagerSingleton()
            }
        })
        service = injector.getInstance(BodyContentTypeService::class.java)
    }

    private fun post(declared: String, isFile: Boolean = false): RestCallAction {
        val gene = ObjectGene("body", listOf(StringGene("data")))
        val body = BodyParam(
            gene,
            EnumGene("contentType", listOf(declared)),
            parts = mapOf("data" to PartMeta(isFile = isFile)),
            withFallbackContentTypes = true
        )
        return RestCallAction("POST:/data", HttpVerb.POST, RestPath("/data"), mutableListOf(body))
    }

    private fun body(action: RestCallAction) = action.parameters.first { it is BodyParam } as BodyParam

    @Test
    fun testOnlyDeclaredWhenNo415() {
        val action = post(json)
        val body = body(action)

        assertEquals(listOf(json, form, multipart).sorted(), body.contentTypeGene.values)
        assertEquals(listOf(json), service.allowedContentTypes(action, body))
        assertFalse(service.canMutate(body.contentTypeGene))

        body.selectContentType(multipart)
        service.repair(action)
        assertEquals(json, body.selectedContentType())
    }

    @Test
    fun testFallbacksWhenDeclaredGet415() {
        val action = post(json)
        val body = body(action)
        body.selectContentType(json)

        service.reportResponse(action, 415)

        assertEquals(setOf(form, multipart), service.allowedContentTypes(action, body).toSet())
        assertTrue(service.canMutate(body.contentTypeGene))
        service.repair(action)
        assertNotEquals(json, body.selectedContentType())
    }

    @Test
    fun testAnyTypeObjectIsJsonOrMultipart() {
        val action = post("*/*")
        val body = body(action)

        assertEquals(setOf(json, multipart), body.declaredContentTypes.toSet())

        body.selectContentType(json)
        service.reportResponse(action, 415)

        assertEquals(listOf(multipart), service.allowedContentTypes(action, body))
        //a single value left, so nothing to mutate to once selected
        service.repair(action)
        assertEquals(multipart, body.selectedContentType())
        assertFalse(service.canMutate(body.contentTypeGene))
        assertTrue(service.mutate(body.contentTypeGene))
        assertEquals(multipart, body.selectedContentType())
    }

    @Test
    fun testJsonWithFileTriesMultipartEvenWithout415() {
        val action = post(json, isFile = true)
        val body = body(action)
        body.selectContentType(json)

        //eg, Spring when a JSON is sent to an upload with no `consumes`
        service.reportResponse(action, 500)

        assertEquals(setOf(json, multipart), service.allowedContentTypes(action, body).toSet())
        assertTrue(service.mutate(body.contentTypeGene))
        assertEquals(multipart, body.selectedContentType())
    }

    @Test
    fun testNoRestrictionWhenAllRejected() {
        val action = post(json)
        val body = body(action)

        body.contentTypeGene.values.forEach {
            body.selectContentType(it)
            service.reportResponse(action, 415)
        }

        assertEquals(body.contentTypeGene.values, service.allowedContentTypes(action, body))
    }

    @Test
    fun testCopyKeepsDeclared() {
        val action = post(json)
        val copy = action.copy() as RestCallAction

        assertEquals(listOf(json), body(copy).declaredContentTypes)
        assertEquals(body(action).contentTypeGene.values, body(copy).contentTypeGene.values)

        body(action).selectContentType(json)
        service.reportResponse(action, 415)
        //same endpoint, so the copy is restricted as well
        assertFalse(service.allowedContentTypes(copy, body(copy)).contains(json))
    }

    @Test
    fun testProvenTypeNotRejectedBy415FromApiCode() {
        val action = post(json)
        val body = body(action)
        body.selectContentType(json)

        //eg, a 422 on invalid data proves JSON was read by the endpoint
        service.reportResponse(action, 422)
        service.reportResponse(action, 415)

        assertEquals(listOf(json), service.allowedContentTypes(action, body))
    }

    @Test
    fun testRejectionLiftedOnceProven() {
        val action = post(json)
        val body = body(action)
        body.selectContentType(json)

        //eg, first call sent data the API code rejects with a 415
        service.reportResponse(action, 415)
        assertFalse(service.allowedContentTypes(action, body).contains(json))

        service.reportResponse(action, 200)
        assertEquals(listOf(json), service.allowedContentTypes(action, body))
    }

    @Test
    fun testStatusesBeforeContentTypeCheckProveNothing() {
        val action = post(json)
        val body = body(action)
        body.selectContentType(json)

        listOf(401, 403, 404, 405, 429).forEach { service.reportResponse(action, it) }
        service.reportResponse(action, 415)

        assertFalse(service.allowedContentTypes(action, body).contains(json))
    }

    @Test
    fun testNotContentTypeGene() {
        val action = post(json)
        val other = body(action).primaryGene()
        assertTrue(service.canMutate(other))
        assertFalse(service.mutate(other))
    }
}
