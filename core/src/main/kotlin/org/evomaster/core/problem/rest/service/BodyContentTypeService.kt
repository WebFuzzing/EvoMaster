package org.evomaster.core.problem.rest.service

import com.google.inject.Inject
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.param.BodyParam
import org.evomaster.core.search.gene.Gene
import org.evomaster.core.search.service.Randomness

/**
 * Keeps track of the body content types that got a 415 on each endpoint, so that they are not used again there.
 * Schemas can declare a wrong type (eg JSON for a file upload), or a vague one (eg any type).
 */
class BodyContentTypeService {

    @Inject
    private lateinit var randomness: Randomness

    /**
     * Endpoint name to rejected content types
     */
    private val rejected = mutableMapOf<String, MutableSet<String>>()

    fun reportUnsupported(action: RestCallAction) {
        val body = bodyOf(action) ?: return
        rejected.getOrPut(action.getName()) { mutableSetOf() }.add(body.selectedContentType())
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
