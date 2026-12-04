package cc.sighs.tactiweave.platform.server.effect.vanilla;

import cc.sighs.tactiweave.domain.encounter.time.RoundTime;
import cc.sighs.tactiweave.platform.server.checkpoint.VanillaEffectSettlementState.Observation;
import cc.sighs.tactiweave.platform.server.checkpoint.VanillaEffectSettlementState.Phase;
import io.github.fatalitaya.combatnexus.combat.platform.api.CombatRegisterEvent;
import io.github.fatalitaya.combatnexus.api.id.NexusId;
import io.github.fatalitaya.combatnexus.combat.api.CombatAccess;
import io.github.fatalitaya.combatnexus.combat.api.WorldLookup;
import io.github.fatalitaya.combatnexus.combat.driver.api.*;
import io.github.fatalitaya.combatnexus.effect.api.EffectRound;
import io.github.fatalitaya.combatnexus.effect.api.EffectView;
import java.util.*;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

/** CombatNexus persists clock progress and layer lifetimes. Only the live driver handle is local. */
public final class EncounterEffectClock {
    private static final NexusId DRIVER = NexusId.parse("dndturn:effect_round");
    private static DriverRegistration registration;

    EncounterEffectClock() {}

    public static void register(CombatRegisterEvent event) {
        var nexus = DriverDefinition.ApplicationOwner.COMBATNEXUS;
        registration = event.registrar().externalDriver(new DriverDefinition(DRIVER,
                Set.of(DriverScope.EFFECT_TIME, DriverScope.NUMERICAL), nexus, nexus, nexus));
    }

    private static DriverSession bind(LivingEntity actor, DriverScope scope) {
        var world = CombatAccess.find((WorldLookup) actor.level()).orElseThrow();
        return world.drivers().bind(registration, actor.getUUID(), Set.of(scope), Optional.empty());
    }

    private record Bound(DriverSession session, RoundTime time) {}
    private final Map<UUID, Bound> clocks = new HashMap<>();
    private static final ThreadLocal<DriverSession> APPLYING = new ThreadLocal<>();

    void bind(LivingEntity actor, RoundTime time) {
        var current = clocks.get(actor.getUUID());
        if (current != null && !current.session().released()) return;
        var session = bind(actor, DriverScope.EFFECT_TIME);
        var world = CombatAccess.find((WorldLookup) actor.level()).orElseThrow();
        int savedUnit = world.effectTime().durationUnit(actor.getUUID());
        var boundTime = savedUnit > 0 ? new RoundTime(savedUnit) : time;
        try {
            if (savedUnit == 0) session.effectDurationUnit(time.ticks());
        } catch (RuntimeException failure) {
            session.close();
            throw failure;
        }
        clocks.put(actor.getUUID(), new Bound(session, boundTime));
    }

    RoundTime time(UUID owner, RoundTime fallback) {
        var bound = clocks.get(owner);
        return bound == null ? fallback : bound.time();
    }

    void release(UUID owner) {
        var bound = clocks.get(owner);
        if (bound != null && !bound.session().released()) {
            var session = bound.session();
            // A stopped encounter cannot resume unfinished upstream work.
            session.time().latest().filter(progress -> !progress.terminal()).ifPresent(progress ->
                session.cancelAdvance(progress.sequence(), progress.request(), progress.requested()));
            session.close();
        }
        clocks.remove(owner);
    }

    void releaseRestored(LivingEntity actor) {
        if (clocks.containsKey(actor.getUUID()) || actor.isRemoved() || !actor.isAlive()) return;
        var world = CombatAccess.find((WorldLookup) actor.level()).orElse(null);
        if (world == null || world.effectTime().durationUnit(actor.getUUID()) == 0
                || world.drivers().snapshot(actor.getUUID()).stream().noneMatch(driver -> driver.driver().equals(DRIVER)
                    && driver.scopes().contains(DriverScope.EFFECT_TIME))) return;
        var session = bind(actor, DriverScope.EFFECT_TIME);
        clocks.put(actor.getUUID(), new Bound(session, new RoundTime(world.effectTime().durationUnit(actor.getUUID()))));
        release(actor.getUUID());
    }

