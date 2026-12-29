package com.example.sdlc.engine;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;

/** File-backed store. Every artifact version is kept, which is what makes decision lineage inspectable. */
public final class RunStore {
    private final Path root;
    private final Clock clock;

    public RunStore(Path root, Clock clock) {
        this.root = root.toAbsolutePath().normalize();
        this.clock = clock;
    }

    public Path dir(String runId) {
        if (!runId.matches("[A-Za-z0-9-]+")) throw new IllegalArgumentException("Invalid run id");
        return root.resolve(runId);
    }

    public Path root() { return root; }

    public Clock clock() { return clock; }

    public AuditLog audit(String runId) { return new AuditLog(dir(runId).resolve("audit.jsonl"), clock); }

    public Path stopFile(String runId) { return dir(runId).resolve("STOP"); }

    public void save(RunState run) {
        try {
            Path dir = Files.createDirectories(dir(run.id));
            Path tmp = dir.resolve("state.json.tmp");
            Files.writeString(tmp, Json.pretty(run));
            Files.move(tmp, dir.resolve("state.json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public RunState load(String runId) {
        Path file = dir(runId).resolve("state.json");
        if (!Files.exists(file)) throw new IllegalArgumentException("No such run: " + runId);
        try {
            return Json.MAPPER.readValue(Files.readString(file), RunState.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void writeArtifact(String runId, String node, int version, Object value) {
        try {
            Path f = artifact(runId, node, version);
            Files.createDirectories(f.getParent());
            Files.writeString(f, Json.pretty(value));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public <T> T readArtifact(String runId, String node, int version, Class<T> type) {
        try {
            return Json.MAPPER.readValue(Files.readString(artifact(runId, node, version)), type);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Path artifact(String runId, String node, int version) {
        return dir(runId).resolve("artifacts").resolve(node.replace(':', '_')).resolve("v" + version + ".json");
    }

    /** Stops two processes from driving, approving or amending the same run at once. */
    public AutoCloseable lock(String runId) {
        try {
            FileChannel ch = FileChannel.open(Files.createDirectories(dir(runId)).resolve(".lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock;
            try {
                lock = ch.tryLock();
            } catch (OverlappingFileLockException e) {
                lock = null;
            }
            if (lock == null) {
                ch.close();
                throw new IllegalStateException("Run " + runId + " is in use by another process");
            }
            return ch;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
