package org.evomaster.client.java.controller.opensearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.evomaster.client.java.controller.opensearch.operations.QueryOperation;
import org.evomaster.client.java.controller.opensearch.selectors.TermSelector;
import org.evomaster.client.java.controller.opensearch.selectors.QuerySelector;

public class OpenSearchQueryParser {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    List<QuerySelector> selectors = Arrays.asList(new TermSelector());

    public QueryOperation parse(String query) {
        if (query == null) {
            return null;
        }

        try {
            JsonNode json = OBJECT_MAPPER.readTree(query);
            return parse(json);
        } catch (IOException e) {
            return null;
        }
    }

    private QueryOperation parse(JsonNode query) {
        return selectors.stream()
            .map(selector -> selector.getOperation(query))
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
    }
}
