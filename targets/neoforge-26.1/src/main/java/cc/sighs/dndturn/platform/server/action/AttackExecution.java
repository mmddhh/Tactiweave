package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.platform.server.damage.DamageResolution;
import cc.sighs.dndturn.platform.server.damage.SurvivalRules;
import cc.sighs.dndturn.domain.encounter.StateView;
import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.fact.RuleFacts;
import cc.sighs.dndturn.domain.resolution.AttackProfile;
import cc.sighs.dndturn.domain.resolution.AttackResolution;
import cc.sighs.dndturn.domain.resolution.CombatRules;
import cc.sighs.dndturn.domain.resolution.RuleResolver;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.character.PlayerArmorRules;
import cc.sighs.dndturn.platform.server.damage.DamageReceivers;
import cc.sighs.dndturn.platform.server.damage.MeleeAdapters;
import cc.sighs.dndturn.platform.server.damage.TacticalDamageContext;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.phys.Vec3;

final class AttackExecution {
    private final CombatActionExecution coordinator;

    AttackExecution(CombatActionExecution owner) { this.coordinator = owner; }

    static boolean mobReach(LivingEntity actor, Entity target, Vec3 feet) {
        var displacement = feet.subtract(actor.position());
        var range = actor.getMainHandItem().get(DataComponents.ATTACK_RANGE);
        if (range != null) {
            // Translate the target into the attacker's current frame to use the native min/max
            // reach, hitbox margin and Mob scale without moving either body during preview.
            return range.isInRange(actor, target.getBoundingBox().move(displacement.reverse()), 0);
        }
        return cc.sighs.dndturn.platform.server.entity.BodyDistance.squared(
                actor.getBoundingBox().move(displacement), target.getBoundingBox()) <= 1;
    }

    static boolean inMeleeReach(LivingEntity actor, LivingEntity target) {
        if (actor instanceof net.minecraft.world.entity.Mob)
            return mobReach(actor, target, actor.position()) && actor.hasLineOfSight(target);
        BlockPos from = actor.blockPosition();
        BlockPos to = target.blockPosition();
        return from.distManhattan(to) <= 3
            && new GridCell(from.getX(), from.getY(), from.getZ()).chebyshev(
                new GridCell(to.getX(), to.getY(), to.getZ())) <= CombatRules.MELEE_RANGE
            && actor.hasLineOfSight(target);
    }

    OperationRecord.Result attack(LivingEntity actor, UUID targetId,
                                                                  UUID operationId, long expectedVersion) {
        return attack(actor, targetId, operationId, expectedVersion, null, false);
    }

