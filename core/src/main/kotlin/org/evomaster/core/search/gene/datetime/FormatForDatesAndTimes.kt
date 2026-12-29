package org.evomaster.core.search.gene.datetime

import java.time.format.DateTimeFormatter

enum class FormatForDatesAndTimes(
    /**
     * String pattern used to format Java strings.
     *
     * WARNING: how Java specify patterns, and how the different specs write them, are DIFFERENT.
     * For example, for ISO 8601:
     *    - specs YYYY-MM-DDThh:mm:ss
     *    - java  uuuu-MM-dd'T'HH:mm:ss
     */
    val pattern: String
) {

    // ISO 8601
    ISO_LOCAL("uuuu-MM-dd'T'HH:mm:ss"),

    RFC3339("YYYY-MM-DDTHH:MM:SS[.mmm](Z|+-hh)"),

    // Note the missing T. used for example in SQL
    DATETIME("YYYY-MM-DD HH:MM:SS");

    /*
        FIXME this is futile.
        Java does not support RFC339.
        Need to use  com.ethlo.time.ITU. Cannot just return a Java formatter
     */

    fun getFormatter() = DateTimeFormatter.ofPattern(pattern)

    private val DATE_PATTERN = "uuuu-MM-dd"
}