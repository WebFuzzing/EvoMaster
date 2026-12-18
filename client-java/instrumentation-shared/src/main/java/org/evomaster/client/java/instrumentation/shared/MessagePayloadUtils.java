package org.evomaster.client.java.instrumentation.shared;

public final class MessagePayloadUtils {

    private MessagePayloadUtils() {
    }

    /**
     * @param payload message text, or null when unavailable
     * @param maxLength maximum number of UTF-16 code units to keep
     * @return the prefix that fits without splitting a surrogate pair, or null for a null payload
     */
    public static String truncate(String payload, int maxLength) {
        if (maxLength < 0) {
            throw new IllegalArgumentException("Negative payload length limit: " + maxLength);
        }
        if (payload == null || payload.length() <= maxLength) {
            return payload;
        }
        int end = maxLength;
        if (end > 0 && Character.isSurrogatePair(payload.charAt(end - 1), payload.charAt(end))) {
            end--;
        }
        return payload.substring(0, end);
    }
}
