package org.evomaster.core.search.gene.regex

import org.evomaster.core.search.service.Randomness
import org.evomaster.core.utils.MultiCharacterRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SurroundingTextRxGeneTest {

    private val randomness = Randomness().apply { updateSeed(42) }

    private fun initialized() = SurroundingTextRxGene("text").apply { doInitialize(randomness) }

    private fun anyValueOfLength(length: Int): String {
        val anyCharMCR = MultiCharacterRange(true, "") // can sample any char
        val sb = StringBuilder()
        repeat(length){
            sb.append(anyCharMCR.sample(randomness))
        }
        return sb.toString()
    }

    @Test
    fun testAnyValueCanBeForcedOnIt() {
        val gene = initialized()

        repeat(100){
            val anyValue = anyValueOfLength(randomness.nextInt(1, 5))
            assertEquals(anyValue.length, gene.absorbableCount(anyValue))
            assertEquals(anyValue.length, gene.tryForce(anyValue))
            assertEquals(anyValue, gene.getValueAsRawString())
            gene.randomize(randomness, true)
            assertEquals(anyValue.length, gene.absorbableSuffixCount(anyValue))
            assertEquals(anyValue.length, gene.tryForceSuffix(anyValue))
            assertEquals(anyValue, gene.getValueAsRawString())
        }

        assertTrue(gene.canBeZeroWidth)
        gene.forceZeroWidth()
        assertEquals("", gene.getValueAsRawString())
    }

    @Test
    fun testCopyKeepsTheValue() {
        val gene = initialized()
        gene.tryForce("abc")

        val copy = gene.copy()
        assertEquals("abc", copy.getValueAsRawString())
        assertTrue(gene.containsSameValueAs(copy))
    }

    @Test
    fun testSampledTextIsMadeOfWordCharacters() {
        val gene = initialized()
        val values = mutableSetOf<String>()
        repeat(1000) {
            gene.randomize(randomness, false)
            val value = gene.getValueAsRawString()
            assertTrue(Regex("\\w*").matches(value))
            values.add(value)
        }
        assertTrue(values.any { it.isNotEmpty() })
        assertTrue(values.size > 1)
    }

    @Test
    fun testForcingANewValueChangesIt() {
        val gene = initialized()
        repeat(1000) {
            val before = gene.getValueAsRawString()
            gene.randomize(randomness, true)
            assertNotEquals(before, gene.getValueAsRawString())
        }
    }
}