    static boolean applying(LivingIncomingDamageEvent event) {
        var session = APPLYING.get();
        return session != null && session.applyingDamage(event.getEntity(), event.getSource()).isPresent();
    }

    record Increment(long sequence, UUID operation, EffectRound round, float health, float absorption) {}

    Increment prepare(LivingEntity actor, UUID operation, RoundTime time) {
        var clock = clocks.get(actor.getUUID()).session();
        var world = CombatAccess.find((WorldLookup) actor.level()).orElseThrow();
        var amounts = new ArrayList<EffectRound.Amount>();
        for (var effect : world.effects().snapshot(actor.getUUID())) {
            if (effect.clockOwner() != EffectView.ClockOwner.DRIVER || effect.source().isEmpty()
                    || effect.remainingTicks().orElse(1) == 0) continue;
            String id = effect.definition().toString();
            int period = EffectAdapters.roundPeriod(id);
            if (period == 0 || id.equals("combatnexus:burning") && actor.isInLava()) continue;
            var layer = new EffectRound.Layer(effect.definition(), effect.source().get(), effect.level());
            double amount = time.periodicAmount(1, Math.max(1, period >> Math.min(30, effect.level())));
            amounts.add(new EffectRound.Amount(layer, amount));
        }
        if (amounts.size() > 129) throw new IllegalStateException("Too many periodic effects to record");
        return new Increment(clock.time().nextSequence(), operation, new EffectRound(false, amounts),
                actor.getHealth(), actor.getAbsorptionAmount());
    }

    boolean advance(LivingEntity actor, Increment increment, RoundTime time, List<Observation> observations) {
        var clock = clocks.get(actor.getUUID()).session();
        try (var numbers = bind(actor, DriverScope.NUMERICAL)) {
            APPLYING.set(numbers);
            var receipt = numbers.withNumericalResolver(ROUND_NUMBERS,
                () -> clock.advanceEffects(increment.sequence(), increment.operation(), time.ticks(), increment.round()));
            for (var entry : receipt.entries()) {
                observations.add(new Observation(entry.layer().effect().toString(), entry.layer().level(), time,
                    entry.requested(), increment.health(), actor.getHealth(), increment.absorption(), actor.getAbsorptionAmount(),
                    entry.healthChange() != 0 || entry.absorptionConsumed() != 0 || entry.shieldConsumed() != 0,
                    entry.outcome().equals("UNKNOWN") ? Phase.UNKNOWN : Phase.OBSERVED,
                    Map.of("operation", entry.operation().toString(), "outcome", entry.outcome(),
                        "source", entry.layer().source().toString(), "healthChange", Double.toString(entry.healthChange()),
                        "shieldConsumed", Double.toString(entry.shieldConsumed()), "absorptionConsumed", Double.toString(entry.absorptionConsumed()))));
            }
            if ((receipt.time().cancelled() && actor.isAlive()) || receipt.entries().stream().anyMatch(entry -> entry.outcome().equals("UNKNOWN")))
                throw new IllegalStateException("Unconfirmed effect settlement: " + increment.operation());
            return receipt.time().terminal();
        } finally {
            APPLYING.remove();
        }
    }

    private static final NumericalResolver ROUND_NUMBERS = new NumericalResolver() {
        public List<ResolvedDamage.Component> damage(Damage input) {
            String channel = switch (input.damageType().toString()) {
                case "minecraft:on_fire" -> "combatnexus:fire";
                case "neoforge:poison" -> "combatnexus:poison";
                case "minecraft:wither" -> "combatnexus:wither";
                default -> throw new IllegalArgumentException("Unexpected effect round damage " + input.damageType());
            };
            return List.of(new ResolvedDamage.Component(NexusId.parse(channel), input.amount()));
        }
        public double healing(Healing input) { return input.request().amount(); }
    };
}
