package com.example.sdlc.engine;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Durable state of one run. Only the engine's coordinator thread mutates it. */
public class RunState {
    public enum Status { ACTIVE, WAITING_FOR_APPROVAL, WAITING_FOR_INPUT, COMPLETED, FAILED, SAFE_STOPPED, REJECTED }

    public enum NodeStatus { PENDING, RUNNING, AWAITING_APPROVAL, AWAITING_INPUT, SUCCEEDED, FAILED }

    public static class Node {
        public NodeStatus status = NodeStatus.PENDING;
        /** Attempts in the current activation; reset when the node is invalidated. */
        public int attempts;
        /** Total executions over the life of the run. */
        public int invocations;
        public int version;
        public boolean onFallback;
        public String inputHash;
        public String outputHash;
        public String approvedHash;
        public List<String> feedback = new ArrayList<>();
    }

    public String id;
    public String scenario;
    public String mode;
    public String requirement;
    public String baselineHash;
    public Status status = Status.ACTIVE;
    public String statusReason;
    public Instant createdAt;
    public int repairCycles;
    public long tokens;
    public List<String> humanInputs = new ArrayList<>();
    public List<String> injectedFaults = new ArrayList<>();
    public List<NodeSpec> graph = new ArrayList<>();
    public Map<String, Node> nodes = new LinkedHashMap<>();

    public Node node(String nodeId) { return nodes.computeIfAbsent(nodeId, k -> new Node()); }
}
