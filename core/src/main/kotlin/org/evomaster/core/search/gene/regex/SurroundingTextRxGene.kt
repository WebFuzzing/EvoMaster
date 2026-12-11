package org.evomaster.core.search.gene.regex

import org.evomaster.core.output.OutputFormat
import org.evomaster.core.search.gene.Gene
import org.evomaster.core.search.gene.root.SimpleGene
import org.evomaster.core.search.gene.utils.GeneUtils
import org.evomaster.core.search.service.Randomness

/**
 * Surrounding text for a regex, represents regex prefix/postfix that is valid when the regex is not anchored.
 *
 * Similar to `\w*` for randomize and can absorb any value during assertion repairs.
 */
class SurroundingTextRxGene(name: String) : RxAtom, SimpleGene(name) {
    companion object {
        val basicChars = CharacterClassEscapeRxGene.wordMultiCharRange

        /**
         * Max length for randomize, repairs may be longer than this.
         */
        private const val MAX_RANDOM_LENGTH = 3
    }

    var value = ""

    override val canBeZeroWidth: Boolean = true

    @Deprecated("Rather use setFromStringValue once fully implemented")
    override fun setValueWithRawString(value: String) {
        this.value = value
    }

    override fun checkForLocallyValidIgnoringChildren(): Boolean = true

    override fun copyContent(): Gene {
        val copy = SurroundingTextRxGene(name)
        copy.value = value
        return copy
    }

    override fun randomize(
        randomness: Randomness,
        tryToForceNewValue: Boolean
    ) {
        val previous = value
        do {
            val newLength = randomness.nextInt(0, MAX_RANDOM_LENGTH)
            val sb = StringBuilder()
            repeat(newLength){
                sb.append(basicChars.sample(randomness))
            }
            value = sb.toString()
        } while (tryToForceNewValue && value == previous)
    }

    // immutable for now as it would cause issues with assertions while there is no mutation repair for regex genes
    override fun isMutable(): Boolean = false

    override fun getValueAsPrintableString(
        previousGenes: List<Gene>,
        mode: GeneUtils.EscapeMode?,
        targetFormat: OutputFormat?,
        extraCheck: Boolean
    ): String = value

    override fun containsSameValueAs(other: Gene): Boolean {
        if (other !is SurroundingTextRxGene) {
            return false
        }
        return value == other.value
    }

    override fun unsafeCopyValueFrom(other: Gene): Boolean {
        if (other !is SurroundingTextRxGene) {
            return false
        }
        this.value = other.value
        return true
    }

    override fun absorbableCount(value: String): Int = value.length

    override fun tryForce(value: String): Int {
        this.value = value
        return value.length
    }

    override fun forceZeroWidth() {
        value = ""
    }

    override fun absorbableSuffixCount(value: String): Int = value.length

    override fun tryForceSuffix(value: String): Int {
        this.value = value
        return value.length
    }
}