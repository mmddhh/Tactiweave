package cc.sighs.tactiweave.platform.mixin.server.control;

import cc.sighs.tactiweave.platform.server.control.ActorControlPolicy;
import cc.sighs.tactiweave.platform.server.runtime.AuthorityProjection;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.control.JumpControl;
import net.minecraft.world.entity.ai.control.LookControl;
import net.minecraft.world.entity.ai.control.MoveControl;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Independent active AI gates. Body/lifecycle eligibility never grants an AI decision or skill. */
@Mixin(Mob.class)
public abstract class MobNavigationLeaseMixin {
    @Shadow protected abstract void customServerAiStep(ServerLevel level);
    private boolean tactiweave$driveAllowed() {
        return ActorControlPolicy.nativeMovement(AuthorityProjection.actor((Mob)(Object)this)).allowed();
    }
    private boolean tactiweave$autonomyAllowed() {
        return ActorControlPolicy.autonomousDecision(AuthorityProjection.actor((Mob)(Object)this)).allowed();
    }

    @Inject(method = "setTarget", at = @At("RETURN"))
    private void tactiweave$committedTarget(net.minecraft.world.entity.LivingEntity requested, CallbackInfo ci) {
        cc.sighs.tactiweave.platform.server.runtime.MinecraftCombatRuntime.onTargetCommitted((Mob)(Object)this);
    }

    @Inject(method = "serverAiStep", at = @At("HEAD"))
    private void tactiweave$clearUnlicensedInput(CallbackInfo ci) {
        if (!tactiweave$driveAllowed()) {
            Mob mob = (Mob) (Object) this;
            mob.xxa = 0; mob.yya = 0; mob.zza = 0;
            mob.setJumping(false);
        }
    }

    @Redirect(method = "serverAiStep", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/ai/goal/GoalSelector;tick()V"))
    private void tactiweave$pauseGoalDecisions(GoalSelector selector) {
        if (tactiweave$autonomyAllowed()) selector.tick();
    }

    @Redirect(method = "serverAiStep", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/ai/goal/GoalSelector;tickRunningGoals(Z)V"))
    private void tactiweave$pauseRunningGoals(GoalSelector selector, boolean full) {
        if (tactiweave$autonomyAllowed()) selector.tickRunningGoals(full);
    }

    @Redirect(method = "serverAiStep", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/Mob;customServerAiStep(Lnet/minecraft/server/level/ServerLevel;)V"))
    private void tactiweave$pauseCustomDecision(Mob mob, ServerLevel level) {
        if (tactiweave$autonomyAllowed()) customServerAiStep(level);
    }

    @Redirect(method = "serverAiStep", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/ai/navigation/PathNavigation;tick()V"))
    private void tactiweave$navigation(PathNavigation navigation) {
        if (tactiweave$driveAllowed()) navigation.tick();
    }
    @Redirect(method = "serverAiStep", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/ai/control/MoveControl;tick()V"))
    private void tactiweave$move(MoveControl control) { if (tactiweave$driveAllowed()) control.tick(); }
    @Redirect(method = "serverAiStep", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/ai/control/LookControl;tick()V"))
    private void tactiweave$look(LookControl control) { if (tactiweave$driveAllowed()) control.tick(); }
    @Redirect(method = "serverAiStep", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/ai/control/JumpControl;tick()V"))
    private void tactiweave$jump(JumpControl control) { if (tactiweave$driveAllowed()) control.tick(); }
    @Redirect(method = "aiStep", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/Mob;canPickUpLoot()Z"))
    private boolean tactiweave$pickup(Mob mob) { return tactiweave$autonomyAllowed() && mob.canPickUpLoot(); }
}
