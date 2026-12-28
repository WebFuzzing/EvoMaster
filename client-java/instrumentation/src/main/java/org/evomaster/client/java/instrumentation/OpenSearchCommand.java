package org.evomaster.client.java.instrumentation;

import java.io.Serializable;
import java.util.List;
import java.util.Objects;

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
        this.index = index;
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

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        OpenSearchCommand that = (OpenSearchCommand) o;
        return Objects.equals(index, that.index)
            && Objects.equals(method, that.method)
            && Objects.equals(queryJson, that.queryJson);
    }

    @Override
    public int hashCode() {
        return Objects.hash(index, method, queryJson);
    }
}
