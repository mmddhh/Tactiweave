function check(value, reason) {
    if (!value) throw Error(reason);
}
function verifyAttack(state, projection, spec) {
    check(state.encounter === projection.encounter && projection.members >= 3, "client encounter mismatch");
    check(state.member && state.initiative >= 1 && state.initiative <= 20, "missing initiative");
    check(state.movement >= 0 && state.movement <= spec.budget, "movement budget exceeded");
    var hits = state.ops.filter(function(op) { return op.kind === "DAMAGE"; });
    if (!hits.length) {
        var missed = state.ops.filter(function(op) {
            return op.kind === "ATTACK" && op.status === "COMPLETED" && op.hit === false &&
                    op.damage === 0 && op.amount === 0 && op.die >= 1 && op.die <= 20;
        });
        var roots = state.ops.filter(function(op) {
            return missed.length === 1 && op.id === missed[0].parent && op.kind === "PLAN" &&
                    op.status === "COMPLETED" && op.damage === 0;
        });
        check(roots.length === 1 && !state.action, "missing damage or confirmed miss");
        return roots[0].id;
    }
    var step = state.ops.filter(function(op) { return op.id === hits[0].parent; })[0];
    check(step && step.kind === "ATTACK" && step.status === "COMPLETED", "unresolved action step");
    var plan = state.ops.filter(function(op) { return op.id === step.parent; })[0];
    check(plan && plan.status === "COMPLETED" && plan.kind === "PLAN", "unresolved action plan");
    check(!state.action, "action not consumed");
    var sum = 0;
    hits.forEach(function(op) {
        check(op.parent === step.id && op.status === "COMPLETED", "damage outcome mismatch");
        var trace = op.hit !== null ? op : step;
        check(trace.hit !== null && (trace.hit || op.damage === 0), "missing hit evidence");
        check(op.damage >= 0 && trace.absorption >= 0 && op.damage + trace.absorption <= trace.amount, "invalid damage");
        sum += op.damage;
    });
    check(sum === step.damage && sum === plan.damage, "parent damage mismatch");
    check(Math.abs(state.hp - projection.health) < 0.01, "health projection mismatch");
    return plan.id;
}

function verifyStrike(step, spec) {
    check(step.hit && (step.reason.split(" ")[0] === spec.id ||
          spec.id === "crossbow" && step.reason.indexOf("arrow hit:") === 0), "action identity");
    if (spec.save_dc) check(step.save && step.save.dc === spec.save_dc && step.save.die >= 1 &&
            step.save.die <= 20 && step.save.success === (step.save.die + step.save.bonus >= step.save.dc),
            "saving throw mismatch");
    check(step.segments.length === spec.damage.length, "missing segments");
    var sum = 0;
    step.segments.forEach(function(segment, i) {
        var def = spec.damage[i];
        check(segment.type === def.type && segment.dice === def.dice && segment.sides === def.sides &&
              segment.flat === def.flat && segment.magical === spec.magical, "wrong damage profile");
        check(segment.rolled >= def.dice + def.flat && segment.rolled <= def.sides * def.dice + def.flat,
              "out-of-range dice");
        var value = segment.rolled;
        if (step.save && step.save.success && i >= spec.save_from)
            value = spec.half_on_save ? Math.floor(value / 2) : 0;
        if (segment.immune) value = 0;
        if (segment.resisted) value = Math.floor(value / 2);
        if (segment.vulnerable) value *= 2;
        check(segment.applied === value, "segment defense mismatch");
        sum += value;
    });
    check(step.amount === Math.max(0, sum - step.reduction) * (step.critical ? 2 : 1), "final damage mismatch");
    return step.id;
}

function verifyProjectile(state, view, spec) {
    check(state.encounter === view.encounter && view.members >= 3, "projectile projection mismatch");
    var impacts = state.ops.filter(function(op) {
        return op.kind === "ATTACK" && op.reason.indexOf("arrow ") === 0 && op.root && op.root !== "null";
    });
    check(impacts.length === 1 && impacts[0].status === "COMPLETED", "missing or duplicate arrow impact");
    var impact = impacts[0];
    var launches = state.ops.filter(function(op) {
        return op.id === impact.root && op.status === "COMPLETED" && op.damage === 0;
    });
    check(launches.length === 1 && impact.target === view.player && impact.die >= 1 && impact.die <= 20,
          "invalid launch or impact");
    var damage = state.ops.filter(function(op) { return op.kind === "DAMAGE" && op.parent === impact.id; });
    check(impact.hit ? damage.length === 1 && damage[0].status === "COMPLETED" &&
          damage[0].damage === impact.damage : damage.length === 0 && impact.damage === 0, "impact result mismatch");
    check(Math.abs(view.health - state.hp) < .01, "impact not projected");
    return impact.id;
}
