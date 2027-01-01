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
    wait_for(lambda: client.query('return String(mc.screen).includes("CharacterCreationScreen")'
                                  ' && !!mc.screen.getLinkedDocument().getElementById("race-human");'), 20, bool)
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


def verify_special(client, evidence, action, branch):
    state = evidence["server"]
    hits = [op for op in state["ops"] if op["kind"] == "DAMAGE" and op["reason"].split()[0] == action["id"]]
    if not hits or not hits[0]["hit"]:
        return
    if len(hits) != 1 or hits[0]["status"] != "COMPLETED":
        raise AssertionError("duplicate or incomplete damage")
    client.query(script("shared/assertions") + "return verifyStrike(" + json.dumps(hits[0]) + "," + json.dumps(action) + ");")
    if action.get("condition") == "levitating" and not state["levitation"]:
        raise AssertionError("levitation not applied")
    branch.update(status="PASS", reason="", operationId=hits[0]["id"],
                  observed=dict(hit=hits[0], shot=evidence.get("shot"), levitation=state["levitation"], ops=state["ops"]))


def verify_launch(launches, state, view, spec, evidence, variant, initial):
    blue = variant == "blue_wither_head"
    if len(launches) != 1 or state["action"] or len(state["shots"]) != 1:
        raise AssertionError("one paid projectile launch required")
    if blue and (state["mobHp"] >= evidence["mob"]["hp"] or state["blue"] != 0):
        raise AssertionError("blue charge not consumed exactly once")
    shot = next(item for item in state["shots"] if item["step"] == launches[0]["id"])
    if (shot["step"] != launches[0]["id"] or shot["domain"] != initial["encounter"]
            or shot["type"] != spec["projectile"] or shot["quarantined"]
            or not any(op["kind"] == "PLAN" and op["status"] == "COMPLETED"
                       and op["id"] == launches[0]["parent"] for op in state["ops"])):
        raise AssertionError("shot identity, domain or plan mismatch")
    impacts = [op for op in state["ops"] if op["kind"] == "ENVIRONMENT" and op["source"] == shot["entity"]]
    if impacts and abs(view["health"] - state["hp"]) < .01:
        children = [op for op in state["ops"] if op["kind"] == "DAMAGE"]
        if (len(impacts) != 1 or impacts[0]["parent"] != shot["step"] or impacts[0]["status"] != "COMPLETED"
                or not children or any(op["parent"] != impacts[0]["id"] or op["status"] != "COMPLETED"
                                      or op["hit"] is None or not op["hit"] and op["damage"] != 0 for op in children)
                or sum(op["damage"] for op in children) != impacts[0]["damage"]
                or abs(evidence["admission"]["hp"] - state["hp"] - impacts[0]["damage"]) > .01
                or view["encounter"] != state["encounter"] or view["members"] < 3):
            raise AssertionError("projectile contact, damage or projection mismatch")
        evidence["shot"] = shot
        return impacts[0]["id"]


