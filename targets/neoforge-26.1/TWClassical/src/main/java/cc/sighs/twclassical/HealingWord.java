package cc.sighs.twclassical;

import cc.sighs.tactiweave.domain.ability.*;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.actor.ActorPersistentState;
import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.fact.RuleFacts;
import cc.sighs.tactiweave.platform.server.action.*;
import cc.sighs.tactiweave.platform.server.character.CharacterResources;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.*;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/** Each upcast choice binds its slot before the submitted plan can approach its target. */
final class HealingWord extends MinecraftAbilityAdapter {
    private static final Set<String> CLASSES = Set.of("dndturn:bard", "dndturn:cleric", "dndturn:druid");
    private final int rank;
    private final String pool;
    private static String id(int rank) { return "twclassical:healing_word_" + rank; }
    private HealingWord(int rank) {
        super(new AbilityDefinition(id(rank), 1, "Healing Word (" + rank + ")", ActionIntent.Capability.USE_ITEM,
                Set.of(ActionIntent.TargetKind.SELF, ActionIntent.TargetKind.ENTITY), AbilityDefinition.Activation.MANUAL,
                ActionCost.BONUS, RuleFacts.AVAILABILITY, id(rank), AbilityDefinition.TargetPolicy.NATIVE_INTERACTION,
                AbilityDefinition.Learning.PREPARED));
        this.rank = rank;
        this.pool = "twclassical:spell_slot_" + rank;
    }
    static void register() {
        for (int rank = 1; rank <= 9; rank++) {
            var spell = new HealingWord(rank);
            AbilityExecutors.register(spell.definition(), spell, spell);
        }
        NeoForge.EVENT_BUS.addListener(HealingWord::commands);
    }
    private static void commands(RegisterCommandsEvent event) {
        var spells = Commands.literal("spells");
        for (boolean prepare : List.of(true, false))
            spells.then(Commands.literal(prepare ? "prepare" : "unprepare").then(Commands.literal("healing_word")
                    .executes(c -> configure(c.getSource().getPlayerOrException(), prepare))));
        event.getDispatcher().register(Commands.literal("tactiweave").then(spells));
    }
    private static int configure(ServerPlayer player, boolean prepare) {
        var runtime = ServerRuntime.encounters(player.level().getServer());
        var actors = runtime.actorStates();
        var state = actors.state(player.getUUID());
        var sheet = state.persistent();
        if (runtime.isMember(player.getUUID()) || !sheet.character().created()
                || !CLASSES.contains(sheet.character().progression().classId())) {
            player.sendSystemMessage(Component.translatable("spell.twclassical.preparation_unavailable"));
            return 0;
        }
        var changes = new ArrayList<ActorStates.Change>();
        var prepared = new HashSet<>(sheet.prepared());
        for (int rank = 1; rank <= 9; rank++) {
            String ability = id(rank);
            var grant = sheet.grants().values().stream().filter(g -> g.ability().equals(ability)
                    && g.origin().equals("twclassical:spell_list")).findFirst().orElse(null);
            if (grant == null) {
                if (!prepare) continue;
                grant = new ActorPersistentState.Learned(UUID.randomUUID(), ability, 1, "twclassical:spell_list",
                        true, state.revision() + 1);
                changes.add(new ActorStates.Learn(grant));
            }
            if (prepare) prepared.add(grant.id());
            else prepared.remove(grant.id());
        }
        changes.add(new ActorStates.Prepare(prepared));
        actors.command(actors.context(player), new ActorStates.Command(UUID.randomUUID(), player.getUUID(),
                state.revision(), changes));
        player.sendSystemMessage(Component.translatable(prepare ? "spell.twclassical.prepared" : "spell.twclassical.unprepared"));
        return 1;
    }
    public boolean supportsPersistentSource() { return true; }
    public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) { return null; }
    private LivingEntity target(LiveActorContext actor, ActionIntent intent) {
        if (intent.target().kind() == ActionIntent.TargetKind.SELF) return actor.body();
        return actor.level().getEntity(intent.target().entity()) instanceof LivingEntity living ? living : null;
    }
    public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) {
        if (!(actor.body() instanceof ServerPlayer player) || !actor.state().persistent().character().created()
                || !CLASSES.contains(actor.state().persistent().character().progression().classId()))
            return "class cannot cast Healing Word";
        var slot = new CharacterResources(player).pools().get(pool);
        if (slot == null || slot.available() == 0) return "spell slot unavailable";
        var target = target(actor, intent);
        return target != null && target.isAlive() && state.members().containsKey(target.getUUID()) ? null : "living participant required";
    }
    public boolean canExecute(LiveActorContext actor, ActionIntent intent, Vec3 feet) {
        var target = target(actor, intent);
        return target != null && (target == actor.body() || feet.distanceToSqr(target.position()) <= 144
                && actor.body().hasLineOfSight(target));
    }
    public void start(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        var player = actor.requirePlayer();
        var target = target(actor, execution.snapshot().intent());
        if (target == null || !target.isAlive()) throw new IllegalStateException("healing target unavailable");
        var resources = new CharacterResources(player);
        var held = resources.reserve(Map.of(pool, 1));
        try {
            actions.beginStep(player, execution);
            actions.accept(player, execution, label());
        } catch (RuntimeException failure) {
            resources.settle(held, false);
            throw failure;
        }
        resources.settle(held, true);
        var character = actor.state().persistent().character();
        int hp = character.modifier(character.progression().classId().equals("dndturn:bard") ? Ability.CHA : Ability.WIS);
        for (int die = 0; die < 2 * rank; die++) hp += 1 + player.getRandom().nextInt(4);
        target.heal(Math.max(0, hp));
        actions.finishAction(player, execution, OperationRecord.Outcome.COMPLETED, label());
    }
    public void tick(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        throw new IllegalStateException("instantaneous spell already resolved");
    }
}
