package com.example.sdlc.stage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Runs builds with an allow-listed environment, so model credentials never reach generated code. */
public final class ProcessRunner {
    public record Result(int exitCode, String output) {}

    private static final List<String> INHERITED = List.of("PATH", "HOME", "JAVA_HOME", "TMPDIR", "LANG", "SystemRoot");

    private ProcessRunner() {}

    public static Process start(List<String> cmd, Path dir, Path log, Map<String, String> env) throws IOException {
        Files.createDirectories(log.getParent());
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        Map<String, String> inherited = Map.copyOf(pb.environment());
        pb.environment().clear();
        INHERITED.forEach(k -> { if (inherited.containsKey(k)) pb.environment().put(k, inherited.get(k)); });
        pb.environment().putAll(env);
        return pb.start();
    }

    public static Result run(List<String> cmd, Path dir, Path log, Duration timeout) throws IOException, InterruptedException {
        Process p = start(cmd, dir, log, Map.of());
        if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            kill(p);
            throw new IOException("Timed out after " + timeout + ": " + cmd);
        }
        return new Result(p.exitValue(), Files.readString(log));
    }

    public static void kill(Process p) throws InterruptedException {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroy();
        if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly();
    }
}