def battle(server, client, key, setup, seed, evidence, variant=None):
    projectile = None
    spec = dict(setup, id=key)
    if variant == "blue_wither_head":
        spec.update(shot=variant, distance=6)
    if variant == "jump":
        spec["distance"] = 1.1 if key == "minecraft:breeze" else 5
    if variant == "split":
        spec.update(split=True, distance=1.8)
    if variant == "water_charge":
        spec.update(distance=4.5)
    if variant == "spear":
        spec.update(distance=2.2, spear=True)
    if variant == "water_contact":
        spec.update(water=True, distance=3)
    if variant == "deflection":
        spec["distance"] = 5.5
    if variant == "trident":
        spec.update(trident=True, distance=2.7, shot=variant, projectile="minecraft:trident")
    if variant == "tail":
        spec.update(tail=True, distance=5)
    if variant == "fang_line":
        spec.pop("summon")
        spec["distance"] = .9
    if variant == "drink":
        spec["drink"] = True
    if variant == "teleport":
        spec["distance"] = 10
    if variant in ("sonic_boom", "fireball_volley", "acid_breath"):
        spec["distance"] = 11.8 if variant == "acid_breath" else 3.5
    if variant == "breath_approach":
        spec["distance"] = 13
    if variant == "swimming_approach":
        spec["distance"] = 7.5
    if variant == "venom_stabilization":
        spec["dose"] = True
    if variant == "weapon":
        spec["bow"] = False
        spec["distance"] = .95
    if variant == "gaze_exclusion":
        spec["away"] = True
    if variant in ("silence", "sniff"):
        spec["sound"] = False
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
    if variant == "deflection":
        server.query('AutoJS.command("item replace entity TrialOne weapon.mainhand with minecraft:bow");'
                     'AutoJS.command("give TrialOne minecraft:arrow 1");return true;')
    if variant == "split":
        evidence["attacker"] = server.query('var victim=level.getEntity(UUID.fromString(' + json.dumps(mob["id"]) + '));'
            'var attacker=AutoJS.summon("minecraft:vindicator",4,-58,.5);'
            'attacker.setTarget(victim);return String(attacker.getUUID());')
    if variant == "blue_wither_head":
        evidence["explosive"] = server.query('var tnt = AutoJS.summon("minecraft:tnt",6.5,-52.3,0.5);'
            'tnt.setNoGravity(true);tnt.setFuse(2);return String(tnt.getUUID());')
    if key == "minecraft:breeze" and variant is None:
        server.query('AutoJS.command("setblock 0 -58 1 minecraft:lever[face=floor,powered=false]");return true;')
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
        if variant == "deflection" and turns:
            impacts = [op for op in state["ops"] if op["reason"].startswith("fireball impact")]
            if impacts:
                redirects = [op for op in state["ops"] if op["reason"] == "fireball deflected by arrow"]
                launches = [op for op in state["ops"] if op["kind"] == "ATTACK" and op["reason"].startswith("action=fireball")]
                damage = [op for op in state["ops"] if op["parent"] == impacts[0]["id"] and op["kind"] == "DAMAGE"]
                if (len(redirects) != 1 or len(impacts) != 1 or len(launches) != 1 or not damage
                        or impacts[0]["source"] != redirects[0]["target"] or impacts[0]["parent"] != launches[0]["id"]
                        or any(op["target"] != mob["id"] or op["source"] != view["player"]
                               or op["status"] != "COMPLETED" for op in damage)
                        or state["hp"] != evidence["admission"]["hp"] or state["mobHp"] >= mob["hp"]):
                    raise AssertionError("fireball launch, deflection or returned damage mismatch")
                return impacts[0]["id"]
        elif turns and variant in ("gaze_exclusion", "silence"):
            if (any(op["kind"] in ("ATTACK", "DAMAGE") for op in state["ops"]) or not state["action"]
                    or state["hp"] != evidence["admission"]["hp"]
                    or variant == "gaze_exclusion" and state["facing"] >= .5):
                raise AssertionError("unexpected action with no qualifying perception")
            return turns[0]["id"]
        if variant == "deflection" and turns:
            turn = state["phase"], state["round"]
            if state["current"] == view["player"] == view["current"] and turn != last:
                if "bow" not in evidence:
                    if len(state["shots"]) != 1 or state["action"]:
                        raise AssertionError("expected one paid fireball before the defender's turn")
                    evidence["beforeReturn"] = state
                    evidence["bow"] = server.query("return fireBow(" + json.dumps(mob["id"]) + ");")
                    state = wait_for(lambda: server.query(query), 5,
                                     lambda s: any(op["reason"] == "bow released" for op in s["ops"]))
                client.query("return endTurn();")
                last = turn
            time.sleep(.08)
            state = server.query(query)
            continue
        if variant == "water_charge" and turns:
            hits = [op for op in state["ops"] if op["kind"] == "ATTACK" and op["hit"] and op["damage"] > 0]
            if (state["action"] or len(hits) != 1 or hits[0]["status"] != "COMPLETED"
                    or state["movement"] >= spec["budget"] or evidence["admission"]["distance"] < 4
                    or not any(op["kind"] == "MOVE" and op["status"] == "COMPLETED"
                               for op in state["ops"][:state["ops"].index(hits[0])])):
                raise AssertionError("water charge did not reach contact and land a paid attack")
            return hits[0]["id"]
        if variant == "spear" and turns:
            hits = [op for op in state["ops"] if op["kind"] == "ATTACK" and op["hit"] and op["damage"] > 0]
            if (state["action"] or len(hits) != 1 or hits[0]["status"] != "COMPLETED"
                    or state["movement"] != spec["budget"] or evidence["admission"]["distance"] < 2
                    or any(op["kind"] == "MOVE" for op in state["ops"])):
                raise AssertionError("native spear reach, attack cost or damage mismatch")
            return hits[0]["id"]
        if variant == "water_contact" and turns:
            cold = [op for op in state["ops"] if op["kind"] == "DAMAGE" and op["reason"].startswith("water_cold ")]
            if (len(cold) != 1 or cold[0]["status"] != "COMPLETED" or cold[0]["target"] != mob["id"]
                    or cold[0]["segments"][0]["type"] != "cold" or cold[0]["damage"] != 3
                    or state["mobHp"] != mob["hp"] - 3):
                raise AssertionError("expected one three-point cold hit during water contact")
            return cold[0]["id"]
        if variant == "split":
            attacker = server.query("return observe(" + json.dumps(evidence["attacker"]) + ");")
            evidence["attack"] = attacker
            hits = [op for op in attacker.get("ops", []) if op["kind"] == "DAMAGE" and op["hit"]]
            if hits and not state["member"]:
                children = server.query('var nearby=AutoJS.entitiesNear(0,-58,0,16), kids=[];'
                    'for (var i=0;i<nearby.length;i++){var m=nearby[i];if(String(AutoJS.id(m.getType()))==='
                    + json.dumps(key) + ')kids.push({id:String(m.getUUID()),size:m.getSize(),hp:m.getHealth(),'
                    'encounter:String(runtime.encounterOf(m.getUUID()))});} return kids;')
                evidence["children"] = children
                if (len(hits) != 1 or hits[0]["segments"][0]["type"] != "slashing" or hits[0]["damage"] != 0
                        or hits[0]["status"] != "COMPLETED" or len(children) != 2
                        or any(k["size"] != 2 or k["hp"] != mob["hp"] // 2 or k["id"] not in hits[0]["reason"]
                               or k["encounter"] != initial["encounter"] for k in children)):
                    raise AssertionError("split trigger, child identity, HP or membership mismatch")
                return hits[0]["id"]
        elif variant == "sniff":
            paid = [op for op in state["ops"] if op["kind"] == "USE_ITEM" and op["reason"] == "action=sniff"]
            if paid and "scent" not in evidence:
                if len(paid) != 1 or state["action"] or state["sourceEffects"].get("dndturn:scent") != 2:
                    raise AssertionError("unpaid or repeated sniff")
                evidence["scent"] = state
            strikes = [op for op in state["ops"] if op["kind"] == "DAMAGE" and op["reason"].startswith("slam ")]
            if strikes:
                if ("scent" not in evidence or state["round"] != evidence["scent"]["round"] + 1
                        or len(strikes) != 2 or paid[0]["status"] != "COMPLETED"):
                    raise AssertionError("incorrect scent timing or slam count")
                return paid[0]["id"]
        elif spec.get("fuse"):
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
        elif variant == "drink" and turns:
            drinks = [op for op in state["ops"] if op["kind"] == "ATTACK" and op["reason"] == "action=drink applied=true"]
            if len(drinks) != 1 or state["action"] or state["mobHp"] <= mob["hp"] or drinks[0]["status"] != "COMPLETED":
                raise AssertionError("no paid healing or native health increase")
            return drinks[0]["id"]
        elif variant == "teleport" and turns and key == "minecraft:enderman":
            teleports = [op for op in state["ops"] if op["kind"] == "USE_ITEM" and op["reason"] == "action=teleport applied=true"]
            if (len(teleports) != 1 or state["bonus"] or state["action"] or state["movement"] != spec["budget"]
                    or state["distance"] >= 3 or not any(op["reason"].startswith("slam ") for op in state["ops"])):
                raise AssertionError("teleport did not preserve walking budget and allow one main attack")
            return teleports[0]["id"]
        elif variant == "jump" and turns:
            jumps = [op for op in state["ops"] if op["kind"] == "USE_ITEM" and op["reason"] == "action=jump applied=true"]
            progress = state["distance"] - evidence["admission"]["distance"]
            if (len(jumps) != 1 or jumps[0]["status"] != "COMPLETED" or state["movement"] != spec["budget"]
                    or not state["bonus"] or abs(progress) > 4.05 or (progress if spec.get("shot") else -progress) < 1):
                raise AssertionError("jump range, direction or independent charge mismatch")
            return jumps[0]["id"]
        elif turns and spec.get("mount"):
            moves = [op for op in state["ops"] if op["kind"] == "MOVE" and op["status"] == "COMPLETED"]
            if (not state["action"] or any(op["kind"] in ("ATTACK", "DAMAGE") for op in state["ops"])
                    or state["hp"] != evidence["admission"]["hp"] or not moves or state["movement"] >= spec["budget"]
                    or not any(op["kind"] == "PLAN" and op["id"] == moves[0]["parent"] and op["status"] == "COMPLETED"
                               for op in state["ops"])):
                raise AssertionError("mount needs paid movement and no independent attack")
            return moves[0]["id"]
        elif key == "minecraft:shulker" and turns and not state["shots"]:
            opened = [op for op in state["ops"] if op["kind"] == "ATTACK" and op["reason"] == "action=open applied=true"]
            if len(opened) != 1 or opened[0]["status"] != "COMPLETED":
                raise AssertionError("closed shulker did not open")
            if variant == "close":
                if "open" not in evidence:
                    server.query('var shell = level.getEntity(UUID.fromString("' + mob["id"] + '"));'
                                 'shell.setHealth(shell.getMaxHealth() * .4);'
                                 'AutoJS.command("item replace entity TrialOne weapon.mainhand with minecraft:bow");return true;')
                closed = [op for op in state["ops"] if op["kind"] == "ATTACK" and op["reason"] == "action=close applied=true"]
                if closed:
                    if len(closed) != 1 or closed[0]["status"] != "COMPLETED" or state["action"]:
                        raise AssertionError("unpaid or duplicate closure")
                    return closed[0]["id"]
            evidence["open"] = opened[0]
            if variant == "teleport":
                moved = [op for op in state["ops"] if op["kind"] == "ATTACK" and op["reason"] == "action=teleport applied=true"]
                if moved:
                    if len(moved) != 1 or moved[0]["status"] != "COMPLETED" or state["distance"] >= 6 or state["action"]:
                        raise AssertionError("shulker teleport failed")
                    return moved[0]["id"]
        elif key == "minecraft:illusioner" and turns and not state["shots"]:
            for name, effect in (("mirror", "invisible"), ("blind", "blind")):
                matches = [op for op in state["ops"] if op["kind"] == "ATTACK" and op["reason"] == "action=" + name + " applied=true"]
                if len(matches) == 1 and matches[0]["status"] == "COMPLETED" and state[effect]:
                    evidence[name] = matches[0]
        elif turns and spec.get("shot") and (not spec.get("melee") or variant == spec["shot"]):
            launches = [op for op in state["ops"] if op["kind"] == "ATTACK" and
                        op["reason"] == "action=" + spec["shot"] + " launched=1" and op["status"] == "COMPLETED"]
            result = verify_launch(launches, state, view, spec, evidence, variant, initial)
            if result:
                if key == "minecraft:breeze":
                    evidence["lever"] = server.query('return String(level.getBlockState(new (Java.loadClass("net.minecraft.core.BlockPos"))(0,-58,1)));')
                    if "powered=true" not in evidence["lever"]:
                        raise AssertionError("wind charge did not activate the nearby lever")
                return result
        elif spec.get("bow") and turns:
            if not projectile and (any(op["kind"] == "ATTACK" and op["reason"].startswith("arrow ")
                                       for op in state["ops"]) or len(turns) > 1 and key != "minecraft:illusioner"):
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
                if key == "minecraft:ender_dragon":
                    effects = state["effects"]
                    if (effects.get("dndturn:frightened") == 11) == (effects.get("dndturn:presence_immunity") == 14400):
                        raise AssertionError("expected fear or one tactical day of immunity after presence")
                if variant == "breath_approach":
                    hits = [op for op in state["ops"] if op["kind"] == "DAMAGE"
                            and op["reason"].startswith("acid_breath ")]
                    if (len(hits) != 1 or not hits[0]["save"] or hits[0]["save"]["dc"] != 18
                            or not any(op["kind"] == "MOVE" and op["status"] == "COMPLETED"
                                       for op in state["ops"][:state["ops"].index(hits[0])])
                            or state["movement"] >= spec["budget"]):
                        raise AssertionError("expected a paid approach before one DC18 breath")
                    after = state["ops"][state["ops"].index(hits[0]) + 1:]
                    if (not any(op["kind"] == "MOVE" and op["status"] == "COMPLETED" for op in after)
                            or state["position"][1] <= -57 or abs(state["position"][2] - .5) < 1):
                        raise AssertionError("expected a paid climb and bank after breathing")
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


