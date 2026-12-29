package com.example.sdlc.engine;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A validated DAG, held in topological order. Construction fails on cycles or unknown dependencies. */
public final class Graph {
    private final Map<String, NodeSpec> ordered = new LinkedHashMap<>();

    public Graph(Collection<NodeSpec> specs) {
        Map<String, NodeSpec> byId = new LinkedHashMap<>();
        for (NodeSpec s : specs) {
            if (byId.put(s.id(), s) != null) throw new IllegalArgumentException("Duplicate node: " + s.id());
        }
        Set<String> visiting = new LinkedHashSet<>();
        byId.keySet().forEach(id -> visit(id, byId, visiting));
    }

    private void visit(String id, Map<String, NodeSpec> byId, Set<String> visiting) {
        if (ordered.containsKey(id)) return;
        NodeSpec spec = byId.get(id);
        if (spec == null) throw new IllegalArgumentException("Unknown dependency: " + id);
        if (!visiting.add(id)) throw new IllegalArgumentException("Cycle through: " + visiting);
        spec.dependsOn().forEach(d -> visit(d, byId, visiting));
        visiting.remove(id);
        ordered.put(id, spec);
    }

    public List<NodeSpec> nodes() { return new ArrayList<>(ordered.values()); }

    public NodeSpec node(String id) {
        NodeSpec s = ordered.get(id);
        if (s == null) throw new IllegalArgumentException("No such node: " + id);
        return s;
    }

    /** All transitive dependencies, in topological order. */
    public List<String> ancestors(String id) {
        Set<String> found = new LinkedHashSet<>();
        collect(id, found);
        return ordered.keySet().stream().filter(found::contains).toList();
    }

    private void collect(String id, Set<String> found) {
        for (String d : node(id).dependsOn()) if (found.add(d)) collect(d, found);
    }
}
