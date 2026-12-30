package org.evomaster.client.java.utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class ReflectionUtilsTest {

    private static class Base {
        private final String baseSecret = "base-value";
    }

    private static class Derived extends Base {
        private final int derivedCount = 42;
    }

    @Test
    public void testFindDeclaredFieldFindsInheritedAndValidatesNullArgs() {
        assertNotNull(ReflectionUtils.findDeclaredField(Derived.class, "derivedCount"));
        assertNotNull(ReflectionUtils.findDeclaredField(Derived.class, "baseSecret"));
        assertNull(ReflectionUtils.findDeclaredField(Derived.class, "doesNotExist"));
        assertThrows(IllegalArgumentException.class, () -> ReflectionUtils.findDeclaredField(null, "derivedCount"));
        assertThrows(IllegalArgumentException.class, () -> ReflectionUtils.findDeclaredField(Derived.class, null));
    }

    @Test
    public void testGetFieldValueReadsDirectAndInheritedFields() {
        Derived instance = new Derived();
        assertEquals(42, ReflectionUtils.getFieldValue(instance, "derivedCount"));
        assertEquals("base-value", ReflectionUtils.getFieldValue(instance, "baseSecret"));
    }

    @Test
    public void testGetFieldValueThrowsOnMissingFieldOrNullArgs() {
        Derived instance = new Derived();
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> ReflectionUtils.getFieldValue(instance, "doesNotExist"));
        assertInstanceOf(NoSuchFieldException.class, ex.getCause());
        assertThrows(IllegalArgumentException.class, () -> ReflectionUtils.getFieldValue(null, "derivedCount"));
        assertThrows(IllegalArgumentException.class, () -> ReflectionUtils.getFieldValue(instance, null));
    }

    @Test
    public void testGetFieldValueOrNullHandlesInheritedAndMissingFields() {
        Derived instance = new Derived();
        assertEquals(42, ReflectionUtils.getFieldValueOrNull(instance, "derivedCount"));
        assertEquals("base-value", ReflectionUtils.getFieldValueOrNull(instance, "baseSecret"));
        assertNull(ReflectionUtils.getFieldValueOrNull(instance, "doesNotExist"));
        assertNull(ReflectionUtils.getFieldValueOrNull(null, "derivedCount"));
        assertNull(ReflectionUtils.getFieldValueOrNull(instance, null));
    }
}