def multiplayer(stack, run, server, first, port_number, seed, entry, conflicts, merge, resumed):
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
    try:
        merge_by_movement(server, first, second, other, vote, merge)
    except Exception as error:
        merge.update(status="FAIL", reason=str(error)[:1200])
        return
    try:
        resume_merged(stack, run, server, first, second, seed, vote, merge, resumed)
    except Exception as error:
        resumed.update(status="FAIL", reason=str(error)[:700])


def resume_merged(stack, run, server, first, second, seed, vote, merge, entry):
    facts = entry["observed"]
    before = merge["observed"]["merged"][0]
    facts["source"] = before
    facts["generation"] = server.query("return String(runtime.generation());")
    server.api.eval('AutoJS.command("save-all flush")')
    server.close()
    first.close()
    second.close()
    game_port = port()
    server = Game(stack, run, "server", game_port, seed)
    first = Game(stack, run, "TrialOne", game_port, seed)
    facts["waiting"] = wait_for(lambda: server.query(script("scenarios/recovery")), 10,
        lambda v: v["encounter"] == before["encounter"] and v["recovering"])
    if facts["waiting"]["generation"] == facts["generation"] or facts["waiting"]["round"] != before["round"]:
        raise AssertionError("invalid generation or advance before second player rejoined")
    second = Game(stack, run, "TrialTwo", game_port, seed)
    facts["restored"] = wait_for(lambda: server.query(script("scenarios/recovery")), 15,
        lambda v: v["encounter"] == before["encounter"] and not v["recovering"])
    clients = (first, second)
    views = facts["clients"] = [wait_for(lambda: c.query(vote + "return roster();"), 15,
        lambda v: v["encounter"] == before["encounter"] and v["screen"] == "null" and v["members"] == 3)
        for c in clients]
    if any(v[k] != before[k] for v in views for k in ("order", "round", "current", "phase")):
        raise AssertionError("merged initiative, resource or turn drift at login")
    owner = next(c for c, v in zip(clients, views) if v["player"] == before["current"])
    request = owner.query(vote + 'return sendTurn(null, "END_TURN");')
    entry["operationId"] = request["operation"]
    continued = facts["continued"] = [wait_for(lambda: c.query(vote + "return roster();"), 10,
        lambda v: v["encounter"] == before["encounter"] and v["current"] == before["order"][1]["id"])
        for c in clients]
    if continued[0]["order"] != continued[1]["order"]:
        raise AssertionError("client resources diverged after restored turn")
    entry.update(status="PASS", reason="")


