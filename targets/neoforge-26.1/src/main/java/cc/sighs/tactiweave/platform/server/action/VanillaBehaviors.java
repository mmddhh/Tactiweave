package cc.sighs.tactiweave.platform.server.action;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;

import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.ability.ActionCost;
import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.fact.RuleFacts;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.platform.mixin.server.action.TacticalDestroyAccessor;
import cc.sighs.tactiweave.platform.projection.PresentationUseIdentity;
import cc.sighs.tactiweave.platform.server.action.MinecraftAbilityAdapter;
import cc.sighs.tactiweave.platform.server.control.ActiveBodyControl;
import cc.sighs.tactiweave.platform.spatial.PreviewPathfinder;
import java.util.*;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;
import static cc.sighs.tactiweave.platform.server.action.ActionExecutionCoordinator.*;

public final class VanillaBehaviors {
    private VanillaBehaviors() {}
    public static final class Move extends MinecraftAbilityAdapter {
        public Move(AbilityDefinition definition) { super(definition); }
        public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) { return GrantEvidence.basic(); }
        public String unavailable(LiveActorContext actor, ActionIntent i, StateView s) { return null; }
        public int approachRadius() { return 0; }
        public boolean canExecute(LiveActorContext actor, ActionIntent i, Vec3 feet) {
            return feet.distanceToSqr(i.approach() == null ? point(i.target().cell()) : PreviewPathfinder.vector(i.approach().feet())) < .16;
        }
        public void start(ActionExecutionCoordinator a, LiveActorContext actor, Execution e) { a.finish(actor.body(), e, OperationRecord.Outcome.COMPLETED, "arrived"); }
        public void tick(ActionExecutionCoordinator a, LiveActorContext actor, Execution e) { throw new IllegalStateException("movement is driven by its lease"); }
    }
    public static final class Melee extends PlayerBehavior {
        public Melee(AbilityDefinition definition) { super(definition); }
        public MeleeEffects meleeEffects(LiveActorContext actor, boolean configuredKnockback) {
            double damage = actor.requirePlayer().getMainHandItem().getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS,
                net.minecraft.world.item.component.ItemAttributeModifiers.EMPTY).compute(
                net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE, 0.0, net.minecraft.world.entity.EquipmentSlot.MAINHAND);
            return new MeleeEffects(Math.max(0, damage), configuredKnockback, false, true);
        }
        public boolean supportsItem(ItemStack stack) {
            return !stack.isEmpty();
        }
        public String unavailable(ServerPlayer p, ActionIntent i, StateView s) {
            if (i.hand() != ActionIntent.Hand.MAIN_HAND) return "melee requires main hand";
            if (stack(p, i).isEmpty()) return "selected item is empty";
            return attackTarget(p, i, s);
        }
        public boolean canExecute(ServerPlayer p, ActionIntent i, Vec3 feet) {
            int reach = cc.sighs.tactiweave.platform.server.character.PlayerWeaponRules.meleeReach(p);
            return cell(BlockPos.containing(feet)).chebyshev(targetCell(p, i)) <= reach && super.canExecute(p, i, feet);
        }
        public cc.sighs.tactiweave.platform.network.ActionProtocol.EntityGeometry entityGeometry(LiveActorContext actor) {
            return new cc.sighs.tactiweave.platform.network.ActionProtocol.EntityGeometry(entityRange(),
                cc.sighs.tactiweave.platform.server.character.PlayerWeaponRules.meleeReach(actor.body()), true);
        }
        public void start(ActionExecutionCoordinator a, ServerPlayer p, Execution e) {
            a.combat.attackPlan(a.actorStates.context(p), e.root.target(), UUID.randomUUID(), e.root.operationId(),
                result -> a.finish(p, e, result.outcome(), result.reason()));
        }
        public void tick(ActionExecutionCoordinator a, ServerPlayer p, Execution e) { throw new IllegalStateException("melee already terminal"); }
    }
    /** General original interaction lifecycle; adapters supply only the verified entry point. */
    public abstract static class Interaction extends PlayerBehavior {
        protected Interaction(AbilityDefinition definition) { super(definition); }
        protected abstract InteractionResult invoke(ServerPlayer p, ActionIntent intent);
        protected InteractionResult invoke(ServerPlayer p, Execution execution) { return invoke(p, execution.root.intent()); }
        protected boolean accepted(ServerPlayer p, Execution e, InteractionResult result) { return result.consumesAction(); }
        public Set<Integer> observationSlots(LiveActorContext actor,ActionIntent intent) {
            // Native filled results and split compasses may insert into any inventory slot.
            var slots=new HashSet<Integer>(); for(int n=0;n<=40;n++) slots.add(n); return Set.copyOf(slots);
        }
        public void start(ActionExecutionCoordinator a, ServerPlayer p, Execution e) {
            a.beginStep(p, e);
            try {
                InteractionResult result;
                try (var effects = new ItemWorldMutationScope(p,e,a.effects)) { result = invoke(p, e); }
                // Tactical submission has no client-side use prediction. Bridge either native
                // swing source once through the existing confirmed presentation event channel.
                if (result instanceof InteractionResult.Success success && success.swingSource() != InteractionResult.SwingSource.NONE)
                    a.effects.swing(p, e.root.encounterId(), e.action, hand(e.root.intent()));
                a.confirmSourceChange(p, e);
                if (result.consumesAction() && p.isUsingItem()) {
                    e.useIdentity = ((PresentationUseIdentity)p).tactiweave$useIdentity();
                    a.confirmSourceChange(p, e);
                    a.accept(p, e, "item use started");
                    return;
                }
                if (kind() == ActionIntent.Capability.USE_BLOCK && result.consumesAction()) a.observeMenu(p, e);
                boolean accepted=accepted(p,e,result);
                a.finishAction(p, e, accepted ? OperationRecord.Outcome.COMPLETED : OperationRecord.Outcome.REJECTED,
                    accepted ? "world interaction accepted" : "world interaction not handled");
            } catch (RuntimeException failure) { a.finishAction(p, e, OperationRecord.Outcome.UNKNOWN, "world interaction outcome unknown"); }
        }
        public void tick(ActionExecutionCoordinator a, ServerPlayer p, Execution e) {
            if (!p.isUsingItem() || p.getUsedItemHand() != hand(e.root.intent())) throw new IllegalStateException("item use interrupted");
            try (var effects = new ItemWorldMutationScope(p,e,a.effects)) { ActiveBodyControl.tickUse(p); }
            a.confirmSourceChange(p, e);
            if (!p.isUsingItem()) a.finishAction(p, e, OperationRecord.Outcome.COMPLETED, "item use finished");
        }
    }
    public static final class BlockUse extends Interaction {
        public BlockUse(AbilityDefinition definition) { super(definition); }
        public String unavailable(ServerPlayer p, ActionIntent i, StateView s) {
            return i.hand() == ActionIntent.Hand.MAIN_HAND ? null : "block-only vanilla branch requires main hand";
        }
        protected InteractionResult invoke(ServerPlayer p, ActionIntent i) {
            try (var context = new TacticalUseContext(p, pos(i.target().cell()), true)) {
                return p.gameMode.useItemOn(p, p.level(), stack(p, i), hand(i), hit(i));
            }
        }
    }
    public static final class ItemOnBlock extends Interaction {
        private final Predicate<ItemStack> supports;
        private final Predicate<ItemStack> fallbackUse;
        public ItemOnBlock(AbilityDefinition definition, Predicate<ItemStack> supports, Predicate<ItemStack> fallbackUse) {
            super(definition); this.supports = supports; this.fallbackUse = fallbackUse;
        }
        public List<GridCell> observationFootprint(LiveActorContext actor, ActionIntent intent) {
            return TacticalImpact.itemOnBlock(new net.minecraft.world.item.context.UseOnContext(actor.requirePlayer(), hand(intent), hit(intent)))
                .stream().map(ActionExecutionCoordinator::cell).toList();
        }
        public boolean supportsItem(ItemStack stack) { return supports.test(stack); }
        public String unavailable(ServerPlayer p, ActionIntent i, StateView s) { return supports.test(stack(p, i)) ? null : "item-on-block contract unavailable"; }
        public void prepare(ActionExecutionCoordinator a, ServerPlayer p, Execution e) {
            super.prepare(a,p,e);
            if (!e.preparedImpact.equals(TacticalImpact.prepare(new net.minecraft.world.item.context.UseOnContext(p,hand(e.root.intent()),hit(e.root.intent())))))
                throw new IllegalStateException("prepared impact invalidated");
        }
        public List<GridCell> prepareObservation(LiveActorContext actor, Execution e) {
            var intent = e.snapshot().intent();
            e.preparedImpact = TacticalImpact.prepare(new net.minecraft.world.item.context.UseOnContext(
                actor.requirePlayer(), hand(intent), hit(intent)));
            return e.preparedImpact.writes().stream().map(ActionExecutionCoordinator::cell).toList();
        }
        protected InteractionResult invoke(ServerPlayer p, Execution e) {
            var i = e.root.intent();
            try (var context = new TacticalUseContext(p, pos(i.target().cell()), false, e.preparedImpact)) {
                var result = p.gameMode.useItemOn(p, p.level(), stack(p, i), hand(i), hit(i));
                // A generic item may implement use rather than useOn (maps, horns, shields, etc.).
                // Only an unhandled interaction may continue, with the same bound cursor target.
                // Dedicated placements and explicitly failed interactions never take this branch.
                if (result == InteractionResult.PASS && fallbackUse.test(stack(p, i)))
                    return p.gameMode.useItem(p, p.level(), stack(p, i), hand(i));
                return result;
            }
        }
        protected InteractionResult invoke(ServerPlayer p, ActionIntent i) {
            throw new IllegalStateException("prepared execution required");
        }
    }
    public static final class Break extends PlayerBehavior {
        public Break(AbilityDefinition definition) { super(definition); }
        public String unavailable(ServerPlayer p, ActionIntent i, StateView s) { return i.hand() == ActionIntent.Hand.MAIN_HAND ? null : "breaking requires main hand"; }
        public void start(ActionExecutionCoordinator a, ServerPlayer p, Execution e) {
            a.beginStep(p, e);
            BlockPos target = pos(e.targetCell); var before = p.level().getBlockState(target);
            p.gameMode.handleBlockBreakAction(target, net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                Direction.values()[e.root.intent().target().face()], p.level().getMaxY(), 0);
            var progress = (TacticalDestroyAccessor)p.gameMode;
            if (progress.tactiweave$destroying() && target.equals(progress.tactiweave$destroyPos())) { e.destroyStart = progress.tactiweave$destroyStart(); a.accept(p, e, "breaking started"); return; }
            boolean changed = !before.equals(p.level().getBlockState(target));
            a.finishAction(p, e, changed ? OperationRecord.Outcome.COMPLETED : OperationRecord.Outcome.REJECTED,
                changed ? "block destroyed" : "block breaking rejected");
        }
        public void tick(ActionExecutionCoordinator a, ServerPlayer p, Execution e) {
            BlockPos target = pos(e.targetCell); var state = p.level().getBlockState(target);
            if (!state.toString().equals(e.blockState)) throw new IllegalStateException("breaking target changed");
            var progress = (TacticalDestroyAccessor)p.gameMode;
            if (!progress.tactiweave$destroying() || !target.equals(progress.tactiweave$destroyPos())) throw new IllegalStateException("breaking interrupted");
            p.gameMode.tick();
            float amount = state.getDestroyProgress(p, p.level(), target) * (progress.tactiweave$gameTicks() - progress.tactiweave$destroyStart() + 1);
            if (amount < 1) return;
            p.gameMode.handleBlockBreakAction(target, net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK,
                Direction.values()[e.root.intent().target().face()], p.level().getMaxY(), 0);
            boolean changed = !state.equals(p.level().getBlockState(target));
            a.finishAction(p, e, changed ? OperationRecord.Outcome.COMPLETED : OperationRecord.Outcome.REJECTED,
                changed ? "block destroyed" : "block destruction rejected");
        }
        public void release(ActionExecutionCoordinator a, ServerPlayer p, Execution e) {
            if (e.releaseAction == null) return;
            var progress = (TacticalDestroyAccessor)p.gameMode;
            if (e.destroyStart == null || e.destroyStart != progress.tactiweave$destroyStart()
                || !pos(e.targetCell).equals(progress.tactiweave$destroyPos())) return;
            progress.tactiweave$clearDelayed(false);
            p.gameMode.handleBlockBreakAction(pos(e.targetCell), net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK,
                Direction.values()[e.root.intent().target().face()], p.level().getMaxY(), 0);
        }
    }
}
