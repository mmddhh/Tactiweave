package cc.sighs.tactiweave.domain.mob;

import cc.sighs.tactiweave.domain.character.Ability;
import java.util.*;

/** Only descriptors with an implemented tactical executor are admitted. */
public sealed interface MobAction permits MobAction.Attack, MobAction.SaveArea {
    String id();
    List<DamageComponent> damage();
    record Attack(String id, int attackBonus, int reachTicks, int rangeTicks, List<DamageComponent> damage,
                  String mainHandTag, boolean packTactics, boolean windup) implements MobAction {
        public Attack(String id, int attackBonus, int reachTicks, int rangeTicks, List<DamageComponent> damage) {
            this(id, attackBonus, reachTicks, rangeTicks, damage, null, false, false);
        }
        public Attack {
            validate(id, damage); damage = List.copyOf(damage);
            if (mainHandTag != null) cc.sighs.tactiweave.domain.fact.FactKey.requireId(mainHandTag);
            if (attackBonus < -20 || attackBonus > 50 || reachTicks < 0 || reachTicks > 64 || rangeTicks < 0 || rangeTicks > 512)
                throw new IllegalArgumentException("attack descriptor");
        }
    }
    record SaveArea(String id, Ability saveAbility, int saveDc, boolean halfOnSave, int radiusTicks,
                    int rangeTicks, List<DamageComponent> damage, boolean participantArea, int maxHealthPercent) implements MobAction {
        public SaveArea(String id, Ability saveAbility, int saveDc, boolean halfOnSave, int radiusTicks,
                        int rangeTicks, List<DamageComponent> damage) {
            this(id, saveAbility, saveDc, halfOnSave, radiusTicks, rangeTicks, damage, false, 0);
        }
        public SaveArea {
            validate(id, damage); damage = List.copyOf(damage); Objects.requireNonNull(saveAbility);
            if (maxHealthPercent < 0 || maxHealthPercent > 100 || saveDc < 0 || saveDc > 40 || radiusTicks < 0 || radiusTicks > 64 || rangeTicks < 0 || rangeTicks > 512)
                throw new IllegalArgumentException("save area descriptor");
        }
    }
    private static void validate(String id, List<DamageComponent> damage) {
        Objects.requireNonNull(id); Objects.requireNonNull(damage);
        if (id.isBlank() || id.length() > 128 || damage.isEmpty() || damage.size() > 8)
            throw new IllegalArgumentException("mob action descriptor");
    }
}
