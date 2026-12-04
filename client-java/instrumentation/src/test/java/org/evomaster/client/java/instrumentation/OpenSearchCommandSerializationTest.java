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

import static org.junit.jupiter.api.Assertions.assertEquals;

class OpenSearchCommandSerializationTest {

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
