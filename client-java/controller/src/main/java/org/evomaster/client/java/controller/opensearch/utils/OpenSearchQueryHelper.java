package org.evomaster.client.java.controller.opensearch.utils;

import com.fasterxml.jackson.databind.JsonNode;
import java.lang.reflect.InvocationTargetException;
import java.lang.IllegalAccessException;
import java.lang.NoSuchMethodException;
import java.util.Iterator;
import java.util.Map;
import org.evomaster.client.java.utils.SimpleLogger;

/**
 * Helper class for working with OpenSearch queries.
 */
public class OpenSearchQueryHelper {
    /**
     * Extracts the kind of query (term, match, etc.) from a query object.
     */
    public static String extractQueryKind(Object query) {
        if (query instanceof JsonNode) {
            JsonNode json = (JsonNode) query;
            if (!json.isObject()) {
                return null;
            }

            Iterator<String> fields = json.fieldNames();
            if (!fields.hasNext()) {
                return null;
            }

            String kind = fields.next();
            return kind.isEmpty()
                ? kind
                : Character.toUpperCase(kind.charAt(0)) + kind.substring(1);
        }

        try {
            Object kind = query.getClass().getMethod("_kind").invoke(query);
            return (String) kind.getClass().getMethod("name").invoke(kind);
        } catch (IllegalAccessException | InvocationTargetException | NoSuchMethodException e) {
            throw new RuntimeException(e);
        }

    }

    /**
     * Extracts the field name from a query object.
     */
    public static String extractFieldName(Object query, String structure) {
        if (query instanceof JsonNode) {
            JsonNode body = ((JsonNode) query).path(structure);
            if (!body.isObject()) {
                return null;
            }

            Iterator<String> fields = body.fieldNames();
            return fields.hasNext() ? fields.next() : null;
        }

        try {
            Object term = query.getClass().getMethod(structure).invoke(query);
            return (String) term.getClass().getMethod("field").invoke(term);
        } catch (IllegalAccessException | InvocationTargetException | NoSuchMethodException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Extracts the field value from a query object.
     */
    public static Object extractFieldValue(Object query, String structure) {
        if (query instanceof JsonNode) {
            JsonNode body = ((JsonNode) query).path(structure);
            if (!body.isObject()) {
                return null;
            }

            Iterator<Map.Entry<String, JsonNode>> fields = body.fields();
            if (!fields.hasNext()) {
                return null;
            }

            JsonNode fieldValue = fields.next().getValue();
            if (fieldValue.isObject() && fieldValue.has("value")) {
                fieldValue = fieldValue.get("value");
            }

            return jsonNodeToValue(fieldValue);
        }

        try {
            Object term = query.getClass().getMethod(structure).invoke(query);
            Object value = term.getClass().getMethod("value").invoke(term);
            return extractTypedFieldValue(value);
        } catch (IllegalAccessException | InvocationTargetException | NoSuchMethodException e) {
            throw new RuntimeException(e);
        }
    }

    private static Object jsonNodeToValue(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isIntegralNumber()) {
            return value.longValue();
        }
        if (value.isFloatingPointNumber()) {
            return value.doubleValue();
        }
        if (value.isBoolean()) {
            return value.booleanValue();
        }
        if (value.isTextual()) {
            return value.textValue();
        }
        return value.toString();
    }

    /**
     * Extracts the value from a field by its type (Double, Long, Boolean, String, Null).
     */
    public static Object extractTypedFieldValue(Object value) {
        try {
            Object kind = value.getClass().getMethod("_kind").invoke(value);
            String kindName = (String) kind.getClass().getMethod("name").invoke(kind);

            switch (kindName) {
                case "Double":
                    if ((Boolean) value.getClass().getMethod("isDouble").invoke(value)) {
                        return value.getClass().getMethod("doubleValue").invoke(value);
                    }
                    break;
                case "Long":
                    if ((Boolean) value.getClass().getMethod("isLong").invoke(value)) {
                        return value.getClass().getMethod("longValue").invoke(value);
                    }
                    break;
                case "Boolean":
                    if ((Boolean) value.getClass().getMethod("isBoolean").invoke(value)) {
                        return value.getClass().getMethod("booleanValue").invoke(value);
                    }
                    break;
                case "String":
                    if ((Boolean) value.getClass().getMethod("isString").invoke(value)) {
                        return value.getClass().getMethod("stringValue").invoke(value);
                    }
                    break;
                case "Null":
                    return null;
            }

            SimpleLogger.warn("[OpenSearch] [extractTypedFieldValue] found unknown kind: " + kindName);
            return value.getClass().getMethod("_get").invoke(value);
        } catch (IllegalAccessException | InvocationTargetException | NoSuchMethodException e) {
            throw new RuntimeException(e);
        }
    }
}
