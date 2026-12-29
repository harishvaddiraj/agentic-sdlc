package com.example.sdlc.engine;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** Immutable view handed to a worker. It never exposes the mutable RunState. */
public record NodeContext(String runId, String scenario, String requirement, List<String> humanInputs,
                          List<String> injectedFaults, NodeSpec spec, Graph graph, int attempt, int invocation,
                          List<String> feedback, Map<String, Integer> versions, RunStore store, AuditLog audit,
                          AtomicLong tokens) {

    /** Reads an upstream artifact. Only declared ancestors are visible, so hidden coupling fails loudly. */
    public <T> T upstream(String node, Class<T> type) {
        Integer v = versions.get(node);
        if (v == null) throw new IllegalStateException(spec.id() + " reads '" + node + "' without depending on it");
        return store.readArtifact(runId, node, v, type);
    }

    public Path dir() { return store.dir(runId); }

    public Path baseline() { return dir().resolve("baseline"); }

    public Path workspace() { return dir().resolve("workspace"); }

    public boolean fault(String name) { return injectedFaults.contains(name); }
}
