function observe(mobId) {
    var key = UUID.fromString(mobId);
    var id = runtime.encounterOf(player.getUUID());
    if (!id) return {encounter:null};
    var state = runtime.state(id), member = state.members().get(key);
    var results = runtime.lifecycle().results(id, 0, 64).results();
    var ops = [];
    for (var i = 0; i < results.size(); ++i) {
        var entry = results.get(i), op = entry.snapshot(), trace = entry.damageTrace();
        if (!entry.terminal() || (String(op.owner()) !== mobId && !String(entry.reason()).startsWith("arrow_poison ") &&
                !(trace && trace.evidence() && String(trace.evidence().sourceId()) === mobId))) continue;
        var parts = [], save = null;
        if (trace && trace.evidence()) {
            var segments = trace.evidence().segments();
            for (var j = 0; j < segments.size(); j++) {
                var segment = segments.get(j), component = segment.component();
                parts.push({type:String(component.type().id()), dice:component.dice(), sides:component.sides(),
                    flat:component.flatBonus(), rolled:segment.rolled(), applied:segment.applied(),
                    magical:segment.magical(), immune:segment.immune(), resisted:segment.resisted(),
                    vulnerable:segment.vulnerable()});
            }
            var check = trace.evidence().save();
            if (check) save = {die:check.die(), success:check.success(), dc:check.dc(), bonus:check.bonus()};
        }
        ops.push({mode:trace ? String(trace.rollMode()) : null,
            stabilized:!!(trace && trace.evidence() && trace.evidence().survival() && trace.evidence().survival().stabilizedByVenom()),
            root:trace && trace.evidence() ? String(trace.evidence().rootOperationId()) : null,
            stage:trace && trace.evidence() ? String(trace.evidence().stage()) : null, segments:parts, save:save, critical:trace ? trace.critical() : null,
            reduction:trace ? trace.toughnessReduction() : null, id:String(op.operationId()), parent:String(op.parentId()), kind:String(op.kind()),
            target:String(op.target()), reason:String(entry.reason()), status:String(entry.outcome()),
            damage:entry.actualDamage(), hit:trace ? trace.hit() : null, die:trace ? trace.selectedDie() : null,
            absorption:trace ? trace.absorptionLoss() : 0, amount:trace ? trace.tacticalDamage() : null});
    }
    var invocations = runtime.actorStates().invocations(key);
    var triggers = [];
    for (var k=0; k<invocations.size(); k++) {
        var invocation = invocations.get(k);
        triggers.push({id:String(invocation.operation()), ability:String(invocation.invocation().ability()),
            reason:String(invocation.reason()), status:String(invocation.status()), sourceRemoved:!!invocation.observation() && invocation.observation().sourceRemoved()});
    }
    var summons = [], members = state.members().keySet().iterator();
    while (members.hasNext()) {
        var entity = level.getEntity(members.next());
        if (entity && String(AutoJS.id(entity.getType())) === "minecraft:vex" && entity.isAlive() &&
                String(entity.getUUID()) !== mobId) summons.push(String(entity.getUUID()));
    }
    var body = level.getEntity(key), sourceEffects = {};
    if (body && member) {
        var owned = runtime.actorStates().state(key).runtime().effects().values().iterator();
        while (owned.hasNext()) {
            var item = owned.next();
            sourceEffects[String(item.definition().id())] = Number(item.remaining());
        }
    }
    var actor = runtime.actorStates().state(player.getUUID());
    var effects = actor.runtime().effects().values().iterator(), durations = {};
    while (effects.hasNext()) {
        var condition = effects.next();
        durations[String(condition.definition().id())] = Number(condition.remaining());
    }
    var weakness = player.getEffect(Java.loadClass("net.minecraft.world.effect.MobEffects").WEAKNESS);
    var order = [], initiative = state.order().iterator();
    while (initiative.hasNext()) order.push(String(initiative.next()));
    var hunger = player.getEffect(Java.loadClass("net.minecraft.world.effect.MobEffects").HUNGER);
    var fatigue = player.getEffect(Java.loadClass("net.minecraft.world.effect.MobEffects").MINING_FATIGUE);
    return {hunger:hunger ? hunger.getDuration() : null, fatigue:fatigue ? [fatigue.getAmplifier(),fatigue.getDuration()] : null,
        ammo:body && member ? body.getOffhandItem().getCount() : null, yaw:player.getYRot(), pitch:player.getXRot(), sourceEffects:sourceEffects, order:order, facing:body ? Number(player.getViewVector(1.0).dot(
        body.getEyePosition().subtract(player.getEyePosition()).normalize())) : null, pending:runtime.actorStates().pendingTurnStart(player.getUUID()), effects:durations, weakness:weakness ? weakness.getDuration() : null,
        playerMovement:state.members().get(player.getUUID()).movementTicks(),
        distance:body ? body.distanceTo(player) : null, sight:body && body.hasLineOfSight(player),
        target:body ? String(body.getTarget()) : null, summons:summons, encounter:String(id), triggers:triggers, current:String(state.current()), phase:String(state.phase()), round:Number(state.round()),
        member:!!member, movement:member ? member.movementTicks() : null, action:member ? member.action() : null,
        initiative:member ? member.initiative() : null, hp:player.getHealth(), ops:ops};
}
