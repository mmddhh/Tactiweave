package cc.sighs.dndturn.domain.encounter.operation;

import cc.sighs.dndturn.domain.resolution.CombatRules;
import cc.sighs.dndturn.domain.mob.DamagePacket;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Captured rule decision and observed vanilla damage effects for one root attack. */
public record DamageTrace(UUID operationId, UUID targetId, CombatRules.RollMode rollMode,
                          int firstDie, int secondDie, int selectedDie, int rollTotal,
                          int targetArmorClass, boolean hit, boolean critical,
                          double weaponDamage, int toughnessReduction, int tacticalDamage,
                          boolean vanillaAccepted, float absorptionLoss, float healthLoss,
                          DamageEvidence evidence) {
    public enum Stage { MISS, ZERO_DAMAGE, VANILLA_ACCEPTED, VANILLA_REJECTED, REPLACED, UNKNOWN }

    public record Survival(boolean stabilizedByVenom, DamagePacket.Save fortitude) {}

    /** Value-only observations made after the authorized vanilla call. */
    public record DamageEvidence(UUID sourceId, String rulesRevision, long regionVersion,
                                 boolean knockbackEnabled, Stage stage,
                                 float shieldBlockedContribution, boolean shieldWearCalled,
                                 boolean knockbackEventObserved, boolean knockbackMoved,
                                 List<EquipmentChange> equipmentChanges,
                                 UUID historicalOwnerId, UUID sourceEncounterId, UUID rootOperationId, Displacement displacement,
                                 List<DamagePacket.Resolved> segments, DamagePacket.Save save, Survival survival) {
        public DamageEvidence withSegments(List<DamagePacket.Resolved> segments, DamagePacket.Save save) {
            return new DamageEvidence(sourceId, rulesRevision, regionVersion, knockbackEnabled, stage,
                    shieldBlockedContribution, shieldWearCalled, knockbackEventObserved, knockbackMoved,
                    equipmentChanges, historicalOwnerId, sourceEncounterId, rootOperationId, displacement, segments, save, survival);
        }

        public DamageEvidence {
            Objects.requireNonNull(sourceId);
            Objects.requireNonNull(rulesRevision);
            Objects.requireNonNull(stage);
            segments = List.copyOf(segments);
            if (segments.size() > 8) throw new IllegalArgumentException("damage segment bound");
            equipmentChanges = List.copyOf(equipmentChanges);
            if (rulesRevision.isBlank() || regionVersion < 0
                || !Float.isFinite(shieldBlockedContribution) || shieldBlockedContribution < 0)
                throw new IllegalArgumentException("invalid damage evidence");
        }
    }

    /** Collision response under the damage child's permit; never active movement spending. */
    public record Displacement(UUID operationId, double requestedX, double requestedY, double requestedZ,
                               double actualX, double actualY, double actualZ, long settlementTick) {
        public Displacement {
            Objects.requireNonNull(operationId);
            if (settlementTick < 0 || !Double.isFinite(requestedX) || !Double.isFinite(requestedY) || !Double.isFinite(requestedZ)
                || !Double.isFinite(actualX) || !Double.isFinite(actualY) || !Double.isFinite(actualZ))
                throw new IllegalArgumentException("invalid displacement evidence");
        }
    }

    public record EquipmentChange(UUID ownerId, String slot, String beforeItem, String afterItem,
                                  int beforeCount, int afterCount, int beforeDamage, int afterDamage) {
        public EquipmentChange {
            Objects.requireNonNull(ownerId);
            Objects.requireNonNull(slot);
            Objects.requireNonNull(beforeItem);
            Objects.requireNonNull(afterItem);
            if (slot.isBlank() || beforeItem.isBlank() || afterItem.isBlank()
                || beforeCount < 0 || afterCount < 0 || beforeDamage < 0 || afterDamage < 0)
                throw new IllegalArgumentException("invalid equipment change");
        }
    }

    public DamageTrace {
        Objects.requireNonNull(operationId);
        Objects.requireNonNull(targetId);
        Objects.requireNonNull(rollMode);
        boolean automatic = firstDie == 0 && secondDie == 0 && selectedDie == 0 && rollTotal == 0
                && hit && !critical && evidence != null && (!evidence.segments().isEmpty() || evidence.save() != null);
        if (!automatic && (firstDie < 1 || firstDie > 20 || secondDie < 1 || secondDie > 20
            || selectedDie < 1 || selectedDie > 20) || targetArmorClass < 0
            || !Double.isFinite(weaponDamage) || weaponDamage < 0
            || toughnessReduction < 0 || tacticalDamage < 0
            || !Float.isFinite(absorptionLoss) || absorptionLoss < 0
            || !Float.isFinite(healthLoss) || healthLoss < 0
            || (!hit && (tacticalDamage != 0 || vanillaAccepted || absorptionLoss != 0 || healthLoss != 0)))
            throw new IllegalArgumentException("invalid damage trace");
        if (evidence != null && (evidence.stage() == Stage.MISS && hit
            || evidence.stage() == Stage.REPLACED && (!hit || vanillaAccepted || healthLoss != 0 || absorptionLoss != 0)
            || evidence.stage() == Stage.ZERO_DAMAGE && (!hit || tacticalDamage != 0)
            || evidence.stage() == Stage.VANILLA_ACCEPTED && !vanillaAccepted
            || evidence.stage() == Stage.VANILLA_REJECTED && vanillaAccepted))
            throw new IllegalArgumentException("damage stage conflicts with observed result");
    }
}
