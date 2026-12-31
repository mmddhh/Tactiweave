package cc.sighs.dndturn.platform.server.character;

import cc.sighs.dndturn.platform.server.actor.ActorDefinitions;
import cc.sighs.dndturn.platform.server.actor.ActorStateAuthority;
import cc.sighs.dndturn.domain.mob.MobDefinition;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Mob;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.world.entity.Entity;

/** Server-thread owner of per-encounter participant content. Never re-reads current JSON during a fight. */
public final class EncounterContentCache {
    private final CharacterContentService catalog;

    public EncounterContentCache(CharacterContentService catalog) {
        this.catalog = Objects.requireNonNull(catalog);
    }

    private final Map<UUID, EncounterContent> byEncounter = new HashMap<>();

    private static final String CONTINUITY = "dndturn:participant";
    // Runtime instance evidence is deliberately absent from the persisted content snapshot.
    private final Map<UUID, UUID> instances = new HashMap<>();

    public void release(UUID encounter) {
        var old = byEncounter.remove(encounter);
        if (old != null) old.participants().values().forEach(p -> instances.remove(p.continuity()));
    }

    private void bind(ParticipantContent member, Entity entity) {
        entity.getPersistentData().putString(CONTINUITY, member.continuity().toString());
        instances.put(member.continuity(), new LiveActorContext((net.minecraft.world.entity.LivingEntity)entity).instance());
    }

    public void bindRestored(UUID encounter, net.minecraft.world.entity.LivingEntity entity) {
        var member = participant(encounter, entity.getUUID());
        if (!continuous(member, entity)) throw new IllegalStateException("participant identity changed");
        instances.putIfAbsent(member.continuity(), new LiveActorContext(entity).instance());
    }

    private static boolean continuous(ParticipantContent member, Entity entity) {
        return member != null && member.actor().equals(entity.getUUID())
                && member.entityType().equals(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString())
                && member.dimension().equals(entity.level().dimension().identifier().toString())
                && member.continuity().toString().equals(entity.getPersistentData().getStringOr(CONTINUITY, ""));
    }

    public boolean bound(UUID encounter, LiveActorContext current, UUID continuity) {
        var member = participant(encounter, current.id());
        return continuous(member, current.body()) && member.continuity().equals(continuity)
                && current.instance().equals(instances.get(continuity));
    }

    public boolean admit(UUID encounterId, Entity entity, ActorStateAuthority actors, java.util.function.IntPredicate join) {
        var prepared = prepare(encounterId, entity, actors);
        var member = prepared.require(entity.getUUID());
        int budget = member.mob() == null ? 30
                : member.mob().speedTicks().values().stream().mapToInt(Integer::intValue).max().orElse(0);
        if (!join.test(budget)) return false;
        bind(member, entity);
        byEncounter.put(encounterId, prepared);
        return true;
    }

    public void capture(UUID encounterId, Entity entity, ActorStateAuthority actors) {
        var prepared = prepare(encounterId, entity, actors);
        bind(prepared.require(entity.getUUID()), entity);
        byEncounter.put(encounterId, prepared);
    }

    private EncounterContent prepare(UUID encounterId, Entity entity, ActorStateAuthority actors) {
        Objects.requireNonNull(encounterId);
        Objects.requireNonNull(entity);
        Objects.requireNonNull(actors);
        if (!(entity instanceof net.minecraft.world.entity.LivingEntity living))
            throw new IllegalArgumentException("encounter content requires a living participant");
        EncounterContent current = byEncounter.get(encounterId);
        if (current == null) {
            current = new EncounterContent(encounterId.toString(), catalog.current(), Map.of());
        }
        UUID actor = entity.getUUID();
        if (current.participants().containsKey(actor)) return current;
        var state = actors.state(actor);
        var character = state.persistent().character();
        var definition = ActorDefinitions.capture(new LiveActorContext(living));
        var content = current.content();
        var characterClass = character.created() ? content.classes().get(character.progression().classId()) : null;
        var characterRace = character.created() ? content.races().get(character.progression().raceId()) : null;
        if (character.created() && (characterClass == null || characterRace == null))
            throw new IllegalStateException("character content is not present in the encounter snapshot");
        var participant = new ParticipantContent(actor, UUID.randomUUID(),
                BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString(),
                entity.level().dimension().identifier().toString(), content.revision(), definition.id(), definition.version(), character,
                characterClass, characterRace, character.created()
                    ? content.creation().profession(character.progression().classId().replaceFirst("^dndturn:", "")) : null,
                entity instanceof Mob && content.mobs().containsKey(
                    BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString()), entity instanceof Mob
                    ? content.mobOrFallback(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString()) : null);
        var participants = new LinkedHashMap<>(current.participants());
        participants.put(actor, participant);
        return new EncounterContent(encounterId.toString(), content, participants);
    }

