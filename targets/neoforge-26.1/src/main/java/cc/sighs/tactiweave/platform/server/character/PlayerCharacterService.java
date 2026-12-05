package cc.sighs.tactiweave.platform.server.character;

import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.character.AbilityScores;
import cc.sighs.tactiweave.domain.character.CharacterState;
import cc.sighs.tactiweave.domain.character.DndLeveling;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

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
            throw new IllegalStateException("character created, kit delivery needs reconciliation");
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
            return outcome == null ? new ActorStates.CreationOutcome(List.of(), true) : outcome;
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
        var observations = new ArrayList<ActorStates.GrantedStack>();
        boolean unknown = false;
        try {
            actors.command(new LiveActorContext(player), new ActorStates.Command(operation, player.getUUID(),
                current.revision(), changes(current, definition, new ActorStates.Character(state, selection))));
            CharacterEquipment.grant(player, stacks, observations);
        } catch (RuntimeException failure) {
            if (actors.receipt(operation) == null) throw failure;
            unknown = true;
        }
        var outcome = new ActorStates.CreationOutcome(observations, unknown);
        actors.finishCreation(operation, outcome);
        return outcome;
    }

    public static ActorStates.Upgrade levelUp(ServerPlayer player, long expectedRevision, int level, int quotedCost) {
        var actors = ServerRuntime.encounters(player.level().getServer()).actorStates();
        if (level < 2 || level > DndLeveling.MAX_LEVEL || quotedCost < 1)
            throw new IllegalArgumentException("invalid character upgrade");
        var operation = levelOperation(player, level);
        var debit = new NativeExperience.Debit(expectedRevision, quotedCost);
        var requested = new ActorStates.Upgrade(operation, player.getUUID(), expectedRevision, level, quotedCost);
        var prior = actors.upgrade(player.getUUID(), operation);
        if (prior != null) {
            if (!prior.equals(requested)) throw new IllegalStateException("character upgrade payload mismatch");
            NativeExperience.confirmDebit(player, operation, debit);
            return prior;
        }
        if (player.isDeadOrDying() || inEncounter(player)) throw new IllegalStateException("player unavailable");
        var current = actors.state(player.getUUID());
        if (current.revision() != expectedRevision) throw new IllegalStateException("character sheet has changed");
        var character = current.persistent().character();
        if (!character.created()) throw new IllegalStateException("character has not been created");
        var catalog = ServerRuntime.content(player.level().getServer()).current();
        var definition = catalog.requireClass(character.progression().classId());
        var policy = CharacterContentLoader.policy(definition);
        if (level != character.progression().level() + 1) throw new IllegalStateException("character level changed");
        int cost = policy.experienceTable(catalog.defaults()).upgradeCost(level - 1);
        if (cost != quotedCost) throw new IllegalStateException("character upgrade cost changed");
        var progression = character.progression().withLevel(level);
        if (definition.asiLevels().contains(level)) progression = progression.grantAsiLevel(level);
        var next = character.withProgression(progression);
        var command = new ActorStates.Command(operation, player.getUUID(), expectedRevision,
            changes(current, definition, new ActorStates.Character(next)));
        if (!NativeExperience.canPay(player, operation, debit)) throw new IllegalStateException("insufficient Minecraft experience points");
        actors.commitUpgrade(new LiveActorContext(player), command, requested);
        NativeExperience.confirmDebit(player, operation, debit);
        return requested;
    }

    static UUID levelOperation(ServerPlayer player, int level) {
        return ActorStates.Upgrade.operationFor(player.getUUID(), level);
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
        var desired = definition.features(policy, next).stream().filter(f -> f.level() <= next.progression().level()).toList();
        var old = current.persistent().character();
        var previous = old.created() ? definition.features(policy, old) : List.<cc.sighs.tactiweave.domain.character.CharacterPolicy.Feature>of();
        for (var grant : current.persistent().grants().values()) {
            if (previous.stream().anyMatch(f -> f.origin().equals(grant.origin()) && f.ability().equals(grant.ability()))
                && desired.stream().noneMatch(f -> f.origin().equals(grant.origin()) && f.ability().equals(grant.ability()))) changes.add(new ActorStates.Forget(grant.id()));
        }
        for (var feature : desired) {
            if (current.persistent().grants().values().stream().noneMatch(g -> g.origin().equals(feature.origin())
                && g.ability().equals(feature.ability())))
                changes.add(new ActorStates.Learn(new cc.sighs.tactiweave.domain.actor.ActorPersistentState.Learned(
                    UUID.randomUUID(), feature.ability(), feature.origin(), feature.prepared(), current.revision() + 1)));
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
        for (int level = 2; level <= character.progression().level(); level++) {
            var operation = levelOperation(player, level);
            var receipt = runtime.actorStates().upgrade(player.getUUID(), operation);
            if (receipt != null) NativeExperience.confirmDebit(player, operation,
                new NativeExperience.Debit(receipt.expectedRevision(), receipt.cost()));
        }
        // Player data can reach disk ahead of actor SavedData. Finish only the exact paid selection.
        if (encounter == null) {
            for (int level = character.progression().level() + 1; level <= DndLeveling.MAX_LEVEL; level++) {
                var paid = NativeExperience.debit(player, levelOperation(player, level));
                if (paid == null) break;
                levelUp(player, paid.revision(), level, paid.cost());
            }
        }
        current = runtime.actorStates().state(player.getUUID());
        var changes = featureChanges(current, definition, current.persistent().character());
        if (!changes.isEmpty()) runtime.actorStates().command(new LiveActorContext(player),
            new ActorStates.Command(UUID.randomUUID(), player.getUUID(), current.revision(), changes));
    }

    private static boolean inEncounter(ServerPlayer player) {
        return ServerRuntime.encounters(player.level().getServer()).encounterOf(player.getUUID()) != null;
    }

    private static String namespaced(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("content id");
        return value.indexOf(':') >= 0 ? value : "dndturn:" + value;
    }

}
