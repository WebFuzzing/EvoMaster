package org.evomaster.core.search.gene.utils

import org.evomaster.core.search.gene.datetime.FormatForDatesAndTimes
import org.evomaster.core.search.gene.datetime.TimeNumOffsetGene
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GeneBuilderUtilsTest {

    @Test
    fun buildsRfc3339DateTimePreservingUtcAndNumericOffsets() {
        val utc = GeneBuilderUtils.buildRfc3339DateTimeGeneOrNull("ts", "2026-11-16T19:52:39.906338400Z")
        assertNotNull(utc)
        assertEquals("2026-11-16T19:52:39.906Z", utc!!.getValueAsRawString())
        assertTrue(utc.isLocallyValid())
        assertTrue(utc.time.offset.type.getViewOfChildren().any { it is TimeNumOffsetGene })

        val plusOffset = GeneBuilderUtils.buildRfc3339DateTimeGeneOrNull("ts", "2026-06-11T21:00:00+02:00")
        assertNotNull(plusOffset)
        assertEquals("2026-06-11T21:00:00+02:00", plusOffset!!.getValueAsRawString())
        assertTrue(plusOffset.isLocallyValid())

        val minusOffset = GeneBuilderUtils.buildRfc3339DateTimeGeneOrNull("ts", "2026-06-11T21:00:00.125-05:30")
        assertNotNull(minusOffset)
        assertEquals("2026-06-11T21:00:00.125-05:30", minusOffset!!.getValueAsRawString())
        assertTrue(minusOffset.isLocallyValid())
    }

    @Test
    fun returnsNullForUnrepresentableOrOutOfRangeTemporalAndUuidSeeds() {
        assertNull(GeneBuilderUtils.buildRfc3339DateTimeGeneOrNull("ts", "99999-01-01T00:00:00Z"))
        assertNull(GeneBuilderUtils.buildRfc3339DateTimeGeneOrNull("ts", "2026-06-11T21:00:00+02:00[Europe/Paris]"))
        assertNull(GeneBuilderUtils.buildRfc3339DateTimeGeneOrNull("ts", "not-a-timestamp"))

        assertNull(GeneBuilderUtils.buildIsoLocalDateTimeGeneOrNull("ldt", "2026-06-11T19:00:00.123"))
        assertNull(GeneBuilderUtils.buildIsoLocalDateTimeGeneOrNull("ldt", "99999-01-01T00:00:00"))
        assertNull(GeneBuilderUtils.buildIsoLocalDateTimeGeneOrNull("ldt", "not-a-date-time"))

        assertNull(GeneBuilderUtils.buildDateGeneOrNull("d", "99999-01-01"))
        assertNull(GeneBuilderUtils.buildDateGeneOrNull("d", "not-a-date"))

        assertNull(GeneBuilderUtils.buildTimeGeneOrNull("t", "19:00:00.123", FormatForDatesAndTimes.ISO_LOCAL))
        assertNull(GeneBuilderUtils.buildTimeGeneOrNull("t", "not-a-time"))

        assertNull(GeneBuilderUtils.buildUuidGeneOrNull("u", "not-a-uuid"))
    }

    @Test
    fun buildsSeededIsoLocalAndUuidGenesLosslessly() {
        val ldt = GeneBuilderUtils.buildIsoLocalDateTimeGeneOrNull("ldt", "2026-06-11T19:00:00")
        assertEquals("2026-06-11T19:00:00", ldt?.getValueAsRawString())

        val date = GeneBuilderUtils.buildDateGeneOrNull("d", "2026-06-11")
        assertEquals("2026-06-11", date?.getValueAsRawString())

        val time = GeneBuilderUtils.buildTimeGeneOrNull("t", "19:00:00")
        assertEquals("19:00:00", time?.getValueAsRawString())

        val uuid = GeneBuilderUtils.buildUuidGeneOrNull("u", "123e4567-e89b-12d3-a456-426614174000")
        assertEquals("123e4567-e89b-12d3-a456-426614174000", uuid?.getValueAsRawString())

        assertTrue(GeneBuilderUtils.isInstant("2026-06-11T19:00:00Z"))
        assertFalse(GeneBuilderUtils.isInstant("not-an-instant"))
        assertFalse(GeneBuilderUtils.isInstant(null))
    }
}
