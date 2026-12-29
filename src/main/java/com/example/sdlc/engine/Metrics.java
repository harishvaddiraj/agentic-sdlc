package com.example.sdlc.engine;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Derived purely from the audit log, so the numbers can be recomputed and cannot drift from the record. */
public final class Metrics {
    private Metrics() {}

    public static Map<String, Object> of(List<AuditLog.Event> events) {
        long ok = count(events, "NODE_SUCCEEDED");
        long failed = count(events, "NODE_FAILED");
        Map<String, Instant> brokenSince = new HashMap<>();
        Duration recovery = Duration.ZERO;
        int recoveries = 0;
        Duration active = Duration.ZERO;
        Instant driveStart = null;
        for (AuditLog.Event e : events) {
            switch (e.type()) {
                case "NODE_FAILED" -> brokenSince.putIfAbsent(e.node(), e.at());
                case "NODE_SUCCEEDED" -> {
                    Instant since = brokenSince.remove(e.node());
                    if (since != null) {
                        recovery = recovery.plus(Duration.between(since, e.at()));
                        recoveries++;
                    }
                }
                case "DRIVE_STARTED" -> driveStart = e.at();
                default -> {
                    if (e.type().startsWith("RUN_") && driveStart != null) {
                        active = active.plus(Duration.between(driveStart, e.at()));
                        driveStart = null;
                    }
                }
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("executions", ok + failed);
        m.put("executionSuccessRate", ok + failed == 0 ? 0 : Math.round(1000.0 * ok / (ok + failed)) / 1000.0);
        m.put("retries", count(events, "NODE_RETRY"));
        m.put("repairCycles", count(events, "REPAIR_SCHEDULED"));
        m.put("fallbacks", count(events, "NODE_FALLBACK"));
        m.put("rollbacks", count(events, "ROLLBACK"));
        m.put("replans", count(events, "GRAPH_REPLANNED"));
        m.put("policyBlocks", events.stream().filter(e -> e.type().equals("GATE_FAILED") && e.actor().equals("gate:policy")).count());
        m.put("approvals", count(events, "APPROVED"));
        m.put("recoveries", recoveries);
        m.put("mttrSeconds", recoveries == 0 ? 0 : recovery.toMillis() / recoveries / 1000.0);
        m.put("endToEndSeconds", events.isEmpty() ? 0
                : Duration.between(events.getFirst().at(), events.getLast().at()).toMillis() / 1000.0);
        m.put("activeSeconds", active.toMillis() / 1000.0);
        return m;
    }

    private static long count(List<AuditLog.Event> events, String type) {
        return events.stream().filter(e -> e.type().equals(type)).count();
    }
}
