package org.evomaster.core.problem.rest.service

import com.google.inject.Inject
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
         * Other statuses can be returned before the content type is checked, eg 401 by a filter or 405 by routing
         */
        private val PROVING_ACCEPTED = setOf(400, 409, 422, 500)

        fun provesAccepted(status: Int) = status in 200..299 || status in PROVING_ACCEPTED
    }

    @Inject
    private lateinit var randomness: Randomness

    /**
     * Endpoint name to rejected content types
     */
    private val rejected = mutableMapOf<String, MutableSet<String>>()

    /**
     * Endpoint name to content types proven to be accepted
     */
    private val accepted = mutableMapOf<String, MutableSet<String>>()

    fun reportResponse(action: RestCallAction, status: Int) {
        val body = bodyOf(action) ?: return
        val endpoint = action.getName()
        val type = body.selectedContentType()
        if (provesAccepted(status)) {
            accepted.getOrPut(endpoint) { mutableSetOf() }.add(type)
            //it might have been rejected by a 415 from the API code
            rejected[endpoint]?.remove(type)
        } else if (status == 415 && accepted[endpoint]?.contains(type) != true) {
            rejected.getOrPut(endpoint) { mutableSetOf() }.add(type)
        }
    }

    /**
     * Declared types not rejected yet, else any other not rejected option.
     * If all were rejected, there is nothing left to learn, so no restriction.
     */
    fun allowedContentTypes(action: RestCallAction, body: BodyParam): List<String> {
        val banned = rejected[action.getName()] ?: setOf()
        val declared = body.declaredContentTypes.filter { it !in banned }
        if (declared.isNotEmpty()) return declared
        val all = body.contentTypeGene.values
        return all.filter { it !in banned }.ifEmpty { all }
    }

    /**
     * Make sure the action is not going to use a content type that is not allowed
     */
    fun repair(action: RestCallAction) {
        val body = bodyOf(action) ?: return
        val allowed = allowedContentTypes(action, body)
        if (body.selectedContentType() !in allowed) {
            body.selectContentType(randomness.choose(allowed))
        }
    }

    /**
     * Whether [gene] is not a content type gene, or it has other allowed values to mutate to
     */
    fun canMutate(gene: Gene): Boolean {
        val (action, body) = contentTypeOwner(gene) ?: return true
        return allowedContentTypes(action, body).any { it != body.selectedContentType() }
    }

    /**
     * Mutate [gene] to another allowed value, if it is a content type gene
     *
     * @return whether [gene] was handled here
     */
    fun mutate(gene: Gene): Boolean {
        val (action, body) = contentTypeOwner(gene) ?: return false
        val others = allowedContentTypes(action, body).filter { it != body.selectedContentType() }
        if (others.isNotEmpty()) {
            body.selectContentType(randomness.choose(others))
        }
        return true
    }

    private fun bodyOf(action: RestCallAction) = action.parameters.find { it is BodyParam } as BodyParam?

    private fun contentTypeOwner(gene: Gene): Pair<RestCallAction, BodyParam>? {
        val body = gene.parent as? BodyParam ?: return null
        if (body.contentTypeGene !== gene) return null
        val action = body.getFirstParent(RestCallAction::class.java) ?: return null
        return Pair(action, body)
    }
}
