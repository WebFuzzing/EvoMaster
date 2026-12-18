package org.evomaster.client.java.instrumentation.shared;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MessagePayloadUtilsTest {

    @Test
    void testLengthLimits() {
        assertThrows(IllegalArgumentException.class, () -> MessagePayloadUtils.truncate("abc", -1));
        assertNull(MessagePayloadUtils.truncate(null, 0));
        assertEquals("", MessagePayloadUtils.truncate("abc", 0));
        assertEquals("abc", MessagePayloadUtils.truncate("abc", 3));
    }

    @Test
    void testSurrogatePairAtTheLimit() {
        String pair = new String(Character.toChars(0x1F600));
        String payload = "a" + pair + "b";
        assertEquals("a", MessagePayloadUtils.truncate(payload, 2));
        assertEquals("a" + pair, MessagePayloadUtils.truncate(payload, 3));
    }
}