    OperationRecord.Result attackPlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
                                     java.util.function.Consumer<OperationRecord.Result> complete) {
        context.verifyCurrent();
        LivingEntity actor = context.body();
        coordinator.outcomes.enterOutcome();
        try {
            var result = attack(actor, target, operation, coordinator.engine.stateView(coordinator.engine.encounterOf(actor.getUUID())).version(), parent, false);
            // The confirmed synchronous attack is the final step of this melee plan.
            complete.accept(result);
            return result;
        } finally {
            coordinator.outcomes.exitOutcome();
            if (coordinator.outcomes.outcomeDepth() == 0) {
                coordinator.outcomes.flushWorldOutcome();
            }
        }
    }

    OperationRecord.Result attack(LivingEntity actor, UUID targetId,
                                          UUID operationId, long expectedVersion, UUID planParent, boolean intrusion) {
        coordinator.requireThread();
        Objects.requireNonNull(targetId);
        Objects.requireNonNull(operationId);
        UUID encounterId = coordinator.engine.encounterOf(actor.getUUID());
        if (encounterId == null) throw new IllegalStateException("attacker is not a member");
        OperationRecord.Result previous = coordinator.engine.resultFor(encounterId, operationId);
        if (previous != null) {
            OperationRecord.Snapshot snapshot = previous.snapshot();
            if (snapshot.kind() != OperationRecord.Kind.ATTACK || !snapshot.owner().equals(actor.getUUID())
                || !targetId.equals(snapshot.target()) || snapshot.encounterVersion() != expectedVersion)
                throw new IllegalStateException("operation ID payload conflict");
            return previous;
        }
        StateView state = coordinator.engine.stateView(encounterId);
        if (state.version() != expectedVersion) throw ActionFailure.staleEncounter();
        if (state.phase() != EncounterPhase.CANDIDATE && state.phase() != EncounterPhase.ACTIVE)
            throw new IllegalStateException("not a member attack phase");
        if (!state.members().containsKey(targetId) || !intrusion && !actor.getUUID().equals(state.current()))
            throw new IllegalStateException("attacker or target not authorized");
        if (!(actor.level() instanceof ServerLevel level) || actor.isDeadOrDying())
            throw new IllegalStateException("attacker is not a loaded living member");
        Entity found = level.getEntity(targetId);
        if (!(found instanceof LivingEntity target) || target.isDeadOrDying())
            throw new IllegalStateException("target is not a loaded living member");
        if (MeleeAdapters.server().attacker(actor) == null)
            throw new IllegalStateException("attacker melee adapter unavailable");
        var receiver = DamageReceivers.server().find(target);
        if (receiver == null) throw new IllegalStateException("target combat adapter unavailable");
        // Mob-to-Mob requires Encounter hostility; player attacks still cannot become PvP.
        if (actor == target || actor instanceof ServerPlayer && target instanceof ServerPlayer
            || !(actor instanceof ServerPlayer) && !(target instanceof ServerPlayer)
                && !coordinator.engine.isHostile(encounterId, actor.getUUID(), targetId)
                && !coordinator.engine.isHostile(encounterId, targetId, actor.getUUID()))
            throw new IllegalStateException("melee relationship unsupported");
        Vec3 actorCenter = actor.getBoundingBox().getCenter();
        Vec3 targetCenter = target.getBoundingBox().getCenter();
        if (!state.region().dimension().equals(level.dimension().identifier().toString())
            || !inMeleeReach(actor, target)) throw new IllegalStateException("target is outside supported melee reach");
        boolean openingAdvantage = actor instanceof ServerPlayer
            && !coordinator.engine.hasAttemptedAttack(encounterId, actor.getUUID())
            && receiver.unawareOf(target, actor);
        var plan = planParent == null ? null : coordinator.engine.pendingOperation(encounterId, planParent);
        // Native mob profiles replace both the global bonus and the native attack attribute input.
        // Created players use the migrated classes weapon dice/properties instead of vanilla attack damage.
        AttackProfile profile;
        if (actor instanceof ServerPlayer player) {
            profile = cc.sighs.dndturn.platform.server.character.PlayerWeaponRules.profile(player,
                coordinator.actorStates.state(player.getUUID()).persistent().character());
        } else {
            profile = coordinator.actorStates.content().attackProfile(encounterId, actor.getUUID());
        }
        double directMeleeDamage = plan != null || profile != null ? 0 : actor instanceof ServerPlayer
            ? actor.getMainHandItem().getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY)
                .compute(Attributes.ATTACK_DAMAGE, 0.0, EquipmentSlot.MAINHAND)
            : MeleeAdapters.server().attacker(actor).intrinsicDamage().applyAsDouble(actor);
        var effects = plan == null ? new AbilityExecutor.MeleeEffects(Math.max(0, directMeleeDamage),
            coordinator.host.knockback(encounterId), false, actor instanceof ServerPlayer)
            : AbilityExecutors.resolve(plan.intent()).meleeEffects(coordinator.actorStates.context(actor), coordinator.host.knockback(encounterId));
        double weaponAttribute = effects.baseDamage();
        var defenseFacts = coordinator.actorStates.snapshots().defense(target);
        double toughness = defenseFacts.read(RuleFacts.DEFENSE, RuleFacts.TOUGHNESS);
        if (!Double.isFinite(weaponAttribute) || !Double.isFinite(toughness)
            || weaponAttribute > Integer.MAX_VALUE || toughness > Integer.MAX_VALUE)
            throw new IllegalStateException("unsupported weapon or toughness attribute");
        double weaponDamage = Math.max(0, weaponAttribute);
        int reduction = RuleResolver.reduction(defenseFacts);
        AttackResolution.validateDamage(weaponDamage,
                AttackResolution.defense(defenseFacts));
        int ac = armorClass(target, defenseFacts);
        var origin = actor.blockPosition();
        var destination = target.blockPosition();
        OperationRecord.Snapshot root = coordinator.host.operationSnapshot(operationId, planParent,
            encounterId, actor.getUUID(), actor.getUUID(), targetId, coordinator.host.clock(), expectedVersion,
            new GridCell(origin.getX(), origin.getY(), origin.getZ()),
            new GridCell(destination.getX(), destination.getY(), destination.getZ()), OperationRecord.Kind.ATTACK);
        if (!(intrusion ? coordinator.engine.beginIntrusionAttack(root) : planParent == null ? coordinator.engine.beginOperation(root) : coordinator.engine.beginPlanStep(root))) throw new IllegalStateException("attack already executing or unauthorized");
        UUID permitId = null;
        UUID damageId = null;
        boolean effectStarted = false;
        try {
        // Candidate activation can deliver an actor turn boundary. Rebind facts after that rule mutation.
        defenseFacts = coordinator.actorStates.snapshots().defense(target);
        reduction = RuleResolver.reduction(defenseFacts);
        ac = armorClass(target, defenseFacts);
        AttackResolution.validateDamage(weaponDamage,
                new AttackResolution.Defense(ac, reduction));
        if (plan != null && coordinator.actorStates.snapshots().capture(coordinator.actorStates.context(actor), AbilityAdapterRegistry.definitions().require(plan.intent()))
                .abilities().stream().noneMatch(binding -> binding.id().equals(plan.intent().behaviorId())
                    && binding.source().equals(plan.intent().source()))) throw ActionFailure.source("grant changed at attack admission");
        // Admission above is the once-only operation boundary, including misses and zero damage.
        DebugDiagnostics.log("ATTACK_ACCEPTED", () -> "op=" + operationId + " parent=" + planParent
            + " encounter=" + encounterId + " actor=" + actor.getUUID() + " target=" + targetId);
        coordinator.host.swing(actor, encounterId, operationId, net.minecraft.world.InteractionHand.MAIN_HAND);
        CombatRules.RollMode rollMode = CombatRules.mode(openingAdvantage,
            state.members().get(targetId).dodging() || coordinator.actorStates.frightened(actor));
        var resolved = coordinator.damageResolution.resolveAttack(encounterId, target, ac, reduction, weaponDamage, rollMode, null,
            profile == null ? CombatRules.ATTACK_BONUS : profile.attackBonus(), profile);
        var damagePlan = resolved.plan();
        double baseDamage = damagePlan.baseDamage();
        CombatRules.AttackRoll roll = damagePlan.roll();
        if (!roll.hit()) {
            DamageTrace trace = attackTrace(operationId, targetId, rollMode, roll, ac,
                baseDamage, reduction, 0, false, 0, 0,
                resolved.evidence(coordinator.damageExecution.damageEvidence(actor, state, DamageTrace.Stage.MISS, null, List.of())));
            OperationRecord.Result result = coordinator.engine.publish(encounterId, operationId, 0,
                OperationRecord.Outcome.COMPLETED, "miss: die=" + roll.die() + " AC=" + ac, 0, 0, true, trace);
            coordinator.host.sync(coordinator.engine.stateView(encounterId));
            return result;
        }
        int tacticalDamage = damagePlan.damage();
        if (tacticalDamage == 0 && resolved.segments().isEmpty() && !effects.observeZeroDamage()) {
            DamageTrace trace = attackTrace(operationId, targetId, rollMode, roll, ac,
                baseDamage, reduction, 0, false, 0, 0,
                resolved.evidence(coordinator.damageExecution.damageEvidence(actor, state, DamageTrace.Stage.ZERO_DAMAGE, null, List.of())));
            OperationRecord.Result result = coordinator.engine.publish(encounterId, operationId, 0,
                OperationRecord.Outcome.COMPLETED, "hit with zero tactical damage", 0, 0, true, trace);
            coordinator.host.sync(coordinator.engine.stateView(encounterId));
            return result;
        }
        permitId = UUID.randomUUID();
        coordinator.engine.issueOutcomePermit(new EncounterAuthority.OutcomePermit(permitId, encounterId, operationId,
            actor.getUUID(), Set.of(targetId), Set.of(EncounterPhase.ACTIVE), 1,
            coordinator.engine.stateView(encounterId).round()));
        damageId = UUID.randomUUID();
        OperationRecord.Snapshot child = coordinator.host.operationSnapshot(damageId, operationId,
            encounterId, actor.getUUID(), actor.getUUID(), targetId, coordinator.host.clock(),
            coordinator.engine.stateView(encounterId).version(), root.sourceCell(), root.targetCell(),
            OperationRecord.Kind.DAMAGE);
        if (!coordinator.engine.beginOperation(child, permitId)) throw new IllegalStateException("damage permit rejected");
        DamageSource source = level.damageSources().source(TacticalDamageContext.DAMAGE_TYPE, actor);
        float healthBefore = target.getHealth();
        float absorptionBefore = target.getAbsorptionAmount();
        Map<EquipmentKey, EquipmentValue> equipmentBefore = equipmentSnapshot(actor, target);
        effectStarted = true;
        coordinator.outcomes.enterOutcome();
        try {
            var replacements = receiver.replaceHit(target, actor, encounterId, resolved.segments());
            if (!replacements.isEmpty() || tacticalDamage == 0 && !effects.observeZeroDamage()) {
                var stage = replacements.isEmpty() ? DamageTrace.Stage.ZERO_DAMAGE : DamageTrace.Stage.REPLACED;
                var trace = attackTrace(operationId, targetId, rollMode, roll, ac, baseDamage, reduction, tacticalDamage,
                        false, 0, 0, resolved.evidence(coordinator.damageExecution.damageEvidence(actor, state, stage, null, List.of())));
                String detail = replacements.isEmpty() ? "hit with zero tactical damage" : "hit replaced by " + replacements;
                coordinator.engine.publish(encounterId, damageId, 0, OperationRecord.Outcome.COMPLETED, detail, 0, 0, true);
                return coordinator.engine.publish(encounterId, operationId, 0, OperationRecord.Outcome.COMPLETED,
                        detail, 0, 0, true, trace);
            }
            var definition = coordinator.actorStates.content().configuredMob(encounterId, actor);
            boolean charge = definition != null && definition.passives().contains(
                    cc.sighs.dndturn.domain.mob.MobDefinition.Trait.AQUATIC_ATTACK);
            var observed = TacticalDamageContext.hurtObserved(level, target, source, tacticalDamage,
                !charge && effects.knockback(), damageId, coordinator,
                    new SurvivalRules(encounterId, roll.critical(), reduction, resolved.segments(), false, coordinator.damageResolution.random(encounterId)));
            boolean accepted = observed.accepted();
            if (accepted && charge && target.isAlive()) {
                var beforePush = target.getDeltaMovement();
                var speed = actor.getEffect(net.minecraft.world.effect.MobEffects.SPEED);
                var slow = actor.getEffect(net.minecraft.world.effect.MobEffects.SLOWNESS);
                float factor = Math.clamp(.5F * (float)actor.getAttributeValue(
                        net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED), .2F, 2F)
                        + .25F * ((speed == null ? 0 : speed.getAmplifier() + 1) - (slow == null ? 0 : slow.getAmplifier() + 1));
                actor.causeExtraKnockback(target, 2 * factor, target.position().subtract(actor.position()).normalize().scale(.5));
                if (!target.getDeltaMovement().equals(beforePush))
                    cc.sighs.dndturn.platform.server.runtime.ServerRuntime.encounters(level.getServer())
                            .movement().noteKnockbackImpulse(target, damageId);
            }
            if (accepted && roll.critical()) level.getChunkSource().sendToTrackingPlayersAndSelf(target,
                new net.minecraft.network.protocol.game.ClientboundAnimatePacket(target,
                    net.minecraft.network.protocol.game.ClientboundAnimatePacket.CRITICAL_HIT));
            if (accepted && effects.heldItemHooks() && actor instanceof ServerPlayer player) {
                ItemStack weapon = player.getMainHandItem();
                if (weapon.hurtEnemy(target, player)) weapon.postHurtEnemy(target, player);
            }
            var resultFacts = DamageResolution.observe(target, healthBefore, absorptionBefore, accepted, true);
            float healthLoss = resultFacts.healthLoss(), absorptionLoss = resultFacts.absorptionLoss();
            OperationRecord.Outcome effectOutcome = resultFacts.outcome();
            DamageTrace trace = attackTrace(operationId, targetId, rollMode, roll, ac,
                baseDamage, reduction, tacticalDamage, accepted, absorptionLoss, healthLoss,
                resolved.evidence(coordinator.damageExecution.damageEvidence(actor, state, accepted ? DamageTrace.Stage.VANILLA_ACCEPTED
                    : DamageTrace.Stage.VANILLA_REJECTED, observed,
                    equipmentChanges(equipmentBefore, equipmentSnapshot(actor, target)))));
            coordinator.engine.publish(encounterId, damageId, 0, effectOutcome,
                "vanilla hurtServer=" + accepted + " absorptionLoss=" + absorptionLoss
                    + " healthLoss=" + healthLoss, 0, healthLoss, true);
            coordinator.actorStates.observedHit(damageId, actor, target, accepted, healthLoss + absorptionLoss);
            return coordinator.engine.publish(encounterId, operationId, 0, effectOutcome == OperationRecord.Outcome.PARTIAL
                    ? effectOutcome : OperationRecord.Outcome.COMPLETED,
                "attack hit: die=" + roll.die() + " effect=" + effectOutcome, 0, healthLoss, true, trace);
        } catch (RuntimeException error) {
            var facts = DamageResolution.observe(target, healthBefore, absorptionBefore, false, false);
            var childResult = coordinator.engine.resultFor(encounterId, damageId);
            if (childResult == null)
                childResult = coordinator.engine.publish(encounterId, damageId, 0, facts.outcome(),
                    "world damage outcome unknown: " + error.getClass().getSimpleName()
                        + " absorptionLoss=" + facts.absorptionLoss(), 0, facts.healthLoss(), true);
            CombatActionExecution.LOGGER.error("Tactical damage {} requires reconciliation", damageId, error);
            if (coordinator.engine.resultFor(encounterId, operationId) == null)
                return coordinator.engine.publish(encounterId, operationId, 0, OperationRecord.Outcome.UNKNOWN,
                    "world damage outcome unknown", 0, childResult.actualDamage(), true);
            return coordinator.engine.resultFor(encounterId, operationId);
        } finally {
            coordinator.outcomes.exitOutcome();
            coordinator.outcomes.flushWorldOutcome();
            if (coordinator.engine.encounterIds().contains(encounterId)) coordinator.host.sync(coordinator.engine.stateView(encounterId));
        }
        } catch (RuntimeException error) {
            OperationRecord.Result known = coordinator.engine.resultFor(encounterId, operationId);
            if (known != null) return known;
            if (!coordinator.engine.encounterIds().contains(encounterId)) throw error;
            OperationRecord.Outcome outcome = effectStarted
                ? OperationRecord.Outcome.UNKNOWN : OperationRecord.Outcome.REJECTED;
            if (damageId != null && coordinator.engine.pendingOperation(encounterId, damageId) != null)
                coordinator.engine.publish(encounterId, damageId, 0, outcome,
                    effectStarted ? "damage effect outcome unknown" : "damage preparation failed", 0, 0, true);
            if (permitId != null && !effectStarted) coordinator.engine.revokeEffectPermit(encounterId, permitId);
            if (coordinator.engine.pendingOperation(encounterId, operationId) != null) {
                OperationRecord.Result failed = coordinator.engine.publish(encounterId, operationId, 0, outcome,
                    (effectStarted ? "attack effect outcome unknown: " : "attack preparation failed: ")
                        + error.getClass().getSimpleName(), 0, 0, true);
                coordinator.host.sync(coordinator.engine.stateView(encounterId));
                return failed;
            }
            throw error;
        }
    }

    int armorClass(LivingEntity target, cc.sighs.dndturn.domain.fact.FactSlice defenseFacts) {
        int player = PlayerArmorRules.armorClass(target,
            coordinator.actorStates.state(target.getUUID()).persistent().character());
        return player >= 0 ? player : RuleResolver.armorClass(defenseFacts);
    }

    DamageTrace rangedTrace(LivingEntity player, UUID targetId, UUID operation, boolean opening) {
        var state = coordinator.engine.stateView(coordinator.engine.encounterOf(player.getUUID()));
        LivingEntity target = (LivingEntity) player.level().getEntity(targetId);
        var defenseFacts = coordinator.actorStates.snapshots().defense(target);
        int ac = armorClass(target, defenseFacts);
        var binding = coordinator.actorStates.content().participant(state.id(), player.getUUID());
        var ranged = binding == null ? null : binding.rangedAction();
        var mode = CombatRules.mode(opening, state.members().get(targetId).dodging() || coordinator.actorStates.frightened(player)
                || ranged != null && ranged.longRange() > 0 && player.distanceTo(target) > ranged.range());
        int reduction = RuleResolver.reduction(defenseFacts);
        // The launch intent captures the roll; actual projectile base damage is captured at insertion.
        AttackProfile profile;
        if (player instanceof ServerPlayer shooter) {
            profile = cc.sighs.dndturn.platform.server.character.PlayerWeaponRules.profile(shooter,
                coordinator.actorStates.state(shooter.getUUID()).persistent().character());
        } else {
            profile = binding == null ? null : binding.rangedProfile();
        }
        double base = 0;
        var plan = coordinator.damageResolution.resolveAttack(state.id(), target, ac, reduction, base, mode, null,
            profile == null ? CombatRules.ATTACK_BONUS : profile.attackBonus(), null).plan();
        var roll = plan.roll();
        return attackTrace(operation, targetId, mode, roll, ac, base, reduction,
            plan.damage(), false, 0, 0, null);
    }
}
