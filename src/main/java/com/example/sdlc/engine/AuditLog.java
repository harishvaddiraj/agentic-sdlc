package com.example.sdlc.engine;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Append-only JSONL. Each event carries the previous event's hash, so edits and reordering are detectable. */
public final class AuditLog {
    public record Event(long seq, Instant at, String type, String node, String actor, Map<String, Object> data,
                        String prevHash, String hash) {
        String computeHash() {
            return Json.hash(List.of(seq, at.toString(), type, node, actor, data, prevHash));
        }
    }

    private static final String GENESIS = "0".repeat(64);
    private final Path file;
    private final Clock clock;
    private long nextSeq;
    private String lastHash = GENESIS;

    public AuditLog(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
        List<Event> existing = read(file);
        if (!existing.isEmpty()) {
            nextSeq = existing.getLast().seq() + 1;
            lastHash = existing.getLast().hash();
        }
    }

    public synchronized void record(String type, String node, String actor, Map<String, Object> data) {
        Event draft = new Event(nextSeq, clock.instant(), type, node == null ? "-" : node, actor, data, lastHash, "");
        Event e = new Event(draft.seq(), draft.at(), draft.type(), draft.node(), actor, data, lastHash, draft.computeHash());
        try {
            Files.writeString(file, Json.write(e) + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new UncheckedIOException("Audit write failed; refusing to continue unaudited", ex);
        }
        nextSeq++;
        lastHash = e.hash();
    }

    public List<Event> events() { return read(file); }

    /** Returns null when the chain is intact, otherwise a description of the first break. */
    public static String verify(Path file) {
        String prev = GENESIS;
        long seq = 0;
        for (Event e : read(file)) {
            if (e.seq() != seq || !e.prevHash().equals(prev) || !e.computeHash().equals(e.hash())) {
                return "Audit chain broken at event " + seq;
            }
            prev = e.hash();
            seq++;
        }
        return null;
    }

    public static List<Event> read(Path file) {
        if (!Files.exists(file)) return List.of();
        try {
            return Files.readAllLines(file).stream().map(l -> Json.MAPPER.readValue(l, Event.class)).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
