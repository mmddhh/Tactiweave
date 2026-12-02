package cc.sighs.twclassical.mobs.server.mob;

import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.ai.*;
import cc.sighs.tactiweave.domain.effect.EffectSnapshot;
import cc.sighs.tactiweave.domain.fact.FactKey;
import cc.sighs.tactiweave.domain.fact.ReadContract;
import cc.sighs.tactiweave.domain.resolution.CombatRules;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import static cc.sighs.twclassical.mobs.server.mob.ContentMobActions.*;

final class ContentMobPlanner {
    private ContentMobPlanner() {}
    static FactKey<Double> rangeKey(int index) {
        return new FactKey<>("dndturn:content_range/" + index, Double.class);
    }

    static FactKey<String> actionKey(int index) {
        return new FactKey<>("twclassical:content_action/" + index, String.class);
    }


    static FactKey<Double> areaKey(int index) { return new FactKey<>("twclassical:area_radius/" + index, Double.class); }

    static FactKey<Boolean> heldKey(int index) { return new FactKey<>("twclassical:main_hand/" + index, Boolean.class); }

    private record Choice(PerceptionSnapshot.ObservedActor target, int slot, String action, int score, double range) {}
    private static final Comparator<Choice> PREFERENCE = Comparator.comparingInt(Choice::score).reversed()
        .thenComparing(c -> !c.target().currentTarget()).thenComparingDouble(c -> c.target().distanceSquared())
        .thenComparingDouble(Choice::range).thenComparing(Choice::action).thenComparing(c -> c.target().id());

    static AiPlanner.Decision plan(AiDecisionContext context) {
        if (!context.actionAvailable()) return new AiPlanner.EndTurn("NO_ACTION");
        var aim = context.actor().effects().stream().filter(EffectSnapshot.Tactical.class::isInstance)
            .map(EffectSnapshot.Tactical.class::cast).filter(e -> e.effect().equals(AIMING.definition().id()))
            .findFirst().orElse(null);
        var observed = context.perception().actors().stream().filter(PerceptionSnapshot.ObservedActor::visible)
            .sorted(Comparator.comparing((PerceptionSnapshot.ObservedActor t) -> !t.currentTarget())
                .thenComparingDouble(PerceptionSnapshot.ObservedActor::distanceSquared)
                .thenComparing(PerceptionSnapshot.ObservedActor::id)).limit(32).toList();
        var bindings = context.actor().abilities().stream().filter(b -> b.id().equals(ACTION)).toList();
        var facts = context.actor().definition().defaults();
        var reads = new ReadContract(facts.keys());
        Choice best = null;
        for (int i = 0; !bindings.isEmpty() && i < 32; i++) {
            if (!reads.keys().contains(rangeKey(i))) continue;
            boolean held = reads.keys().contains(heldKey(i));
            if (bindings.stream().noneMatch(b -> held == (b.source().kind() == cc.sighs.tactiweave.domain.ability.GrantEvidence.Kind.EQUIPMENT))) continue;
            double range = facts.read(reads, rangeKey(i));
            String id = facts.read(reads, actionKey(i));
            Double radius = reads.keys().contains(areaKey(i)) ? facts.read(reads, areaKey(i)) : null;
            for (var target : observed) {
                if (!target.nativeAttackable() || target.distanceSquared() > range * range
                    || target.evidence().relations().contains(PerceptionSnapshot.Relation.ALLY)
                    || !(context.hostile().contains(target.id()) || target.currentTarget()
                        || target.player() && context.definition().targetPreference() == AiDefinition.TargetPreference.VISIBLE_PLAYERS_OR_HOSTILE_ACTORS)
                    || aim != null && (aim.targetBinding() == null || !target.id().equals(aim.targetBinding().target()) || !id.equals(aim.targetBinding().action()) || aim.remaining() != 1)) continue;
                int score = radius == null ? 1 : areaScore(context, observed, target, radius);
                var choice = new Choice(target, i, id, score, range);
                if (best == null || PREFERENCE.compare(choice, best) < 0) best = choice;
            }
        }
        if (best != null) {
            boolean held = reads.keys().contains(heldKey(best.slot()));
            var source = bindings.stream().map(b -> b.source())
                .filter(b -> held == (b.kind() == cc.sighs.tactiweave.domain.ability.GrantEvidence.Kind.EQUIPMENT)).findFirst().orElseThrow();
            return new AiPlanner.Propose(new ActionIntent(ACTION, 1, source.hand(), ActionIntent.Capability.USE_ITEM,
                new ActionIntent.Target(ActionIntent.TargetKind.ENTITY, context.dimension(), best.target().id(),
                    null, -1, 0, 0, 0), source.item(), source, null, CombatRules.RULES_REVISION,
                Map.of(ACTION_PARAM, Integer.toString(best.slot()))));
        }
        var option = context.options().stream().filter(o -> o.available() && !o.binding().id().equals(ACTION))
            .filter(o -> context.hostile().contains(o.target()) && o.semantics().contains(AiAffordance.DAMAGE))
            .findFirst().orElse(null);
        if (option != null) return new AiPlanner.Propose(option.binding().invocation(new ActionIntent.Target(
            ActionIntent.TargetKind.ENTITY, context.dimension(), option.target(), null, -1, 0, 0, 0)));
        return context.movementOpportunity() != null ? new AiPlanner.Propose(context.movementOpportunity())
            : new AiPlanner.EndTurn("NO_CONTENT_IN_RANGE");
    }

    private static int areaScore(AiDecisionContext context, List<PerceptionSnapshot.ObservedActor> observed,
                                 PerceptionSnapshot.ObservedActor center, double radius) {
        int score = 1;
        var origin = center.evidence().lastKnownPosition();
        if (origin == null) return score;
        for (var actor : observed) {
            if (actor.id().equals(center.id()) || actor.evidence().lastKnownPosition() == null) continue;
            var pos = actor.evidence().lastKnownPosition();
            double dx = origin.x() - pos.x(), dy = origin.y() - pos.y(), dz = origin.z() - pos.z();
            if (dx * dx + dy * dy + dz * dz > radius * radius) continue;
            if (context.hostile().contains(actor.id())) score++;
            else if (radius < 0 || !actor.evidence().relations().contains(PerceptionSnapshot.Relation.ALLY)) score--;
        }
        return score;
    }
}