def merge_by_movement(server, first, second, other, vote, entry):
    facts = entry["observed"]
    server.query('arena(false); AutoJS.command("tp TrialTwo 72.5 -58 0.5"); return true;')
    clients = (first, second)
    read = vote + "return roster();"
    wait_for(lambda: second.query(read), 8, lambda v: abs(v["x"] - 72.5) < .1)
    server.query('AutoJS.command("fill 60 -59 -12 84 -59 12 minecraft:stone");'
                 'AutoJS.command("tp TrialTwo 72.5 -58 0.5");'
                 'var near=AutoJS.entitiesNear(72,-58,0,40);'
                 'for(var i=0;i<near.length;i++) if(near[i] instanceof Java.loadClass("net.minecraft.world.entity.Mob")) near[i].discard();return true;')
    wait_for(lambda: second.query("return mc.player.getY();"), 8, lambda y: abs(y + 58) < .01)
    before = facts["independent"] = []
    for c in clients:
        c.query("return startCombat();")
        before.append(wait_for(lambda: c.query(read), 10, lambda v: v["encounter"] and v["current"] == v["player"]))
    ids = {v["encounter"] for v in before}
    if len(ids) != 2 or any(v["members"] != 2 for v in before):
        raise AssertionError("two independent fields required")
    index = next((i for i in (1, 0) if clients[i].query("return mc.isWindowActive();")), None)
    if index is None:
        raise RuntimeError("tactical movement requires a focused game window")
    mover, origin = clients[index], before[index]
    entry["operationId"] = mover.query(vote + "return march(" + str(68 if index else 4) + ");")
    try:
        paid = facts["moved"] = wait_for(lambda: mover.query(read), 10,
            lambda v: abs(v["x"] - origin["x"]) > 2.5 and not v["moving"]
                      and v["order"][0]["movement"] < origin["order"][0]["movement"])
    finally:
        facts["last"] = mover.query(read)
        facts["orders"] = server.query('player = server.getPlayerList().getPlayer(UUID.fromString("'
                                       + origin["player"] + '"));return observe("' + origin["player"] + '").ops;')
    if not any(op["kind"] == "PLAN" and op["status"] == "COMPLETED" and op["id"] == entry["operationId"]
               for op in facts["orders"]):
        raise AssertionError("movement plan receipt missing")
    if paid["encounter"] != origin["encounter"]:
        raise AssertionError("field changed before a boundary")
    for c in clients:
        v = c.query(read)
        if v["members"] == 2 and v["current"] == v["player"]:
            c.query("return endTurn();")
    after = facts["merged"] = [wait_for(lambda: c.query(read), 20,
        lambda v: v["members"] == 3 and v["current"] in {b["player"] for b in before}) for c in clients]
    if (after[0]["encounter"] not in ids or any(after[0][k] != after[1][k]
            for k in ("encounter", "round", "current", "order"))):
        raise AssertionError("clients disagree about the merged field")
    roster = after[0]["order"]
    if roster[-1]["kind"] != "ENVIRONMENT" or any(m["kind"] != "ENTITY" for m in roster[:-1]):
        raise AssertionError("environment must be unique and last")
    if roster[0]["initiative"] < roster[1]["initiative"]:
        raise AssertionError("invalid merged initiative order")
    for b in before:
        member = next(m for m in roster if m["id"] == b["player"])
        if member["initiative"] != b["order"][0]["initiative"] or not 0 <= member["movement"] <= b["order"][0]["movement"]:
            raise AssertionError("resource or initiative changed during merge")
    if after[0]["round"] <= before[0]["round"] or any(not roster[0][k] for k in ("action", "bonus", "reaction")):
        raise AssertionError("missing next-round resources or duplicate turn")
    entry.update(status="PASS", reason="")


