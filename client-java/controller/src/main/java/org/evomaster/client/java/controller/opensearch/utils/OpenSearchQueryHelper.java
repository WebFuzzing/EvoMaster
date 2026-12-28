package org.evomaster.client.java.controller.opensearch.utils;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.Map;

/**
 * Helper class for working with OpenSearch queries.
 */
public class OpenSearchQueryHelper {
    /**
     * Extracts the kind of query (term, match, etc.) from a JSON query.
     */
    public static String extractQueryKind(JsonNode query) {
        if (query == null || !query.isObject()) {
            return null;
        }

        Iterator<String> fields = query.fieldNames();
        if (!fields.hasNext()) {
            return null;
        }

        return fields.next();
    }

    /**
     * Extracts the field name from a JSON query.
     */
    public static String extractFieldName(JsonNode query, String structure) {
        if (query == null) {
            return null;
        }

        JsonNode body = query.path(structure);
        if (!body.isObject()) {
            return null;
        }

        Iterator<String> fields = body.fieldNames();
        return fields.hasNext() ? fields.next() : null;
    }

    /**
     * Extracts the raw JSON value from a field-oriented query. Interpretation
     * of that value belongs to the selector for the specific query kind.
     */
    public static JsonNode extractFieldValue(JsonNode query, String structure) {
        if (query == null) {
            return null;
        }

        JsonNode body = query.path(structure);
        if (!body.isObject()) {
            return null;
        }

        Iterator<Map.Entry<String, JsonNode>> fields = body.fields();
        if (!fields.hasNext()) {
            return null;
        }

        return fields.next().getValue();
    }

    /** Converts a JSON scalar to a plain Java value, preserving objects/arrays as JSON text. */
    public static Object jsonNodeToValue(JsonNode value) {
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

}
