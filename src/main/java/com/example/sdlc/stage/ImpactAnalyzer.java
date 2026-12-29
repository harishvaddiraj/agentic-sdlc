package com.example.sdlc.stage;

import com.example.sdlc.model.Artifacts.Impact;
import com.example.sdlc.model.Artifacts.Module;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds a who-uses-whom map of the baseline from source text. It matches type names, so it
 * over-approximates (a mention in a comment counts) and cannot see reflection or bean wiring by interface.
 */
public final class ImpactAnalyzer {
    private static final Pattern MAPPING = Pattern.compile("@(Get|Post|Put|Patch|Delete)Mapping(?:\\(\\s*\"([^\"]*)\")?");
    private static final Pattern BASE = Pattern.compile("@RequestMapping\\(\\s*\"([^\"]*)\"");

    private ImpactAnalyzer() {}

    public static Impact analyze(Path baseline) throws IOException {
        Map<String, String> java = new LinkedHashMap<>();
        List<String> migrations = new ArrayList<>();
        for (var e : Workspace.files(baseline).entrySet()) {
            if (e.getKey().endsWith(".java")) java.put(e.getKey(), Files.readString(e.getValue()));
            if (e.getKey().contains("/db/migration/")) migrations.add(e.getKey());
        }
        List<Module> modules = new ArrayList<>();
        List<String> endpoints = new ArrayList<>();
        java.forEach((path, source) -> {
            Pattern type = Pattern.compile("\\b" + Pattern.quote(typeName(path)) + "\\b");
            modules.add(new Module(path, java.entrySet().stream()
                    .filter(o -> !o.getKey().equals(path) && type.matcher(o.getValue()).find())
                    .map(Map.Entry::getKey).toList()));
            Matcher base = BASE.matcher(source);
            String prefix = base.find() ? base.group(1) : "";
            Matcher m = MAPPING.matcher(source);
            while (m.find()) {
                endpoints.add(m.group(1).toUpperCase() + " " + prefix + (m.group(2) == null ? "" : m.group(2)) + " -> " + typeName(path));
            }
        });
        boolean brownfield = java.keySet().stream().filter(p -> p.startsWith("src/main/")).count() > 1;
        return new Impact(brownfield, modules, endpoints, migrations);
    }

    /** Everything that directly or transitively uses the given files. */
    public static List<String> blastRadius(Impact impact, Collection<String> paths) {
        Map<String, List<String>> usedBy = new LinkedHashMap<>();
        impact.modules().forEach(m -> usedBy.put(m.path(), m.usedBy()));
        TreeSet<String> seen = new TreeSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>(paths);
        while (!queue.isEmpty()) {
            for (String user : usedBy.getOrDefault(queue.poll(), List.of())) if (seen.add(user)) queue.add(user);
        }
        paths.forEach(seen::remove);
        return List.copyOf(seen);
    }

    /** Existing endpoints whose controller is changed, or uses something that is. */
    public static List<String> affectedEndpoints(Impact impact, Collection<String> paths) {
        List<String> touched = new ArrayList<>(paths);
        touched.addAll(blastRadius(impact, paths));
        List<String> types = touched.stream().map(ImpactAnalyzer::typeName).toList();
        return impact.endpoints().stream().filter(e -> types.contains(e.substring(e.lastIndexOf(' ') + 1))).toList();
    }

    static String typeName(String path) {
        return path.substring(path.lastIndexOf('/') + 1).replace(".java", "");
    }
}
