function arena(boost) {
    AutoJS.command("time set midnight");
    AutoJS.command("difficulty normal");
    AutoJS.command("gamerule minecraft:natural_health_regeneration false");
    AutoJS.command("gamerule minecraft:spawn_mobs false");
    AutoJS.command("gamerule minecraft:advance_time false");
    AutoJS.command("fill -12 -59 -12 12 -59 12 minecraft:stone");
    AutoJS.command("fill -12 -58 -12 12 -45 12 minecraft:air");
    AutoJS.tp(player, 0.5, -58, 0.5);
    if (boost) AutoJS.command("attribute TrialOne minecraft:max_health base set 256");
    AutoJS.command("effect clear TrialOne");
    AutoJS.heal(player);
    return String(player.getUUID());
}
function summon(spec) {
    if (spec.water) {
        AutoJS.command("fill 1 -58 -2 10 -55 2 minecraft:water");
    }
    if (spec.id === "minecraft:zombie_nautilus")
        AutoJS.command("fill -1 -58 -2 0 -55 2 minecraft:water");
    var yaw = -Math.PI/2;
    var mob = AutoJS.summon(spec.id, 0.5 - Math.sin(yaw) * spec.distance, spec.hover ? -57 : -58,
            0.5 + Math.cos(yaw) * spec.distance);
    if (!mob) throw Error("native summon failed for " + spec.id);
    mob.setPersistenceRequired();
    if (spec.split) mob.setSize(4, true);
    if (spec.tail) mob.setYRot(90);
    if (spec.hover) mob.setNoGravity(true);
    if (spec.drink) mob.setHealth(mob.getMaxHealth() * .4);
    if (spec.dose) player.setHealth(8);
    if (spec.spear) {
        mob.setItemSlot(Java.loadClass("net.minecraft.world.entity.EquipmentSlot").MAINHAND,
                new (Java.loadClass("net.minecraft.world.item.ItemStack"))(Java.loadClass("net.minecraft.world.item.Items").GOLDEN_SPEAR));
    }
    if (spec.trident) {
        mob.setItemSlot(Java.loadClass("net.minecraft.world.entity.EquipmentSlot").MAINHAND,
                new (Java.loadClass("net.minecraft.world.item.ItemStack"))(Java.loadClass("net.minecraft.world.item.Items").TRIDENT));
    }
    if (spec.bow) {
        AutoJS.command("difficulty hard");
        var slot = Java.loadClass("net.minecraft.world.entity.EquipmentSlot");
        var stack = Java.loadClass("net.minecraft.world.item.ItemStack");
        var items = Java.loadClass("net.minecraft.world.item.Items");
        mob.setItemSlot(slot.MAINHAND, new stack(spec.crossbow ? items.CROSSBOW : items.BOW));
        if (spec.ammo) mob.setItemSlot(slot.OFFHAND, new stack(items.ARROW, 5));
    }
    if (spec.brain) {
        var memory = Java.loadClass("net.minecraft.world.entity.ai.memory.MemoryModuleType");
        mob.getBrain().setMemory(memory.ATTACK_TARGET, player);
    }
    mob.setTarget(player);
    return {id:String(mob.getUUID()), type:String(AutoJS.id(mob.getType())), hp:mob.getHealth()};
}
// This world belongs to the test run. Remove only the persistent doses administered to its test character.
function clearScenarioConditions() {
    var states = runtime.actorStates(), state = states.state(player.getUUID());
    var effects = state.runtime().effects().values().iterator();
    var Action = Java.loadClass("cc.sighs.dndturn.domain.actor.ActorStates$Command");
    var Remove = Java.loadClass("cc.sighs.dndturn.domain.actor.ActorStates$Remove");
    var changes = new (Java.loadClass("java.util.ArrayList"))();
    var selected = ["dndturn:paralyzing_venom", "dndturn:arrow_slowed", "dndturn:arrow_poisoned",
        "dndturn:arrow_weakness", "dndturn:frightened", "dndturn:presence_immunity"];
    while (effects.hasNext()) {
        var effect = effects.next();
        if (selected.indexOf(String(effect.definition().id())) >= 0) changes.add(new Remove(effect.id()));
    }
    if (changes.size() > 0) {
        states.command(states.context(player), new Action(UUID.randomUUID(), player.getUUID(), state.revision(), changes));
        effects = states.state(player.getUUID()).runtime().effects().values().iterator();
        while (effects.hasNext()) {
            if (selected.indexOf(String(effects.next().definition().id())) >= 0)
                throw Error("persistent fixture dose retained");
        }
    }
}
function cleanup() {
    var id = runtime.encounterOf(player.getUUID());
    if (id) runtime.lifecycle().stop(id);
    if (runtime.encounterOf(player.getUUID())) throw Error("encounter retained");
    clearScenarioConditions();
    var nearby = AutoJS.entitiesNear(0, -58, 0, 32);
    for (var i = 0; i < nearby.length; i++) {
        if (!(nearby[i] instanceof Java.loadClass("net.minecraft.world.entity.player.Player"))) nearby[i].discard();
    }
    return true;
}
