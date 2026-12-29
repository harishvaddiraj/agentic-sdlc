package com.example.sdlc.agent;

/** The only seam through which a model is reached. Implementations: live models, or replay. */
public interface AgentClient {
    /** @param model the model to use, or null when no model is involved (replay) */
    record Request(String scenario, String runId, String node, int invocation, ModelRouter.Model model, String system, String user) {}

    record Response<T>(T value, long tokens) {}

    <T> Response<T> call(Request request, Class<T> type) throws Exception;
}
