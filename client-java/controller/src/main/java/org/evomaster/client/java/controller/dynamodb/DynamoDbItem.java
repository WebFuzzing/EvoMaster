package org.evomaster.client.java.controller.dynamodb;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Represents one normalized DynamoDB table item as an unmodifiable mapping from attribute name
 * ({@link String}) to plain Java attribute value ({@link Object}).
 * <p>
 * Source attribute iteration order is preserved via {@link LinkedHashMap}. Attribute names cannot be
 * {@code null}, while attribute values may be {@code null} to represent DynamoDB {@code NULL}
 * attributes. Note that while the item's attribute map is unmodifiable, nested attribute value
 * {@link Object}s (such as nested maps, collections, or byte arrays) are not guaranteed to be deeply
 * immutable.
 */
public final class DynamoDbItem {

    private static final DynamoDbItem EMPTY = new DynamoDbItem(Collections.emptyMap());

    /** Unmodifiable map from attribute name to normalized plain Java attribute value. */
    private final Map<String, Object> attributes;

    /**
     * Copies and validates one normalized DynamoDB item independently of its source map.
     *
     * @param attributes map from attribute name ({@link String}) to normalized attribute value ({@link Object})
     * @throws NullPointerException when {@code attributes} or any attribute name is {@code null}
     */
    public DynamoDbItem(Map<String, Object> attributes) {
        Objects.requireNonNull(attributes, "DynamoDB table item cannot be null");
        Map<String, Object> copy = new LinkedHashMap<>(attributes.size());
        for (Map.Entry<String, Object> entry : attributes.entrySet()) {
            String attributeName = Objects.requireNonNull(entry.getKey(), "DynamoDB attribute name cannot be null");
            copy.put(attributeName, entry.getValue());
        }
        this.attributes = Collections.unmodifiableMap(copy);
    }

    /**
     * Returns an empty DynamoDB item with no attributes.
     *
     * @return shared empty item instance
     */
    public static DynamoDbItem empty() {
        return EMPTY;
    }

    /**
     * Returns the unmodifiable attribute map for this item.
     * <p>
     * Note that individual nested attribute values are not guaranteed to be deeply immutable.
     *
     * @return unmodifiable map from attribute name to normalized attribute value
     */
    public Map<String, Object> getAttributes() {
        return attributes;
    }

    /**
     * Returns the normalized value for a top-level attribute, or {@code null} if absent or explicitly null.
     *
     * @param attributeName top-level attribute name
     * @return attribute value, or {@code null}
     */
    public Object get(String attributeName) {
        return attributes.get(attributeName);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof DynamoDbItem)) {
            return false;
        }
        DynamoDbItem that = (DynamoDbItem) other;
        return attributes.equals(that.attributes);
    }

    @Override
    public int hashCode() {
        return attributes.hashCode();
    }

    @Override
    public String toString() {
        return "DynamoDbItem" + attributes;
    }
}
