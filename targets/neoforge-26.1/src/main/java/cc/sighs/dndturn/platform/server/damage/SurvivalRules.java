package cc.sighs.dndturn.platform.server.damage;

import cc.sighs.dndturn.domain.character.Ability;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.mob.DamagePacket;
import cc.sighs.dndturn.domain.mob.DamageType;
import cc.sighs.dndturn.domain.mob.MobDefinition;
import cc.sighs.dndturn.domain.resolution.CombatRules;
import cc.sighs.dndturn.platform.server.character.EncounterContentCache;
import cc.sighs.dndturn.platform.server.character.SaveService;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;

/** Exists only during the authorized native damage call, after reductions and before absorption. */
public record SurvivalRules(UUID encounter, boolean critical, int toughness, List<DamagePacket.Resolved> parts,
                            boolean stabilizingVenom, Random random) {
    DamageTrace.Survival apply(LivingDamageEvent.Pre event) {
        var target = event.getEntity();
        float lethal = target.getHealth() + target.getAbsorptionAmount();
        float amount = event.getNewDamage();
        if (amount < lethal || !target.isAlive() || amount <= 0) return null;
        var runtime = cc.sighs.dndturn.platform.server.runtime.ServerRuntime.existingEncounter(target.level().getServer());
        var definition = EncounterContentCache.server().mob(encounter, target);
        if (stabilizingVenom && runtime != null && !runtime.actorStates().incapacitated(target.getUUID())
                && (definition == null || !definition.conditionImmunities().contains("poisoned")
                    && !definition.conditionImmunities().contains("paralyzed")) && parts.stream().anyMatch(p -> p.component().type() == DamageType.POISON && p.applied() > 0)) {
            int physical = parts.stream().filter(p -> p.component().type() != DamageType.POISON)
                    .mapToInt(DamagePacket.Resolved::applied).sum();
            if (CombatRules.damageAfterReduction(physical, toughness, critical) < lethal) {
                event.setNewDamage(Math.max(0, lethal - 1));
                return new DamageTrace.Survival(true, null);
            }
        }
        if (critical || definition == null || !definition.passives().contains(MobDefinition.Trait.UNDEAD_FORTITUDE)
                || parts.stream().anyMatch(p -> p.component().type() == DamageType.RADIANT && p.applied() > 0)) return null;
        int dc = 5 + (int) Math.floor(amount);
        if (dc > 100) return null;
        var check = SaveService.roll(target, Ability.CON, dc, "undead_fortitude", random);
        if (check.success()) event.setNewDamage(Math.max(0, lethal - 1));
        return new DamageTrace.Survival(false, new DamagePacket.Save(check.die(), check.bonus(), dc, check.success()));
    }
}
