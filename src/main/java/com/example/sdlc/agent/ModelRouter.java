package com.example.sdlc.agent;

import com.example.sdlc.model.Artifacts.TaskKind;
import java.util.List;
import java.util.Set;

/**
 * Picks the cheapest tier expected to do a step well, and a stronger one each time its output is not accepted. Once at
 * the top, further rejections move to the next provider, which also covers an outage.
 *
 * <p>Rules, not a model, make the choice: it is free, repeatable and can be explained from the audit log. Gates and
 * tests judge the result, so a poor first choice costs a retry, not quality.
 */
public final class ModelRouter {
    public enum Tier { FAST, BALANCED, STRONG }

    /** Written as {@code provider:model}. A bare model name means Claude. */
    public record Model(String provider, String name) {
        public static Model parse(String text) {
            int colon = text.indexOf(':');
            return colon < 0 ? new Model("claude", text.strip())
                    : new Model(text.substring(0, colon).strip(), text.substring(colon + 1).strip());
        }

        @Override public String toString() { return provider + ":" + name; }
    }

    /** Candidates per tier, in order of preference. */
    public record Tiers(List<String> fast, List<String> balanced, List<String> strong) {}

    public record Route(Model model, String reason) {}

    private final Tiers tiers;
    private final Set<String> available;
    private final Model pinned;

    /**
     * @param available providers that have an API key; candidates from any other are skipped
     * @param pinned used for every step when not blank, which turns routing off
     */
    public ModelRouter(Tiers tiers, Set<String> available, String pinned) {
        this.tiers = tiers;
        this.available = Set.copyOf(available);
        this.pinned = pinned == null || pinned.isBlank() ? null : Model.parse(pinned);
        if (this.pinned != null && !available.contains(this.pinned.provider())) {
            throw new IllegalStateException("SDLC_MODEL needs an API key for '" + this.pinned.provider() + "'");
        }
        for (Tier tier : Tier.values()) {
            if (this.pinned == null && candidates(tier).isEmpty()) {
                throw new IllegalStateException("No " + tier + " model is configured for the providers with an API key: " + available);
            }
        }
    }

    /** @param kind the task's kind, or null for a lifecycle step such as design or review */
    public Route route(String step, TaskKind kind, int rejections) {
        if (pinned != null) return new Route(pinned, "pinned by SDLC_MODEL");
        Tier start = startingTier(kind);
        int wanted = start.ordinal() + rejections;
        Tier tier = Tier.values()[Math.min(wanted, Tier.STRONG.ordinal())];
        List<Model> candidates = candidates(tier);
        int switches = wanted - tier.ordinal();
        // Code is written by the first choice, so a review by the second is a more independent opinion.
        boolean secondOpinion = step.equals("review") && candidates.size() > 1;
        Model model = candidates.get((switches + (secondOpinion ? 1 : 0)) % candidates.size());

        String reason = (kind == null ? "lifecycle step" : kind + " task") + " starts at " + start;
        if (secondOpinion) reason += "; reviewed by another provider";
        if (rejections > 0) reason += "; now " + tier + " after " + rejections + " rejected";
        return new Route(model, reason);
    }

    private List<Model> candidates(Tier tier) {
        List<String> names = switch (tier) {
            case FAST -> tiers.fast();
            case BALANCED -> tiers.balanced();
            case STRONG -> tiers.strong();
        };
        return names.stream().map(Model::parse).filter(m -> available.contains(m.provider())).toList();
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
