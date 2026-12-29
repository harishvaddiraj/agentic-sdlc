package com.example.sdlc.stage;

import com.example.sdlc.engine.Json;
import com.example.sdlc.model.Artifacts.ChangeAction;
import com.example.sdlc.model.Artifacts.ChangeSet;
import com.example.sdlc.model.Artifacts.FileChange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Stream;

/** Source-tree operations. Build output is never copied or hashed. */
public final class Workspace {
    private static final Set<String> IGNORED = Set.of(".gradle", "build", ".git", ".DS_Store");

    private Workspace() {}

    public static SortedMap<String, Path> files(Path root) throws IOException {
        SortedMap<String, Path> out = new TreeMap<>();
        if (!Files.exists(root)) return out;
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)).toList()) {
                Path rel = root.relativize(p);
                boolean skip = false;
                for (Path part : rel) skip |= IGNORED.contains(part.toString());
                if (!skip) out.put(rel.toString().replace('\\', '/'), p);
            }
        }
        return out;
    }

    public static void copy(Path from, Path to) throws IOException {
        for (var e : files(from).entrySet()) {
            Path target = to.resolve(e.getKey());
            Files.createDirectories(target.getParent());
            Files.copy(e.getValue(), target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    public static void delete(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }

    public static void reset(Path workspace, Path baseline) throws IOException {
        delete(workspace);
        Files.createDirectories(workspace);
        copy(baseline, workspace);
    }

    public static void apply(Path workspace, ChangeSet set) throws IOException {
        for (FileChange c : set.changes()) {
            Path target = resolve(workspace, c.path());
            if (c.action() == ChangeAction.DELETE) {
                Files.deleteIfExists(target);
            } else {
                Files.createDirectories(target.getParent());
                Files.writeString(target, c.content());
            }
        }
    }

    public static Path resolve(Path root, String relative) {
        Path base = root.toAbsolutePath().normalize();
        Path p = base.resolve(relative).normalize();
        if (!p.startsWith(base) || p.equals(base)) throw new IllegalArgumentException("Path escapes workspace: " + relative);
        return p;
    }

    public static String treeHash(Path root) throws IOException {
        SortedMap<String, String> hashes = new TreeMap<>();
        for (var e : files(root).entrySet()) hashes.put(e.getKey(), Json.sha256(Files.readAllBytes(e.getValue())));
        return Json.hash(hashes);
    }

    /** Text sources for prompts. Fails rather than silently truncating what an agent sees. */
    public static String render(Path root, int maxChars) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (var e : files(root).entrySet()) {
            if (!e.getKey().matches(".*\\.(java|sql|ya?ml|md|gradle|properties)")) continue;
            sb.append("\n=== ").append(e.getKey()).append(" ===\n")
              .append(Files.readString(e.getValue(), StandardCharsets.UTF_8));
        }
        if (sb.length() > maxChars) {
            throw new IllegalStateException("Codebase exceeds the " + maxChars + " character prompt budget");
        }
        return sb.toString();
    }

    public static List<String> changed(Path before, Path after) throws IOException {
        var a = files(before);
        var b = files(after);
        var all = new java.util.TreeSet<>(a.keySet());
        all.addAll(b.keySet());
        List<String> out = new java.util.ArrayList<>();
        for (String f : all) {
            if (!a.containsKey(f)) out.add("A " + f);
            else if (!b.containsKey(f)) out.add("D " + f);
            else if (Files.mismatch(a.get(f), b.get(f)) != -1) out.add("M " + f);
        }
        return out;
    }
}
