package cc.sighs.tactiweave.platform.server.character;

import com.google.gson.Gson;
import cc.sighs.tactiweave.domain.character.CharacterState;
import cc.sighs.tactiweave.platform.network.CharacterProtocol;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/** Builds the bounded sheet JSON consumed by the linked classes page. */
public final class CharacterSheet {
    private CharacterSheet() {}

    public static void send(ServerPlayer player) {
        send(player, 0);
    }

    private static final int PAGE_SIZE = 12;
    private static void send(ServerPlayer player, int offset) {
        var status = CharacterOptions.status(player);
        if (status.problem() != null) { player.sendSystemMessage(status.problem()); return; }
        if (!status.created()) { CharacterOptions.send(player); return; }
        var service = ServerRuntime.existingEncounter(player.level().getServer());
        if (service == null) throw new IllegalStateException("server runtime is not active");
        CharacterState character = service.actorStates().state(player.getUUID()).persistent().character();
        if (!character.created()) throw new IllegalStateException("character has not been created");
        PacketDistributor.sendToPlayer(player, new CharacterProtocol.Sheet(json(player, character, offset)));
    }

    public static String json(ServerPlayer player, CharacterState character) {
        return json(player, character, 0);
    }

    private static String json(ServerPlayer player, CharacterState character, int offset) {
        var progression = character.progression();
        var abilities = character.abilities();
        JsonObject root = new JsonObject();
        root.addProperty("mode", "sheet");
        var runtime = ServerRuntime.encounters(player.level().getServer());
        var encounter = runtime.encounterOf(player.getUUID());
        var catalog = encounter == null ? ServerRuntime.content(player.level().getServer()).current()
            : runtime.contentCache().find(encounter).contentFor(player.getUUID());
        var definition = catalog.requireClass(progression.classId());
        root.addProperty("class", definition.id());
        root.addProperty("className", definition.name());
        root.addProperty("hitDie", definition.hitDie());
        root.add("subclasses", new Gson().toJsonTree(definition.subclasses()));
        root.addProperty("subclassLevel", definition.subclassLevel());
        root.addProperty("subclass", progression.subclassId());
        root.addProperty("level", progression.level());
        var actor = runtime.actorStates().state(player.getUUID());
        root.addProperty("exp", NativeExperience.balance(player));
        var policy = CharacterContentLoader.policy(definition);
        var experience = policy.experienceTable(catalog.defaults());
        int cost = experience.upgradeCost(progression.level());
        root.addProperty("upgradeCost", cost);
        if (encounter == null && cost > 0 && NativeExperience.canPay(player, PlayerCharacterService.levelOperation(player, progression.level() + 1),
                new NativeExperience.Debit(actor.revision(), cost)))
            root.addProperty("levelUp", "level/" + actor.revision() + "/" + (progression.level() + 1) + "/" + cost);
        root.addProperty("proficiency", progression.proficiencyBonus());
        root.add("pools", new Gson().toJsonTree(new CharacterResources(player).pools()));
        root.addProperty("created", true);
        root.addProperty("pendingAsi", progression.pendingAsi());
        root.addProperty("subclassAvailable", encounter == null && CharacterSubclass.available(definition, character));
        var preparation = new com.google.gson.JsonArray();
        if (encounter == null) {
            var features = definition.features(CharacterContentLoader.policy(definition), character);
            var grants = actor.persistent().grants().values().stream()
                .filter(g -> canPrepare(features, character, g)).sorted(java.util.Comparator.comparing(
                    cc.sighs.tactiweave.domain.actor.ActorPersistentState.Learned::ability)
                    .thenComparing(cc.sighs.tactiweave.domain.actor.ActorPersistentState.Learned::id))
                .skip(offset).limit(PAGE_SIZE + 1).toList();
            if (offset > 0 && grants.isEmpty()) throw new IllegalStateException("character sheet page expired");
            if (offset > 0) root.addProperty("previousPage", "page/" + actor.revision() + "/" + (offset - PAGE_SIZE));
            if (grants.size() > PAGE_SIZE) root.addProperty("nextPage", "page/" + actor.revision() + "/" + (offset + PAGE_SIZE));
            for (var grant : grants.subList(0, Math.min(grants.size(), PAGE_SIZE))) {
                var entry = cc.sighs.tactiweave.platform.server.ability.AbilityAdapterRegistry.definitions().require(grant.ability());
                var option = new JsonObject();
                boolean prepared = actor.persistent().prepared().contains(grant.id());
                option.addProperty("label", entry.label());
                option.addProperty("prepared", prepared);
                option.addProperty("action", (prepared ? "unprepare/" : "prepare/") + actor.revision() + "/" + grant.id());
                preparation.add(option);
            }
        }
        root.add("preparation", preparation);

        JsonObject scores = new JsonObject();
        scores.addProperty("str", abilities.strength());
        scores.addProperty("dex", abilities.dexterity());
        scores.addProperty("con", abilities.constitution());
        scores.addProperty("int", abilities.intelligence());
        scores.addProperty("wis", abilities.wisdom());
        scores.addProperty("cha", abilities.charisma());
        root.add("abilities", scores);
        root.addProperty("weightCapacity", policy.carryingCapacity(character));
        root.addProperty("ac", cc.sighs.tactiweave.domain.resolution.RuleResolver.armorClass(
            ServerRuntime.encounters(player.level().getServer()).actorStates().snapshots().defense(player)));
        double scale = encounter == null ? 1 : runtime.contentCache().find(encounter)
            .healthScale(player.getUUID(), player.getMaxHealth());
        root.addProperty("hp", player.getHealth() * scale);
        root.addProperty("hpMax", player.getMaxHealth() * scale);
        return root.toString();
    }

