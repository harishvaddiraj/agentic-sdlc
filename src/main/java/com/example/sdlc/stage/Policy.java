package com.example.sdlc.stage;

import com.example.sdlc.model.Artifacts.ChangeAction;
import com.example.sdlc.model.Artifacts.ChangeSet;
import com.example.sdlc.model.Artifacts.FileChange;
import com.example.sdlc.model.Artifacts.Task;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Deterministic guardrails on every change an agent proposes, applied before it reaches the workspace.
 * These are tripwires for reviewable mistakes, not a sandbox: pattern checks can be evaded.
 */
public final class Policy {
    public static final List<String> WRITABLE = List.of("src/main/", "src/test/", "docs/", "README.md", "openapi.yaml");
    private static final int MAX_FILES = 25;
    private static final int MAX_FILE_CHARS = 60_000;

    private static final Pattern SECRET = Pattern.compile(
            "AKIA[0-9A-Z]{16}|\\bsk-[A-Za-z0-9_-]{20,}|\\bAIza[A-Za-z0-9_-]{30,}|\\bxai-[A-Za-z0-9]{20,}|gh[pousr]_[A-Za-z0-9]{30,}|-----BEGIN [A-Z ]*PRIVATE KEY-----"
            + "|(?i)(password|secret|api[-_]?key)\\s*[:=]\\s*[\"'][^\"'${}\\s]{12,}[\"']");
    private static final Pattern DANGEROUS_API = Pattern.compile(
            "ProcessBuilder|Runtime\\s*\\.\\s*getRuntime|System\\s*\\.\\s*(exit|load)|ObjectInputStream|sun\\.misc|ScriptEngine");
    private static final Pattern DESTRUCTIVE_SQL = Pattern.compile(
            "(?i)\\b(drop\\s+(table|column|schema)|truncate\\b|delete\\s+from\\s+\\w+\\s*;)");
    private static final Pattern TEST_METHOD = Pattern.compile("@(Test|ParameterizedTest|RepeatedTest)\\b");
    private static final Pattern DISABLED_TEST = Pattern.compile("@Disabled|@Ignore\\b");

    private Policy() {}

    public static List<String> check(ChangeSet set, Task task, Path baseline) {
        List<String> v = new ArrayList<>();
        if (set.changes() == null || set.changes().isEmpty()) return List.of("CHG-00 change set is empty");
        if (set.changes().size() > MAX_FILES) v.add("CHG-01 more than " + MAX_FILES + " files in one task");
        for (FileChange c : set.changes()) checkFile(c, task, baseline, v);
        return v;
    }

    private static void checkFile(FileChange c, Task task, Path baseline, List<String> v) {
        String path = c.path() == null ? "" : c.path();
        Path existing;
        try {
            existing = Workspace.resolve(baseline, path);
        } catch (IllegalArgumentException e) {
            v.add("SEC-01 path escapes the workspace: " + path);
            return;
        }
        // Compare the canonical form, so "src/main/../../build.gradle" cannot pass as "src/main/".
        if (!baseline.toAbsolutePath().normalize().relativize(existing).toString().replace('\\', '/').equals(path)) {
            v.add("SEC-01 path is not canonical: " + path);
            return;
        }
        if (WRITABLE.stream().noneMatch(p -> covers(p, path))) {
            v.add("CHG-02 protected path (build, CI and wrapper files need a human change): " + path);
        }
        if (task.ownedPaths().stream().noneMatch(p -> covers(p, path))) {
            v.add("CHG-03 outside the paths this task owns: " + path);
        }
        boolean exists = Files.exists(existing);
        if (path.contains("/db/migration/") && exists) {
            v.add("CHG-04 applied migrations are immutable; add a new version instead of editing " + path);
        }
        if (c.action() == ChangeAction.DELETE) {
            if (path.startsWith("src/test/")) v.add("CHG-05 deleting an existing test: " + path);
            return;
        }
        String content = c.content() == null ? "" : c.content();
        if (content.isBlank()) v.add("CHG-06 empty content: " + path);
        if (content.length() > MAX_FILE_CHARS) v.add("CHG-07 file too large to review: " + path);
        if (SECRET.matcher(content).find()) v.add("SEC-02 possible hard-coded secret: " + path);
        if (path.endsWith(".java") && DANGEROUS_API.matcher(content).find()) v.add("SEC-03 forbidden API: " + path);
        if (path.endsWith(".sql") && DESTRUCTIVE_SQL.matcher(content).find()) v.add("CMP-01 destructive SQL: " + path);
        if (path.startsWith("src/test/") && DISABLED_TEST.matcher(content).find()) v.add("CMP-02 disabled test: " + path);
        if (path.startsWith("src/test/") && exists && testCount(content) < testCount(read(existing))) {
            v.add("CMP-03 an existing test file lost tests: " + path);
        }
    }

    private static long testCount(String source) { return TEST_METHOD.matcher(source).results().count(); }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static boolean covers(String owned, String path) {
        return owned.endsWith("/") ? path.startsWith(owned) : path.equals(owned);
    }
}
