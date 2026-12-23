package org.evomaster.client.java.instrumentation.shared;

/**
 * Semantic formats for constrained DynamoDB attributes captured from enhanced-client table schemas.
 */
public enum DynamoDbAttributeFormat {

    /** ISO-8601 / RFC 3339 timestamp with offset or UTC {@code Z} (e.g., {@code Instant}, {@code OffsetDateTime}, {@code ZonedDateTime}). */
    DATE_TIME("date-time"),

    /** ISO-8601 local date-time without timezone offset (e.g., {@code LocalDateTime}). */
    LOCAL_DATE_TIME("local-date-time"),

    /** ISO-8601 full calendar date {@code YYYY-MM-DD} (e.g., {@code LocalDate}). */
    DATE("date"),

    /** ISO-8601 local time without timezone offset {@code HH:MM:SS[.nnnnnnnnn]} (e.g., {@code LocalTime}). */
    LOCAL_TIME("local-time"),

    /** RFC 4122 36-character UUID string (e.g., {@code UUID}). */
    UUID("uuid"),

    /** 8-bit signed integer attribute (e.g., {@code byte}, {@code Byte}). */
    INT8("int8"),

    /** 16-bit signed integer attribute (e.g., {@code short}, {@code Short}). */
    INT16("int16"),

    /** 32-bit signed integer attribute (e.g., {@code int}, {@code Integer}, {@code AtomicInteger}). */
    INT32("int32"),

    /** 64-bit signed integer attribute (e.g., {@code long}, {@code Long}, {@code AtomicLong}). */
    INT64("int64"),

    /** Arbitrary-precision integer attribute (e.g., {@code BigInteger}). */
    INTEGER("integer");

    private final String value;

    DynamoDbAttributeFormat(String value) {
        this.value = value;
    }

    /**
     * @return OpenAPI/EvoMaster format identifier corresponding to this enum constant
     */
    public String getValue() {
        return value;
    }

    /**
     * Resolves an OpenAPI/EvoMaster format identifier to its matching enum constant.
     *
     * @param value format identifier string, may be {@code null}
     * @return matching {@link DynamoDbAttributeFormat}, or {@code null} if unknown or {@code null}
     */
    public static DynamoDbAttributeFormat fromValue(String value) {
        if (value == null) {
            return null;
        }
        for (DynamoDbAttributeFormat format : values()) {
            if (format.value.equals(value)) {
                return format;
            }
        }
        return null;
    }
}
