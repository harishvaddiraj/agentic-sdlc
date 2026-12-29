package com.example.sdlc.model;

import java.util.List;

/** Typed contracts passed between SDLC stages. Agents must return exactly these shapes. */
public final class Artifacts {
    private Artifacts() {}

    public record Requirement(String title, String problemStatement, List<String> functional,
                              List<String> nonFunctional, List<String> acceptanceCriteria,
                              List<Ambiguity> ambiguities, List<String> assumptions, List<String> outOfScope) {}

    /** A blocking ambiguity halts the run until a human answers; others proceed on proposedDefault. */
    public record Ambiguity(String id, String question, String whyItMatters, boolean blocking, String proposedDefault) {}

    /** Computed from source by static analysis, not by a model. */
    public record Impact(boolean brownfield, List<Module> modules, List<String> endpoints, List<String> migrations) {}

    public record Module(String path, List<String> usedBy) {}

    public record Design(String overview, List<String> impactedPaths, List<Component> components, List<String> api,
                         List<String> schemaChanges, List<Decision> decisions, List<Risk> risks) {}

    public record Component(String name, String responsibility) {}

    public record Decision(String choice, String rationale, String rejectedAlternative) {}

    public record Risk(String risk, String mitigation, String validation) {}

    public record Plan(String rationale, List<Task> tasks) {}

    public enum TaskKind { CODE, MIGRATION, TEST, DOCS }

    /** ownedPaths are exact files, or directory prefixes ending in '/'. The task may write nowhere else. */
    public record Task(String id, String title, TaskKind kind, String description, List<String> dependsOn,
                       List<String> ownedPaths) {}

    public enum ChangeAction { WRITE, DELETE }

    public record FileChange(String path, ChangeAction action, String content) {}

    public record ChangeSet(String rationale, List<FileChange> changes) {}

    public record Verification(int tests, int failures, int skipped, String treeHash, List<String> changedFiles, String logFile) {}

    public enum Verdict { APPROVE, NEEDS_HUMAN_ATTENTION, REQUEST_CHANGES }

    public record Finding(String severity, String path, String detail) {}

    public record Review(Verdict verdict, String summary, List<Finding> findings) {}

    public record Check(String name, boolean passed, String evidence) {}

    public record Readiness(List<Check> checks) {}

    public record Release(String target, String treeHash, boolean replacedExisting, List<String> smokeChecks) {}
}
