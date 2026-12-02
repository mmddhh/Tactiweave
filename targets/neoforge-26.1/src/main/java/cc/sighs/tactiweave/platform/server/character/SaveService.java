package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.character.CharacterRules;
import cc.sighs.tactiweave.domain.mob.MobDefinition;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.neoforge.common.NeoForge;

/** Backend d20 save for any participant; no client QTE and no automatic retry. */
public final class SaveService {
    private SaveService() {}

    public record Result(int die, int bonus, int dc, int total, boolean success, String source) {}

    public static Result roll(LivingEntity actor, Ability ability, int dc, String source,
                              EncounterContent content, java.util.Random random) {
        return roll(actor, ability, dc, source, content, random, null);
    }

    public static Result roll(LivingEntity actor, Ability ability, int dc, String source, EncounterContent content,
                              java.util.Random random, java.util.UUID operation) {
        if (actor == null || ability == null || random == null) throw new IllegalArgumentException("save source");
        if (dc < 0 || dc > 100) throw new IllegalArgumentException("save dc");
        int bonus = bonus(actor, ability, content);
        int die = 1 + random.nextInt(20);
        SaveRollEvent event = new SaveRollEvent(actor.getUUID(), ability, die, bonus, dc, source);
        NeoForge.EVENT_BUS.post(event);
        int total = event.total();
        boolean success = event.success();
        if (!success && operation != null) {
            var failure = new FailedSaveEvent(actor, content, operation, source, ability, event.dc());
            NeoForge.EVENT_BUS.post(failure);
            success = failure.resisted();
        }
        if (actor instanceof ServerPlayer player) {
            player.sendOverlayMessage(Component.translatable(
                success ? "save.dndturn.success" : "save.dndturn.failure",
                total, event.dc()));
        }
        return new Result(event.die(), event.bonus(), event.dc(), total, success, source);
    }

    public static int bonus(LivingEntity actor, Ability ability, EncounterContent content) {
        java.util.Objects.requireNonNull(content, "saving throw content");
        var participant = content.participants().get(actor.getUUID());
        if (participant != null && participant.character().created()) {
            return characterBonus(participant.characterClass(), participant.character(), ability);
        }
        if (actor instanceof ServerPlayer player) {
            var service = cc.sighs.tactiweave.platform.server.runtime.ServerRuntime.existingEncounter(
                player.level().getServer());
            if (service == null) throw new IllegalStateException("saving throw actor owner unavailable");
            var character = service.actorStates().state(player.getUUID()).persistent().character();
            return character.created() ? characterBonus(
                content.content().requireClass(character.progression().classId()), character, ability) : 0;
        }
        String id = participant == null ? BuiltInRegistries.ENTITY_TYPE.getKey(actor.getType()).toString() : participant.definitionId();
        var catalog = content.contentFor(actor.getUUID());
        // An actor provider identity need not be the species key in the captured rules catalog.
        if (!catalog.mobs().containsKey(id)) id = BuiltInRegistries.ENTITY_TYPE.getKey(actor.getType()).toString();
        if (!catalog.mobs().containsKey(id) && catalog.defaults().mob() == null) return 0;
        MobDefinition definition = catalog.mobOrFallback(id);
        Integer explicit = definition.saveBonuses().get(ability);
        return explicit != null ? explicit : definition.abilities().modifier(ability);
    }
    private static int characterBonus(cc.sighs.tactiweave.domain.character.CharacterClass definition,
            cc.sighs.tactiweave.domain.character.CharacterState character, Ability ability) {
        return definition.policy() == null ? CharacterRules.savingThrowBonus(definition, character, ability)
            : CharacterContentLoader.policy(definition).savingThrowBonus(definition, character, ability);
    }
}
