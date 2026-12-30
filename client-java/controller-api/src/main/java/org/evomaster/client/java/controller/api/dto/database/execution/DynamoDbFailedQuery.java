package org.evomaster.client.java.controller.api.dto.database.execution;

import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbAttributeValueDto;
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbKeyScalarTypeDto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Equality constraints from a successful DynamoDB read that returned no matching item.
 */
public class DynamoDbFailedQuery {

    public String tableName;
    public List<DynamoDbAttributeValueDto> attributes = new ArrayList<>();

    /**
     * Maps each missing base-table primary-key attribute name to its DynamoDB scalar type.
     * Entries are ordered by key role (partition key, then sort key) for generation by core.
     */
    public Map<String, DynamoDbKeyScalarTypeDto> missingPrimaryKeyAttributes = new LinkedHashMap<>();

    /**
     * Observed string values for missing base-table primary-key attributes, used only to infer
     * formats and never copied as new keys.
     * Key -> missing base-table primary-key attribute name.
     * Value -> a sample string value observed for that attribute in existing table items.
     */
    public Map<String, String> primaryKeyValueExamples = new LinkedHashMap<>();

    /**
     * Semantic attribute formats reported by enhanced-client attribute converters for table attributes.
     * Key -> DynamoDB attribute name from the table's enhanced-client schema.
     * Value -> semantic format identifier (e.g. "date-time", "date", "uuid", "int32"), or {@code null} if unspecified.
     */
    public Map<String, String> attributeFormats = new LinkedHashMap<>();

    public DynamoDbFailedQuery() {
    }

    /**
     * Creates a failed-query description.
     *
     * @param tableName target table
     * @param attributes equality-constrained attributes
     */
    public DynamoDbFailedQuery(String tableName, List<DynamoDbAttributeValueDto> attributes) {
        this.tableName = tableName;
        this.attributes = new ArrayList<>(attributes);
    }

    /**
     * Creates a failed-query description with the key attributes that core must generate.
     *
     * @param tableName target table
     * @param attributes inferred query and template values
     * @param missingPrimaryKeyAttributes missing key names and supported scalar types
     */
    public DynamoDbFailedQuery(String tableName, List<DynamoDbAttributeValueDto> attributes,
                               Map<String, DynamoDbKeyScalarTypeDto> missingPrimaryKeyAttributes) {
        this(tableName, attributes);
        this.missingPrimaryKeyAttributes = new LinkedHashMap<>(missingPrimaryKeyAttributes);
    }
}
