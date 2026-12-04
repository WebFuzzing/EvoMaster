package org.evomaster.client.java.instrumentation.shared;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class DynamoDbAttributeFormatTest {

    @Test
    public void testFromValueRoundTripsAllFormats() {
        for (DynamoDbAttributeFormat format : DynamoDbAttributeFormat.values()) {
            assertEquals(format, DynamoDbAttributeFormat.fromValue(format.getValue()));
        }
    }

    @Test
    public void testFromValueReturnsNullForNullOrUnknown() {
        assertNull(DynamoDbAttributeFormat.fromValue(null));
        assertNull(DynamoDbAttributeFormat.fromValue(""));
        assertNull(DynamoDbAttributeFormat.fromValue("custom"));
    }
}
