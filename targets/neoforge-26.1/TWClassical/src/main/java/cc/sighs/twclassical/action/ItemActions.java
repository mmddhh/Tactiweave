package cc.sighs.twclassical.action;
import cc.sighs.tactiweave.platform.spatial.LoadedChunks;
import cc.sighs.tactiweave.platform.server.action.*;
import cc.sighs.tactiweave.platform.server.action.VanillaBehaviors.Interaction;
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
import cc.sighs.tactiweave.platform.server.action.ActionExecutionCoordinator.Execution;
import static cc.sighs.tactiweave.platform.spatial.MinecraftCoordinates.*;

public final class ItemActions {
    private ItemActions() {}
    public static final class Consume extends Interaction {
        public boolean supportsItem(ItemStack stack) { return stack.has(DataComponents.CONSUMABLE); }
        public Consume(AbilityDefinition definition) { super(definition); }
        public String unavailable(ServerPlayer p, ActionIntent i, StateView s) {
            return stack(p, i).has(DataComponents.CONSUMABLE) ? null : "consumable component required";
        }
        protected InteractionResult invoke(ServerPlayer p, ActionIntent i) { return p.gameMode.useItem(p, p.level(), stack(p, i), hand(i)); }
    }
    /** Default item.use entry. Known charging/aimed abilities retain their dedicated lifecycle. */
    public static final class NativeUse extends Interaction {
        public NativeUse() { super(new AbilityDefinition("dndturn:native_use", 1, "使用物品",
                ActionIntent.Capability.USE_ITEM, Set.of(ActionIntent.TargetKind.SELF),
                AbilityDefinition.Activation.MANUAL, ActionCost.USE,
                RuleFacts.AVAILABILITY, "dndturn:native_use",
                AbilityDefinition.TargetPolicy.NATIVE_INTERACTION, cc.sighs.tactiweave.domain.ability.AbilityDefinition.Learning.UNAVAILABLE)); }
        public boolean supportsItem(ItemStack stack) {
            return supportsUse(stack);
        }
        public static boolean supportsUse(ItemStack stack) {
            var item = stack.getItem();
            return !stack.isEmpty() && !stack.has(DataComponents.CONSUMABLE) && !stack.has(DataComponents.EQUIPPABLE)
                    && !(item instanceof BowItem) && !(item instanceof CrossbowItem) && !(item instanceof BucketItem)
                    && !(item instanceof FishingRodItem) && !(item instanceof BoatItem)
                    && !(item instanceof SnowballItem) && !(item instanceof EggItem)
                    && !(item instanceof ExperienceBottleItem) && !(item instanceof SplashPotionItem);
        }
        public String unavailable(ServerPlayer p, ActionIntent i, StateView s) {
            return supportsItem(stack(p,i)) ? null : "item uses a dedicated ability";
        }
        protected InteractionResult invoke(ServerPlayer p, ActionIntent i) {
            return p.gameMode.useItem(p,p.level(),stack(p,i),hand(i));
        }
    }
    public static final class Equip extends Interaction {
        public Equip(AbilityDefinition definition) { super(definition); }
        public boolean supportsItem(ItemStack stack) {
            var value=stack.get(DataComponents.EQUIPPABLE);
            return value!=null && value.swappable() && !stack.has(DataComponents.CONSUMABLE);
        }
        public String unavailable(ServerPlayer p,ActionIntent i,StateView s) {
            var stack=stack(p,i);var equip=stack.get(DataComponents.EQUIPPABLE);
            if(equip==null || !equip.swappable() || !equip.canBeEquippedBy(p.typeHolder()) || !p.canUseSlot(equip.slot())) return "equipment slot unavailable";
            if(stack.getCount()>1 && !p.getItemBySlot(equip.slot()).isEmpty() && p.getInventory().getFreeSlot()<0)
                return "no inventory space for displaced equipment";
            return null;
        }
        protected InteractionResult invoke(ServerPlayer p,ActionIntent i) { return p.gameMode.useItem(p,p.level(),stack(p,i),hand(i)); }
    }
    /** One complete brushing action; the player's turn stays active until explicitly ended. */
    public static final class Brush extends Interaction {
        public Brush(AbilityDefinition definition) { super(definition); }
        public boolean supportsItem(ItemStack stack) { return stack.getItem() instanceof BrushItem; }
        public String unavailable(ServerPlayer p, ActionIntent i, StateView s) {
            return p.level().getBlockEntity(pos(i.target().cell())) instanceof net.minecraft.world.level.block.entity.BrushableBlockEntity
                ? null : "target is not brushable";
        }
        public List<GridCell> observationFootprint(LiveActorContext actor, ActionIntent i) {
            return List.of(i.target().cell(), cell(pos(i.target().cell()).relative(Direction.values()[i.target().face()])));
        }
        public void prepare(ActionExecutionCoordinator a, ServerPlayer p, Execution e) {
            super.prepare(a,p,e);
            for (var c : observationFootprint(new LiveActorContext(p),e.snapshot().intent())) TacticalImpact.authorize(p,pos(c));
            verifyRay(p,e.snapshot().intent());
        }
        private void verifyRay(ServerPlayer p, ActionIntent i) {
            var result = BrushRay.current(p);
            if (!(result instanceof BlockHitResult b) || result.getType() != HitResult.Type.BLOCK
                || !b.getBlockPos().equals(pos(i.target().cell())) || b.getDirection().ordinal() != i.target().face())
                throw new IllegalStateException("brush ray no longer matches selected target");
        }
        protected InteractionResult invoke(ServerPlayer p, ActionIntent i) {
            return stack(p,i).useOn(new net.minecraft.world.item.context.UseOnContext(p,hand(i),hit(i)));
        }
        public void tick(ActionExecutionCoordinator a, ServerPlayer p, Execution e) {
            if (!(p.level().getBlockEntity(pos(e.snapshot().intent().target().cell())) instanceof net.minecraft.world.level.block.entity.BrushableBlockEntity)) {
                a.finishAction(p,e,OperationRecord.Outcome.COMPLETED,"brushing completed"); return;
            }
            verifyRay(p,e.snapshot().intent());
            super.tick(a,p,e);
        }
    }
    public static final class Bucket extends Interaction {
        public List<GridCell> observationFootprint(LiveActorContext actor, ActionIntent intent) {
            var clicked = pos(intent.target().cell());
            return List.of(cell(clicked), cell(clicked.relative(Direction.values()[intent.target().face()])));
        }
        public boolean supportsItem(ItemStack stack) { return stack.getItem() instanceof BucketItem; }
        public Bucket(AbilityDefinition definition) { super(definition); }
        public String unavailable(ServerPlayer p, ActionIntent i, StateView s) {
            var stack = stack(p, i);
            if (!supportsItem(stack)) return "fluid or vanilla entity bucket required";
            BlockPos adjacent = pos(i.target().cell()).relative(Direction.values()[i.target().face()]);
            if (!LoadedChunks.contains(p.level(), adjacent) || !s.region().containsPoint(adjacent.getX()+.5, adjacent.getY()+.5, adjacent.getZ()+.5)) return "bucket effect outside loaded encounter";
            if (p.level().getServer().isUnderSpawnProtection(p.level(), adjacent, p) || !p.level().mayInteract(p, adjacent)) return "protected fluid destination";
            return null;
        }
        protected ClipContext.Fluid fluids(ServerPlayer p, ActionIntent i) { return stack(p, i).is(Items.BUCKET) ? ClipContext.Fluid.SOURCE_ONLY : ClipContext.Fluid.NONE; }
        public void prepare(ActionExecutionCoordinator a, ServerPlayer p, Execution e) {
            super.prepare(a, p, e);
            TacticalImpact.authorize(p, pos(e.snapshot().intent().target().cell()));
            TacticalImpact.authorize(p, pos(e.snapshot().intent().target().cell()).relative(Direction.values()[e.snapshot().intent().target().face()]));
            var i = e.snapshot().intent();
            var clicked = p.level().getBlockState(pos(i.target().cell()));
            var adjacent = p.level().getBlockState(pos(i.target().cell()).relative(Direction.values()[i.target().face()]));
            var eye = p.getEyePosition();
            var actual = p.level().clip(new ClipContext(eye, eye.add(p.calculateViewVector(p.getXRot(), p.getYRot()).scale(p.blockInteractionRange())), ClipContext.Block.OUTLINE, fluids(p, i), p));
            if (actual.getType() != HitResult.Type.BLOCK || !actual.getBlockPos().equals(pos(i.target().cell())) || actual.getDirection().ordinal() != i.target().face())
                throw new IllegalStateException("bucket vanilla ray no longer matches target and face: " + actual.getType() + " " + actual.getBlockPos() + " " + actual.getDirection() + " eye=" + eye + " view=" + p.getViewVector(1));
        }
        protected InteractionResult invoke(ServerPlayer p, ActionIntent i) { return p.gameMode.useItem(p, p.level(), stack(p, i), hand(i)); }
    }
    public static final class Bottle extends Interaction {
        public Bottle(AbilityDefinition definition) { super(definition); }
        public boolean supportsItem(ItemStack stack) { return stack.is(Items.GLASS_BOTTLE); }
        protected ClipContext.Fluid fluids(ServerPlayer p,ActionIntent i) { return ClipContext.Fluid.SOURCE_ONLY; }
        public String unavailable(ServerPlayer p,ActionIntent i,StateView s) {
            return p.level().getFluidState(pos(i.target().cell())).is(net.minecraft.tags.FluidTags.WATER) ? null : "water source required";
        }
        public void prepare(ActionExecutionCoordinator a,ServerPlayer p,Execution e) {
            super.prepare(a,p,e); var i=e.snapshot().intent(); TacticalImpact.authorize(p,pos(i.target().cell()));
            // BottleItem prioritizes nearby dragon breath over its water ray. Never redirect the selected action.
            if (!p.level().getEntitiesOfClass(net.minecraft.world.entity.AreaEffectCloud.class,p.getBoundingBox().inflate(2),
                cloud -> cloud.isAlive() && cloud.getOwner() instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon).isEmpty())
                throw new IllegalStateException("dragon breath conflicts with selected water collection");
            var actual=p.level().clip(new ClipContext(p.getEyePosition(),p.getEyePosition().add(p.getViewVector(1).scale(p.blockInteractionRange())),
                ClipContext.Block.OUTLINE,ClipContext.Fluid.SOURCE_ONLY,p));
            if (actual.getType()!=HitResult.Type.BLOCK || !actual.getBlockPos().equals(pos(i.target().cell())))
                throw new IllegalStateException("bottle ray changed");
        }
        public Set<Integer> observationSlots(LiveActorContext actor,ActionIntent i) {
            var slots=new HashSet<Integer>(); for(int n=0;n<=40;n++) slots.add(n); return Set.copyOf(slots);
        }
        protected InteractionResult invoke(ServerPlayer p,ActionIntent i) { return p.gameMode.useItem(p,p.level(),stack(p,i),hand(i)); }
    }
    public static final class EntityItem extends Interaction {
        public boolean supportsItem(ItemStack stack) { return MinecraftEntityUse.supports(stack); }
        public EntityItem(AbilityDefinition definition) { super(definition); }
        public String unavailable(ServerPlayer p, ActionIntent i, StateView s) {
            return MinecraftEntityUse.unavailable(p,i);
        }
        public void prepare(ActionExecutionCoordinator a, ServerPlayer p, Execution e) {
            super.prepare(a,p,e);
            var target=p.level().getEntity(e.snapshot().target());
            for (var pos:BlockPos.betweenClosed(target.getBoundingBox().inflate(1))) TacticalImpact.authorize(p,pos);
        }
        protected InteractionResult invoke(ServerPlayer p, ActionIntent i) {
            return MinecraftEntityUse.invoke(p,i);
        }
    }
}
