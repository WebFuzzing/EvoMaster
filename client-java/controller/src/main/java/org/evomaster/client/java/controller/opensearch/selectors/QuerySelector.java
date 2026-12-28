package org.evomaster.client.java.controller.opensearch.selectors;

import com.fasterxml.jackson.databind.JsonNode;
import org.evomaster.client.java.controller.opensearch.operations.QueryOperation;

/**
 * A selector is used to determine if a query correspond to a certain operation.
 * To do so it checks that the syntax is correct (operator, value type, etc.).
 * Each selector maps to a unique operation.
 */
abstract public class QuerySelector {
    /**
     * Returns the operation mapped to the selector if the query satisfy all syntax checks or null if not.
     */
    public abstract QueryOperation getOperation(JsonNode query);

    protected Boolean hasTheExpectedOperator(JsonNode query) {
        String actualOperator = extractOperator(query);
        return structure().equals(actualOperator);
    }

    /**
     * Extracts the operator (for example $eq) from the query.
     */
    protected abstract String extractOperator(JsonNode query);

    protected abstract String structure();
}
