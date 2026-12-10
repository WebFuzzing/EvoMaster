package org.evomaster.client.java.controller.internal.db.dynamodb;

import org.evomaster.client.java.controller.dynamodb.DynamoDbItem;
import org.evomaster.client.java.controller.dynamodb.ReflectionBasedDynamoDbClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Caches normalized DynamoDB table items loaded during one command evaluation batch.
 * <p>
 * The cache maintains an unmodifiable list of {@link DynamoDbItem} instances for each table accessed
 * in the batch. Note that while the outer list and each item's attribute map are unmodifiable, the
 * underlying {@link Object} attribute values (for instance, nested collections, maps, or byte arrays)
 * are not guaranteed to be deeply immutable.
 */
public final class DynamoDbTableItemsCache {

    private final Object dynamoDbClient;

    /**
     * Map from DynamoDB table name ({@link String}) to the list of normalized {@link DynamoDbItem}s
     * scanned from that table.
     */
    private final Map<String, List<DynamoDbItem>> itemsByTable = new HashMap<>();

    /**
     * Creates a cache backed by the given DynamoDB client.
     *
     * @param dynamoDbClient SDK v2 synchronous or asynchronous DynamoDB client
     */
    public DynamoDbTableItemsCache(Object dynamoDbClient) {
        this.dynamoDbClient = Objects.requireNonNull(dynamoDbClient,
                "DynamoDB client cannot be null");
    }

    /**
     * Returns the cached items for a table, scanning it on the first request in this batch.
     *
     * @param tableName table to read
     * @return unmodifiable list of normalized {@link DynamoDbItem}s for the table. Note that individual
     *         nested attribute value {@link Object}s within each item are not guaranteed to be deeply
     *         immutable.
     */
    public List<DynamoDbItem> getItems(String tableName) {
        String validTableName = validateTableName(tableName);
        List<DynamoDbItem> items = itemsByTable.get(validTableName);
        if (items == null) {
            items = validateItems(new ReflectionBasedDynamoDbClient(dynamoDbClient).getItems(validTableName));
            itemsByTable.put(validTableName, items);
        }
        return items;
    }

    /**
     * Checks that a table name can be used as a stable cache key and returns its trimmed representation.
     *
     * @param tableName candidate table name
     * @return validated and trimmed table name
     */
    private String validateTableName(String tableName) {
        Objects.requireNonNull(tableName, "DynamoDB table name cannot be null");
        String trimmed = tableName.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("DynamoDB table name cannot be blank");
        }
        return trimmed;
    }

    /**
     * Copies scanned items into an unmodifiable list and checks the cache invariants.
     *
     * @param items scanned table items
     * @return unmodifiable list of non-null {@link DynamoDbItem} instances
     */
    private List<DynamoDbItem> validateItems(List<DynamoDbItem> items) {
        Objects.requireNonNull(items, "DynamoDB table items cannot be null");
        List<DynamoDbItem> copy = new ArrayList<>(items.size());
        for (DynamoDbItem item : items) {
            Objects.requireNonNull(item, "DynamoDB table item cannot be null");
            copy.add(item);
        }
        return Collections.unmodifiableList(copy);
    }
}
