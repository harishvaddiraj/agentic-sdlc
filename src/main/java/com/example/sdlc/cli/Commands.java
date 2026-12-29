package com.example.sdlc.cli;

import com.example.sdlc.cli.SdlcApplication.EngineFactory;
import com.example.sdlc.cli.SdlcApplication.Settings;
import com.example.sdlc.engine.AuditLog;
import com.example.sdlc.engine.Json;
import com.example.sdlc.engine.Metrics;
import com.example.sdlc.engine.RunState;
import com.example.sdlc.engine.RunState.NodeStatus;
import com.example.sdlc.engine.RunState.Status;
import com.example.sdlc.engine.RunStore;
import com.example.sdlc.engine.WorkflowEngine;
import com.example.sdlc.stage.StageRegistry;
import com.example.sdlc.stage.SummaryWriter;
import com.example.sdlc.stage.Workspace;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Command line. By default a run stops at every human checkpoint and prints how to continue. */
final class Commands {
    /** scripted* fields are only used with --auto-approve, to demonstrate a run unattended. */
    record Scenario(String requirement, String baseline, String scriptedAnswer, String scriptedAmendment) {}

    private static final String AUTO = "auto-approver (demo, not a human)";
    private static final String USAGE = """
            Usage: ./sdlc <command>
              run <scenario> [--live] [--auto-approve] [--requirement "text"] [--inject release|review]
              show <run> [step]                      state, or one step's latest artifact
              approve <run> <step> --as <name>       approve and continue
              reject <run> <step> --as <name> --reason "text"
              answer <run> "text" --as <name>        answer questions, or change the requirement mid-run
              resume <run>                           continue after a stop or crash
              stop <run>                             safe-stop once in-flight steps finish
              metrics <run>  |  audit <run>""";

    private final Settings settings;
    private final RunStore store;
    private final EngineFactory engines;

    Commands(Settings settings, RunStore store, EngineFactory engines) {
        this.settings = settings;
        this.store = store;
        this.engines = engines;
    }

    int execute(String... raw) throws Exception {
        List<String> args = new ArrayList<>(List.of(raw));
        boolean live = args.remove("--live");
        boolean auto = args.remove("--auto-approve");
        String actor = option(args, "--as");
        String reason = option(args, "--reason");
        String requirement = option(args, "--requirement");
        List<String> faults = new ArrayList<>();
        for (String f = option(args, "--inject"); f != null; f = option(args, "--inject")) {
            if (!List.of("release", "review").contains(f)) throw new IllegalArgumentException("Unknown fault: " + f);
            faults.add(f);
        }
        if (args.size() < 2) {
            System.out.println(USAGE);
            return 2;
        }
        String id = args.get(1);
        switch (args.getFirst()) {
            case "run" -> {
                // Fails on a missing API key before a run is created.
                engines.create(live ? "live" : "replay");
                return drive(create(id, live, requirement, faults), auto);
            }
            case "resume" -> {
                Files.deleteIfExists(store.stopFile(id));
                return drive(id, auto);
            }
            case "approve" -> {
                engine(id).approve(id, arg(args, 2), actor);
                return drive(id, auto);
            }
            case "reject" -> {
                if (reason == null) throw new IllegalArgumentException("--reason is required");
                RunState run = engine(id).reject(id, arg(args, 2), actor, reason);
                return run.status == Status.REJECTED ? report(run) : drive(id, auto);
            }
            case "answer" -> {
                engine(id).amend(id, actor, arg(args, 2));
                return drive(id, auto);
            }
            case "stop" -> {
                store.load(id);
                Files.writeString(store.stopFile(id), "stop");
                System.out.println("Stop requested.");
            }
            case "show" -> {
                RunState run = store.load(id);
                if (args.size() > 2) System.out.println(Files.readString(store.artifact(id, args.get(2), run.node(args.get(2)).version)));
                else report(run);
            }
            case "metrics" -> System.out.println(Json.pretty(Metrics.of(store.audit(id).events())));
            case "audit" -> {
                Path file = store.dir(id).resolve("audit.jsonl");
                AuditLog.read(file).forEach(e -> System.out.printf("%4d %s %-20s %-14s %s %s%n", e.seq(), e.at(), e.type(), e.node(), e.actor(), e.data()));
                String broken = AuditLog.verify(file);
                System.out.println(broken == null ? "Audit chain intact." : broken);
                return broken == null ? 0 : 1;
            }
            default -> {
                System.out.println(USAGE);
                return 2;
            }
        }
        return 0;
    }

