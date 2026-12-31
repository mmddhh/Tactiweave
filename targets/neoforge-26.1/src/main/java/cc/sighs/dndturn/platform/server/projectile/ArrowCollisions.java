package cc.sighs.dndturn.platform.server.projectile;

import cc.sighs.dndturn.platform.server.damage.SurvivalRules;
import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.platform.server.damage.DamageResolution;
import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.encounter.operation.ProjectileOrigin;
import cc.sighs.dndturn.domain.fact.RuleFacts;
import cc.sighs.dndturn.domain.resolution.AttackProfile;
import cc.sighs.dndturn.domain.resolution.CombatRules;
import cc.sighs.dndturn.domain.resolution.RuleResolver;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.server.character.PlayerArmorRules;
import cc.sighs.dndturn.platform.server.damage.TacticalDamageContext;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import cc.sighs.dndturn.platform.server.projectile.ProjectileExecutionCoordinator.*;

final class ArrowCollisions {
    private final ProjectileExecutionCoordinator coordinator;

    ArrowCollisions(ProjectileExecutionCoordinator owner) { this.coordinator = owner; }

    boolean handleArrowImpact(AbstractArrow arrow, HitResult hit) {
        coordinator.requireThread();
        if (coordinator.projectileQuarantine.quarantinedProjectiles.containsKey(arrow.getUUID())) return true;
        if (!(arrow.level() instanceof ServerLevel level)) return false;
        UUID recorded = coordinator.projectileDomains.liveProjectileDomain(arrow.getUUID());
        if (recorded == null) return false;
        UUID encounterId = coordinator.engine.canonicalEncounterId(recorded);
        if (!coordinator.engine.encounterIds().contains(encounterId)) return false;
        if (!encounterId.equals(coordinator.environment.domain(level))) return true;
        ProjectileOrigin origin = coordinator.projectileSources.projectileOrigins.get(arrow.getUUID());
        if (origin == null) origin = new ProjectileOrigin(arrow.getUUID(), null, null, null,
            level.dimension().identifier().toString(), coordinator.host.clock(), 0, "", "", false, false, false);
        if (hit instanceof EntityHitResult impact
                && impact.getEntity() instanceof net.minecraft.world.entity.projectile.hurtingprojectile.LargeFireball fireball
                && origin.launchVerified() && origin.ownerWasPlayer() && origin.rootOperationId() != null
                && ammoSupported(origin.ammoId()) && weaponSupported(origin.weaponId())
                && !origin.weaponEnchanted() && !arrow.isOnFire() && arrow.getPierceLevel() == 0
                && coordinator.deflect(arrow, origin, fireball, encounterId)) return true;
        if (!(hit instanceof EntityHitResult entityHit)
            || !(entityHit.getEntity() instanceof LivingEntity target)
            || coordinator.engine.encounterOf(target.getUUID()) == null) {
            rejectArrowImpact(arrow, hit, encounterId, origin,
                "arrow impact target is outside the authorized living member set");
            return true;
        }
        UUID ownerId = origin.ownerId();
        if (origin.ownerWasPlayer() && target instanceof ServerPlayer) {
            rejectArrowImpact(arrow, hit, encounterId, origin, "PvP arrow forbidden");
            return true;
        }
        if (origin.launchTrace() != null && !origin.launchTrace().targetId().equals(target.getUUID())) {
            rejectArrowImpact(arrow, hit, encounterId, origin, "projectile collided with unselected target"); return true;
        }
        String unsupported = !origin.launchVerified() ? "launch evidence unavailable"
            : !ammoSupported(origin.ammoId()) ? "arrow ammunition effect unsupported"
            : origin.weaponEnchanted() ? "bow enchantment effect unsupported"
            : arrow.isOnFire() ? "arrow fire effect unsupported"
            : arrow.getPierceLevel() > 0 ? "piercing arrow effect unsupported"
            : !weaponSupported(origin.weaponId()) ? "weapon effect unsupported" : null;
        if (unsupported != null) {
            rejectArrowImpact(arrow, hit, encounterId, origin, unsupported);
            return true;
        }
        Entity owner = ownerId == null ? null : coordinator.host.resolve(ownerId);
        UUID shooterDomain = ownerId == null ? null : coordinator.engine.encounterOf(ownerId);
        UUID targetDomain = coordinator.engine.encounterOf(target.getUUID());
        if (!encounterId.equals(targetDomain)) {
            UUID sourceDomain = encounterId;
            coordinator.host.queueMerge(coordinator.engine.requestCausalMerge(sourceDomain, targetDomain));
            coordinator.projectileRecovery.pendingProjectileAttacks.put(arrow.getUUID(),
                new PendingProjectileAttack(target.getUUID(), sourceDomain));
            coordinator.persistence.changed();
            return true;
        }
        if (shooterDomain != null && !coordinator.engine.canonicalEncounterId(shooterDomain).equals(encounterId)) {
            coordinator.host.queueMerge(coordinator.engine.requestCausalMerge(shooterDomain, encounterId));
            coordinator.projectileRecovery.pendingProjectileAttacks.put(arrow.getUUID(),
                new PendingProjectileAttack(target.getUUID(), shooterDomain));
            coordinator.persistence.changed();
            return true;
        }
        if (owner instanceof LivingEntity living && !living.isDeadOrDying()
            && shooterDomain == null && owner.level() == level)
            coordinator.actorStates.content().admit(encounterId, living, coordinator.actorStates,
                    budget -> coordinator.engine.join(encounterId, ownerId, budget));
        UUID operationId = arrowOperationId(arrow.getUUID(), target.getUUID());
        OperationRecord.Result previous = coordinator.engine.resultFor(encounterId, operationId);
        if (previous != null) {
            arrow.discard();
            return true;
        }
        StateView state = coordinator.engine.stateView(encounterId);
        boolean openingAdvantage = owner instanceof LivingEntity livingOwner
            && target instanceof Mob mob && mob.getTarget() != livingOwner
            && state.members().containsKey(ownerId)
            && !coordinator.engine.hasAttemptedAttack(encounterId, ownerId);
        OperationRecord.Snapshot root = coordinator.host.operationSnapshot(operationId, null,
            encounterId, ownerId == null ? arrow.getUUID() : ownerId, arrow.getUUID(),
            target.getUUID(), coordinator.host.clock(), state.version(), null, null,
            OperationRecord.Kind.ATTACK);
        UUID permitId = null;
        UUID damageId = null;
        DamageTrace attempted = null;
        float healthBefore = target.getHealth();
        float absorptionBefore = target.getAbsorptionAmount();
        LivingEntity equipmentOwner = owner instanceof LivingEntity living ? living : null;
        Map<EquipmentKey, EquipmentValue> equipmentBefore = equipmentSnapshot(equipmentOwner, target);
        if (!coordinator.engine.beginCausalProjectileAttack(origin, root)) return true;
        if (shooterDomain == null && ownerId != null) coordinator.engine.preserveActionOnNextTurn(encounterId, ownerId);
        var diagnosticOrigin = origin;
        DebugDiagnostics.log("PROJECTILE_ATTACK_ACCEPTED", () -> "op=" + root.operationId()
            + " root=" + diagnosticOrigin.rootOperationId() + " actor=" + root.owner() + " projectile=" + root.source()
            + " encounter=" + root.encounterId() + " target=" + root.target());
        try {
            if (ownerId != null && state.members().containsKey(ownerId))
                coordinator.engine.setHostile(encounterId, ownerId, target.getUUID(), true);
            var definition = coordinator.actorStates.content().mob(encounterId, target);
            if (definition != null && definition.passives().contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.SHELL)
                    && target instanceof cc.sighs.dndturn.platform.server.damage.TacticalDamageContext.Shell shell
                    && shell.dndturn$peek() == 0 && arrow instanceof net.minecraft.world.entity.projectile.arrow.Arrow) {
                var direction = net.minecraft.world.entity.projectile.ProjectileDeflection.REVERSE;
                direction.deflect(arrow, target, arrow.getRandom());
                coordinator.engine.publish(encounterId, operationId, 0, OperationRecord.Outcome.COMPLETED,
                        "arrow deflected by closed shell", 0, 0, true);
                coordinator.host.sync(coordinator.engine.stateView(encounterId));
                return true;
            }
            var defenseFacts = coordinator.actorStates.snapshots().defense(target);
            int armorClass = PlayerArmorRules.armorClass(target,
                coordinator.actorStates.state(target.getUUID()).persistent().character());
            if (armorClass < 0) armorClass = RuleResolver.armorClass(defenseFacts);
            double toughness = defenseFacts.read(RuleFacts.DEFENSE, RuleFacts.TOUGHNESS);
            if (!Double.isFinite(toughness) || toughness > Integer.MAX_VALUE)
                throw new IllegalStateException("unsupported target toughness");
            int reduction = RuleResolver.reduction(defenseFacts);
            CombatRules.RollMode mode = CombatRules.mode(openingAdvantage,
                state.members().get(target.getUUID()).dodging()
                        || owner instanceof LivingEntity shooter && coordinator.actorStates.frightened(shooter));
            DamageTrace launchTrace = origin.launchTrace();
            if (launchTrace != null) { mode = launchTrace.rollMode(); armorClass = launchTrace.targetArmorClass(); reduction = launchTrace.toughnessReduction(); }
            AttackProfile profile;
            if (origin.ownerWasPlayer() && ownerId != null && owner instanceof ServerPlayer player) {
                profile = cc.sighs.dndturn.platform.server.character.PlayerWeaponRules.profileFor(
                    coordinator.actorStates.state(player.getUUID()).persistent().character(), origin.weaponId());
            } else {
                var bound = ownerId == null ? null : coordinator.actorStates.content().participant(encounterId, ownerId);
                profile = bound == null ? null : bound.rangedProfile();
            }
            // A captured launch already fixed the total with its own bonus; recompute from those dice only.
            int attackBonus = launchTrace != null ? launchTrace.rollTotal() - launchTrace.selectedDie()
                : profile != null ? profile.attackBonus()
                : CombatRules.ATTACK_BONUS;
            var resolved = coordinator.damageResolution.resolveAttack(encounterId, target, armorClass, reduction, origin.arrowBaseDamage(),
                mode, launchTrace, attackBonus, profile);
            var damagePlan = resolved.plan();
            double baseDamage = damagePlan.baseDamage();
            CombatRules.AttackRoll roll = damagePlan.roll();
            if (!roll.hit()) {
                DamageTrace trace = attackTrace(operationId, target.getUUID(), mode, roll, armorClass,
                    baseDamage, reduction, 0, false, 0, 0,
                    resolved.evidence(damageEvidence(arrow, state, DamageTrace.Stage.MISS, null, List.of())));
                coordinator.engine.publish(encounterId, operationId, 0, OperationRecord.Outcome.COMPLETED,
                    "arrow missed: die=" + roll.die() + " AC=" + armorClass, 0, 0, true, trace);
                arrow.discard();
                coordinator.host.sync(coordinator.engine.stateView(encounterId));
                return true;
            }
            int tacticalDamage = damagePlan.damage();
            if (definition != null && tacticalDamage > 0) {
                var traits = definition.passives();
                if (traits.contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.ARROW_WARD_BELOW_HALF)
                        && target.getHealth() < target.getMaxHealth() * .5F) tacticalDamage = 0;
                if (traits.contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.PROJECTILE_REACTION)
                        && !coordinator.actorStates.incapacitated(target.getUUID())) {
                    var reaction = coordinator.host.operationSnapshot(UUID.randomUUID(), operationId, encounterId,
                            target.getUUID(), target.getUUID(), root.owner(), coordinator.host.clock(),
                            coordinator.engine.stateView(encounterId).version(), null, null, OperationRecord.Kind.INTERRUPT);
                    if (coordinator.engine.beginOperation(reaction)) {
                        coordinator.engine.publish(encounterId, reaction.operationId(), 0, OperationRecord.Outcome.COMPLETED,
                                "projectile cancelled by reaction", 0, 0, true);
                        tacticalDamage = 0;
                    }
                }
            }
            attempted = attackTrace(operationId, target.getUUID(), mode, roll, armorClass,
                baseDamage, reduction, tacticalDamage, false, 0, 0,
                resolved.evidence(damageEvidence(arrow, state, DamageTrace.Stage.UNKNOWN, null, List.of())));
            if (tacticalDamage == 0) {
                DamageTrace trace = attackTrace(operationId, target.getUUID(), mode, roll, armorClass,
                    baseDamage, reduction, 0, false, 0, 0,
                    resolved.evidence(damageEvidence(arrow, state, DamageTrace.Stage.ZERO_DAMAGE, null, List.of())));
                coordinator.engine.publish(encounterId, operationId, 0, OperationRecord.Outcome.COMPLETED,
                    "arrow hit with zero tactical damage", 0, 0, true, trace);
                arrow.discard();
                coordinator.host.sync(coordinator.engine.stateView(encounterId));
                return true;
            }
            permitId = UUID.randomUUID();
            coordinator.engine.issueOutcomePermit(new EncounterAuthority.OutcomePermit(permitId, encounterId,
                operationId, arrow.getUUID(), Set.of(target.getUUID()),
                Set.of(EncounterPhase.ENVIRONMENT), 1, coordinator.engine.stateView(encounterId).round()));
            damageId = UUID.randomUUID();
            OperationRecord.Snapshot child = coordinator.host.operationSnapshot(damageId, operationId,
                encounterId, root.owner(), arrow.getUUID(), target.getUUID(), coordinator.host.clock(),
                coordinator.engine.stateView(encounterId).version(), null, null, OperationRecord.Kind.DAMAGE);
            if (!coordinator.engine.beginOperation(child, permitId))
                throw new IllegalStateException("arrow damage permit rejected");
            coordinator.host.enterOutcome();
            try {
                DamageSource source = level.damageSources().source(TacticalDamageContext.DAMAGE_TYPE,
                    arrow, owner);
                var observation = TacticalDamageContext.hurtObserved(level, target, source,
                    tacticalDamage, coordinator.host.knockback(encounterId), damageId, coordinator.host.damageAttempt(),
                        new SurvivalRules(encounterId, roll.critical(), reduction, resolved.segments(), false, coordinator.damageResolution.random(encounterId)));
                var resultFacts = DamageResolution.observe(target, healthBefore, absorptionBefore, observation.accepted(), true);
                float healthLoss = resultFacts.healthLoss(), absorptionLoss = resultFacts.absorptionLoss();
                var save = observation.accepted() && ownerId != null && !origin.ownerWasPlayer()
                        ? cc.sighs.dndturn.platform.server.action.ArrowConditions.impact(coordinator.actorStates,
                            encounterId, damageId, ownerId, target, coordinator.damageResolution.random(encounterId)) : null;
                DamageTrace trace = attackTrace(operationId, target.getUUID(), mode, roll, armorClass,
                    baseDamage, reduction, tacticalDamage, observation.accepted(),
                    absorptionLoss, healthLoss,
                    damageEvidence(arrow, state, observation.accepted() ? DamageTrace.Stage.VANILLA_ACCEPTED
                        : DamageTrace.Stage.VANILLA_REJECTED, observation,
                        equipmentChanges(equipmentBefore, equipmentSnapshot(equipmentOwner, target))).withSegments(resolved.segments(), save));
                coordinator.engine.publish(encounterId, damageId, 0,
                    resultFacts.outcome(),
                    "arrow hurtServer=" + observation.accepted() + " absorptionLoss=" + absorptionLoss,
                    0, healthLoss, true);
                coordinator.actorStates.observedHit(damageId, equipmentOwner, target, observation.accepted(), healthLoss + absorptionLoss);
                coordinator.engine.publish(encounterId, operationId, 0, resultFacts.outcome() == OperationRecord.Outcome.PARTIAL
                        ? OperationRecord.Outcome.PARTIAL : OperationRecord.Outcome.COMPLETED,
                    "arrow hit: die=" + roll.die(), 0, healthLoss, true, trace);
                arrow.discard();
                coordinator.host.sync(coordinator.engine.stateView(encounterId));
                return true;
            } finally {
                coordinator.host.exitOutcome();
            }
        } catch (RuntimeException failure) {
            coordinator.projectileQuarantine.quarantineProjectile(arrow.getUUID(), encounterId, target.getUUID(),
                "arrow world effect uncertain: " + failure.getClass().getSimpleName());
            float healthLoss = Math.max(0, healthBefore - target.getHealth());
            float absorptionLoss = Math.max(0, absorptionBefore - target.getAbsorptionAmount());
            DamageTrace unknown = attempted == null ? null : new DamageTrace(operationId,
                target.getUUID(), attempted.rollMode(), attempted.firstDie(), attempted.secondDie(),
                attempted.selectedDie(), attempted.rollTotal(), attempted.targetArmorClass(),
                attempted.hit(), attempted.critical(), attempted.weaponDamage(), attempted.toughnessReduction(),
                attempted.tacticalDamage(), false, absorptionLoss, healthLoss,
                damageEvidence(arrow, state, DamageTrace.Stage.UNKNOWN, null,
                    equipmentChanges(equipmentBefore, equipmentSnapshot(equipmentOwner, target))));
            if (damageId != null && coordinator.engine.pendingOperation(encounterId, damageId) != null)
                coordinator.engine.publish(encounterId, damageId, 0, OperationRecord.Outcome.UNKNOWN,
                    "arrow world effect uncertain: " + failure.getClass().getSimpleName(), 0, healthLoss, true);
            if (coordinator.engine.pendingOperation(encounterId, operationId) != null)
                coordinator.engine.publish(encounterId, operationId, 0, OperationRecord.Outcome.UNKNOWN,
                    "arrow world effect uncertain: " + failure.getClass().getSimpleName(), 0, healthLoss, true, unknown);
            coordinator.host.sync(coordinator.engine.stateView(encounterId));
            ProjectileExecutionCoordinator.LOGGER.error("Arrow {} tactical settlement failed", arrow.getUUID(), failure);
            return true;
        } finally {
            if (permitId != null && coordinator.engine.encounterIds().contains(encounterId))
                coordinator.engine.revokeEffectPermit(encounterId, permitId);
            coordinator.host.flushOutcome();
        }
    }

    private static boolean ammoSupported(String id) {
        return "minecraft:arrow".equals(id) || "dndturn:iron_arrow".equals(id) || "dndturn:iron_bolt".equals(id);
    }

    private static boolean weaponSupported(String id) {
        if (id == null || id.isEmpty() || "minecraft:bow".equals(id) || "minecraft:crossbow".equals(id)) return true;
        if (!id.startsWith("dndturn:iron_")) return false;
        String path = id.substring("dndturn:iron_".length());
        var spec = cc.sighs.dndturn.platform.server.character.DndEquipmentCatalog.WEAPONS.get(path);
        return spec != null && spec.ranged();
    }

    static UUID arrowOperationId(UUID projectileId, UUID targetId) {
        return UUID.nameUUIDFromBytes(("dndturn:arrow:" + projectileId + ':' + targetId)
            .getBytes(StandardCharsets.UTF_8));
    }

    private void rejectArrowImpact(AbstractArrow arrow, HitResult hit, UUID encounterId,
                                   ProjectileOrigin origin, String reason) {
        String collision = hit instanceof EntityHitResult entityHit
            ? "entity:" + entityHit.getEntity().getUUID()
            : hit.getType() + ":" + BlockPos.containing(hit.getLocation());
        UUID operationId = UUID.nameUUIDFromBytes(("dndturn:arrow-effect:" + arrow.getUUID()
            + ':' + collision).getBytes(StandardCharsets.UTF_8));
        coordinator.engine.rejectCausalProjectileEffect(encounterId, operationId,
            origin.ownerId() == null ? arrow.getUUID() : origin.ownerId(), arrow.getUUID(),
            hit instanceof EntityHitResult entityHit ? entityHit.getEntity().getUUID() : null,
            coordinator.host.clock(), reason);
        arrow.discard();
        coordinator.host.sync(coordinator.engine.stateView(encounterId));
    }

    DamageTrace.DamageEvidence damageEvidence(Entity actor, StateView state,
            DamageTrace.Stage stage, TacticalDamageContext.HurtObservation observed,
            List<DamageTrace.EquipmentChange> changes) {
        return DamageResolution.damageEvidence(actor, state, stage, observed, changes,
            coordinator.projectileSources.projectileOrigins.get(actor.getUUID()), coordinator.host.knockback(state.id()));
    }
}
