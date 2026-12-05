package cc.sighs.tactiweave.platform.server.damage;

import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import io.github.fatalitaya.combatnexus.api.id.NexusId;
import io.github.fatalitaya.combatnexus.combat.api.CombatAccess;
import io.github.fatalitaya.combatnexus.combat.api.CombatSource;
import io.github.fatalitaya.combatnexus.combat.api.ApplicationJournal;
import io.github.fatalitaya.combatnexus.combat.driver.api.*;
import io.github.fatalitaya.combatnexus.combat.platform.api.CombatRegisterEvent;
import io.github.fatalitaya.combatnexus.combat.api.WorldLookup;
import io.github.fatalitaya.combatnexus.combat.api.transaction.CombatOperation;
import io.github.fatalitaya.combatnexus.combat.api.transaction.RequestTicket;
import java.util.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

/** Native application only. The action owner supplies an admitted child and already resolved numbers. */
public final class CombatNexusAdapter {
    private static final NexusId DRIVER = NexusId.parse("dndturn:tactical");
    private static DriverRegistration registration;
    private record Applying(UUID request, DriverSession session, DamageAttempt reactions) {}
    private static final ThreadLocal<Applying> APPLYING = new ThreadLocal<>();
    private CombatNexusAdapter() {}
    public static void register(CombatRegisterEvent event) {
        event.registrar().damageBody(NexusId.parse("dndturn:body_facet"), BodyTargets::registeredOwner);
        event.registrar().nativeDamageIngress(NexusId.parse("dndturn:melee_intrusion"),
            cc.sighs.tactiweave.platform.server.runtime.DamageHooks::replaceNativeDamage);
        var local = DriverDefinition.ApplicationOwner.COMBATNEXUS;
        registration = event.registrar().externalDriver(new DriverDefinition(DRIVER,
            Set.of(DriverScope.NUMERICAL), local, local, local));
    }
    public static String channel(cc.sighs.tactiweave.domain.mob.DamageType type) {
        return type == cc.sighs.tactiweave.domain.mob.DamageType.FIRE ? "combatnexus:fire" : "dndturn:" + type.id();
    }
    public record Receipt(UUID request, String channel, String nativeType, OperationRecord.Outcome outcome, float health, float absorption, double shields, String reason) {}
    public static io.github.fatalitaya.combatnexus.combat.healing.api.HealingSettlement heal(
            ServerLevel level, LivingEntity healer, LivingEntity target, String ability, double amount) {
        if (!level.getServer().isSameThread() || level.getEntity(healer.getUUID()) != healer
                || level.getEntity(target.getUUID()) != target || !target.isAlive())
            throw new IllegalStateException("healing participant unavailable");
        var world = CombatAccess.find((WorldLookup) level).orElseThrow();
        var source = new CombatSource(NexusId.parse(ability), Optional.of(healer.getUUID()), Optional.empty());
        var heal = new io.github.fatalitaya.combatnexus.combat.healing.api.HealingRequest(world.issue(CombatOperation.HEALING), target.getUUID(), source,
            io.github.fatalitaya.combatnexus.combat.healing.api.HealingRequest.Reason.SKILL, amount / healthScale(level, target), Optional.of(healer.getUUID()));
        try (var session = world.drivers().bind(Objects.requireNonNull(registration), target.getUUID(),
                Set.of(DriverScope.NUMERICAL), Optional.empty())) {
            return session.heal(heal);
        }
    }
    /** Convert encounter HP to native units at the settlement boundary. */
    private static double healthScale(ServerLevel level, LivingEntity target) {
        if (!(target instanceof net.minecraft.server.level.ServerPlayer)) return 1;
        var runtime = cc.sighs.tactiweave.platform.server.runtime.ServerRuntime.existingEncounter(level.getServer());
        var encounter = runtime == null ? null : runtime.encounterOf(target.getUUID());
        if (encounter == null) return 1;
        return runtime.contentCache().find(encounter).healthScale(target.getUUID(), target.getMaxHealth());
    }