def recovery(stack, run, server, client, seed, entry, character, branches, creeper):
    server.query("arena(false); return true;")
    entry["operationId"] = client.query("return startCombat();")
    wait_for(lambda: client.query("return projection();"), 8, lambda v: v["encounter"])
    spec = dict(creeper, id="minecraft:creeper")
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
    server.query('runtime.actorStates().catalog().reload(); return true;')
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
    wait_for(lambda: client.query("return projection();"), 8, lambda v: not v["encounter"])
    branch = branches["channel"]
    try:
        server, client = recover_channel(stack, run, server, client, seed, branch)
    except Exception as error:
        branch.update(status="FAIL", reason=str(error)[:500])
        return
    branch = branches["flight"]
    try:
        recover_flight(stack, run, server, client, seed, branch)
    except Exception as error:
        branch.update(status="FAIL", reason=str(error)[:500])


def recover_channel(stack, run, server, client, seed, entry):
    facts = entry["observed"]
    server.query("arena(true); return true;")
    client.query("return startCombat();")
    first = wait_for(lambda: client.query("return projection();"), 8, lambda v: v["encounter"])
    guardian = server.query('return summon({id:"minecraft:guardian",distance:3,water:true});')
    query = "return observe(" + json.dumps(guardian["id"]) + ");"
    state = wait_for(lambda: server.query(query), 8, lambda v: v.get("member"))
    for _ in range(3):
        if state["current"] != first["player"]:
            raise AssertionError("guardian fixture did not reach a player boundary")
        client.query("return endTurn();")
        prior = state["phase"], state["round"]
        state = wait_for(lambda: server.query(query), 12, lambda v: v.get("current") == first["player"]
                         and (v["phase"], v["round"]) != prior)
        if "dndturn:channel" in state["sourceEffects"]:
            break
    facts["before"] = state
    channels = [op for op in state["ops"] if op["kind"] == "ATTACK" and op["reason"] == "channel=laser"]
    if len(channels) != 1 or state["action"] or state["sourceEffects"].get("dndturn:channel") != 2:
        raise AssertionError("expected exactly one paid laser before shutdown")
    entry["operationId"] = channels[0]["id"]
    facts["generation"] = server.query("return String(runtime.generation());")
    server.api.eval('AutoJS.command("save-all flush")')
    server.close()
    client.close()
    game_port = port()
    server = Game(stack, run, "server", game_port, seed)
    client = Game(stack, run, "TrialOne", game_port, seed)
    facts["restored"] = wait_for(lambda: server.query(script("scenarios/recovery")), 18,
        lambda v: v["encounter"] == first["encounter"] and not v["recovering"])
    wait_for(lambda: client.query("return projection();"), 12, lambda v: v["encounter"] == first["encounter"]
             and v["current"] == first["player"] and v["screen"] == "null")
    resumed = facts["resumed"] = server.query(query)
    if (facts["generation"] == facts["restored"]["generation"] or not resumed["member"]
            or any(resumed[k] != state[k] for k in ("round", "phase", "current", "action", "sourceEffects", "hp"))
            or any(op["reason"].startswith("laser ") for op in resumed["ops"])):
        raise AssertionError("paid channel changed or fired at login")
    client.query("return endTurn();")
    result = facts["after"] = wait_for(lambda: server.query(query), 12, lambda v:
        v.get("current") == first["player"] and v["round"] == state["round"] + 1)
    hits = [op for op in result["ops"] if op["kind"] == "DAMAGE" and op["reason"].startswith("laser ")]
    if (len(hits) != 1 or hits[0]["status"] != "COMPLETED" or hits[0]["damage"] <= 0
            or abs(resumed["hp"] - result["hp"] - hits[0]["damage"]) > .01
            or not any(t["id"] == hits[0]["parent"] and t["status"] == "COMPLETED" for t in result["triggers"])):
        raise AssertionError("restored laser did not settle exactly once on its original boundary")
    entry.update(status="PASS", reason="")
    server.query("return cleanup();")
    wait_for(lambda: client.query("return projection();"), 8, lambda v: not v["encounter"])
    return server, client


