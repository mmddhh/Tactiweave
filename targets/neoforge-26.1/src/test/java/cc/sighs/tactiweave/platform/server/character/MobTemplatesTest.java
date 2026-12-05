package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.mob.MovementMode;
import com.google.gson.JsonParser;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MobTemplatesTest {
    private MobTemplates catalog = new MobTemplates();
    private void add(String json, boolean family) {
        catalog.add(JsonParser.parseString(json).getAsJsonObject(), Path.of("sample.json"), family, false);
    }
    private void base() {
        add("""
            {"id":"test:base","abilities":{"str":12,"dex":8,"con":11,"int":5,"wis":9,"cha":6},
             "saves":{"str":3},"speeds":{"ground":20,"swimming":40},"traits":["old"],
             "actions":[{"id":"bite","kind":"ATTACK","attack_bonus":1,"damage":[{"type":"fire","flat":1}]}]}
            """, true);
    }
    @Test void expandsNestedFamiliesAndExplicitClears() {
        base();
        add("""
            {"id":"test:child","parent":"test:base","abilities":{"dex":15,"int":0},"saves":{"con":2},"traits":[]}
            """, true);
        add("""
            {"id":"test:mob","parent":"test:child","saves":{"str":0},"speeds":{"ground":0},"actions":[]}
            """, false);
        var mob = catalog.resolve().get("test:mob");
        assertEquals(-5, mob.modifier(Ability.INT));
        assertEquals(12, mob.abilities().get(Ability.STR));
        assertEquals(15, mob.abilities().get(Ability.DEX));
        assertEquals(0, mob.saveBonuses().get(Ability.STR));
        assertEquals(2, mob.saveBonuses().get(Ability.CON));
        assertEquals(0, mob.speed(MovementMode.GROUND));
        assertEquals(40, mob.speed(MovementMode.SWIMMING));
        assertTrue(mob.traits().isEmpty());
        assertTrue(mob.actions().isEmpty());
    }
    @Test void partialFamilyRequiresConcreteEntityToSupplyRemainingFields() {
        add("{\"id\":\"test:partial\",\"abilities\":{\"str\":0}}", true);
        add("""
            {"id":"test:complete","parent":"test:partial","abilities":{"dex":8,"con":11,"int":5,"wis":9,"cha":6},
             "speeds":{"ground":20},"actions":[]}
            """, false);
        assertEquals(0, catalog.resolve().get("test:complete").abilities().get(Ability.STR));
        add("{\"id\":\"test:incomplete\",\"parent\":\"test:partial\"}", false);
        checkError("sample.json", catalog::resolve);
    }
    @Test void rejectsUnknownParentsCyclesAndFieldsAtPublication() {
        add("""
            {"id":"test:orphan","parent":"test:absent"}
            """, true);
        checkError("parent", catalog::resolve);
        add("""
            {"id":"test:absent","parent":"test:orphan"}
            """, true);
        checkError("parent", catalog::resolve);
        checkError("bogus", () -> add("""
            {"id":"test:invalid","bogus":true}
            """, false));
    }
    private void checkError(String field, Runnable operation) {
        var message = assertThrows(IllegalArgumentException.class, operation::run).getMessage();
        assertTrue(message.contains("sample.json") && message.contains("test:") && message.contains(field), message);
    }
    @Test void rejectsDuplicateActionsAndSixtyFifthAction() {
        base();
        var actions = new com.google.gson.JsonArray();
        for (int i = 0; i < 65; i++) {
            var action = JsonParser.parseString("""
                {"kind":"ATTACK","attack_bonus":1,"damage":[{"type":"fire","flat":1}]}
                """).getAsJsonObject();
            action.addProperty("id", "strike_" + i);
            actions.add(action);
        }
        var entry = JsonParser.parseString("""
            {"id":"test:mob","parent":"test:base"}
            """).getAsJsonObject();
        entry.add("actions", actions);
        catalog.add(entry, Path.of("sample.json"), false, false);
        checkError("actions", catalog::resolve);
        actions.remove(64);
        catalog = new MobTemplates();
        base();
        catalog.add(entry, Path.of("sample.json"), false, false);
        assertEquals(64, catalog.resolve().get("test:mob").actions().size());
        actions.get(63).getAsJsonObject().addProperty("id", "strike_0");
        catalog = new MobTemplates();
        base();
        catalog.add(entry, Path.of("sample.json"), false, false);
        checkError("actions.id", catalog::resolve);
    }
}
