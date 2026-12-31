function fireBow(mobId) {
    var id = runtime.encounterOf(player.getUUID()), state = runtime.state(id);
    var ctx = runtime.actorStates().context(player);
    var queries = Java.loadClass("cc.sighs.dndturn.platform.server.ability.AbilityQueries").forActor(ctx);
    var target = Java.loadClass("cc.sighs.dndturn.domain.action.ActionIntent$Target");
    var kind = Java.loadClass("cc.sighs.dndturn.domain.action.ActionIntent$TargetKind");
    var aim = new target(kind.ENTITY, state.region().dimension(), UUID.fromString(mobId), null, -1, 0, 0, 0);
    var options = queries.discover(ctx, state, aim), operation = UUID.randomUUID();
    for (var i=0; i<options.size(); i++) {
        var option = options.get(i);
        if (String(option.binding().id()) !== "dndturn:bow" || String(option.availability()) !== "EXECUTABLE") continue;
        runtime.actions().submit(ctx, runtime.generation(), id, operation, state.version(), option.intent(), false);
        return String(operation);
    }
    throw Error("no legal bow shot");
}
function observe(mobId) {
    var key = UUID.fromString(mobId);
    var id = runtime.encounterOf(player.getUUID());
    if (!id) return {encounter:null};
    var state = runtime.state(id), member = state.members().get(key);
    var results = new (Java.loadClass("java.util.ArrayList"))();
    for (var cursor = 0; ; ) {
        var page = runtime.lifecycle().results(id, cursor, 64);
        results.addAll(page.results());
        if (page.nextIndex() >= page.total()) break;
        if (page.nextIndex() <= cursor || page.total() > 2048) throw Error("operation observation bound");
        cursor = page.nextIndex();
    }
    var ops = [];
    for (var i = 0; i < results.size(); ++i) {
        var entry = results.get(i), op = entry.snapshot(), trace = entry.damageTrace();
        if (!entry.terminal() || (String(op.owner()) !== mobId && !String(entry.reason()).startsWith("arrow_poison ") &&
                String(entry.reason()) !== "fireball deflected by arrow" && String(entry.reason()) !== "bow released" &&
                !(String(op.target()) === mobId && String(op.owner()) === String(player.getUUID()) && op.kind().name() === "ATTACK") &&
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
            source:String(op.source()), target:String(op.target()), reason:String(entry.reason()), status:String(entry.outcome()),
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
    var shots = [], origins = runtime.projectiles().origins().values().iterator();
    while (origins.hasNext()) {
        var origin = origins.next();
        if (String(origin.ownerId()) !== mobId || !origin.launchVerified()) continue;
        shots.push({entity:String(origin.projectileId()), type:String(origin.ammoId()), step:String(origin.rootOperationId()),
            domain:String(origin.sourceEncounterId()), quarantined:runtime.projectiles().isProjectileQuarantined(origin.projectileId())});
    }
    var levitation = player.getEffect(Java.loadClass("net.minecraft.world.effect.MobEffects").LEVITATION);
    var wither = player.getEffect(Java.loadClass("net.minecraft.world.effect.MobEffects").WITHER);
    var fangs = 0;
    if (body && String(AutoJS.id(body.getType())) === "minecraft:evoker") {
        var nearby = AutoJS.entitiesNear(0,-58,0,6);
        for (var n = 0; n < nearby.length; n++)
            if (String(AutoJS.id(nearby[n].getType())) === "minecraft:evoker_fangs"
                    && String(nearby[n].getOwner().getUUID()) === mobId) fangs++;
    }
    var blue = body && member ? runtime.actorStates().state(key).persistent().resources().get("dndturn:blue_skull") : null;
    return {blue:blue === null ? null : Number(blue), fangs:fangs, bonus:member ? member.bonus() : null, mobHp:body ? body.getHealth() : null,
        invisible:body ? body.isInvisible() : false, blind:player.hasEffect(Java.loadClass("net.minecraft.world.effect.MobEffects").BLINDNESS),
        shots:shots, levitation:levitation ? levitation.getDuration() : null,
        wither:wither ? [wither.getAmplifier(),wither.getDuration()] : null, hunger:hunger ? hunger.getDuration() : null, fatigue:fatigue ? [fatigue.getAmplifier(),fatigue.getDuration()] : null,
        ammo:body && member ? body.getOffhandItem().getCount() : null, yaw:player.getYRot(), pitch:player.getXRot(), sourceEffects:sourceEffects, order:order, facing:body ? Number(player.getViewVector(1.0).dot(
        body.getEyePosition().subtract(player.getEyePosition()).normalize())) : null, pending:runtime.actorStates().pendingTurnStart(player.getUUID()), effects:durations, weakness:weakness ? weakness.getDuration() : null,
        playerMovement:state.members().get(player.getUUID()).movementTicks(),
        position:body ? [body.getX(), body.getY(), body.getZ()] : null,
        distance:body ? body.distanceTo(player) : null, sight:body && body.hasLineOfSight(player),
        target:body && body instanceof Java.loadClass("net.minecraft.world.entity.Mob") ? String(body.getTarget()) : null, summons:summons, encounter:String(id), triggers:triggers, current:String(state.current()), phase:String(state.phase()), round:Number(state.round()),
        member:!!member, movement:member ? member.movementTicks() : null, action:member ? member.action() : null,
        initiative:member ? member.initiative() : null, hp:player.getHealth(), ops:ops};
}
