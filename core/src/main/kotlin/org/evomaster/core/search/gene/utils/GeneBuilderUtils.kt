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
 * Shared builders for common temporal and identifier genes, optionally seeded from string values.
 */
object GeneBuilderUtils {

    private const val NANOS_PER_MILLISECOND = 1_000_000
    private const val SECONDS_PER_MINUTE = 60
    private const val MINUTES_PER_HOUR = 60

    /**
     * Builds a [DateTimeGene] using the requested [format] and validity constraint.
     */
    fun buildDateTimeGene(
        name: String,
        format: FormatForDatesAndTimes = FormatForDatesAndTimes.RFC3339,
        onlyValid: Boolean = true
    ): DateTimeGene = DateTimeGene(
        name,
        onlyValid = onlyValid,
        format = format
    )

    /**
     * Builds a [DateGene] using the requested [format] and validity constraint.
     */
    fun buildDateGene(
        name: String,
        format: FormatForDatesAndTimes = FormatForDatesAndTimes.ISO_LOCAL,
        onlyValid: Boolean = true
    ): DateGene = DateGene(
        name,
        onlyValidDates = onlyValid,
        format = format
    )

    /**
     * Builds a [TimeGene] using the requested [format] and validity constraint.
     */
    fun buildTimeGene(
        name: String,
        format: FormatForDatesAndTimes = FormatForDatesAndTimes.ISO_LOCAL,
        onlyValid: Boolean = true
    ): TimeGene = TimeGene(
        name,
        onlyValidTimes = onlyValid,
        format = format
    )

    /**
     * Builds a [UUIDGene] with default bits.
     */
    fun buildUuidGene(name: String): UUIDGene = UUIDGene(name)

    /**
     * Parses an RFC 3339 date-time string into a seeded [DateTimeGene], preserving numeric offsets
     * and truncating sub-millisecond precision to milliseconds.
     *
     * Returns `null` when [value] cannot be parsed as an [OffsetDateTime], its year falls outside
     * [DateGene.MIN_YEAR]..[DateGene.MAX_YEAR], or its offset cannot be represented by [TimeNumOffsetGene].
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
        if (odt.year !in DateGene.MIN_YEAR..DateGene.MAX_YEAR) {
            return null
        }
        val totalSeconds = odt.offset.totalSeconds
        if (totalSeconds % SECONDS_PER_MINUTE != 0) {
            return null
        }

        val gene = buildDateTimeGene(name, FormatForDatesAndTimes.RFC3339, onlyValid)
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
            val offsetHour = absMinutes / MINUTES_PER_HOUR
            val offsetMinute = absMinutes % MINUTES_PER_HOUR
            val minOffsetHour = numOffset.hour.min
            val maxOffsetHour = numOffset.hour.max
            if ((minOffsetHour != null && offsetHour < minOffsetHour)
                || (maxOffsetHour != null && offsetHour > maxOffsetHour)
            ) {
                return null
            }
            val isNegative = totalSeconds < 0 || (totalSeconds == 0 && value.endsWith("-00:00"))
            val signIndex = numOffset.sign.values.indexOf(if (isNegative) "-" else "+")
            if (signIndex < 0) {
                return null
            }
            numOffset.sign.index = signIndex
            numOffset.hour.value = offsetHour
            numOffset.minute.value = offsetMinute
            gene.time.offset.type.selectActiveGene(numOffsetIndex)
        }

        return gene
    }

    /**
     * Parses an ISO local date-time string into a seeded [DateTimeGene].
     *
     * Returns `null` when [value] cannot be parsed as a [LocalDateTime], its year falls outside
     * [DateGene.MIN_YEAR]..[DateGene.MAX_YEAR], or it carries fractional seconds that [TimeGene]
     * does not render for [FormatForDatesAndTimes.ISO_LOCAL].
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
        if (ldt.year !in DateGene.MIN_YEAR..DateGene.MAX_YEAR || ldt.nano != 0) {
            return null
        }

        val gene = buildDateTimeGene(name, FormatForDatesAndTimes.ISO_LOCAL, onlyValid)
        gene.date.year.value = ldt.year
        gene.date.month.value = ldt.monthValue
        gene.date.day.value = ldt.dayOfMonth
        gene.time.hour.value = ldt.hour
        gene.time.minute.value = ldt.minute
        gene.time.second.value = ldt.second
        return gene
    }

    /**
     * Parses an ISO local date string into a seeded [DateGene], or returns `null` when parsing fails
     * or the year falls outside [DateGene.MIN_YEAR]..[DateGene.MAX_YEAR].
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
        if (localDate.year !in DateGene.MIN_YEAR..DateGene.MAX_YEAR) {
            return null
        }

        val gene = buildDateGene(name, format, onlyValid)
        gene.year.value = localDate.year
        gene.month.value = localDate.monthValue
        gene.day.value = localDate.dayOfMonth
        return gene
    }

    /**
     * Parses an ISO local time string into a seeded [TimeGene], or returns `null` when parsing fails
     * or fractional seconds cannot be rendered in [format].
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

        val gene = buildTimeGene(name, format, onlyValid)
        gene.hour.value = localTime.hour
        gene.minute.value = localTime.minute
        gene.second.value = localTime.second
        if (format == FormatForDatesAndTimes.RFC3339) {
            val millis = localTime.nano / NANOS_PER_MILLISECOND
            (gene.millisecond.gene as IntegerGene).value = millis
            gene.useMilliseconds(millis > 0)
        }
        return gene
    }

    /**
     * Parses a UUID string into a seeded [UUIDGene], or returns `null` when [value] is not a valid UUID.
     */
    fun buildUuidGeneOrNull(name: String, value: String): UUIDGene? {
        val gene = UUIDGene(name)
        return if (gene.unsafeSetFromStringValue(value)) gene else null
    }

    /**
     * Returns whether [value] is a non-null string accepted by [Instant.parse].
     */
    fun isInstant(value: String?): Boolean =
        value != null && runCatching { Instant.parse(value) }.isSuccess
}
