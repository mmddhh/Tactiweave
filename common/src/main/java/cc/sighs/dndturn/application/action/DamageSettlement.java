package cc.sighs.dndturn.application.action;

import cc.sighs.dndturn.domain.encounter.operation.OperationRecord.Outcome;
import cc.sighs.dndturn.domain.mob.DamagePacket;
import cc.sighs.dndturn.domain.mob.DefenseProfile;
import cc.sighs.dndturn.domain.resolution.AttackResolution;
import cc.sighs.dndturn.domain.resolution.CombatRules;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;

/** One admitted strike. Native callbacks supply observations only, never another roll. */
public final class DamageSettlement {
    private DamageSettlement() {}

    public record Strike(CombatRules.AttackRoll roll, double baseDamage, int damage,
                         List<DamagePacket.Resolved> segments, DamagePacket.Save save) {
        public Strike { segments = List.copyOf(segments); }
    }

    public static Strike resolve(AttackResolution.Defense defense, CombatRules.RollMode mode, int bonus,
            boolean attack, CombatRules.AttackRoll launch, double base, DamagePacket packet,
            DefenseProfile profile, Random random, Supplier<DamagePacket.Save> savingThrow,
            int saveFrom, boolean half) {
        AttackResolution.validateDamage(base, defense);
        var roll = launch != null ? launch : attack
                ? CombatRules.rollAttack(random, mode, defense.armorClass(), bonus)
                : new CombatRules.AttackRoll(0, 0, 0, 0, true, false);
        if (!roll.hit()) return new Strike(roll, base, 0, List.of(), null);
        var save = savingThrow == null ? null : savingThrow.get();
        var parts = packet == null ? List.<DamagePacket.Resolved>of()
                : packet.resolve(profile, random, save, saveFrom, half);
        if (packet != null) base = parts.stream().mapToInt(DamagePacket.Resolved::applied).reduce(0, Math::addExact);
        return new Strike(roll, base, CombatRules.damageAfterReduction(base, defense.reduction(), roll.critical()),
                parts, save);
    }

    public record Observation(float healthLoss, float absorptionLoss, Outcome outcome) {}

    public static Observation observe(float health, float after, float absorption, float remaining,
                                      boolean accepted, boolean known) {
        float loss = Math.max(0, health - after);
        float absorbed = Math.max(0, absorption - remaining);
        return new Observation(loss, absorbed, !known ? Outcome.UNKNOWN : accepted ? Outcome.COMPLETED
                : loss > 0 || absorbed > 0 ? Outcome.PARTIAL : Outcome.REJECTED);
    }
}
