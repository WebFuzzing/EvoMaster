package org.evomaster.core.search.gene.utils

import org.evomaster.core.search.gene.UUIDGene
import org.evomaster.core.search.gene.datetime.DateGene
import org.evomaster.core.search.gene.datetime.DateTimeGene
import org.evomaster.core.search.gene.datetime.FormatForDatesAndTimes
import org.evomaster.core.search.gene.datetime.TimeGene
import org.evomaster.core.search.gene.datetime.TimeNumOffsetGene
import org.evomaster.core.search.gene.numeric.IntegerGene
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlin.math.abs

/**
 * Shared builders for seeding common temporal and identifier genes from string values.
 */
object GeneBuilderUtils {

    private const val NANOS_PER_MILLISECOND = 1_000_000
    private const val SECONDS_PER_MINUTE = 60
    private const val MINUTES_PER_HOUR = 60

    /**
     * Parses an RFC 3339 date-time string into a seeded [DateTimeGene], preserving numeric offsets
     * and truncating sub-millisecond precision to milliseconds.
     *
     * Returns `null` when [value] cannot be parsed as an [OffsetDateTime], its offset has sub-minute
     * precision, or the resulting gene is not locally valid.
     */
    fun buildRfc3339DateTimeGeneOrNull(
        name: String,
        value: String,
        onlyValid: Boolean = true
    ): DateTimeGene? {
        val odt = try {
            OffsetDateTime.parse(value)
        } catch (_: DateTimeParseException) {
            return null
        }
        val totalSeconds = odt.offset.totalSeconds
        if (totalSeconds % SECONDS_PER_MINUTE != 0) {
            return null
        }

        val gene = DateTimeGene(name, onlyValid = onlyValid, format = FormatForDatesAndTimes.RFC3339)
        gene.date.year.value = odt.year
        gene.date.month.value = odt.monthValue
        gene.date.day.value = odt.dayOfMonth

        gene.time.hour.value = odt.hour
        gene.time.minute.value = odt.minute
        gene.time.second.value = odt.second
        val millis = odt.nano / NANOS_PER_MILLISECOND
        (gene.time.millisecond.gene as IntegerGene).value = millis
        gene.time.useMilliseconds(millis > 0)

        if (value.endsWith("Z", ignoreCase = true)) {
            gene.time.selectZ()
        } else {
            val offsetChoices = gene.time.offset.type.getViewOfChildren()
            val numOffsetIndex = offsetChoices.indexOfFirst { it is TimeNumOffsetGene }
            if (numOffsetIndex < 0) {
                return null
            }
            val numOffset = offsetChoices[numOffsetIndex] as TimeNumOffsetGene
            val absMinutes = abs(totalSeconds) / SECONDS_PER_MINUTE
            val isNegative = totalSeconds < 0 || (totalSeconds == 0 && value.endsWith("-00:00"))
            val signIndex = numOffset.sign.values.indexOf(if (isNegative) "-" else "+")
            if (signIndex < 0) {
                return null
            }
            numOffset.sign.index = signIndex
            numOffset.hour.value = absMinutes / MINUTES_PER_HOUR
            numOffset.minute.value = absMinutes % MINUTES_PER_HOUR
            gene.time.offset.type.selectActiveGene(numOffsetIndex)
        }

        return if (gene.isLocallyValid()) gene else null
    }

    /**
     * Parses an ISO local date-time string into a seeded [DateTimeGene].
     *
     * Returns `null` when [value] cannot be parsed as a [LocalDateTime], carries fractional seconds
     * that [TimeGene] does not render for [FormatForDatesAndTimes.ISO_LOCAL], or the resulting gene
     * is not locally valid.
     */
    fun buildIsoLocalDateTimeGeneOrNull(
        name: String,
        value: String,
        onlyValid: Boolean = true
    ): DateTimeGene? {
        val ldt = try {
            LocalDateTime.parse(value)
        } catch (_: DateTimeParseException) {
            return null
        }
        if (ldt.nano != 0) {
            return null
        }

        val gene = DateTimeGene(name, onlyValid = onlyValid, format = FormatForDatesAndTimes.ISO_LOCAL)
        gene.date.year.value = ldt.year
        gene.date.month.value = ldt.monthValue
        gene.date.day.value = ldt.dayOfMonth
        gene.time.hour.value = ldt.hour
        gene.time.minute.value = ldt.minute
        gene.time.second.value = ldt.second
        return if (gene.isLocallyValid()) gene else null
    }

    /**
     * Parses an ISO local date string into a seeded [DateGene], or returns `null` when parsing fails
     * or the resulting gene is not locally valid.
     */
    fun buildDateGeneOrNull(
        name: String,
        value: String,
        format: FormatForDatesAndTimes = FormatForDatesAndTimes.ISO_LOCAL,
        onlyValid: Boolean = true
    ): DateGene? {
        val localDate = try {
            LocalDate.parse(value)
        } catch (_: DateTimeParseException) {
            return null
        }

        val gene = DateGene(name, onlyValidDates = onlyValid, format = format)
        gene.year.value = localDate.year
        gene.month.value = localDate.monthValue
        gene.day.value = localDate.dayOfMonth
        return if (gene.isLocallyValid()) gene else null
    }

    /**
     * Parses an ISO local time string into a seeded [TimeGene], or returns `null` when parsing fails,
     * fractional seconds cannot be rendered in [format], or the resulting gene is not locally valid.
     */
    fun buildTimeGeneOrNull(
        name: String,
        value: String,
        format: FormatForDatesAndTimes = FormatForDatesAndTimes.ISO_LOCAL,
        onlyValid: Boolean = true
    ): TimeGene? {
        val localTime = try {
            LocalTime.parse(value)
        } catch (_: DateTimeParseException) {
            return null
        }
        if (format != FormatForDatesAndTimes.RFC3339 && localTime.nano != 0) {
            return null
        }

        val gene = TimeGene(name, format = format, onlyValidTimes = onlyValid)
        gene.hour.value = localTime.hour
        gene.minute.value = localTime.minute
        gene.second.value = localTime.second
        if (format == FormatForDatesAndTimes.RFC3339) {
            val millis = localTime.nano / NANOS_PER_MILLISECOND
            (gene.millisecond.gene as IntegerGene).value = millis
            gene.useMilliseconds(millis > 0)
        }
        return if (gene.isLocallyValid()) gene else null
    }

    /**
     * Parses a UUID string into a seeded [UUIDGene], or returns `null` when [value] is not a valid UUID.
     */
    fun buildUuidGeneOrNull(name: String, value: String): UUIDGene? {
        val gene = UUIDGene(name)
        return if (gene.setFromStringValue(value)) gene else null
    }

    /**
     * Returns whether [value] is a non-null string accepted by [Instant.parse].
     */
    fun isInstant(value: String?): Boolean =
        value != null && runCatching { Instant.parse(value) }.isSuccess
}
