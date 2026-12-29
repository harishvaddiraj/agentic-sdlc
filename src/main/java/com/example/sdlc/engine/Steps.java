package com.example.sdlc.engine;

import java.util.List;
import java.util.Map;

/** Extension points the engine calls, and the signals they use to steer it. */
public final class Steps {
    private Steps() {}

    @FunctionalInterface
    public interface Handler { Object run(NodeContext ctx) throws Exception; }

    /** Returns violations; empty means the gate passes. Entry gates receive a null output. */
    @FunctionalInterface
    public interface Gate { List<String> check(NodeContext ctx, Object output); }

    /** Rebuilds the graph when the plan changes. */
    @FunctionalInterface
    public interface Expander { List<NodeSpec> expand(List<NodeSpec> current, Object plan); }

    @FunctionalInterface
    public interface HighImpact { boolean test(NodeContext ctx, Object output); }

    /** Output is valid but a person must supply information before it can be used. */
    @FunctionalInterface
    public interface InputNeeded { List<String> questions(Object output); }

    /** The fault lies upstream: send feedback to those nodes and redo them. */
    public static class RepairNeeded extends RuntimeException {
        public final Map<String, String> feedbackByNode;

        public RepairNeeded(String message, Map<String, String> feedbackByNode) {
            super(message);
            this.feedbackByNode = Map.copyOf(feedbackByNode);
        }
    }

    /** Retrying cannot help, for example an integrity failure. */
    public static class Fatal extends RuntimeException {
        public Fatal(String message) { super(message); }
    }
}
