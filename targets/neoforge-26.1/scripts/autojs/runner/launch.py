"""Run real, isolated NeoForge processes. Only observation and player input decide results."""
import argparse
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import time
import uuid
from contextlib import ExitStack

from report import save
from transport import Side

ROOT = Path(__file__).resolve().parents[1]
TARGET = ROOT.parents[1]
BUILD = TARGET / "build" / "autojs"
RANDOM = 'Java.loadClass("cc.sighs.dndturn.autojs.ScenarioRandom")'


def script(name):
    return (ROOT / (name + ".js")).read_text(encoding="utf-8") + "\n"


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def wait_for(fn, timeout, condition):
    until = time.monotonic() + timeout
    last = None
    while time.monotonic() < until:
        try:
            last = fn()
            if condition(last):
                return last
        except ChildProcessError:
            raise
        except (OSError, RuntimeError) as error:
            last = str(error)
        time.sleep(.25)
    raise TimeoutError(str(last)[:500])


class Game:
    def __init__(self, stack, run, name, game_port, seed):
        self.path = run / name
        self.path.mkdir(exist_ok=True)
        server = name == "server"
        self.side = "server" if server else "client"
        token, endpoint = secrets.token_urlsafe(32), port()
        config = self.path / "config"
        config.mkdir(exist_ok=True)
        self.config = config / "autojs.json"
        self.config.write_text(json.dumps(dict(bindAddress="127.0.0.1", port=endpoint, token=token, logEval=False)))
        if server:
            (self.path / "server.properties").write_text(
                f"server-ip=127.0.0.1\nserver-port={game_port}\nonline-mode=false\nlevel-seed={seed}\n"
                "spawn-protection=0\nview-distance=6\nsimulation-distance=6\nlevel-type=minecraft:flat\ngenerator-settings={\"biome\":\"minecraft:plains\",\"layers\":[{\"block\":\"minecraft:bedrock\",\"height\":1},{\"block\":\"minecraft:stone\",\"height\":4}]}\n")
        else:
            (self.path / "options.txt").write_text(
                "renderDistance:5\nsimulationDistance:5\npauseOnLostFocus:false\nmaxFps:40\n")
        self.api = Side(self.side, endpoint, token)
        args = [str(TARGET / ("gradlew.bat" if os.name == "nt" else "gradlew")),
                "runServer" if server else "runClient", "-Pautojs=true", "--console", "plain",
                "-PlocalRunDirectory=" + self.path.relative_to(TARGET).as_posix(), "--no-daemon"]
        if not server:
            args += [f"-PautojsServerPort={game_port}", "-PlocalClientName=" + name]
        if os.getenv("AUTOJS_OFFLINE") == "1":
            args.append("--offline")
        env = dict(os.environ, AUTOJS_PORT=str(endpoint))
        self.log = stack.enter_context((self.path / "launch.log").open("ab"))
        self.process = subprocess.Popen(args, cwd=TARGET, env=env, stdout=self.log, stderr=subprocess.STDOUT,
                                        creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        stack.callback(self.close)
        self.prelude = script("shared/" + self.side)
        if server:
            self.prelude += script("shared/arena") + script("shared/combat")
        wait_for(self.ready, 180, lambda result: result)

    def ready(self):
        if self.process.poll() is not None:
            raise ChildProcessError(f"{self.side} exited: {self.path / 'launch.log'}")
        snapshot = json.loads(self.api.eval("AutoJS.snapshot()"))
        return bool(snapshot.get("player") if self.side == "client" else snapshot.get("tick"))

    def query(self, code):
        return self.api.query(self.prelude + code)

    def close(self):
        if self.process.poll() is None:
            try:
                self.api.eval('AutoJS.command("stop")' if self.side == "server"
                              else 'Java.loadClass("net.minecraft.client.Minecraft").getInstance().stop()')
            except Exception:
                pass  # MCP may close before sending the shutdown response.
            try:
                self.process.wait(65)
            except subprocess.TimeoutExpired:
                if os.name == "nt":
                    subprocess.run(["taskkill", "/PID", str(self.process.pid), "/T", "/F"], check=True)
                else:
                    self.process.terminate()
                self.process.wait(10)
                raise RuntimeError("forced termination: " + self.side)
        self.config.unlink(missing_ok=True)
        if self.process.returncode:
            raise RuntimeError(f"{self.side} exited {self.process.returncode}")


def create(server, client):
    wait_for(lambda: client.query("return String(mc.screen);"), 20, lambda x: "CharacterCreationScreen" in x)
    who = client.query(script("scenarios/character"))
    wait_for(lambda: client.query("return projection();"), 15, lambda x: x["screen"] == "null")
    state = server.query("player=server.getPlayerList().getPlayer(UUID.fromString(" + json.dumps(who)
                         + "));return character();")
    if not state["created"] or state["hp"] != 13 or sorted(state["items"]) != sorted([
            "minecraft:shield", "dndturn:iron_longsword", "dndturn:iron_chain_mail_helmet",
            "dndturn:iron_chain_mail_chestplate", "dndturn:iron_chain_mail_leggings", "dndturn:iron_chain_mail_boots"]):
        raise AssertionError(state)
    if (len(state["delivery"]) != 6 or not state["operation"] or
            any(d["result"] != "INVENTORY" or d["inserted"] != 1 or d["dropped"] for d in state["delivery"]) or
            sorted(d["id"] for d in state["delivery"]) != sorted(state["items"])):
        raise AssertionError("equipment receipts differ from inventory")
    return state


def battle(server, client, key, seed, evidence, variant=None):
    projectile = None
    spec = server.query(script("scenarios/mobs/" + key.split(":")[1]))
    if variant == "swimming_approach":
        spec["distance"] = 7.5
    if variant == "venom_stabilization":
        spec["dose"] = True
    if variant == "weapon":
        spec["bow"] = False
        spec["distance"] = .95
    if variant == "gaze_exclusion":
        spec["away"] = True
    if variant == "silence":
        spec["sound"] = False
    if spec["id"] != key:
        raise AssertionError("species mismatch")
    server.query(f"arena(true); {RANDOM}.seed(runtime,null,{seed});return true;")
    client.query('return startCombat();')
    initial = wait_for(lambda: client.query("return projection();"), 6, lambda x: x["encounter"])
    mob = server.query(f"{RANDOM}.seed(runtime,runtime.encounterOf(player.getUUID()),{seed});"
                       + "return summon(" + json.dumps(spec) + ");")
    evidence["mob"] = mob
    if mob["type"] != key:
        raise AssertionError("wrong native species")
    query = "return observe(" + json.dumps(mob["id"]) + ");"
    state = wait_for(lambda: server.query(query), 4, lambda x: x.get("member"))
    evidence["admission"] = state
    if spec.get("sound"):
        server.query('player.gameEvent(Java.loadClass("net.minecraft.world.level.gameevent.GameEvent").STEP); return true;')
    if state["movement"] != spec["budget"]:
        raise AssertionError("wrong initial movement budget")
    last = None
    deadline = time.monotonic() + 18
    while time.monotonic() < deadline:
        view = client.query("return projection();")
        evidence.update(server=state, client=view)
        if state["encounter"] != initial["encounter"]:
            raise AssertionError("encounter lost")
        if state["pending"]:
            time.sleep(.08)
            state = server.query(query)
            continue
        turns = [op for op in state["ops"] if op["kind"] == "END_TURN"]
        if turns and variant in ("gaze_exclusion", "silence"):
            if (any(op["kind"] in ("ATTACK", "DAMAGE") for op in state["ops"]) or not state["action"]
                    or state["hp"] != evidence["admission"]["hp"]
                    or variant == "gaze_exclusion" and state["facing"] >= .5):
                raise AssertionError("unexpected action with no qualifying perception")
            return turns[0]["id"]
        if spec.get("fuse"):
            charges = [op for op in state["ops"] if op["kind"] == "USE_ITEM" and op["reason"] == "fuse charged"]
            if not state["member"]:
                explosions = [item for item in state["triggers"] if item["ability"] == "dndturn:creeper_explode"]
                if (len(turns) != 2 or len(charges) != 1 or len(explosions) != 1 or
                        explosions[0]["status"] != "COMPLETED" or not explosions[0]["sourceRemoved"]):
                    raise AssertionError("wrong explosion timing or removal evidence")
                if abs(view["health"] - state["hp"]) < .01 and view["members"] == 2:
                    return explosions[0]["id"]
        elif not state.get("member"):
            raise AssertionError("membership lost")
        elif spec.get("channel"):
            channels = [op for op in state["ops"] if op["kind"] == "ATTACK" and op["reason"] == "channel=laser"]
            hits = [op for op in state["ops"] if op["kind"] == "DAMAGE" and op["reason"].startswith("laser ")]
            if turns and not channels:
                raise AssertionError("channel not started")
            if turns and channels and not hits:
                if variant == "occlusion" and "channel" not in evidence:
                    server.query('AutoJS.command("fill 1 -58 -2 1 -53 2 minecraft:stone"); return true;')
                evidence.setdefault("channel", state)
            if variant == "occlusion":
                interrupted = [op for op in state["ops"] if op["kind"] == "TRIGGERED" and op["status"] == "INTERRUPTED"]
                if hits:
                    raise AssertionError("damage through an occluder")
                if interrupted and state["round"] == evidence["channel"]["round"] + 1:
                    if (evidence["channel"]["action"] or state["hp"] != evidence["admission"]["hp"]
                            or "dndturn:channel" in state["sourceEffects"]):
                        raise AssertionError("channel cost, release or HP mismatch")
                    return interrupted[0]["id"]
            if hits and abs(view["health"] - state["hp"]) < .01:
                if ("channel" not in evidence or len(hits) != 1 or hits[0]["status"] != "COMPLETED" or
                        state["round"] != evidence["channel"]["round"] + 1 or
                        not any(t["id"] == hits[0]["parent"] and t["status"] == "COMPLETED" for t in state["triggers"])):
                    raise AssertionError("channel completion timing or trigger mismatch")
                if variant == "swimming_approach":
                    start = evidence["channel"]
                    if (start["movement"] >= spec["budget"] or start["distance"] >= evidence["admission"]["distance"]
                            or not any(op["kind"] == "MOVE" and op["status"] == "COMPLETED" for op in start["ops"])):
                        raise AssertionError("no charged swim before channel")
                if key.endswith(":elder_guardian"):
                    curses = [op for op in state["ops"] if op["kind"] == "DAMAGE" and op["reason"].startswith("curse ")]
                    if len(curses) == 1:
                        evidence["curse"] = curses[0]
                return hits[0]["id"]
        elif spec.get("summon") and turns:
            steps = [op for op in state["ops"] if op["kind"] == "ATTACK" and op["status"] == "COMPLETED"
                     and op["reason"] == "action=" + spec["summon"] + " summoned=4"]
            if (len(steps) != 1 or len(set(state["summons"])) != 4 or state["action"] or
                    not any(op["kind"] == "PLAN" and op["id"] == steps[0]["parent"] and op["status"] == "COMPLETED"
                            for op in state["ops"])):
                raise AssertionError("summon roster, cost or operation mismatch")
            start = state["order"].index(mob["id"]) + 1
            if sorted(state["order"][start:start+4]) != sorted(state["summons"]):
                raise AssertionError("summons missing immediately after creator in initiative")
            if view["members"] == 7 and view["encounter"] == state["encounter"]:
                evidence["summon"] = spec["summon"]
                return steps[0]["id"]
        elif spec.get("bow") and turns:
            if not projectile and (any(op["kind"] == "ATTACK" and op["reason"].startswith("arrow ")
                                       for op in state["ops"]) or len(turns) > 1):
                if abs(view["health"] - state["hp"]) < .01:
                    projectile = client.query(script("shared/assertions") + "return verifyProjectile("
                                              + ",".join(map(json.dumps, [state, view, spec])) + ");")
                    impact = next(op for op in state["ops"] if op["id"] == projectile)
                    evidence["impact"] = impact
                    if not impact["save"] or impact["save"]["success"]:
                        return projectile
                    # Isolate this dose from reapplication without changing the victim or its clocks.
                    server.query('level.getEntity(UUID.fromString("' + mob["id"] + '")).setItemSlot('
                                 'Java.loadClass("net.minecraft.world.entity.EquipmentSlot").MAINHAND,'
                                 'Java.loadClass("net.minecraft.world.item.ItemStack").EMPTY); return true;')
            if projectile and state["current"] == view["player"] and state["round"] > 1:
                doses = [op for op in state["ops"] if op["reason"].startswith("arrow_poison ")]
                evidence.setdefault("intervals", {})[int(state["round"])] = dict(
                    movement=state["playerMovement"], effects=state["effects"], weakness=state["weakness"],
                    poison=doses, health=state["hp"])
                if key.endswith(":stray") and state["playerMovement"] == evidence["admission"]["playerMovement"] - 10:
                    return projectile
                if key.endswith(":parched") and state["weakness"]:
                    return projectile
                if key.endswith(":bogged") and state["round"] >= 5:
                    counts = [len(x["poison"]) for x in evidence["intervals"].values()]
                    if counts != [1, 2, 3, 3] or any(op["status"] != "COMPLETED" or not 1 <= op["damage"] <= 4
                                                       or op["segments"][0]["type"] != "poison" for op in doses):
                        raise AssertionError("poison dose or duration mismatch: " + str(counts))
                    return projectile
        elif turns:
            if spec.get("gaze") and not evidence["gaze"]["facing"] > .5:
                raise AssertionError("gaze fixture is outside the accepted angle")
            if abs(view["health"] - state["hp"]) < .01:
                if variant == "venom_stabilization":
                    if (state["hp"] != 1 or state["effects"].get("dndturn:paralyzing_venom") not in (599, 600)
                            or not any(op["stabilized"] and op["damage"] == 7 for op in state["ops"])):
                        raise AssertionError("venom stabilization, health loss or paralysis missing")
                if variant == "weapon" and not any(op["reason"].startswith("weapon ") and op["hit"]
                                                   for op in state["ops"]):
                    raise AssertionError("piglin did not use melee weapon")
                return client.query(script("shared/assertions") + "return verifyAttack("
                                    + ",".join(map(json.dumps, [state, view, spec])) + ");")
        turn = (state["phase"], state["round"])
        if state["current"] == view["player"] == view["current"] and turn != last:
            if spec.get("gaze"):
                client.query("return faceAndEnd(" + json.dumps(bool(spec.get("away"))) + ");")
                try:
                    held = wait_for(lambda: server.query(query), 8, lambda s:
                        any(op["kind"] == "END_TURN" for op in s.get("ops", []))
                        or s.get("current") == view["player"] and (s["phase"], s["round"]) != turn)
                    evidence["gaze"] = held
                finally:
                    client.query("mc.setScreen(null); return true;")
                if held["ops"]:
                    state = held
                    last = turn
                    continue
            else:
                client.query('return endTurn();')
            last = turn
        time.sleep(.15)
        state = server.query(query)
    raise TimeoutError("AI turn or client projection not observed")


def multiplayer(stack, run, server, first, port_number, seed, entry, conflicts):
    second = Game(stack, run, "TrialTwo", port_number, seed)
    facts = entry["observed"]
    facts["second"] = create(server, second)
    other = second.query("return projection();")["player"]
    server.query('arena(false); AutoJS.tp(server.getPlayerList().getPlayer(UUID.fromString("'
                 + other + '")), 2.5,-58,0.5); return true;')
    vote = script("scenarios/multiplayer")
    for agree in (False, True):
        first.query("return startCombat();")
        wait_for(lambda: second.query(vote + "return !!consent();"), 8, bool)
        answer = second.query(vote + "return respond(" + json.dumps(agree) + ");")
        facts["accept" if agree else "decline"] = answer
        wait_for(lambda: second.query(vote + "return !!consent();"), 8, lambda x: not x)
        if not agree and any(c.query("return projection();")["encounter"] for c in (first, second)):
            raise AssertionError("declined encounter started")
    views = [wait_for(lambda: c.query("return projection();"), 8, lambda x: x["encounter"]) for c in (first, second)]
    facts["clients"] = views
    if views[0]["encounter"] != views[1]["encounter"] or any(v["members"] != 3 for v in views):
        raise AssertionError("roster mismatch")
    current = views[0]["current"]
    if current != views[1]["current"] or current not in {v["player"] for v in views}:
        raise AssertionError("initiative mismatch")
    owner, foreign = (first, second) if views[0]["player"] == current else (second, first)
    foreign.query("return endTurn();")
    time.sleep(.5)
    if server.query("return String(runtime.state(runtime.encounterOf(player.getUUID())).current());") != current:
        raise AssertionError("foreign end turn changed initiative")
    request = owner.query(vote + 'return sendTurn(null, "END_TURN");')
    for c in (first, second):
        wait_for(lambda: c.query("return projection();"), 8, lambda v: v["current"] != current and v["encounter"])
    conflicts["operationId"] = request["operation"]
    try:
        for name, endpoint, payload, kind in (
                ("replay", owner, request, "END_TURN"),
                ("conflict", owner, request, "DODGE"),
                ("stale", foreign, dict(request, operation=str(uuid.uuid4())), "END_TURN")):
            endpoint.query(vote + "return sendTurn(" + json.dumps(payload) + "," + json.dumps(kind) + ");")
            reply = wait_for(lambda: endpoint.query(vote + "return status();"), 5,
                lambda r: r and r["id"] == payload["operation"] and r["kind"] == kind
                and (name != "replay" or r["replay"]))
            conflicts["observed"][name] = reply
            if reply["accepted"] != (name == "replay"):
                raise AssertionError("incorrect response: " + name)
        if server.query("return String(runtime.state(runtime.encounterOf(player.getUUID())).current());") != foreign.query("return projection();")["player"]:
            raise AssertionError("turn changed on retry")
        conflicts.update(status="PASS", reason="")
    except Exception as exc:
        conflicts.update(status="FAIL", reason=str(exc)[:400])
    server.query("return cleanup();")
    for c in (first, second):
        wait_for(lambda: c.query("return projection();"), 5, lambda v: not v["encounter"])
    entry.update(operationId=answer["operation"], status="PASS", reason="")


def recovery(stack, run, server, client, seed, entry, character, branches):
    server.query("arena(false); return true;")
    entry["operationId"] = client.query("return startCombat();")
    wait_for(lambda: client.query("return projection();"), 8, lambda v: v["encounter"])
    spec = server.query(script("scenarios/mobs/creeper"))
    mob = server.query("return summon(" + json.dumps(spec) + ");")
    query = "return observe(" + json.dumps(mob["id"]) + ");"
    wait_for(lambda: server.query(query), 6, lambda x: x.get("member"))
    player = client.query("return projection();")["player"]
    for _ in range(4):
        previous = server.query(query)
        if previous.get("current") != player:
            raise AssertionError("waiting for player before save")
        client.query("return endTurn();")
        armed = wait_for(lambda: server.query(query), 12, lambda x: x.get("current") == player
                         and (x["phase"], x["round"]) != (previous["phase"], previous["round"]))
        if "dndturn:creeper_fuse" in armed["sourceEffects"]:
            break
    else:
        raise AssertionError("creeper fuse was not observed before restart")
    fuse = branches["fuse"]
    fuse["observed"]["armed"] = armed
    before = server.query(script("scenarios/recovery"))
    entry["observed"]["before"] = before
    server.query('Java.loadClass("cc.sighs.dndturn.platform.server.character.CharacterContentService").reload(); return true;')
    changed = server.query(script("scenarios/recovery"))
    branches["reload"]["observed"]["changed"] = changed
    server.api.eval('AutoJS.command("save-all flush")')
    server.close()
    client.close()
    game_port = port()
    server = Game(stack, run, "server", game_port, seed)
    client = Game(stack, run, "TrialOne", game_port, seed)
    after = server.query(script("scenarios/recovery"))
    entry["observed"]["after"] = after
    character["observed"] = after["character"]
    if before["generation"] == after["generation"] or before["actor"] != after["actor"]:
        raise AssertionError("process generation or player identity mismatch")
    if before["character"] != after["character"]:
        character.update(status="FAIL", reason="character or equipment changed")
    else:
        character.update(status="PASS", reason="")
    entry["observed"]["rejoined"] = wait_for(lambda: client.query("return projection();"), 20,
        lambda v: v["encounter"] == before["encounter"] and v["screen"] == "null" and v["active"])
    wait_for(lambda: server.query(script("scenarios/recovery")), 15, lambda v: not v["recovering"])
    after = server.query(script("scenarios/recovery"))
    entry["observed"]["after"] = after
    if any(before[k] != after[k] for k in ("encounter", "round", "phase", "current")):
        raise AssertionError("active turn changed")
    binding = branches["reload"]
    binding["observed"].update(before=before, after=after)
    if (before["bound"] and before["bound"] == changed["bound"] == after["bound"]
            and before["catalog"] != changed["catalog"] and after["catalog"] != before["catalog"]):
        binding.update(status="PASS", reason="")
    else:
        binding.update(status="FAIL", reason="content binding changed across reload or restart")
    resumed = server.query(query)
    fuse["observed"]["resumed"] = resumed
    if not resumed.get("member") or armed["sourceEffects"] != resumed["sourceEffects"]:
        fuse.update(status="FAIL", reason="fuse lost or advanced across restart")
    client.query("return endTurn();")
    entry["observed"]["continued"] = wait_for(lambda: server.query(script("scenarios/recovery")), 10,
        lambda v: v["encounter"] == before["encounter"] and v["round"] > before["round"])
    entry.update(status="PASS", reason="")
    if fuse["status"] != "FAIL":
        try:
            for step in range(2):
                check = wait_for(lambda: server.query(query), 10, lambda x: not x.get("member")
                                 or x.get("current") == player and x["round"] > resumed["round"] + step)
                fuse["observed"]["step" + str(step)] = check
                if not check.get("member"):
                    break
                if step == 0:
                    wait_for(lambda: client.query("return projection();"), 5, lambda v: v["current"] == player)
                    client.query("return endTurn();")
            fired = [i for i in check["triggers"] if i["ability"] == "dndturn:creeper_explode"]
            if (check["member"] or len(fired) != 1 or fired[0]["status"] != "COMPLETED" or not fired[0]["sourceRemoved"]
                    or len([op for op in check["ops"] if op["kind"] == "END_TURN"]) != 2):
                raise AssertionError("fuse did not expire on the second turn after charging")
            fuse.update(status="PASS", operationId=fired[0]["id"], reason="")
        except Exception as exc:
            fuse.update(status="FAIL", reason=str(exc)[:220])
    server.query("return cleanup();")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--suite", default="all", choices=["all", "character", "multiplayer", "recovery"])
    parser.add_argument("--mob")
    parser.add_argument("--failed-only", action="store_true")
    parser.add_argument("--seed", type=int, default=1953)
    options = parser.parse_args()
    manifest = json.loads((ROOT / "manifest.json").read_text(encoding="utf-8"))
    mobs = json.loads((TARGET / "src/main/resources/dndturn-content/default-mobs.json").read_text(encoding="utf-8"))["mobs"]
    content = {m["id"]: dict(actions=[a["id"] for a in m["actions"]], traits=m["traits"]) for m in mobs}
    keys = set("minecraft:" + path.stem for path in (ROOT / "scenarios/mobs").glob("*.js"))
    registered = {k: dict(actions=v["actions"], traits=v["traits"]) for k, v in manifest.items()}
    if registered != content or keys != set(content) or len(content) != len(mobs):
        parser.error("missing or stale scenarios: " + str(sorted(k for k in keys | manifest.keys() | content.keys()
                    if k not in keys or registered.get(k) != content.get(k))))
    if options.mob and options.mob not in manifest:
        parser.error("unknown mob")
    selection = [options.mob] if options.mob else list(manifest) if options.suite == "all" else []
    if options.failed_only:
        index = BUILD / ("latest-" + options.suite + ".json")
        if not index.exists():
            parser.error("no previous run of this suite")
        previous = json.loads(index.read_text(encoding="utf-8"))
        failed = {r["scenario"] for r in previous if r["status"] in {"FAIL", "BLOCKED"}}
        if "runtime" in failed:
            failed.update(r["scenario"] for r in previous if r["status"] == "NOT_RUN")
        if not failed:
            print("No FAIL or BLOCKED results in previous run")
            return int(any(r["status"] != "PASS" for r in previous))
        selection = [k for k in selection if k in failed]
    run = BUILD / (time.strftime("%Y%m%d-%H%M%S") + "-" + secrets.token_hex(3))
    run.mkdir(parents=True)
    print(run, flush=True)
    rows = []

    def row(scenario, action, expected):
        item = dict(scenario=scenario, action=action, seed=options.seed, operationId=None, expected=expected,
                    observed={}, reason="no observed branch", status="NOT_RUN", logs=str(run))
        rows.append(item)
        return item

    char = row("character", "creation", "level 1 fighter, 13 HP, six starting items")
    if options.suite == "multiplayer":
        extra = row("multiplayer", "consent", "decline, accept, enforce turn owner and sync both clients")
        conflicts = row("multiplayer", "conflicts", "replay once, reject conflicting payload and stale turn")
        for branch in ("area_pvp", "opportunity", "creaking", "summons_boss", "merge_reconnect"):
            row("multiplayer", branch, "branch-specific observation")
    if options.suite == "recovery":
        extra = row("recovery", "resume", "same active encounter in a new server process and next round")
        restored = row("recovery", "character", "same character and inventory after restart")
        branches = {}
        for branch in ("fuse", "channel", "projectile", "duration", "recharge", "legendary", "summons", "reload"):
            branches[branch] = row("recovery", branch, "branch-specific observation")
    checks, strikes, variants = {}, {}, {}
    definitions = {m["id"]: m for m in mobs}
    for key in selection:
        checks[key] = row(key, "combat", "native membership, initiative, budget, action, damage and projection")
        for action in definitions[key]["actions"]:
            strikes[key, action["id"]] = row(key, action["id"], "action-specific world and damage evidence")
        for trait in manifest[key]["traits"]:
            variants[key, trait] = row(key, trait, "trait-specific observation")
        for variant in manifest[key]["checks"]:
            variants[key, variant] = row(key, variant, "independent " + variant + " observation")
    try:
        with ExitStack() as stack:
            game_port = port()
            server = Game(stack, run, "server", game_port, options.seed)
            client = Game(stack, run, "TrialOne", game_port, options.seed)
            created = create(server, client)
            char.update(observed=created, operationId=created["operation"], status="PASS", reason="")
            if options.suite in ("multiplayer", "recovery"):
                try:
                    if options.suite == "multiplayer":
                        multiplayer(stack, run, server, client, game_port, options.seed, extra, conflicts)
                    else:
                        recovery(stack, run, server, client, options.seed, extra, restored, branches)
                except Exception as exc:
                    extra.update(status="FAIL", reason=str(exc)[:500])
                print(extra["action"], extra["status"], extra["reason"], flush=True)
            for key, entry in checks.items():
                try:
                    # Separate deterministic substream for failed condition saves.
                    scenario_seed = options.seed + 21 if key in ("minecraft:husk", "minecraft:elder_guardian") else options.seed
                    entry["seed"] = scenario_seed
                    operation = battle(server, client, key, scenario_seed, entry["observed"])
                    entry.update(operationId=operation, status="PASS", reason="")
                    if (key, "proximity_fuse") in variants:
                        variants[key, "proximity_fuse"].update(status="PASS", reason="", operationId=operation,
                            observed=entry["observed"]["server"]["triggers"])
                    if (key, "ammunition") in variants:
                        ammo = [entry["observed"][stage]["ammo"] for stage in ("admission", "server")]
                        variants[key, "ammunition"].update(status="PASS" if ammo == [5, 5] else "FAIL",
                            reason="" if ammo == [5, 5] else "arrow stack changed", operationId=operation, observed=ammo)
                    for action in definitions[key]["actions"]:
                        strikes[key, action["id"]]["seed"] = scenario_seed
                        if "curse" in entry["observed"] and action["id"] == "curse":
                            curse = entry["observed"]["curse"]
                            fatigue = entry["observed"]["server"]["fatigue"]
                            if curse["save"] and not curse["save"]["success"]:
                                ok = curse["status"] == "COMPLETED" and fatigue and fatigue[0] == 2 and fatigue[1] > 0
                                strikes[key, "curse"].update(operationId=curse["id"], observed=[curse, fatigue],
                                    status="PASS" if ok else "FAIL", reason="" if ok else "fatigue III missing")
                            continue
                        if entry["observed"].get("summon") == action["id"]:
                            strikes[key, action["id"]].update(observed=entry["observed"]["server"]["summons"],
                                    operationId=operation, status="PASS", reason="")
                            continue
                        impact = entry["observed"].get("impact")
                        if impact and impact["hit"] and action["id"] in ("arrow", "crossbow"):
                            if action.get("condition") and (not impact["save"] or impact["save"]["success"]):
                                continue
                            branch = strikes[key, action["id"]]
                            branch.update(operationId=impact["id"], observed=dict(
                                impact=impact, intervals=entry["observed"].get("intervals", {})))
                            try:
                                client.query(script("shared/assertions") + "return verifyStrike("
                                             + json.dumps(impact) + "," + json.dumps(action) + ");")
                                branch.update(status="PASS", reason="")
                            except Exception as error:
                                branch.update(status="FAIL", reason=str(error)[:400])
                            continue
                        if action.get("combo"):
                            attacks = [op for op in entry["observed"]["server"]["ops"]
                                       if op["kind"] == "DAMAGE"]
                            if attacks and attacks[0]["reason"].split()[0] == action["id"]:
                                branch = strikes[key, action["id"]]
                                branch.update(observed=attacks, operationId=attacks[0]["parent"])
                                try:
                                    if len(attacks) != len(action["combo"]) or not all(
                                            1 <= hit["die"] <= 20 and hit["parent"] == attacks[0]["parent"]
                                            for hit in attacks):
                                        raise AssertionError("wrong attack count, dice or parent")
                                    for name, hit in zip(action["combo"], attacks):
                                        if hit["reason"].split()[0] != name:
                                            raise AssertionError("wrong combo order")
                                        component = next(a for a in definitions[key]["actions"] if a["id"] == name)
                                        if hit["hit"]:
                                            client.query(script("shared/assertions") + "return verifyStrike("
                                                         + json.dumps(hit) + "," + json.dumps(component) + ");")
                                    branch.update(status="PASS", reason="")
                                except Exception as error:
                                    branch.update(status="FAIL", reason=str(error)[:400])
                            continue
                        # A miss or fallback melee never proves a species-specific damage profile.
                        if (action["kind"] not in ("ATTACK", "CHANNEL") or
                                action.get("condition") and key not in ("minecraft:husk", "minecraft:cave_spider") or
                                action.get("combo") or action["kind"] == "ATTACK" and action["range"] > 0):
                            continue
                        hits = [op for op in entry["observed"]["server"]["ops"] if op["kind"] == "DAMAGE"
                                and op["reason"].split()[0] == action["id"] and op["hit"]]
                        if not hits:
                            continue
                        if key == "minecraft:husk":
                            if not hits[0]["save"] or hits[0]["save"]["success"]:
                                continue
                            if not entry["observed"]["server"]["hunger"]:
                                raise AssertionError("failed save without hunger")
                        branch = strikes[key, action["id"]]
                        branch.update(observed=hits, operationId=hits[0]["id"])
                        try:
                            for hit in hits:
                                client.query(script("shared/assertions") + "return verifyStrike("
                                             + json.dumps(hit) + "," + json.dumps(action) + ");")
                            branch.update(status="PASS", reason="")
                        except Exception as error:
                            branch.update(status="FAIL", reason=str(error)[:400])
                except Exception as exc:
                    entry.update(status="FAIL", reason=str(exc)[:450])
                finally:
                    try:
                        server.query("return cleanup();")
                        wait_for(lambda: client.query("return projection();"), 5, lambda x: not x["encounter"])
                    except Exception as exc:
                        entry.update(status="FAIL", reason=entry["reason"][:170] + " cleanup: " + str(exc)[:300])
                        raise
                print(key, entry["status"], entry["reason"][:140], flush=True)
                save(run, rows)
                for variant in ("gaze_exclusion", "silence", "occlusion", "venom_stabilization", "weapon", "swimming_approach"):
                    branch = (strikes if variant == "weapon" else variants).get((key, variant))
                    if not branch:
                        continue
                    try:
                        result = battle(server, client, key, options.seed, branch["observed"], variant)
                        branch.update(operationId=result, status="PASS", reason="")
                        if variant in ("gaze_exclusion", "silence") and entry["status"] == "PASS":
                            trait = "木头人" if variant == "gaze_exclusion" else "循声辩位"
                            if variant == "gaze_exclusion" or strikes[key, "slam"]["status"] == "PASS":
                                variants[key, trait].update(status="PASS", reason="", operationId=result,
                                    observed=dict(active=entry["observed"]["server"], excluded=branch["observed"]["server"]))
                        if variant == "weapon" and strikes[key, "crossbow"]["status"] == "PASS":
                            variants[key, "equipment_selection"].update(operationId=result, status="PASS", reason="",
                                observed=[result, strikes[key, "crossbow"]["operationId"]])
                    except Exception as exc:
                        branch.update(status="FAIL", reason=str(exc)[:450])
                    finally:
                        server.query("return cleanup();")
                        wait_for(lambda: client.query("return projection();"), 5, lambda x: not x["encounter"])
                    save(run, rows)
    except Exception as exc:
        row("runtime", options.suite, "process and cleanup").update(status="BLOCKED", reason=str(exc)[:600])
    save(run, rows)
    for index in ("latest.json", "latest-" + options.suite + ".json"):
        (BUILD / index).write_text(json.dumps(rows, ensure_ascii=False), encoding="utf-8")
    return int(any(r["status"] != "PASS" for r in rows))


if __name__ == "__main__":
    sys.exit(main())