    public boolean matchesMember(UUID encounter, net.minecraft.world.entity.LivingEntity body, ActorStateAuthority actors) {
        var captured = participant(encounter, body.getUUID());
        if (!continuous(captured, body)) return false;
        var definition = ActorDefinitions.capture(actors.context(body));
        return definition.id().equals(captured.definitionId()) && definition.version() == captured.definitionVersion()
                && captured.character().equals(actors.state(body.getUUID()).persistent().character())
                && (body instanceof Mob) == (captured.mob() != null);
    }

    public ParticipantContent participant(UUID encounter, UUID actor) {
        EncounterContent content = byEncounter.get(encounter);
        return content == null ? null : content.participants().get(actor);
    }

    public MobDefinition configuredMob(UUID encounter, Entity entity) {
        var binding = participant(encounter, entity.getUUID());
        if (binding != null) return binding.configuredMob() ? binding.mob() : null;
        var session = byEncounter.get(encounter);
        var content = session == null ? catalog.current() : session.content();
        return content.mobs().get(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
    }

    public MobDefinition mob(UUID encounter, Entity entity) {
        var participant = participant(encounter, entity.getUUID());
        if (participant != null) return participant.mob();
        var session = byEncounter.get(encounter);
        var content = session == null ? catalog.current() : session.content();
        return entity instanceof Mob ? content.mobOrFallback(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString()) : null;
    }

    public int movement(UUID encounter, Entity entity) {
        if (entity == null || !(entity instanceof Mob)) return 30;
        return mob(encounter, entity).speedTicks().values().stream().mapToInt(Integer::intValue).max().orElse(0);
    }

    public EncounterContent prepareMerge(UUID primary, Set<UUID> sources, Set<UUID> members) {
        var base = Objects.requireNonNull(find(primary), "missing primary content");
        var participants = new LinkedHashMap<UUID, ParticipantContent>();
        for (UUID source : sources) {
            var content = Objects.requireNonNull(find(source), "missing merge content");
            content.participants().forEach((actor, evidence) -> {
                if (members.contains(actor) && participants.putIfAbsent(actor, evidence) != null)
                    throw new IllegalStateException("duplicate actor binding");
            });
        }
        if (!participants.keySet().equals(members)) throw new IllegalStateException("incomplete merge content");
        return new EncounterContent(primary.toString(), base.content(), participants);
    }

    public void commitMerge(UUID primary, Set<UUID> sources, EncounterContent merged) {
        sources.forEach(byEncounter::remove);
        byEncounter.put(primary, merged);
    }

    public EncounterContent find(UUID encounterId) { return byEncounter.get(encounterId); }

    public cc.sighs.dndturn.domain.resolution.AttackProfile attackProfile(UUID encounterId, UUID actor) {
        EncounterContent content = byEncounter.get(encounterId);
        if (content == null) return null;
        ParticipantContent participant = content.participants().get(actor);
        return participant == null ? null : participant.attackProfile();
    }

    public Map<UUID, EncounterContent> snapshot() { return Map.copyOf(byEncounter); }

    public void restore(Map<UUID, EncounterContent> values) {
        clear();
        byEncounter.putAll(values);
    }

    public void leave(UUID encounter, UUID actor) {
        var current = byEncounter.get(encounter);
        if (current == null || !current.participants().containsKey(actor)) return;
        var remaining = new LinkedHashMap<>(current.participants());
        instances.remove(remaining.remove(actor).continuity());
        if (remaining.isEmpty()) byEncounter.remove(encounter);
        else byEncounter.put(encounter, new EncounterContent(encounter.toString(), current.content(), remaining));
    }

    public void retain(Set<UUID> encounters) {
        for (var id : Set.copyOf(byEncounter.keySet())) if (!encounters.contains(id)) release(id);
    }

    public void clear() { byEncounter.clear(); instances.clear(); }
}
