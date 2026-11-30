package cc.sighs.tactiweave.platform.server.character;

import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.character.AbilityScores;
import cc.sighs.tactiweave.domain.character.CharacterCreation;
import cc.sighs.tactiweave.domain.character.CharacterState;
import cc.sighs.tactiweave.domain.character.DndLeveling;
import cc.sighs.tactiweave.platform.server.actor.ActorStateAuthority;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;

/** Server-side player character creation. UI/network callers must still validate through this path. */
public final class PlayerCharacterService {
    private PlayerCharacterService() {}

    public static CharacterState create(ServerPlayer player, String classId, String raceId,
                                        AbilityScores scores) {
        var runtime = ServerRuntime.encounters(player.level().getServer());
        var catalogs = ServerRuntime.content(player.level().getServer());
        var selection = new ActorStates.Creation(catalogs.current().revision(), namespaced(classId),
            namespaced(raceId), null, null, scores, List.of(), null);
        if (submit(player, UUID.randomUUID(), selection).unknown())
            throw new IllegalStateException("character created, native health update needs reconciliation");
        return runtime.actorStates().state(player.getUUID()).persistent().character();
    }

    public static ActorStates.CreationOutcome submit(ServerPlayer player, UUID operation, ActorStates.Creation selection) {
        var actors = ServerRuntime.encounters(player.level().getServer()).actorStates();
        var prior = actors.receipt(operation);
        if (prior != null) {
            if (!prior.command().actor().equals(player.getUUID()) || prior.command().changes().isEmpty()
                || !(prior.command().changes().getFirst() instanceof ActorStates.Character change)
                || !selection.equals(change.creation())) throw new IllegalStateException("operation payload mismatch");
            var outcome = actors.creation(operation);
            return outcome == null ? new ActorStates.CreationOutcome(null, List.of(), true) : outcome;
        }
        if (player.isDeadOrDying() || inEncounter(player)) throw new IllegalStateException("player unavailable");
        var catalog = ServerRuntime.content(player.level().getServer()).current();
        if (!catalog.revision().equals(selection.revision())) throw new IllegalStateException("catalog changed");
        var definition = catalog.requireClass(selection.characterClass());
        var race = catalog.requireRace(selection.race());
        var current = actors.state(player.getUUID());
        if (current.persistent().character().created()) throw new IllegalStateException("character already created");
        boolean defaults = selection.kit() == null;
        if (defaults && (selection.subrace() != null || selection.subclass() != null || !selection.targets().isEmpty()))
            throw new IllegalArgumentException("invalid default allocation");
        var policy = CharacterContentLoader.policy(definition);
        var state = policy.create(definition, race, selection);
        if (state.extension() != null && !state.extension().policy().equals(definition.policy()))
            throw new IllegalArgumentException("character extension policy mismatch");
        policy.validateExtension(state.extension());
        var stacks = defaults ? List.<ItemStack>of() : CharacterEquipment.prepare(definition, selection.kit());
        var hp = policy.maxHealth(definition, state);
        if (player.getAttribute(Attributes.MAX_HEALTH) == null) throw new IllegalStateException("missing health attribute");
        var observations = new ArrayList<ActorStates.GrantedStack>();
        Double maxHealth = null;
        boolean unknown = false;
        try {
            actors.command(new LiveActorContext(player), new ActorStates.Command(operation, player.getUUID(),
                current.revision(), changes(current, definition, new ActorStates.Character(state, selection))));
            applyMaxHealth(player, hp);
            player.setHealth(Math.min(hp, player.getMaxHealth()));
            maxHealth = player.getAttribute(Attributes.MAX_HEALTH).getBaseValue();
            CharacterEquipment.grant(player, stacks, observations);
        } catch (RuntimeException failure) {
            if (actors.receipt(operation) == null) throw failure;
            unknown = true;
        }
        var outcome = new ActorStates.CreationOutcome(maxHealth, observations, unknown);
        actors.finishCreation(operation, outcome);
        return outcome;
    }

    /** Adds XP and applies all reached levels/ASI slots. Refuses inside an encounter so content stays pinned. */
    public static CharacterState addExperience(ServerPlayer player, int amount) {
        return awardExperience(player, UUID.randomUUID(), amount);
    }

