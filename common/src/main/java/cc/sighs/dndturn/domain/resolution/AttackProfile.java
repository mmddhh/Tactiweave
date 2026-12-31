package cc.sighs.dndturn.domain.resolution;

import cc.sighs.dndturn.domain.mob.DamagePacket;
import java.util.Objects;

/** Captured attack and all of its damage segments. */
public record AttackProfile(int attackBonus, DamagePacket damage, boolean magical) {
    public AttackProfile {
        if (attackBonus < -20 || attackBonus > 50) throw new IllegalArgumentException("attack bonus");
        Objects.requireNonNull(damage);
    }
}