def recover_flight(stack, run, server, client, seed, entry):
    facts = entry["observed"]
    server.query(f"arena(true); {RANDOM}.seed(runtime,null,{seed});return true;")
    client.query("return startCombat();")
    first = wait_for(lambda: client.query("return projection();"), 8, lambda v: v["encounter"])
    for actor in ("evoker", "wither"):
        source = server.query(f"{RANDOM}.seed(runtime,runtime.encounterOf(player.getUUID()),{seed});"
            + 'var m=AutoJS.summon("minecraft:' + actor + '",'
            + ('.5,-58,-3' if actor == "evoker" else '5,-58,.5') + ');'
            'm.setPersistenceRequired();m.setTarget(player);return String(m.getUUID());')
        facts[actor] = source
        wait_for(lambda: server.query("return observe(" + json.dumps(source) + ");"), 8, lambda v: v.get("member"))
    query = ('var boss=observe(' + json.dumps(facts["wither"]) + '), caster=observe(' + json.dumps(facts["evoker"]) + ');'
             'var live=[], owners=[];for(var i=0;i<boss.shots.length;i++){var s=boss.shots[i];'
             'var p=level.getEntity(UUID.fromString(s.entity));if(p && p.isAlive())live.push(s.entity);}'
             'for(var j=0;j<caster.summons.length;j++){var vex=level.getEntity(UUID.fromString(caster.summons[j]));'
             'owners.push(vex.getOwner()?String(vex.getOwner().getUUID()):null);}'
             'return {boss:boss,caster:caster,live:live,owners:owners,charge:Number(runtime.actorStates().state('
             'UUID.fromString(' + json.dumps(facts["evoker"]) + ')).persistent().resources().get("dndturn:recharge/summon_vex"))};')
    before = server.query(query)
    for _ in range(3):
        phase = before["boss"]["phase"], before["boss"]["round"]
        client.query("return endTurn();")
        before = facts["before"] = wait_for(lambda: server.query(query), 18, lambda x:
            x["boss"]["current"] == first["player"] and (x["boss"]["phase"], x["boss"]["round"]) != phase)
        if before["boss"]["round"] > 0:
            break
        wait_for(lambda: client.query("return projection();"), 5, lambda v: v["current"] == first["player"])
    boss, caster = before["boss"], before["caster"]
    if (len(boss["shots"]) != 1 or before["live"] != [boss["shots"][0]["entity"]] or boss["action"]
            or caster["action"] or len(set(caster["summons"])) != 4 or before["charge"] != 1
            or before["owners"] != [facts["evoker"]] * 4):
        raise AssertionError("expected a paid in-flight skull and four bound Vexes at a player boundary")
    shot = boss["shots"][0]
    entry["operationId"] = shot["step"]
    facts["generation"] = server.query("return String(runtime.generation());")
    server.api.eval('AutoJS.command("save-all flush")')
    server.close()
    client.close()
    game_port = port()
    server = Game(stack, run, "server", game_port, seed)
    client = Game(stack, run, "TrialOne", game_port, seed)
    facts["restored"] = wait_for(lambda: server.query(script("scenarios/recovery")), 18,
        lambda v: v["encounter"] == first["encounter"] and not v["recovering"])
    wait_for(lambda: client.query("return projection();"), 12, lambda v: v["encounter"] == first["encounter"]
             and v["current"] == first["player"] and v["screen"] == "null")
    resumed = facts["resumed"] = server.query(query)
    if (facts["generation"] == facts["restored"]["generation"] or resumed["live"] != before["live"]
            or resumed["charge"] != 1 or resumed["owners"] != before["owners"] or resumed["caster"]["action"]
            or set(resumed["caster"]["summons"]) != set(caster["summons"])
            or any(boss[k] != resumed["boss"][k] for k in ("action","shots","round","order","hp","current"))):
        raise AssertionError("in-flight shot, summon ownership, initiative or resources changed at login")
    client.query("return endTurn();")
    after = facts["after"] = wait_for(lambda: server.query(query), 20, lambda x:
        x["boss"]["round"] > boss["round"] and x["boss"]["current"] == first["player"])
    contacts = [op for op in after["boss"]["ops"] if op["kind"] == "ENVIRONMENT" and op["source"] == shot["entity"]]
    if (len(contacts) != 1 or contacts[0]["parent"] != shot["step"] or contacts[0]["status"] != "COMPLETED"
            or shot["entity"] in after["live"] or not any(op["parent"] == contacts[0]["id"]
            and op["kind"] == "DAMAGE" and op["status"] == "COMPLETED" for op in after["boss"]["ops"])):
        raise AssertionError("restored skull failed to settle once under original launch")
    entry.update(status="PASS", reason="")
    server.query("return cleanup();")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--suite", default="all", choices=["all", "character", "multiplayer", "recovery"])
    parser.add_argument("--mob", action="append")
    parser.add_argument("--failed-only", action="store_true")
    parser.add_argument("--seed", type=int, default=1953)
    options = parser.parse_args()
    manifest = json.loads((ROOT / "manifest.json").read_text(encoding="utf-8"))
    mobs = json.loads((TARGET / "src/main/resources/dndturn-content/default-mobs.json").read_text(encoding="utf-8"))["mobs"]
    definitions = {mob["id"]: mob for mob in mobs}
    stale = manifest.keys() ^ definitions.keys()
    for key in manifest.keys() & definitions.keys():
        entry, mob = manifest[key], definitions[key]
        if (not {"budget", "distance", "water"} <= entry["setup"].keys()
                or entry["actions"] != [action["id"] for action in mob["actions"]]
                or not set(entry.get("traits", ())).issubset(mob["traits"])):
            stale.add(key)
    if stale or len(definitions) != len(mobs):
        parser.error("missing or stale scenarios: " + str(sorted(stale)))
    if options.mob and not set(options.mob).issubset(manifest):
        parser.error("unknown mob")
    selection = list(dict.fromkeys(options.mob)) if options.mob else list(manifest) if options.suite == "all" else []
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
        resumed = row("multiplayer", "merged_restart", "staggered rejoin and turn advance after restart")
        merge = row("multiplayer", "merge", "two separate fields, paid movement, environment merge and matching rosters")
        conflicts = row("multiplayer", "conflicts", "replay once, reject conflicting payload and stale turn")
    if options.suite == "recovery":
        extra = row("recovery", "resume", "same active encounter in a new server process and next round")
        restored = row("recovery", "character", "same character and inventory after restart")
        branches = {"flight": row("recovery", "flight", "in-flight Wither skull and four summoned Vexes"),
                    "channel": row("recovery", "channel", "paid laser survives restart and settles once at next turn"),
                    "fuse": row("recovery", "fuse", "armed fuse survives restart and fires once"),
                    "reload": row("recovery", "reload", "active content stays pinned after reload and restart")}
    checks, strikes, variants = {}, {}, {}
    for key in selection:
        checks[key] = row(key, "combat", "native membership, initiative, budget, action, damage and projection")
        for action in definitions[key]["actions"]:
            strikes[key, action["id"]] = row(key, action["id"], "action-specific world and damage evidence")
        for trait in manifest[key].get("traits", ()):
            variants[key, trait] = row(key, trait, "trait-specific observation")
        for variant in manifest[key].get("checks", ()):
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
                        multiplayer(stack, run, server, client, game_port, options.seed, extra, conflicts, merge, resumed)
                    else:
                        recovery(stack, run, server, client, options.seed, extra, restored, branches,
                                 manifest["minecraft:creeper"]["setup"])
                except Exception as exc:
                    extra.update(status="FAIL", reason=str(exc)[:500])
                print(extra["action"], extra["status"], extra["reason"], flush=True)
            for key, entry in checks.items():
                try:
                    # Separate deterministic substream for failed condition saves.
                    scenario_seed = options.seed + 21 if key in ("minecraft:husk", "minecraft:elder_guardian") else options.seed
                    entry["seed"] = scenario_seed
                    operation = battle(server, client, key, manifest[key]["setup"], scenario_seed, entry["observed"])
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
                        if action["id"] in ("open", "mirror", "blind") and action["id"] in entry["observed"]:
                            applied = entry["observed"][action["id"]]
                            strikes[key, action["id"]].update(observed=applied, operationId=applied["id"], status="PASS", reason="")
                            continue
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
                        if entry["observed"].get("shot"):
                            verify_special(client, entry["observed"], action, strikes[key, action["id"]])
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
                                action.get("condition") and key not in ("minecraft:husk", "minecraft:cave_spider", "minecraft:wither_skeleton") or
                                action.get("combo") or action["kind"] == "ATTACK" and action["range"] > 0):
                            continue
                        hits = [op for op in entry["observed"]["server"]["ops"] if op["kind"] == "DAMAGE"
                                and op["reason"].split()[0] == action["id"] and op["hit"]]
                        if not hits:
                            continue
                        if key == "minecraft:wither_skeleton":
                            status = entry["observed"]["server"]["wither"]
                            if not status or status[0] != 0 or status[1] <= 0:
                                raise AssertionError("missing Wither I")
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
                for variant in ("sonic_boom", "fireball_volley", "acid_breath", "drink", "teleport",
                                "close", "tail", "trident", "blue_wither_head", "fang_line", "jump", "sniff"):
                    if (key, variant) not in strikes:
                        continue
                    branch = strikes[key, variant]
                    if branch["status"] == "PASS":
                        continue
                    try:
                        result = battle(server, client, key, manifest[key]["setup"], options.seed, branch["observed"], variant)
                        if variant in ("drink", "teleport", "close", "jump", "sniff"):
                            branch.update(status="PASS", reason="", operationId=result)
                            continue
                        action = next(a for a in definitions[key]["actions"] if a["id"] == variant)
                        observation = branch["observed"]
                        verify_special(client, observation, action, branch)
                        if variant == "blue_wither_head":
                            burst = next(a for a in definitions[key]["actions"] if a["id"] == "blue_burst")
                            verify_special(client, observation, burst, strikes[key, "blue_burst"])
                        if variant == "fang_line" and not observation["server"]["fangs"]:
                            raise AssertionError("no native fangs observed")
                    except Exception as exc:
                        branch.update(status="FAIL", reason=str(exc)[:450])
                    finally:
                        if variant == "close":
                            server.query('AutoJS.command("item replace entity TrialOne weapon.mainhand with minecraft:air");return true;')
                        server.query("return cleanup();")
                        wait_for(lambda: client.query("return projection();"), 5, lambda x: not x["encounter"])
                    save(run, rows)
                for variant in ("gaze_exclusion", "silence", "occlusion", "venom_stabilization", "weapon", "swimming_approach", "breath_approach", "split", "water_contact", "spear", "deflection", "water_charge"):
                    branch = (strikes if variant == "weapon" else variants).get((key, variant))
                    if not branch:
                        continue
                    try:
                        result = battle(server, client, key, manifest[key]["setup"], options.seed, branch["observed"], variant)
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
                        if variant == "deflection":
                            server.query('AutoJS.command("item replace entity TrialOne weapon.mainhand with minecraft:air");return true;')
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
