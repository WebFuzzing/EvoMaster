package org.evomaster.client.java.instrumentation;

import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.evomaster.client.java.instrumentation.coverage.methodreplacement.thirdpartyclasses.OpenSearchClientClassReplacement;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectInputStream;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class OpenSearchCommandSerializationTest {

    @Test
    void commandsWithSameIndexMethodAndQueryAreEqualAndDeduplicated() {
        OpenSearchCommand first = new OpenSearchCommand(
            Collections.singletonList("people"), "search", "{\"term\":{\"name\":\"Alice\"}}", 10L);
        OpenSearchCommand sameQueryDifferentDuration = new OpenSearchCommand(
            Collections.singletonList("people"), "search", "{\"term\":{\"name\":\"Alice\"}}", 20L);

        assertEquals(first, sameQueryDifferentDuration);
        assertEquals(first.hashCode(), sameQueryDifferentDuration.hashCode());

        Set<OpenSearchCommand> commands = new HashSet<>();
        commands.add(first);
        commands.add(sameQueryDifferentDuration);
        assertEquals(1, commands.size());

        assertNotEquals(first, new OpenSearchCommand(
            Collections.singletonList("people"), "search", "{\"term\":{\"name\":\"Bob\"}}", 10L));
        assertNotEquals(first, new OpenSearchCommand(
            Collections.singletonList("other"), "search", "{\"term\":{\"name\":\"Alice\"}}", 10L));
        assertNotEquals(first, new OpenSearchCommand(
            Collections.singletonList("people"), "get", "{\"term\":{\"name\":\"Alice\"}}", 10L));
    }

    @Test
    void commandWithRealOpenSearchQueryJsonIsJavaSerializable() throws Exception {
        Query query = Query.of(q -> q.term(t -> t
            .field("name")
            .value(FieldValue.of("Alice"))));

        SearchRequest request = new SearchRequest.Builder()
            .index("people")
            .query(query)
            .build();

        Method getQueryJson = OpenSearchClientClassReplacement.class
            .getDeclaredMethod("getQueryJson", Object.class);
        getQueryJson.setAccessible(true);
        String queryJson = (String) getQueryJson.invoke(null, request);

        assertEquals(query.toJsonString(), queryJson);

        OpenSearchCommand command = new OpenSearchCommand(
            Collections.singletonList("people"),
            "search",
            queryJson,
            1L
        );

        byte[] serialized;
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             ObjectOutputStream output = new ObjectOutputStream(bytes)) {
            output.writeObject(command);
            serialized = bytes.toByteArray();
        }

        try (ObjectInputStream input = new ObjectInputStream(new ByteArrayInputStream(serialized))) {
            OpenSearchCommand copy = (OpenSearchCommand) input.readObject();
            assertEquals(queryJson, copy.getQuery());
        }
    }
}
