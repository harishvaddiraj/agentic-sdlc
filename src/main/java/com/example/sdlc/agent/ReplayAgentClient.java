package com.example.sdlc.agent;

import com.example.sdlc.engine.Json;
import com.example.sdlc.model.Artifacts.ChangeAction;
import com.example.sdlc.model.Artifacts.ChangeSet;
import com.example.sdlc.model.Artifacts.FileChange;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Serves checked-in agent responses, so the system runs with no credentials. Only the model is replaced:
 * gates, builds, tests, approvals and release all execute for real.
 *
 * <p>Layout: {@code <scenario>/replay/<node>/<n>.json}, or {@code <n>/files/**} for code. Invocation n uses
 * the highest recorded response at or below n.
 */
public final class ReplayAgentClient implements AgentClient {
    private final Path scenarios;

    public ReplayAgentClient(Path scenarios) { this.scenarios = scenarios; }

    @Override
    public <T> Response<T> call(Request r, Class<T> type) throws IOException {
        Path dir = scenarios.resolve(r.scenario()).resolve("replay").resolve(r.node().replace(':', '_'));
        for (int n = r.invocation(); n >= 1; n--) {
            Path json = dir.resolve(n + ".json");
            if (Files.exists(json)) return new Response<>(Json.MAPPER.readValue(Files.readString(json), type), 0);
            Path tree = dir.resolve(n + "/files");
            if (Files.isDirectory(tree)) return new Response<>(type.cast(readTree(tree)), 0);
        }
        throw new IllegalStateException("No replay response for " + r.node() + " in scenario '" + r.scenario()
                + "'. Custom requirements need --live.");
    }

    private static ChangeSet readTree(Path tree) throws IOException {
        List<FileChange> changes = new ArrayList<>();
        try (Stream<Path> s = Files.walk(tree)) {
            for (Path p : s.filter(Files::isRegularFile).sorted().toList()) {
                if (p.getFileName().toString().equals(".DS_Store")) continue;
                changes.add(new FileChange(tree.relativize(p).toString().replace('\\', '/'), ChangeAction.WRITE, Files.readString(p)));
            }
        }
        return new ChangeSet("Replayed response", changes);
    }
}
