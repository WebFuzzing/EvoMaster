package org.evomaster.client.java.utils;

import java.lang.reflect.Field;

/**
 * Shared reflection helpers for reading declared fields across class hierarchies.
 */
public final class ReflectionUtils {

    private ReflectionUtils() {
    }

    /**
     * Searches {@code clazz} and its superclasses for a declared field named {@code fieldName}.
     *
     * @param clazz starting class to inspect (must not be {@code null})
     * @param fieldName declared field name (must not be {@code null})
     * @return matching {@link Field}, or {@code null} if not found
     * @throws IllegalArgumentException if {@code clazz} or {@code fieldName} is {@code null}
     */
    public static Field findDeclaredField(Class<?> clazz, String fieldName) {
        if (clazz == null) {
            throw new IllegalArgumentException("clazz must not be null");
        }
        if (fieldName == null) {
            throw new IllegalArgumentException("fieldName must not be null");
        }
        Class<?> current = clazz;
        while (current != null) {
            try {
                return current.getDeclaredField(fieldName);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    /**
     * Reads a declared field from {@code target} or one of its superclasses via reflection.
     *
     * @param target object whose field is read (must not be {@code null})
     * @param fieldName declared field name (must not be {@code null})
     * @return field value
     * @throws IllegalArgumentException if {@code target} or {@code fieldName} is {@code null}
     * @throws RuntimeException if the field does not exist or cannot be accessed
     */
    public static Object getFieldValue(Object target, String fieldName) {
        if (target == null) {
            throw new IllegalArgumentException("target must not be null");
        }
        if (fieldName == null) {
            throw new IllegalArgumentException("fieldName must not be null");
        }
        Field field = findDeclaredField(target.getClass(), fieldName);
        if (field == null) {
            throw new RuntimeException(new NoSuchFieldException(
                    "Field '" + fieldName + "' not found in " + target.getClass().getName()));
        }
        try {
            field.setAccessible(true);
            return field.get(target);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Reads a declared field from {@code target} or one of its superclasses via reflection,
     * returning {@code null} if {@code target} or {@code fieldName} is {@code null}, or if the
     * field cannot be found or accessed.
     *
     * @param target object whose field is read
     * @param fieldName declared field name
     * @return field value, or {@code null} when unavailable
     */
    public static Object getFieldValueOrNull(Object target, String fieldName) {
        if (target == null || fieldName == null) {
            return null;
        }
        Field field = findDeclaredField(target.getClass(), fieldName);
        if (field == null) {
            return null;
        }
        try {
            field.setAccessible(true);
            return field.get(target);
        } catch (IllegalAccessException | RuntimeException ignored) {
            return null;
        }
    }
}
