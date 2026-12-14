package org.evomaster.core.problem.rest.service

import com.google.inject.Inject
import org.evomaster.core.problem.rest.StatusGroup
import org.evomaster.core.problem.rest.data.Endpoint
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.param.BodyParam
import org.evomaster.core.search.gene.Gene
import org.evomaster.core.search.service.Randomness

/**
 * Keeps track of the body content types that got a 415 on each endpoint, so that they are not used again there.
 * Schemas can declare a wrong type (eg JSON for a file upload), or a vague one (eg any type).
 *
 * A 415 can also come from the API code on a supported type, eg an upload with a file of the wrong kind.
 * So, a type that got a response proving it was read by the endpoint is never rejected.
 */
class BodyContentTypeService {

    companion object {
        /**
         * Besides 2xx. Other statuses can be returned before the content type is checked, eg 401 by a filter or 405 by routing
         */
        private val PROVING_ACCEPTED = setOf(400, 409, 422, 500)
    }

    @Inject
    private lateinit var randomness: Randomness

    private val rejected = mutableMapOf<Endpoint, MutableSet<String>>()

    /**
     * Types proven to be accepted
     */
    private val accepted = mutableMapOf<Endpoint, MutableSet<String>>()

    fun reportResponse(action: RestCallAction, status: Int) {
        val type = bodyOf(action)?.contentType() ?: return
        val endpoint = action.endpoint
        if (StatusGroup.G_2xx.isInGroup(status) || status in PROVING_ACCEPTED) {
            accepted.getOrPut(endpoint) { mutableSetOf() }.add(type)
            //it might have been rejected by a 415 from the API code
            rejected[endpoint]?.remove(type)
        } else if (status == 415 && accepted[endpoint]?.contains(type) != true) {
            rejected.getOrPut(endpoint) { mutableSetOf() }.add(type)
        }
    }

    /**
     * Make sure the action does not use a rejected content type.
     * Fallback types are only used once all the options in the schema are rejected.
     * If those are rejected as well, there is nothing left to learn, so no restriction.
     */
    fun repair(action: RestCallAction) {
        val body = bodyOf(action) ?: return
        val options = notRejected(action, body.contentTypeGene.values)
        val fallbacks = if (options.isEmpty()) notRejected(action, body.possibleFallbackContentTypes()) else listOf()

        if (body.fallbackContentType !in fallbacks) {
            body.fallbackContentType = if (fallbacks.isEmpty()) null else randomness.choose(fallbacks)
        }
        if (options.isNotEmpty() && body.contentTypeGene.getValueAsRawString() !in options) {
            body.contentTypeGene.index = body.contentTypeGene.values.indexOf(randomness.choose(options))
        }
    }

    /**
     * False only for the gene of a content type with no other option left to mutate to
     */
    fun canMutate(gene: Gene): Boolean {
        val body = gene.parent as? BodyParam ?: return true
        if (body.contentTypeGene !== gene) return true
        val action = body.getFirstParent(RestCallAction::class.java) ?: return true
        return notRejected(action, body.contentTypeGene.values).any { it != gene.getValueAsRawString() }
    }

    private fun notRejected(action: RestCallAction, types: List<String>): List<String> {
        val banned = rejected[action.endpoint] ?: return types
        return types.filter { it.trim() !in banned }
    }

    private fun bodyOf(action: RestCallAction) = action.parameters.find { it is BodyParam } as BodyParam?
}