    public static void prepare(ServerPlayer player, String action) {
        var runtime = ServerRuntime.encounters(player.level().getServer());
        if (runtime.isMember(player.getUUID())) throw new IllegalStateException("preparation requires leaving the encounter");
        var actors = runtime.actorStates();
        var state = actors.state(player.getUUID());
        var parts = action.split("/");
        long expectedRevision = Long.parseLong(parts[1]);
        if (parts[0].equals("level")) {
            PlayerCharacterService.levelUp(player, expectedRevision, Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
            send(player);
            return;
        }
        if (state.revision() != expectedRevision) throw new IllegalStateException("character sheet has changed");
        if (parts[0].equals("page")) {
            int offset = Integer.parseInt(parts[2]);
            if (offset < 0 || offset % PAGE_SIZE != 0) throw new IllegalArgumentException("invalid preparation page");
            send(player, offset);
            return;
        }
        var grant = state.persistent().grants().get(java.util.UUID.fromString(parts[2]));
        var character = state.persistent().character();
        var definition = ServerRuntime.content(player.level().getServer()).current().requireClass(character.progression().classId());
        if (grant == null || !canPrepare(definition.features(CharacterContentLoader.policy(definition), character), character, grant))
            throw new IllegalStateException("character sheet has changed");
        var prepared = new java.util.HashSet<>(state.persistent().prepared());
        if (parts[0].equals("prepare")) prepared.add(grant.id());
        else prepared.remove(grant.id());
        actors.command(actors.context(player), new cc.sighs.tactiweave.domain.actor.ActorStates.Command(
            java.util.UUID.randomUUID(), player.getUUID(), state.revision(),
            java.util.List.of(new cc.sighs.tactiweave.domain.actor.ActorStates.Prepare(prepared))));
        send(player);
    }

    private static boolean canPrepare(java.util.List<cc.sighs.tactiweave.domain.character.CharacterPolicy.Feature> features,
            CharacterState character, cc.sighs.tactiweave.domain.actor.ActorPersistentState.Learned grant) {
        return grant.requiresPreparation() && features.stream().anyMatch(f -> f.prepared() && f.level() <= character.progression().level()
            && f.origin().equals(grant.origin()) && f.ability().equals(grant.ability()));
    }

}
