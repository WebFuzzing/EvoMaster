package org.evomaster.client.java.controller.opensearch.selectors;

import com.fasterxml.jackson.databind.JsonNode;
import org.evomaster.client.java.controller.opensearch.operations.TermOperation;
import org.evomaster.client.java.controller.opensearch.operations.QueryOperation;

import static org.evomaster.client.java.controller.opensearch.utils.OpenSearchQueryHelper.extractFieldName;
import static org.evomaster.client.java.controller.opensearch.utils.OpenSearchQueryHelper.extractFieldValue;
import static org.evomaster.client.java.controller.opensearch.utils.OpenSearchQueryHelper.jsonNodeToValue;

/**
 * { term: { field: value } }
 */
public class TermSelector extends SingleConditionQuerySelector {

    private static final String STRUCTURE = "term";

    @Override
    protected QueryOperation parse(JsonNode query) {
        String fieldName = extractFieldName(query, structure());
        if (fieldName == null) {
            return null;
        }

        JsonNode valueNode = extractFieldValue(query, structure());
        if (valueNode != null && valueNode.isObject() && valueNode.has("value")) {
            valueNode = valueNode.get("value");
        }

        Object value = jsonNodeToValue(valueNode);
        return new TermOperation<>(fieldName, value);
    }

    @Override
    protected String structure() {
        return STRUCTURE;
    }
}
