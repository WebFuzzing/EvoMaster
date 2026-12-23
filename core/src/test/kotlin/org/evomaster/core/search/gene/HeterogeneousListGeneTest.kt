package org.evomaster.core.search.gene

import com.google.inject.Injector
import com.google.inject.Module
import com.netflix.governator.guice.LifecycleInjector
import org.evomaster.core.BaseModule
import org.evomaster.core.EMConfig
import org.evomaster.core.search.gene.collection.HeterogeneousListGene
import org.evomaster.core.search.gene.collection.TupleGene
import org.evomaster.core.search.gene.numeric.BigDecimalGene
import org.evomaster.core.search.gene.numeric.IntegerGene
import org.evomaster.core.search.gene.placeholder.CycleObjectGene
import org.evomaster.core.search.gene.placeholder.LimitObjectGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.impact.impactinfocollection.ImpactUtils
import org.evomaster.core.search.impact.impactinfocollection.value.collection.HeterogeneousListGeneImpact
import org.evomaster.core.search.service.AdaptiveParameterControl
import org.evomaster.core.search.service.Randomness
import org.evomaster.core.search.service.mutator.MutationWeightControl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/** Unit tests for [HeterogeneousListGene] and [HeterogeneousListGeneImpact]. */
class HeterogeneousListGeneTest {

    private fun createMutationSupport(): Pair<AdaptiveParameterControl, MutationWeightControl> {
        val injector: Injector = LifecycleInjector.builder()
            .withModules(*arrayOf<Module>(BaseModule(arrayOf("--blackBox", "false"), true)))
            .build().createInjector()
        injector.getInstance(EMConfig::class.java).apply {
            stoppingCriterion = EMConfig.StoppingCriterion.ACTION_EVALUATIONS
            maxEvaluations = 1000
            seed = 2026
            weightBasedMutationRate = true
        }
        return injector.getInstance(AdaptiveParameterControl::class.java) to
            injector.getInstance(MutationWeightControl::class.java)
    }