    public static boolean incoming(LivingIncomingDamageEvent event) {
        var applying = APPLYING.get();
        if (applying == null || !applying.session().applyingDamage(event.getEntity(), event.getSource())
                .filter(applying.request()::equals).isPresent()) return false;
        TacticalDamageContext.bindResolvedSource(event.getEntity(), event.getSource(), applying.request());
        if (applying.reactions() != null && applying.reactions().cancelDamageAttempt(event.getEntity(), event.getSource(), event.getAmount(), applying.request()))
            event.setCanceled(true);
        event.setInvulnerabilityTicks(1);
        return true;
    }
    /** Issued once after the operation owner admits a damage step. */
    public record DamageSubmission(UUID operation, RequestTicket ticket) {}
    public static DamageSubmission issueDamage(ServerLevel level, UUID operation) {
        var world = CombatAccess.find((WorldLookup) level).orElseThrow();
        return new DamageSubmission(operation, world.issue(CombatOperation.DAMAGE));
    }
    public static Receipt apply(ServerLevel level, LivingEntity source, LivingEntity target, DamageSubmission submission,
            String nativeType, String channel, float amount, DamageAttempt reactions) {
        return apply(level, level.damageSources().source(net.minecraft.resources.ResourceKey.create(
            net.minecraft.core.registries.Registries.DAMAGE_TYPE, net.minecraft.resources.Identifier.parse(nativeType)), source),
            target, submission, channel, amount, reactions);
    }
    public static Receipt apply(ServerLevel level, net.minecraft.world.damagesource.DamageSource source,
            LivingEntity target, DamageSubmission submission, String channel, float amount, DamageAttempt reactions) {
        return apply(level, source, target, target, submission, channel, amount, reactions);
    }
    public static Receipt apply(ServerLevel level, net.minecraft.world.damagesource.DamageSource source,
            LivingEntity target, net.minecraft.world.entity.Entity body, DamageSubmission submission, String channel, float amount, DamageAttempt reactions) {
        UUID request = submission.operation();
        String nativeType = source.typeHolder().unwrapKey().orElseThrow().identifier().toString();
        if (!level.getServer().isSameThread() || target.level() != level
                || source.getEntity() != null && source.getEntity().level() != level
                || target.isRemoved() || !target.isAlive() || level.getEntity(target.getUUID()) != target)
            return new Receipt(request, channel, nativeType, OperationRecord.Outcome.REJECTED, 0, 0, 0, "target instance unavailable");
        if (APPLYING.get() != null) throw new IllegalStateException("Nested numerical application requires a child boundary");
        var world = CombatAccess.find((WorldLookup) level).orElseThrow();
        try (var session = world.drivers().bind(Objects.requireNonNull(registration), target.getUUID(), Set.of(DriverScope.NUMERICAL), Optional.empty())) {
            amount = (float) (amount / healthScale(level, target));
            var damage = new ResolvedDamage(request,
                new CombatSource(DRIVER, Optional.ofNullable(source.getEntity()).map(net.minecraft.world.entity.Entity::getUUID), Optional.empty()),
                NexusId.parse(nativeType), List.of(new ResolvedDamage.Component(NexusId.parse(channel), amount)));
            APPLYING.set(new Applying(request, session, reactions));
            try {
                var nativeRequest = io.github.fatalitaya.combatnexus.combat.damage.api.damage.DamageRequest.builder(level, target,
                    io.github.fatalitaya.combatnexus.combat.damage.api.damage.DamageSourceDescriptor.of(damage.damageType()), amount)
                    .kind(io.github.fatalitaya.combatnexus.combat.damage.api.damage.DamageRequestKind.CUSTOM).applicationBody(body)
                    .directEntity(source.getDirectEntity()).effectOwner(source.getEntity())
                    .logicalAttacker(source.getEntity() instanceof LivingEntity living ? living : null).build();
                var result = session.damage(submission.ticket(), damage, nativeRequest);
                var settlement = result.settlement();
                if (settlement.isEmpty()) return new Receipt(request, channel, nativeType, result.status() == io.github.fatalitaya.combatnexus.combat.damage.api.damage.DamageSubmissionStatus.REJECTED
                    ? OperationRecord.Outcome.REJECTED : OperationRecord.Outcome.UNKNOWN, 0, 0, 0, result.status().name());
                var value = settlement.get();
                var evidence = value.evidence();
                boolean unknown = evidence.journal().entries().stream().anyMatch(e -> e.observation() == ApplicationJournal.Observation.UNKNOWN);
                double written = evidence.healthLoss() + value.absorptionDamage() + evidence.shieldLoss();
                var outcome = unknown ? OperationRecord.Outcome.UNKNOWN
                    : evidence.applicationCompleted() && (result.applied() || written > 0) ? OperationRecord.Outcome.COMPLETED
                    : written > 0 ? OperationRecord.Outcome.PARTIAL
                    : result.status() == io.github.fatalitaya.combatnexus.combat.damage.api.damage.DamageSubmissionStatus.FAILED ? OperationRecord.Outcome.UNKNOWN
                    : OperationRecord.Outcome.REJECTED;
                return new Receipt(request, channel, nativeType, outcome, evidence.healthLoss(), value.absorptionDamage(), evidence.shieldLoss(), result.status().name());
            } finally { APPLYING.remove(); }
        }
    }
}
