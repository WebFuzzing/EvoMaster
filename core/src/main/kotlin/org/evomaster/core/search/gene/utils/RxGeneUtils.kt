package org.evomaster.core.search.gene.utils

import org.evomaster.core.search.gene.Gene
import org.evomaster.core.search.gene.regex.AssertionRxGene
import org.evomaster.core.search.gene.regex.DisjunctionListRxGene
import org.evomaster.core.search.gene.regex.DisjunctionRxGene
import org.evomaster.core.search.gene.regex.QuantifierRxGene
import org.evomaster.core.search.gene.regex.RxTerm

object RxGeneUtils {

    /**
     * Like [Gene.flatView], but also includes the genes under the template of each [QuantifierRxGene],
     * which is not among the quantifier's children (so a quantifier with no atoms looks empty).
     * Only regex genes are handled (hence the [RxTerm] bound), templates of other kinds of genes are not included.
     *
     * The atoms of a quantifier are copies of its template, so what is in the template can appear more than once.
     * @see Gene.flatView
     */
    fun <T> flatViewWithQuantifierTemplates(gene: T): List<Gene> where T : Gene, T : RxTerm =
        expand(gene)

    /**
     * Whether [gene] can only match at the start of the input, because it has an assertion that
     * requires nothing before it ([AssertionRxGene.requiresEmptyBefore]), in all of its alternatives.
     */
    fun isStartAnchored(gene: Gene): Boolean = isAnchored(gene, atStart = true)

    /**
     * Whether [gene] can only match at the end of the input, because it has an assertion that
     * requires nothing after it ([AssertionRxGene.requiresEmptyAfter]), in all of its alternatives.
     * @see isStartAnchored
     */
    fun isEndAnchored(gene: Gene): Boolean = isAnchored(gene, atStart = false)

    private fun isAnchored(gene: Gene, atStart: Boolean): Boolean = when (gene) {
        is DisjunctionRxGene -> gene.terms.any { isAnchored(it, atStart) }
        // all alternatives must be anchored to consider a disjList anchored, for example (^|.*) is not
        is DisjunctionListRxGene -> gene.disjunctions.all { isAnchored(it, atStart) }
        is AssertionRxGene -> if (atStart) gene.requiresEmptyBefore else gene.requiresEmptyAfter
        else -> false
    }

    /**
     * The numbers of the capture groups that are in [gene], or that are [gene] itself, including the ones inside the
     * templates of quantifiers (see [flatViewWithQuantifierTemplates]). Empty if there are none.
     */
    fun <T> captureGroupIndexesIn(gene: T): Set<Int> where T : Gene, T : RxTerm =
        flatViewWithQuantifierTemplates(gene)
            .mapNotNull { (it as? DisjunctionListRxGene)?.captureGroupIndex }
            .toSet()

    private fun expand(gene: Gene): List<Gene> =
        gene.flatView().flatMap { g ->
            if (g is QuantifierRxGene) listOf(g) + expand(g.template) else listOf(g)
        }
}