    @Test
    fun supportsEmptyListsInBothFixedAndMutableModes() {
        val fixedEmpty = HeterogeneousListGene("emptyFixed", emptyList())
        assertTrue(fixedEmpty.isFixed)
        assertTrue(fixedEmpty.elements.isEmpty())
        assertTrue(fixedEmpty.templates.isEmpty())
        assertFalse(fixedEmpty.isMutable())
        assertEquals("[]", fixedEmpty.getValueAsRawString())

        val callerTemplates = mutableListOf<Gene>(StringGene("s"), BigDecimalGene("n"), BooleanGene("b"))
        val mutableEmpty = HeterogeneousListGene(
            name = "emptyMutable",
            elements = emptyList(),
            isFixed = false,
            templates = callerTemplates,
            minSize = 0,
            maxSize = 5
        )
        callerTemplates.clear()

        assertFalse(mutableEmpty.isFixed)
        assertTrue(mutableEmpty.elements.isEmpty())
        assertEquals(3, mutableEmpty.templates.size)
        assertTrue(mutableEmpty.isMutable())
        assertTrue(mutableEmpty.templates.all { it.parent == null })
        assertEquals("[]", mutableEmpty.getValueAsRawString())

        assertThrows(IllegalArgumentException::class.java) {
            HeterogeneousListGene(
                name = "invalidFixed",
                elements = emptyList(),
                isFixed = true,
                templates = listOf(StringGene("s"))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            HeterogeneousListGene(
                name = "invalidMutable",
                elements = emptyList(),
                isFixed = false,
                templates = emptyList()
            )
        }
    }

    @Test
    fun elementsLiveViewUpdatesOnShallowMutateWithMultiTemplatesAndProtectsMinSizePrefix() {
        val rand = Randomness().apply { updateSeed(1986L) }
        val (apc, mwc) = createMutationSupport()
        val seedPlayer = StringGene("timeline_0", "Argentina")
        val seedGoals = IntegerGene("timeline_1", 3)
        val templates = listOf<Gene>(
            StringGene("timeline_s", minLength = 1, maxLength = 8),
            BigDecimalGene("timeline_n"),
            BooleanGene("timeline_b")
        )

        val list = HeterogeneousListGene(
            name = "matchTimeline",
            elements = listOf(seedPlayer, seedGoals),
            isFixed = false,
            templates = templates,
            minSize = 2,
            maxSize = 5
        )
        list.markAllAsInitialized()

        assertEquals(2, list.elements.size)
        assertTrue(templates.all { it.parent == null })

        val seenAppendedTypes = mutableSetOf<Class<out Gene>>()
        repeat(400) {
            list.standardMutation(
                randomness = rand,
                apc = apc,
                mwc = mwc
            )
            assertTrue(list.elements.size in 2..5)
            assertTrue(list.elements[0] === seedPlayer)
            assertTrue(list.elements[1] === seedGoals)
            assertTrue(list.flatView().all { it.initialized })
            assertTrue(templates.all { it.parent == null })
            list.elements.drop(2).forEach { elem ->
                assertTrue(elem is StringGene || elem is BigDecimalGene || elem is BooleanGene)
                seenAppendedTypes.add(elem.javaClass)
            }
        }
        assertEquals(
            setOf(StringGene::class.java, BigDecimalGene::class.java, BooleanGene::class.java),
            seenAppendedTypes
        )
    }

    @Test
    fun filtersPlaceholderTemplatesAndCollapsesOnlyWhenNoValidTemplatesRemain() {
        val rand = Randomness().apply { updateSeed(42L) }
        val (apc, mwc) = createMutationSupport()

        val mixed = HeterogeneousListGene(
            name = "mixed",
            elements = listOf(IntegerGene("mixed_0", 7)),
            isFixed = false,
            templates = listOf(CycleObjectGene("cycle"), LimitObjectGene("limit"), StringGene("s")),
            minSize = 1,
            maxSize = 4
        )
        mixed.markAllAsInitialized()
        assertEquals(1, mixed.minSize)
        assertEquals(4, mixed.maxSize)
        assertEquals(1, mixed.elements.size)
        assertTrue(mixed.isMutable())

        var sawGrowth = false
        repeat(200) {
            mixed.standardMutation(rand, apc, mwc)
            assertTrue(mixed.elements.size in 1..4)
            mixed.elements.drop(1).forEach { elem ->
                assertTrue(elem is StringGene, "Expected StringGene, got ${elem::class.java.simpleName}")
                sawGrowth = true
            }
        }
        assertTrue(sawGrowth)

        val placeholdersOnly = HeterogeneousListGene(
            name = "collapsed",
            elements = listOf(StringGene("collapsed_0", "x")),
            isFixed = false,
            templates = listOf(CycleObjectGene("cycle"), LimitObjectGene("limit")),
            minSize = 1,
            maxSize = 4
        )
        assertEquals(0, placeholdersOnly.minSize)
        assertEquals(0, placeholdersOnly.maxSize)
        assertTrue(placeholdersOnly.elements.isEmpty())
        assertFalse(placeholdersOnly.isMutable())

        val collapsedCopy = placeholdersOnly.copy() as HeterogeneousListGene
        assertEquals(0, collapsedCopy.minSize)
        assertEquals(0, collapsedCopy.maxSize)
        assertTrue(collapsedCopy.elements.isEmpty())
        assertEquals(2, collapsedCopy.templates.size)
    }

    @Test
    fun copyContentDeepCopiesElementsAndTemplates() {
        val original = HeterogeneousListGene(
            name = "items",
            elements = listOf(StringGene("items_0", "initial"), BooleanGene("items_1", true)),
            isFixed = false,
            templates = listOf(StringGene("items_s"), BigDecimalGene("items_n"), BooleanGene("items_b")),
            minSize = 1,
            maxSize = 6
        )
        val copied = original.copy() as HeterogeneousListGene

        assertEquals(original.elements.size, copied.elements.size)
        assertEquals(original.templates.size, copied.templates.size)
        for (i in original.elements.indices) {
            assertNotSame(original.elements[i], copied.elements[i])
        }
        for (i in original.templates.indices) {
            assertNotSame(original.templates[i], copied.templates[i])
            assertNull(copied.templates[i].parent)
        }

        (copied.elements[0] as StringGene).value = "mutated"
        assertEquals("initial", (original.elements[0] as StringGene).value)
    }

    @Test
    fun unsafeCopyValueFromChecksTemplateListCompatibilityAndSizeBounds() {
        val fixedTarget = HeterogeneousListGene(
            "fixed",
            listOf(StringGene("a", "old"), BooleanGene("b", false))
        )
        val fixedSource = HeterogeneousListGene(
            "fixed",
            listOf(StringGene("a", "new"), BooleanGene("b", true))
        )
        val fixedWrongType = HeterogeneousListGene(
            "fixed",
            listOf(BooleanGene("a", true), StringGene("b", "x"))
        )
        assertTrue(fixedTarget.unsafeCopyValueFrom(fixedSource))
        assertEquals("new", (fixedTarget.elements[0] as StringGene).value)
        assertTrue((fixedTarget.elements[1] as BooleanGene).value)
        assertFalse(fixedTarget.unsafeCopyValueFrom(fixedWrongType))

        val target = HeterogeneousListGene(
            name = "tags",
            elements = listOf(StringGene("tags_0", "seed")),
            isFixed = false,
            templates = listOf(StringGene("tags_s"), BigDecimalGene("tags_n"), BooleanGene("tags_b")),
            minSize = 1,
            maxSize = 3
        )
        target.markAllAsInitialized()

        val compatibleSource = HeterogeneousListGene(
            name = "tags",
            elements = listOf(StringGene("tags_0", "one"), BigDecimalGene("tags_1", BigDecimal("42"))),
            isFixed = false,
            templates = listOf(StringGene("tags_s"), BigDecimalGene("tags_n"), BooleanGene("tags_b")),
            minSize = 0,
            maxSize = 5
        )
        assertTrue(target.unsafeCopyValueFrom(compatibleSource))
        assertEquals(2, target.elements.size)
        assertEquals("one", (target.elements[0] as StringGene).value)
        assertEquals(BigDecimal("42"), (target.elements[1] as BigDecimalGene).value)
        assertTrue(target.flatView().all { it.initialized })
        assertNotSame(compatibleSource.elements[0], target.elements[0])

        val fewerTemplates = HeterogeneousListGene(
            name = "tags",
            elements = listOf(StringGene("tags_0", "x")),
            isFixed = false,
            templates = listOf(StringGene("tags_s"), BigDecimalGene("tags_n")),
            minSize = 0,
            maxSize = 5
        )
        assertFalse(target.unsafeCopyValueFrom(fewerTemplates))

        val mismatchedTemplateType = HeterogeneousListGene(
            name = "tags",
            elements = listOf(StringGene("tags_0", "x")),
            isFixed = false,
            templates = listOf(StringGene("tags_s"), BooleanGene("tags_n"), BooleanGene("tags_b")),
            minSize = 0,
            maxSize = 5
        )
        assertFalse(target.unsafeCopyValueFrom(mismatchedTemplateType))

        val tooSmallSource = HeterogeneousListGene(
            name = "tags",
            elements = emptyList(),
            isFixed = false,
            templates = listOf(StringGene("tags_s"), BigDecimalGene("tags_n"), BooleanGene("tags_b")),
            minSize = 0,
            maxSize = 5
        )
        assertFalse(target.unsafeCopyValueFrom(tooSmallSource))

        val tooLargeSource = HeterogeneousListGene(
            name = "tags",
            elements = listOf(
                StringGene("tags_0", "1"),
                StringGene("tags_1", "2"),
                StringGene("tags_2", "3"),
                StringGene("tags_3", "4")
            ),
            isFixed = false,
            templates = listOf(StringGene("tags_s"), BigDecimalGene("tags_n"), BooleanGene("tags_b")),
            minSize = 0,
            maxSize = 5
        )
        assertFalse(target.unsafeCopyValueFrom(tooLargeSource))

        assertFalse(target.unsafeCopyValueFrom(fixedSource))
    }

    @Test
    fun rejectsSubclassInstancesAndValidatesImpactType() {
        val hetList = HeterogeneousListGene(
            "stats",
            listOf(StringGene("stats_0", "Messi"), BigDecimalGene("stats_1", BigDecimal("10")))
        )
        val tupleSubclass = TupleGene(
            "stats",
            listOf(StringGene("stats_0", "Messi"), BigDecimalGene("stats_1", BigDecimal("10")))
        )

        assertFalse(hetList.containsSameValueAs(tupleSubclass))
        assertFalse(hetList.unsafeCopyValueFrom(tupleSubclass))

        val hetOtherTypes = HeterogeneousListGene(
            "stats",
            listOf(BigDecimalGene("stats_0", BigDecimal("10")), StringGene("stats_1", "Messi"))
        )
        assertFalse(hetList.containsSameValueAs(hetOtherTypes))

        val listImpact = ImpactUtils.createGeneImpact(hetList, hetList.name)
        assertTrue(listImpact is HeterogeneousListGeneImpact)
        assertTrue(listImpact.validate(hetList))
        assertFalse(listImpact.validate(tupleSubclass))
    }
}
