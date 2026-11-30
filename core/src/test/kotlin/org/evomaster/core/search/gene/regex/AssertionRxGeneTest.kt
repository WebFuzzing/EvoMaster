package org.evomaster.core.search.gene.regex

import org.evomaster.core.parser.RegexHandler
import org.evomaster.core.search.service.Randomness
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.regex.Pattern

class AssertionRxGeneTest {
    @Test
    fun testZAssertionRepairLeavesNothingAfterTheTerminator() {
        val regex = """(?s)^(\Z.*).*(.*.*)(a|b|)"""
        val matcher = Pattern.compile(regex).matcher("")
        val gene = RegexHandler.createGeneForJVM(regex)
        val randomness = Randomness().apply { updateSeed(42) }

        repeat(1000) {
            gene.disjunctions.randomize(randomness, false)
            if (gene.disjunctions.attemptAssertionRepair(randomness).success) {
                val value = gene.getValueAsRawString()
                assertTrue(
                    matcher.reset(value).find(),
                    "Repaired into a value that does not match: ${value.map { it.code }}"
                )
            }
        }
    }
}
