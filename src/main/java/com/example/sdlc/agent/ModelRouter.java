package com.example.sdlc.agent;

import com.example.sdlc.model.Artifacts.TaskKind;

/**
 * Picks the cheapest model expected to do a step well, and a stronger one each time its output is not accepted.
 *
 * <p>Rules, not a model, make the choice: it is free, repeatable and can be explained from the audit log. Gates and
 * tests judge the result, so a poor first choice costs a retry, not quality.
 */
public final class ModelRouter {
    public enum Tier { FAST, BALANCED, STRONG }

    public record Models(String fast, String balanced, String strong) {}

    public record Route(String model, String reason) {}

    private final Models models;
    private final String pinned;

    /** A non-blank pinned model is used for every step and turns routing off. */
    public ModelRouter(Models models, String pinned) {
        this.models = models;
        this.pinned = pinned;
    }

    /** @param kind the task's kind, or null for a lifecycle step such as design or review */
    public Route route(TaskKind kind, int rejections) {
        if (pinned != null && !pinned.isBlank()) return new Route(pinned, "pinned by SDLC_MODEL");
        Tier start = startingTier(kind);
        Tier tier = Tier.values()[Math.min(start.ordinal() + rejections, Tier.STRONG.ordinal())];
        String reason = (kind == null ? "lifecycle step" : kind + " task") + " starts at " + start
                + (tier == start ? "" : "; raised to " + tier + " after " + rejections + " rejected");
        return new Route(switch (tier) {
            case FAST -> models.fast();
            case BALANCED -> models.balanced();
            case STRONG -> models.strong();
        }, reason);
    }

    private static Tier startingTier(TaskKind kind) {
        // Mistakes in requirements, design, plan and review spread to everything after them.
        if (kind == null) return Tier.STRONG;
        return switch (kind) {
            case MIGRATION -> Tier.STRONG;
            case CODE, TEST -> Tier.BALANCED;
            case DOCS -> Tier.FAST;
        };
    }
}