    private Scenario scenario(String name) throws Exception {
        Path file = settings.scenarios().resolve(name).resolve("scenario.json");
        if (!name.matches("[a-z-]+") || !Files.exists(file)) throw new IllegalArgumentException("Unknown scenario: " + name);
        return Json.MAPPER.readValue(Files.readString(file), Scenario.class);
    }

    private String create(String name, boolean live, String requirement, List<String> faults) throws Exception {
        Scenario sc = scenario(name);
        if (requirement != null && !live) throw new IllegalArgumentException("--requirement needs --live; replay can only answer its own request");
        RunState run = new RunState();
        run.createdAt = store.clock().instant();
        run.id = name + "-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(run.createdAt)
                + "-" + UUID.randomUUID().toString().substring(0, 4);
        run.scenario = name;
        run.mode = live ? "live" : "replay";
        run.requirement = requirement == null ? sc.requirement() : requirement;
        run.injectedFaults = faults;
        run.graph = new ArrayList<>(StageRegistry.skeleton());
        run.graph.forEach(s -> run.node(s.id()));
        Path baseline = store.dir(run.id).resolve("baseline");
        Workspace.copy(settings.scenarios().resolve(sc.baseline()), baseline);
        run.baselineHash = Workspace.treeHash(baseline);
        store.save(run);
        store.audit(run.id).record("RUN_CREATED", null, "cli",
                java.util.Map.of("scenario", name, "mode", run.mode, "baseline", run.baselineHash, "faults", faults));
        System.out.println("Run " + run.id + " (" + run.mode + ")");
        return run.id;
    }

    private WorkflowEngine engine(String id) { return engines.create(store.load(id).mode); }

    private int drive(String id, boolean auto) throws Exception {
        WorkflowEngine engine = engine(id);
        RunState run = engine.drive(id);
        Scenario sc = scenario(run.scenario);
        while (auto) {
            if (run.status == Status.WAITING_FOR_INPUT && run.humanInputs.isEmpty() && sc.scriptedAnswer() != null) {
                engine.amend(id, AUTO, sc.scriptedAnswer());
            } else if (run.status == Status.WAITING_FOR_APPROVAL) {
                String step = waiting(run, NodeStatus.AWAITING_APPROVAL).getFirst();
                if (step.equals("release") && sc.scriptedAmendment() != null && !run.humanInputs.contains(sc.scriptedAmendment())) {
                    engine.amend(id, AUTO, sc.scriptedAmendment());
                } else {
                    engine.approve(id, step, AUTO);
                }
            } else {
                break;
            }
            run = engine.drive(id);
        }
        return report(run);
    }

    private static List<String> waiting(RunState run, NodeStatus status) {
        return run.nodes.entrySet().stream().filter(e -> e.getValue().status == status).map(java.util.Map.Entry::getKey).toList();
    }

    private int report(RunState run) throws Exception {
        System.out.println();
        for (var s : new com.example.sdlc.engine.Graph(run.graph).nodes()) {
            var n = run.node(s.id());
            System.out.printf("  %-14s %-18s runs=%d version=%d  %s%n", s.id(), n.status, n.invocations, n.version, s.task() == null ? "" : s.task().title());
        }
        System.out.println("\n" + run.status + (run.statusReason == null ? "" : ": " + run.statusReason));
        for (String step : waiting(run, NodeStatus.AWAITING_INPUT)) {
            var r = store.readArtifact(run.id, step, run.node(step).version, com.example.sdlc.model.Artifacts.Requirement.class);
            r.ambiguities().stream().filter(a -> a.blocking()).forEach(a ->
                    System.out.println("  " + a.id() + ": " + a.question() + "\n      why: " + a.whyItMatters() + "\n      suggested: " + a.proposedDefault()));
            System.out.println("  ./sdlc answer " + run.id + " \"...\" --as <name>");
        }
        for (String step : waiting(run, NodeStatus.AWAITING_APPROVAL)) {
            System.out.println("  Inspect:  ./sdlc show " + run.id + " " + (step.equals("release") ? "review" : step));
            System.out.println("  Approve:  ./sdlc approve " + run.id + " " + step + " --as <name>");
        }
        System.out.println("Summary: " + SummaryWriter.write(store, run.id));
        return run.status == Status.FAILED || run.status == Status.REJECTED ? 1 : 0;
    }

    private static String arg(List<String> args, int i) {
        if (args.size() <= i) throw new IllegalArgumentException(USAGE);
        return args.get(i);
    }

    private static String option(List<String> args, String name) {
        int i = args.indexOf(name);
        if (i < 0) return null;
        if (i + 1 >= args.size()) throw new IllegalArgumentException(name + " needs a value");
        args.remove(i);
        return args.remove(i);
    }
}
