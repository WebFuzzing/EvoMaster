package org.evomaster.client.java.instrumentation;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

public class OpenSearchCommand implements Serializable {
    /**
     * Comma-separated list of index names to search; <code>_all</code> or
     * empty string to performs operations on all indices
     */
    private final List<String> index;

    /**
     * Name of the operation that was executed
     */
    private final String method;

    /**
     * JSON representation of the executed operation query.
     *
     * This is intentionally stored as a String because OpenSearch client query
     * objects are JSON-serializable, but are not Java-serializable.
     */
    private final String queryJson;

    /**
     * Elapsed execution time
     */
    private final long executionTime;

    public OpenSearchCommand(List<String> index, String method, String queryJson, long executionTime) {
        this.index = index == null ? null : new ArrayList<>(index);
        this.method = method;
        this.queryJson = queryJson;
        this.executionTime = executionTime;
    }

    public  String getMethod() {
        return method;
    }

    public String getQuery() {
        return queryJson;
    }

    public List<String> getIndex() {
        return index;
    }

    public long getExecutionTime() {
        return executionTime;
    }
}
