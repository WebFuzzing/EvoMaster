package org.evomaster.client.java.controller.dynamodb;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests validation, defensive copying, immutability, and value semantics of {@link DynamoDbItem}.
 */
public class DynamoDbItemTest {

    /**
     * Verifies that attribute order, scalar values, and explicit null values are preserved.
     */
    @Test
    public void testPreservesWorldCupPlayerAttributesAndNullValues() {
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("country", "Argentina");
        attributes.put("playerName", "Lionel Messi");
        attributes.put("age", 36L);
        attributes.put("retiredYear", null);

        DynamoDbItem item = new DynamoDbItem(attributes);

        assertEquals(Arrays.asList("country", "playerName", "age", "retiredYear"),
                new ArrayList<>(item.getAttributes().keySet()));
        assertEquals("Argentina", item.get("country"));
        assertEquals("Lionel Messi", item.get("playerName"));
        assertEquals(36L, item.get("age"));
        assertTrue(item.getAttributes().containsKey("retiredYear"));
        assertNull(item.get("retiredYear"));
        assertNull(item.get("unknownField"));
    }

    /**
     * Verifies that mutating the source map after construction does not affect the item.
     */
    @Test
    public void testCopiesSourceAttributes() {
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("country", "France");
        attributes.put("playerName", "Kylian Mbappe");

        DynamoDbItem item = new DynamoDbItem(attributes);
        attributes.put("country", "Spain");
        attributes.put("goals", 12L);

        assertEquals("France", item.get("country"));
        assertNull(item.get("goals"));
        assertEquals(2, item.getAttributes().size());
    }

    /**
     * Verifies that the exposed attribute map cannot be mutated by callers.
     */
    @Test
    public void testExposesUnmodifiableAttributes() {
        DynamoDbItem item = new DynamoDbItem(Collections.singletonMap("country", "Croatia"));

        assertThrows(UnsupportedOperationException.class, () -> item.getAttributes().put("age", 38L));
        assertThrows(UnsupportedOperationException.class, () -> item.getAttributes().remove("country"));
    }

    /**
     * Verifies that empty items are supported and share the canonical empty instance.
     */
    @Test
    public void testSupportsEmptyItem() {
        DynamoDbItem empty = DynamoDbItem.empty();

        assertSame(empty, DynamoDbItem.empty());
        assertTrue(empty.getAttributes().isEmpty());
        assertEquals(new DynamoDbItem(Collections.emptyMap()), empty);
    }

    /**
     * Verifies that null attribute maps and null attribute names are rejected.
     */
    @Test
    public void testRejectsNullMapAndNullAttributeName() {
        NullPointerException nullItem = assertThrows(NullPointerException.class, () -> new DynamoDbItem(null));
        assertEquals("DynamoDB table item cannot be null", nullItem.getMessage());

        NullPointerException nullKey = assertThrows(NullPointerException.class,
                () -> new DynamoDbItem(Collections.singletonMap(null, "Brazil")));
        assertEquals("DynamoDB attribute name cannot be null", nullKey.getMessage());
    }

    /**
     * Verifies equality, hash code, and string representation semantics.
     */
    @Test
    public void testValueEqualityHashCodeAndToString() {
        Map<String, Object> firstAttributes = new LinkedHashMap<>();
        firstAttributes.put("country", "Uruguay");
        firstAttributes.put("age", 25L);
        Map<String, Object> secondAttributes = new LinkedHashMap<>();
        secondAttributes.put("country", "Uruguay");
        secondAttributes.put("age", 25L);

        DynamoDbItem first = new DynamoDbItem(firstAttributes);
        DynamoDbItem second = new DynamoDbItem(secondAttributes);
        DynamoDbItem different = new DynamoDbItem(Collections.singletonMap("country", "Spain"));

        assertEquals(first, first);
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertNotEquals(first, different);
        assertNotEquals(first, firstAttributes);
        assertTrue(first.toString().contains("Uruguay"));
    }
}
