package com.example.sdlc.agent;

/** The only seam through which a model is reached. Implementations: live Claude, or replay. */
public interface AgentClient {
    record Request(String scenario, String runId, String node, int invocation, String system, String user) {}

    record Response<T>(T value, long tokens) {}

    <T> Response<T> call(Request request, Class<T> type) throws Exception;
}
