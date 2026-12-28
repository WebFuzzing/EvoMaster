package org.evomaster.core.problem.rest.service

import com.google.inject.AbstractModule
import com.google.inject.Guice
import org.evomaster.core.EMConfig
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.data.RestPath
import org.evomaster.core.problem.rest.param.BodyParam
import org.evomaster.core.problem.rest.param.PartMeta
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_FORM
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_JSON
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_MULTIPART
import org.evomaster.core.search.gene.ObjectGene
import org.evomaster.core.search.gene.collection.EnumGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.service.Randomness
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class BodyContentTypeServiceTest {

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

    private fun post(vararg declared: String = arrayOf(CONTENT_TYPE_JSON)): RestCallAction {
        val body = BodyParam(
            ObjectGene("body", listOf(StringGene("data"))),
            EnumGene("contentType", declared.toList()),
            parts = mapOf("data" to PartMeta(isFile = false))
        )
        return RestCallAction("POST:/data", HttpVerb.POST, RestPath("/data"), mutableListOf(body))
    }

    private fun body(action: RestCallAction) = action.parameters.first { it is BodyParam } as BodyParam

    @Test
    fun testNothingChangesWithout415() {
        //default must be the declared one, as it is what is used when seeding tests
        val action = post(CONTENT_TYPE_FORM)
        service.repair(action)

        assertEquals(CONTENT_TYPE_FORM, body(action).contentType())
        assertFalse(service.canMutate(body(action).contentTypeGene))
    }

    @Test
    fun testFallbacksOneByOneUntilNoneLeft() {
        val action = post()
        val used = mutableSetOf<String>()

        repeat(3) {
            used.add(body(action).contentType())
            service.reportResponse(action, 415)
            service.repair(action)
        }

        assertEquals(setOf(CONTENT_TYPE_JSON, CONTENT_TYPE_FORM, CONTENT_TYPE_MULTIPART), used)
        //all rejected, so back to the declared one
        assertEquals(CONTENT_TYPE_JSON, body(action).contentType())
    }

    @Test
    fun testOtherDeclaredBeforeFallbacks() {
        val action = post("*/*")
        val body = body(action)
        assertTrue(service.canMutate(body.contentTypeGene))

        service.reportResponse(action, 415)
        service.repair(action)

        assertEquals(CONTENT_TYPE_MULTIPART, body.contentType())
        assertNull(body.fallbackContentType)
        assertFalse(service.canMutate(body.contentTypeGene))
    }

    @Test
    fun testSharedByActionsOnSameEndpoint() {
        val action = post()
        val copyBefore = action.copy() as RestCallAction
        service.reportResponse(action, 415)

        service.repair(copyBefore)
        assertNotEquals(CONTENT_TYPE_JSON, body(copyBefore).contentType())

        val copyAfter = copyBefore.copy() as RestCallAction
        assertEquals(body(copyBefore).contentType(), body(copyAfter).contentType())
    }

    @Test
    fun testProvenTypeNotRejectedBy415FromApiCode() {
        val action = post()

        //eg, a 422 on invalid data proves JSON was read by the endpoint
        service.reportResponse(action, 422)
        service.reportResponse(action, 415)
        service.repair(action)

        assertEquals(CONTENT_TYPE_JSON, body(action).contentType())
    }

    @Test
    fun testRejectionLiftedOnceProven() {
        val action = post()
        val other = action.copy() as RestCallAction

        //eg, first call sent data the API code rejects with a 415
        service.reportResponse(action, 415)
        service.repair(other)
        assertNotNull(body(other).fallbackContentType)

        service.reportResponse(action, 200)
        service.repair(other)
        assertEquals(CONTENT_TYPE_JSON, body(other).contentType())
    }

    @Test
    fun testStatusesBeforeContentTypeCheckProveNothing() {
        val action = post()

        listOf(401, 403, 404, 405, 429).forEach { service.reportResponse(action, it) }
        service.reportResponse(action, 415)
        service.repair(action)

        assertNotEquals(CONTENT_TYPE_JSON, body(action).contentType())
    }

    @Test
    fun testOtherGenesCanMutate() {
        val action = post()
        service.reportResponse(action, 415)
        assertTrue(service.canMutate(body(action).primaryGene()))
    }
}
