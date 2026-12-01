package org.evomaster.client.java.controller.internal.db.redis;

import org.evomaster.client.java.controller.api.dto.database.execution.RedisFailedCommand;
import org.evomaster.client.java.controller.api.dto.database.execution.RedisSearchFieldType;
import org.evomaster.client.java.controller.api.dto.database.execution.RedisSearchFilterDto;
import org.evomaster.client.java.controller.redis.ReflectionBasedRedisClient;
import org.evomaster.client.java.controller.redis.RedisIndexInfo;
import org.evomaster.client.java.instrumentation.RedisCommand;
import org.evomaster.client.java.instrumentation.RedisHashSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.evomaster.client.java.distance.heuristics.DistanceHelper.H_MAX_VALUE;
import static org.evomaster.client.java.distance.heuristics.DistanceHelper.H_MIN_VALUE;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class RedisHandlerTest {

    private RedisHandler handler;

    @BeforeEach
    void setup() {
        handler = new RedisHandler();
        handler.setCalculateHeuristics(true);
    }

    @Test
    void testHandleStoresCommands() {
        RedisCommand cmd = new RedisCommand(
                RedisCommand.RedisCommandType.EXISTS,
                new String[]{"user:1"},
                true,
                5
        );
        handler.handle(cmd);

        List<RedisCommandEvaluation> evals = handler.getEvaluatedRedisCommands();

        assertNotNull(evals);
        assertFalse(evals.isEmpty());
    }

    @Test
    void testResetClearsOperations() {
        RedisCommand cmd = new RedisCommand(
                RedisCommand.RedisCommandType.EXISTS,
                new String[]{"user:1"},
                true,
                5
        );
        handler.handle(cmd);
        handler.reset();

        List<RedisCommandEvaluation> evals = handler.getEvaluatedRedisCommands();
        assertTrue(evals.isEmpty());
    }

    @Test
    void testResetClearsFailedCommands() {
        RedisCommand cmd = new RedisCommand(
                RedisCommand.RedisCommandType.GET,
                new String[]{"key<user:1>"},
                true,
                5
        );
        handler.handle(cmd);
        handler.getEvaluatedRedisCommands();

        assertFalse(handler.getExecutionDto().failedCommands.isEmpty());

        handler.reset();

        assertTrue(handler.getExecutionDto().failedCommands.isEmpty());
    }

    // ---------------------------------------------------------------------------------------
    // HGETALL: the Java type captured for a key's keyspace, if any
    // ---------------------------------------------------------------------------------------

    @Test
    void testHgetallFailedCommandCarriesEntityTypeForKnownKeyspace() {
        ReflectionBasedRedisClient client = mock(ReflectionBasedRedisClient.class);
        when(client.getKeysByType("hash")).thenReturn(Collections.emptySet());
        handler.setRedisClient(client);

        String schema = "\"com.foo.Entity\":{\"com.foo.Entity\":{\"type\":\"object\"}}";
        handler.handle(new RedisHashSchema("entities", schema));

        RedisCommand cmd = new RedisCommand(RedisCommand.RedisCommandType.HGETALL, new String[]{"entities:1"}, true, 1);
        handler.handle(cmd);
        handler.getEvaluatedRedisCommands();

        List<RedisFailedCommand> failed = handler.getExecutionDto().failedCommands;
        assertEquals(1, failed.size());
        assertEquals(schema, failed.get(0).entityType);
    }

    @Test
    void testHgetallFailedCommandCarriesIdFieldOfKnownKeyspace() {
        ReflectionBasedRedisClient client = mock(ReflectionBasedRedisClient.class);
        when(client.getKeysByType("hash")).thenReturn(Collections.emptySet());
        handler.setRedisClient(client);

        handler.handle(new RedisHashSchema("entities", "{}", "id"));

        RedisCommand cmd = new RedisCommand(RedisCommand.RedisCommandType.HGETALL, new String[]{"entities:1"}, true, 1);
        handler.handle(cmd);
        handler.getEvaluatedRedisCommands();

        List<RedisFailedCommand> failed = handler.getExecutionDto().failedCommands;
        assertEquals(1, failed.size());
        assertEquals("id", failed.get(0).entityIdField);
    }

    @Test
    void testHgetallFailedCommandHasNullIdFieldWhenSchemaHasNone() {
        ReflectionBasedRedisClient client = mock(ReflectionBasedRedisClient.class);
        when(client.getKeysByType("hash")).thenReturn(Collections.emptySet());
        handler.setRedisClient(client);

        handler.handle(new RedisHashSchema("entities", "{}"));

        RedisCommand cmd = new RedisCommand(RedisCommand.RedisCommandType.HGETALL, new String[]{"entities:1"}, true, 1);
        handler.handle(cmd);
        handler.getEvaluatedRedisCommands();

        assertNull(handler.getExecutionDto().failedCommands.get(0).entityIdField);
    }

    @Test
    void testHgetallFailedCommandHasNullEntityTypeForUnknownKeyspace() {
        ReflectionBasedRedisClient client = mock(ReflectionBasedRedisClient.class);
        when(client.getKeysByType("hash")).thenReturn(Collections.emptySet());
        handler.setRedisClient(client);

        RedisCommand cmd = new RedisCommand(RedisCommand.RedisCommandType.HGETALL, new String[]{"unknown:1"}, true, 1);
        handler.handle(cmd);
        handler.getEvaluatedRedisCommands();

        List<RedisFailedCommand> failed = handler.getExecutionDto().failedCommands;
        assertEquals(1, failed.size());
        assertNull(failed.get(0).entityType);
    }

    @Test
    void testHgetallFailedCommandHasNullEntityTypeForKeyWithNoKeyspace() {
        ReflectionBasedRedisClient client = mock(ReflectionBasedRedisClient.class);
        when(client.getKeysByType("hash")).thenReturn(Collections.emptySet());
        handler.setRedisClient(client);

        // a bare key, with no ":" separator, has no keyspace of its own
        RedisCommand cmd = new RedisCommand(RedisCommand.RedisCommandType.HGETALL, new String[]{"bareKey"}, true, 1);
        handler.handle(cmd);
        handler.getEvaluatedRedisCommands();

        List<RedisFailedCommand> failed = handler.getExecutionDto().failedCommands;
        assertEquals(1, failed.size());
        assertNull(failed.get(0).entityType);
    }

    // ---------------------------------------------------------------------------------------
    // FT.SEARCH / FT.AGGREGATE: how the candidate documents of an index are built
    // ---------------------------------------------------------------------------------------

    private static final String INDEX = "idx:products";

    private ReflectionBasedRedisClient clientWith(List<String> indexPrefixes, Map<String, Map<String, String>> hashes) {
        return clientWith(indexPrefixes, Collections.emptyMap(), hashes);
    }

    private ReflectionBasedRedisClient clientWith(List<String> indexPrefixes, Map<String, RedisSearchFieldType> indexAttributes,
                                                   Map<String, Map<String, String>> hashes) {
        ReflectionBasedRedisClient client = mock(ReflectionBasedRedisClient.class);
        RedisIndexInfo info = new RedisIndexInfo("HASH", indexPrefixes, indexAttributes);
        when(client.getIndexInfo(INDEX)).thenReturn(info);
        when(client.getKeysByType("hash")).thenReturn(new HashSet<>(hashes.keySet()));
        hashes.forEach((key, fields) -> when(client.getHashFields(key)).thenReturn(fields));
        handler.setRedisClient(client);
        return client;
    }

    private ReflectionBasedRedisClient clientWithUnknownIndex(Map<String, Map<String, String>> hashes) {
        ReflectionBasedRedisClient client = mock(ReflectionBasedRedisClient.class);
        when(client.getIndexInfo(INDEX)).thenReturn(null);
        when(client.getKeysByType("hash")).thenReturn(new HashSet<>(hashes.keySet()));
        hashes.forEach((key, fields) -> when(client.getHashFields(key)).thenReturn(fields));
        handler.setRedisClient(client);
        return client;
    }

    private RedisCommandEvaluation evaluateSingle(RedisCommand cmd) {
        handler.handle(cmd);
        List<RedisCommandEvaluation> evals = handler.getEvaluatedRedisCommands();
        assertEquals(1, evals.size());
        return evals.get(0);
    }

    private static RedisCommand ftSearch(String query) {
        return new RedisCommand(RedisCommand.RedisCommandType.FT_SEARCH, new String[]{INDEX, query}, true, 1);
    }

    private static Map<String, Map<String, String>> hashes(String... keysAndTitles) {
        Map<String, Map<String, String>> result = new LinkedHashMap<>();
        for (int i = 0; i < keysAndTitles.length; i += 2) {
            result.put(keysAndTitles[i], Collections.singletonMap("title", keysAndTitles[i + 1]));
        }
        return result;
    }

    @Test
    void testFtSearchOnlyEvaluatesHashKeysCoveredByIndexPrefix() {
        clientWith(Collections.singletonList("product:"),
                hashes("product:1", "redis handbook", "product:2", "mongodb handbook", "other:1", "redis"));

        RedisDistanceWithMetrics metrics = evaluateSingle(ftSearch("@title:redis")).getRedisDistanceWithMetrics();

        assertEquals(2, metrics.getNumberOfEvaluatedKeys(), "other:1 is outside the index prefix");
        assertEquals(H_MIN_VALUE, metrics.getDistance(), 1e-6);
        assertFalse(metrics.isEvaluationFailure());
    }

    @Test
    void testFtSearchDoesNotUseDocumentsOutsideThePrefixToSatisfyTheQuery() {
        clientWith(Collections.singletonList("product:"),
                hashes("product:1", "mongodb handbook", "other:1", "redis"));

        RedisDistanceWithMetrics metrics = evaluateSingle(ftSearch("@title:redis")).getRedisDistanceWithMetrics();

        assertEquals(1, metrics.getNumberOfEvaluatedKeys());
        assertTrue(metrics.getDistance() > H_MIN_VALUE,
                "The only document matching the query is not indexed, so the search cannot succeed");
    }

    @Test
    void testFtSearchAcceptsKeysMatchingAnyOfTheDeclaredPrefixes() {
        clientWith(Arrays.asList("product:", "book:"),
                hashes("product:1", "a", "book:1", "b", "other:1", "c"));

        RedisDistanceWithMetrics metrics = evaluateSingle(ftSearch("*")).getRedisDistanceWithMetrics();

        assertEquals(2, metrics.getNumberOfEvaluatedKeys());
    }

    @Test
    void testFtSearchWithEmptyPrefixCoversEveryHashKey() {
        // an index created without PREFIX reports a single empty prefix and covers the whole keyspace
        clientWith(Collections.singletonList(""), hashes("product:1", "a", "other:1", "b"));

        RedisDistanceWithMetrics metrics = evaluateSingle(ftSearch("*")).getRedisDistanceWithMetrics();

        assertEquals(2, metrics.getNumberOfEvaluatedKeys());
        assertEquals(H_MIN_VALUE, metrics.getDistance(), 1e-6);
    }

    @Test
    void testFtSearchOnUnknownIndexHasNoCandidates() {
        clientWithUnknownIndex(hashes("product:1", "redis"));

        RedisDistanceWithMetrics metrics = evaluateSingle(ftSearch("*")).getRedisDistanceWithMetrics();

        assertEquals(0, metrics.getNumberOfEvaluatedKeys());
        assertTrue(metrics.getDistance() > H_MIN_VALUE);
    }

    @Test
    void testFtSearchAsksTheClientForTheIndexInTheCommandAndOnlyForHashKeys() {
        ReflectionBasedRedisClient client = clientWith(Collections.singletonList("product:"), hashes("product:1", "a"));

        evaluateSingle(ftSearch("*"));

        verify(client).getIndexInfo(INDEX);
        verify(client).getKeysByType("hash");
        verify(client, never()).getKeysByType("set");
        verify(client, never()).getKeysByType("string");
    }

    @Test
    void testFtAggregateBuildsTheSameCandidatesAsFtSearch() {
        clientWith(Collections.singletonList("product:"),
                hashes("product:1", "redis handbook", "other:1", "redis"));

        RedisCommand aggregate = new RedisCommand(RedisCommand.RedisCommandType.FT_AGGREGATE,
                new String[]{INDEX, "*", "GROUPBY", "1", "@title"}, true, 1);
        RedisDistanceWithMetrics metrics = evaluateSingle(aggregate).getRedisDistanceWithMetrics();

        assertEquals(1, metrics.getNumberOfEvaluatedKeys());
        assertEquals(H_MIN_VALUE, metrics.getDistance(), 1e-6);
    }

    @Test
    void testFtAggregateGroupByFieldMissingFromIndexedDocuments() {
        clientWith(Collections.singletonList("product:"), hashes("product:1", "redis handbook"));

        RedisCommand aggregate = new RedisCommand(RedisCommand.RedisCommandType.FT_AGGREGATE,
                new String[]{INDEX, "*", "GROUPBY", "1", "@category"}, true, 1);
        RedisDistanceWithMetrics metrics = evaluateSingle(aggregate).getRedisDistanceWithMetrics();

        assertTrue(metrics.getDistance() > H_MIN_VALUE);
    }

    @Test
    void testFtSearchWhenTheClientFailsReturnsMaxDistance() {
        ReflectionBasedRedisClient client = mock(ReflectionBasedRedisClient.class);
        when(client.getIndexInfo(anyString())).thenThrow(new RuntimeException("connection lost"));
        handler.setRedisClient(client);

        RedisDistanceWithMetrics metrics = evaluateSingle(ftSearch("*")).getRedisDistanceWithMetrics();

        assertEquals(H_MAX_VALUE, metrics.getDistance(), 1e-6);
        assertEquals(0, metrics.getNumberOfEvaluatedKeys());
        assertTrue(metrics.isEvaluationFailure());
    }

    @Test
    void testFtSearchWithoutRedisClientReturnsMaxDistance() {
        RedisDistanceWithMetrics metrics = evaluateSingle(ftSearch("*")).getRedisDistanceWithMetrics();

        assertEquals(H_MAX_VALUE, metrics.getDistance(), 1e-6);
        assertTrue(metrics.isEvaluationFailure());
    }

    // ---------------------------------------------------------------------------------------
    // FT.SEARCH / FT.AGGREGATE: data generation - what gets registered as a failed command
    // ---------------------------------------------------------------------------------------

    @Test
    void testFtSearchRegistersFailedCommandWithIndexPrefixesAttributesAndFilters() {
        Map<String, RedisSearchFieldType> attributes = new LinkedHashMap<>();
        attributes.put("title", RedisSearchFieldType.TEXT);
        clientWith(Collections.singletonList("product:"), attributes, hashes("product:1", "mongodb handbook"));

        evaluateSingle(ftSearch("@title:redis"));

        List<RedisFailedCommand> failedCommands = handler.getExecutionDto().failedCommands;
        assertEquals(1, failedCommands.size());

        RedisFailedCommand failed = failedCommands.get(0);
        assertEquals("FT_SEARCH", failed.command);
        assertEquals(INDEX, failed.indexName);
        assertEquals(Collections.singletonList("product:"), failed.indexPrefixes);
        assertEquals(attributes, failed.indexAttributes);
        assertTrue(failed.groupByFields.isEmpty());

        assertEquals(1, failed.filters.size());
        RedisSearchFilterDto filter = failed.filters.get(0);
        assertEquals(RedisSearchFieldType.TEXT, filter.type);
        assertEquals("title", filter.field);
        assertEquals("redis", filter.term);
    }

    @Test
    void testFtSearchDoesNotRegisterFailedCommandWhenIndexIsUnknown() {
        clientWithUnknownIndex(hashes("product:1", "redis handbook"));

        evaluateSingle(ftSearch("@title:redis"));

        assertTrue(handler.getExecutionDto().failedCommands.isEmpty());
    }

    @Test
    void testFtSearchDoesNotRegisterFailedCommandForUnsupportedQueryGrammar() {
        clientWith(Collections.singletonList("product:"), hashes("product:1", "redis handbook"));

        evaluateSingle(ftSearch("@age:[25")); // malformed numeric range

        assertTrue(handler.getExecutionDto().failedCommands.isEmpty());
    }

    @Test
    void testFtAggregateFailedCommandCarriesGroupByFields() {
        clientWith(Collections.singletonList("product:"), hashes("product:1", "redis handbook"));

        RedisCommand aggregate = new RedisCommand(RedisCommand.RedisCommandType.FT_AGGREGATE,
                new String[]{INDEX, "*", "GROUPBY", "1", "@category"}, true, 1);
        evaluateSingle(aggregate);

        List<RedisFailedCommand> failedCommands = handler.getExecutionDto().failedCommands;
        assertEquals(1, failedCommands.size());
        assertEquals("FT_AGGREGATE", failedCommands.get(0).command);
        assertEquals(Collections.singletonList("category"), failedCommands.get(0).groupByFields);
    }

    @Test
    void testFtSearchDoesNotRegisterFailedCommandWhenTheQueryAlreadyMatches() {
        clientWith(Collections.singletonList("product:"), hashes("product:1", "redis handbook"));

        evaluateSingle(ftSearch("@title:redis"));

        assertTrue(handler.getExecutionDto().failedCommands.isEmpty());
    }
}