    public static CharacterState awardExperience(ServerPlayer player, UUID operation, int amount) {
        if (player == null) throw new IllegalArgumentException("player unavailable");
        java.util.Objects.requireNonNull(operation);
        if (amount <= 0) throw new IllegalArgumentException("experience amount");
        ActorStateAuthority actors = ServerRuntime.encounters(player.level().getServer()).actorStates();
        var prior = actors.receipt(operation);
        if (prior != null) {
            if (!prior.command().actor().equals(player.getUUID()) || prior.command().changes().isEmpty()
                || !(prior.command().changes().getFirst() instanceof ActorStates.Character change)
                || !Integer.valueOf(amount).equals(change.awardedExperience()))
                throw new IllegalStateException("experience reward payload mismatch");
            return change.state();
        }
        if (player.isDeadOrDying()) throw new IllegalArgumentException("player unavailable");
        if (inEncounter(player)) throw new IllegalStateException("experience cannot change during an encounter");
        var current = actors.state(player.getUUID());
        var character = current.persistent().character();
        if (!character.created()) throw new IllegalStateException("character has not been created");
        var catalog = ServerRuntime.content(player.level().getServer()).current();
        var characterClass = catalog.requireClass(character.progression().classId());
        var progression = character.progression();
        int oldLevel = progression.level();
        int experience = DndLeveling.addExperience(progression.experience(), amount);
        var policy = CharacterContentLoader.policy(characterClass);
        int newLevel = policy.experienceTable(catalog.defaults()).level(experience);
        progression = progression.withExperience(experience).withLevel(newLevel);
        for (int level = oldLevel + 1; level <= newLevel; level++)
            if (characterClass.asiLevels().contains(level)) progression = progression.grantAsiLevel(level);
        var next = character.withProgression(progression);
        var command = new ActorStates.Command(operation, player.getUUID(), current.revision(),
            changes(current, characterClass, new ActorStates.Character(next, null, amount)), null);
        actors.command(new LiveActorContext(player), command);
        if (newLevel != oldLevel) applyMaxHealth(player, policy.maxHealth(characterClass, next));
        return next;
    }

    public static void refreshMaxHealth(ServerPlayer player, CharacterState character) {
        var characterClass = ServerRuntime.content(player.level().getServer()).current().requireClass(character.progression().classId());
        applyMaxHealth(player, CharacterContentLoader.policy(characterClass).maxHealth(characterClass, character));
    }

    static List<ActorStates.Change> changes(ActorStates.State current,
            cc.sighs.tactiweave.domain.character.CharacterClass definition, ActorStates.Character next) {
        var changes = new ArrayList<ActorStates.Change>();
        changes.add(next);
        changes.addAll(featureChanges(current, definition, next.state()));
        return changes;
    }

    private static List<ActorStates.Change> featureChanges(ActorStates.State current,
            cc.sighs.tactiweave.domain.character.CharacterClass definition, CharacterState next) {
        var changes = new ArrayList<ActorStates.Change>();
        var policy = CharacterContentLoader.policy(definition);
        var desired = policy.features(next).stream().filter(f -> f.level() <= next.progression().level()).toList();
        var old = current.persistent().character();
        var previous = old.created() ? policy.features(old) : List.<cc.sighs.tactiweave.domain.character.CharacterPolicy.Feature>of();
        for (var grant : current.persistent().grants().values()) {
            if (previous.stream().anyMatch(f -> f.origin().equals(grant.origin()) && f.ability().equals(grant.ability()))
                && desired.stream().noneMatch(f -> f.origin().equals(grant.origin()) && f.ability().equals(grant.ability())
                    && f.version() == grant.version())) changes.add(new ActorStates.Forget(grant.id()));
        }
        for (var feature : desired) {
            if (current.persistent().grants().values().stream().noneMatch(g -> g.origin().equals(feature.origin())
                && g.ability().equals(feature.ability()) && g.version() == feature.version()))
                changes.add(new ActorStates.Learn(new cc.sighs.tactiweave.domain.actor.ActorPersistentState.Learned(
                    UUID.randomUUID(), feature.ability(), feature.version(), feature.origin(), feature.prepared(), current.revision() + 1)));
        }
        return changes;
    }
    static void restoreFeatures(ServerPlayer player) {
        var runtime = ServerRuntime.encounters(player.level().getServer());
        if (runtime.actorStates().unavailable(player.getUUID()) != null) return;
        var current = runtime.actorStates().state(player.getUUID());
        var character = current.persistent().character();
        if (!character.created()) return;
        var encounter = runtime.encounterOf(player.getUUID());
        var binding = encounter == null ? null : runtime.contentCache().find(encounter);
        if (encounter != null && binding == null) return;
        var catalog = binding == null ? ServerRuntime.content(player.level().getServer()).current() : binding.contentFor(player.getUUID());
        var definition = catalog.classes().get(character.progression().classId());
        if (definition == null) return;
        var changes = featureChanges(current, definition, character);
        if (!changes.isEmpty()) runtime.actorStates().command(new LiveActorContext(player),
            new ActorStates.Command(UUID.randomUUID(), player.getUUID(), current.revision(), changes));
    }

    private static boolean inEncounter(ServerPlayer player) {
        return ServerRuntime.encounters(player.level().getServer()).encounterOf(player.getUUID()) != null;
    }

    private static void applyMaxHealth(ServerPlayer player, int maxHp) {
        AttributeInstance attribute = player.getAttribute(Attributes.MAX_HEALTH);
        if (attribute == null) throw new IllegalStateException("player lacks max health attribute");
        attribute.setBaseValue(maxHp);
        if (player.getHealth() > player.getMaxHealth()) player.setHealth(player.getMaxHealth());
    }

    private static String namespaced(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("content id");
        return value.indexOf(':') >= 0 ? value : "dndturn:" + value;
    }

}
