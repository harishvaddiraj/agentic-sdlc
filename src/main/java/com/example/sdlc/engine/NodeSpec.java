package com.example.sdlc.engine;

import com.example.sdlc.model.Artifacts.Task;
import java.util.List;

/** Immutable definition of one step in the dependency graph. */
public record NodeSpec(String id, String handler, List<String> dependsOn, List<String> entryGates,
                       List<String> exitGates, Approval approval, int maxAttempts, String fallback, Task task) {

    public enum Approval {
        NONE,
        /** The produced artifact must be approved before anything downstream may start. */
        OUTPUT,
        /** As OUTPUT, but only when the approval policy judges the artifact high-impact. */
        OUTPUT_IF_HIGH_IMPACT,
        /** Approval is needed before the step runs, because running it has side effects. */
        BEFORE_EXECUTION
    }

    public static NodeSpec of(String id, String... dependsOn) {
        return new NodeSpec(id, id, List.of(dependsOn), List.of(), List.of(), Approval.NONE, 1, null, null);
    }

    public NodeSpec handledBy(String name) {
        return new NodeSpec(id, name, dependsOn, entryGates, exitGates, approval, maxAttempts, fallback, task);
    }

    public NodeSpec entry(String... gates) {
        return new NodeSpec(id, handler, dependsOn, List.of(gates), exitGates, approval, maxAttempts, fallback, task);
    }

    public NodeSpec exit(String... gates) {
        return new NodeSpec(id, handler, dependsOn, entryGates, List.of(gates), approval, maxAttempts, fallback, task);
    }

    public NodeSpec approval(Approval value) {
        return new NodeSpec(id, handler, dependsOn, entryGates, exitGates, value, maxAttempts, fallback, task);
    }

    public NodeSpec attempts(int value) {
        return new NodeSpec(id, handler, dependsOn, entryGates, exitGates, approval, value, fallback, task);
    }

    public NodeSpec fallbackTo(String name) {
        return new NodeSpec(id, handler, dependsOn, entryGates, exitGates, approval, maxAttempts, name, task);
    }

    public NodeSpec forTask(Task value) {
        return new NodeSpec(id, handler, dependsOn, entryGates, exitGates, approval, maxAttempts, fallback, value);
    }
}
