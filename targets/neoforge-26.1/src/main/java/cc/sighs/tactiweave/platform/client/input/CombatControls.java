package cc.sighs.tactiweave.platform.client.input;

import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.encounter.operation.ActionFailure;
import cc.sighs.tactiweave.platform.bootstrap.TactiweaveNeoForge;
import cc.sighs.tactiweave.platform.client.action.ClientTacticalPlan;
import cc.sighs.tactiweave.platform.client.state.ClientCombatState;
import cc.sighs.tactiweave.platform.client.ui.ConsentOverlay;
import cc.sighs.tactiweave.platform.client.ui.TacticalOverlay;
import cc.sighs.tactiweave.platform.network.EncounterProtocol;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.UUID;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import org.lwjgl.glfw.GLFW;

/** Rebindable tactical controls. Packets carry intent, never authoritative costs or damage. */
public final class CombatControls {
    private static final KeyMapping.Category CATEGORY = new KeyMapping.Category(
        Identifier.fromNamespaceAndPath(TactiweaveNeoForge.MOD_ID, "tactical"));
    private static final KeyMapping START = key("start", GLFW.GLFW_KEY_F8);
    private static final KeyMapping EXIT = key("exit", GLFW.GLFW_KEY_UNKNOWN);
    private static final KeyMapping MOVE = key("move", GLFW.GLFW_KEY_UNKNOWN);
    private static final KeyMapping ATTACK = key("attack", GLFW.GLFW_KEY_LEFT_CONTROL);
    private static final KeyMapping DASH = key("dash", GLFW.GLFW_KEY_UNKNOWN);
    private static final KeyMapping DODGE = key("dodge", GLFW.GLFW_KEY_UNKNOWN);
    private static final KeyMapping DISENGAGE = key("disengage", GLFW.GLFW_KEY_UNKNOWN);
    private static final KeyMapping END_TURN = key("end_turn", GLFW.GLFW_KEY_ENTER);
    private static final KeyMapping INVENTORY = key("inventory", GLFW.GLFW_KEY_I);
    private static final KeyMapping ROTATE_LEFT = key("rotate_left", GLFW.GLFW_KEY_Q);
    private static final KeyMapping ROTATE_RIGHT = key("rotate_right", GLFW.GLFW_KEY_E);
    private static final KeyMapping CAMERA_UP = key("camera_up", GLFW.GLFW_KEY_SPACE);
    private static final KeyMapping CAMERA_DOWN = key("camera_down", GLFW.GLFW_KEY_LEFT_SHIFT);
    private static final KeyMapping HOME = key("camera_home", GLFW.GLFW_KEY_HOME);
    private static final KeyMapping PRESET = key("camera_preset", GLFW.GLFW_KEY_O);
    private static final KeyMapping CHARACTER = key("character", GLFW.GLFW_KEY_C);
    private static final ExitRequests exits = new ExitRequests();
    private static boolean exitAfterStart;
    private static UUID startOperationId;

    private CombatControls() {}

    private static KeyMapping key(String name, int code) {
        return new KeyMapping("key.dndturn." + name, KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, code, CATEGORY);
    }

    public static void registerKeys(RegisterKeyMappingsEvent event) {
        event.registerCategory(CATEGORY);
        event.register(START);
        event.register(EXIT);
        event.register(MOVE);
        event.register(ATTACK);
        event.register(DASH);
        event.register(DODGE);
        event.register(DISENGAGE);
        event.register(END_TURN);
        event.register(INVENTORY);
        event.register(HOME); event.register(PRESET);
        event.register(CHARACTER);
        event.register(ROTATE_LEFT);
        event.register(ROTATE_RIGHT);
        event.register(CAMERA_UP);
        event.register(CAMERA_DOWN);
    }

    public static void registerHud(RegisterGuiLayersEvent event) {
        event.registerAboveAll(Identifier.fromNamespaceAndPath(TactiweaveNeoForge.MOD_ID, "combat_hud"),
            CombatControls::renderHud);
    }

    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.screen != null || !game.isWindowActive() || game.getConnection() == null || ConsentOverlay.isOpen()) {
            for (KeyMapping mapping : new KeyMapping[]{START, EXIT, MOVE, ATTACK, DASH, DODGE,
                    DISENGAGE, END_TURN, INVENTORY, HOME, PRESET, ROTATE_LEFT, ROTATE_RIGHT, CAMERA_UP, CAMERA_DOWN}) clear(mapping);
            return;
        }
        while (START.consumeClick()) {
            if (ClientCombatState.encounter() != null) { requestExit(); continue; }
            if (startOperationId == null) startOperationId = UUID.randomUUID();
            send(EncounterProtocol.IntentKind.START, null, startOperationId);
        }
        while (EXIT.consumeClick()) requestExit();
        while (MOVE.consumeClick()) ClientTacticalPlan.select(ActionIntent.Capability.MOVE);
        while (ATTACK.consumeClick()) {
            ClientTacticalPlan.select(ActionIntent.Capability.ATTACK);
        }
        while (DASH.consumeClick()) send(EncounterProtocol.IntentKind.DASH, null);
        while (DODGE.consumeClick()) send(EncounterProtocol.IntentKind.DODGE, null);
        while (DISENGAGE.consumeClick()) send(EncounterProtocol.IntentKind.DISENGAGE, null);
        while (END_TURN.consumeClick()) requestEndTurn();
        while (INVENTORY.consumeClick()) game.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(game.player));
        while (HOME.consumeClick()) ClientControl.home();
        while (PRESET.consumeClick()) ClientControl.preset();
        while (ROTATE_LEFT.consumeClick()) { }
        while (ROTATE_RIGHT.consumeClick()) { }
        while (CAMERA_UP.consumeClick()) { }
        while (CAMERA_DOWN.consumeClick()) { }
    }

    /** Called after vanilla KeyMapping.set/click, before the next client input tick. */
    public static void onKeyInput(InputEvent.Key event) {
        if (!ClientControl.key(event.getKeyEvent(), event.getAction())) return;
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.screen != null || !game.isWindowActive() || ClientControl.modal()) return;
        if (event.getAction() == GLFW.GLFW_PRESS
            && CHARACTER.isActiveAndMatches(InputConstants.getKey(event.getKeyEvent()))) {
            ClientPacketDistributor.sendToServer(new cc.sighs.tactiweave.platform.network.CharacterProtocol.RequestUi());
            return;
        }
        boolean tactical = ClientCombatState.encounter() != null;
        if (tactical && event.getAction() == GLFW.GLFW_PRESS) {
            for (int i = 0; i < game.options.keyHotbarSlots.length; i++)
                if (game.options.keyHotbarSlots[i].matches(event.getKeyEvent())
                    && game.options.keyHotbarSlots[i].isActiveAndMatches(InputConstants.getKey(event.getKeyEvent()))
                    && !matchesAction(event.getKeyEvent())) {
                    ClientTacticalPlan.selectSlot(i); clear(game.options.keyHotbarSlots[i]); return;
                }
        }
        boolean toggle = START.matches(event.getKeyEvent()) && START.isActiveAndMatches(InputConstants.getKey(event.getKeyEvent()));
        if (!tactical && !toggle) return;
        boolean handled = toggle;
        if (tactical) for (KeyMapping mapping : new KeyMapping[]{EXIT, MOVE, ATTACK, DASH, DODGE,
                DISENGAGE, END_TURN, INVENTORY, HOME, PRESET, ROTATE_LEFT, ROTATE_RIGHT, CAMERA_UP, CAMERA_DOWN}) {
            if (mapping.matches(event.getKeyEvent())) handled = true;
        }
        if (!handled) return;
        KeyMapping winner = null;
        for (KeyMapping mapping : new KeyMapping[]{START, EXIT, MOVE, ATTACK, DASH, DODGE,
                DISENGAGE, END_TURN, INVENTORY, HOME, PRESET, ROTATE_LEFT, ROTATE_RIGHT, CAMERA_UP, CAMERA_DOWN}) {
            if (!mapping.matches(event.getKeyEvent()) || !mapping.isActiveAndMatches(InputConstants.getKey(event.getKeyEvent()))) continue;
            if (winner == null) winner = mapping;
            else clear(mapping);
        }
        // Consume only overlapping vanilla bindings; preserve the user's saved key configuration.
        for (KeyMapping mapping : game.options.keyMappings)
            if (!isAction(mapping) && mapping.matches(event.getKeyEvent())) clear(mapping);
        if (toggle) clear(END_TURN);
        if (tactical && CAMERA_UP.matches(event.getKeyEvent())
            && CAMERA_UP.isActiveAndMatches(InputConstants.getKey(event.getKeyEvent()))
            && END_TURN.matches(event.getKeyEvent())) clear(END_TURN);
        if (event.getAction() == GLFW.GLFW_REPEAT)
            for (KeyMapping mapping : new KeyMapping[]{START, EXIT, MOVE, ATTACK, DASH, DODGE,
                    DISENGAGE, END_TURN, INVENTORY}) while (mapping.consumeClick()) { }
    }

    private static void clear(KeyMapping mapping) {
        mapping.setDown(false);
        while (mapping.consumeClick()) { }
    }

    static boolean matchesAction(net.minecraft.client.input.KeyEvent event) {
        for (KeyMapping key : new KeyMapping[]{START, EXIT, MOVE, ATTACK, DASH, DODGE,
                DISENGAGE, END_TURN, INVENTORY, HOME, PRESET, ROTATE_LEFT, ROTATE_RIGHT, CAMERA_UP, CAMERA_DOWN})
            if (key.matches(event) && key.isActiveAndMatches(InputConstants.getKey(event))) return true;
        return false;
    }
    private static boolean isAction(KeyMapping candidate) {
        for (KeyMapping key : new KeyMapping[]{START, EXIT, MOVE, ATTACK, DASH, DODGE,
                DISENGAGE, END_TURN, INVENTORY, HOME, PRESET, ROTATE_LEFT, ROTATE_RIGHT, CAMERA_UP, CAMERA_DOWN}) if (key == candidate) return true;
        return false;
    }

    static KeyMapping cameraUpKey() { return CAMERA_UP; }
    static KeyMapping cameraDownKey() { return CAMERA_DOWN; }

    static KeyMapping rotateLeftKey() { return ROTATE_LEFT; }
    static KeyMapping rotateRightKey() { return ROTATE_RIGHT; }

    static boolean hasMouseBinding(int button) {
        InputConstants.Key code = InputConstants.Type.MOUSE.getOrCreate(button);
        for (KeyMapping mapping : Minecraft.getInstance().options.keyMappings)
            if (isAction(mapping) && mapping.isActiveAndMatches(code)) return true;
        if (ClientControl.active()) for (KeyMapping mapping : Minecraft.getInstance().options.keyHotbarSlots)
            if (mapping.isActiveAndMatches(code)) return true;
        return false;
    }

    static boolean mouseBinding(int button, int action) {
        InputConstants.Key code = InputConstants.Type.MOUSE.getOrCreate(button);
        if (action == GLFW.GLFW_RELEASE) {
            boolean matched = false;
            for (KeyMapping mapping : Minecraft.getInstance().options.keyMappings)
                if (isAction(mapping) && mapping.getKey().equals(code)) { mapping.setDown(false); matched = true; }
            return matched;
        }
        if (!hasMouseBinding(button)) return false;
        boolean actionMatch = false;
        for (KeyMapping mapping : Minecraft.getInstance().options.keyMappings)
            if (isAction(mapping) && mapping.isActiveAndMatches(code)) actionMatch = true;
        if (!actionMatch && ClientControl.active()) {
            var hotbar = Minecraft.getInstance().options.keyHotbarSlots;
            for (int i=0;i<hotbar.length;i++) if (hotbar[i].isActiveAndMatches(code)) {
                if (action == GLFW.GLFW_PRESS) ClientTacticalPlan.selectSlot(i);
                clear(hotbar[i]); return true;
            }
        }
        KeyMapping.set(code, action != GLFW.GLFW_RELEASE);
        if (action == GLFW.GLFW_PRESS) KeyMapping.click(code);
        boolean winner = false;
        for (KeyMapping mapping : new KeyMapping[]{START, EXIT, MOVE, ATTACK, DASH, DODGE,
                DISENGAGE, END_TURN, INVENTORY, HOME, PRESET, ROTATE_LEFT, ROTATE_RIGHT, CAMERA_UP, CAMERA_DOWN}) if (mapping.isActiveAndMatches(code)) {
            if (!winner) winner = true;
            else clear(mapping);
        }
        for (KeyMapping mapping : Minecraft.getInstance().options.keyMappings)
            if (!isAction(mapping) && mapping.getKey().equals(code)) clear(mapping);
        if (CAMERA_UP.isActiveAndMatches(code) && END_TURN.getKey().equals(code)) clear(END_TURN);
        return true;
    }

    public static String keyLabel(String id) {
        KeyMapping mapping = switch (id) {
            case "move" -> MOVE; case "attack" -> ATTACK; case "dash" -> DASH;
            case "dodge" -> DODGE; case "disengage" -> DISENGAGE; case "end" -> END_TURN;
            case "exit" -> EXIT.isUnbound() ? START : EXIT; case "inventory-toggle" -> INVENTORY;
            default -> null;
        };
        return mapping == null ? "" : mapping.getTranslatedKeyMessage().getString();
    }

    private static void requestEndTurn() {
        if (ClientTacticalPlan.running()) { ClientTacticalPlan.endTurn(); return; }
        ClientTacticalPlan.suspendSelection();
        send(EncounterProtocol.IntentKind.END_TURN, null);
    }

    /** AUI and key bindings share the same pending movement/stop state machine. */
    public static void requestFromUi(EncounterProtocol.IntentKind kind) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.getConnection() == null || game.screen != null) return;
        switch (kind) {
            case END_TURN -> requestEndTurn();
            case EXIT -> requestExit();
            case DASH, DODGE, DISENGAGE -> send(kind, null);
            default -> throw new IllegalArgumentException("unsupported UI action");
        }
    }

    public static void reset() {
        exits.reset();
        exitAfterStart = false;
        startOperationId = null;
    }

    public static void resetForNewEncounter() {
        boolean exitRequested = exitAfterStart;
        reset();
        exitAfterStart = exitRequested;
    }

    public static void onEncounterState(EncounterProtocol.EncounterState state) {
        if (!state.active()) { reset(); return; }
        if (exitAfterStart) {
            exitAfterStart = false;
            requestExit();
        }
        if (exits.needsRefresh(state.version())) requestExit();
    }

    public static void onIntentStatus(EncounterProtocol.IntentStatus status) {
        if (status.kind() == EncounterProtocol.IntentKind.START) {
            if (status.operationId().equals(startOperationId)) {
                startOperationId = null;
                if (!status.accepted()) exitAfterStart = false;
            }
            return;
        }
        exits.receive(status);
        var state = ClientCombatState.encounter();
        if (state != null && exits.needsRefresh(state.version())) requestExit();
    }

    /** Correlates EXIT replies with the operation sent for a particular projection. */
    public static final class ExitRequests {
        private UUID pending;
        private long version;
        private boolean refresh;

        public UUID request(long currentVersion) {
            if (pending == null || version != currentVersion) pending = UUID.randomUUID();
            version = currentVersion;
            refresh = false;
            return pending;
        }

        public void receive(EncounterProtocol.IntentStatus status) {
            if (status.kind() != EncounterProtocol.IntentKind.EXIT || !status.operationId().equals(pending)) return;
            pending = null;
            refresh = !status.accepted() && status.code() == ActionFailure.Code.STALE_ENCOUNTER
                && status.retry() == ActionFailure.Retry.REFRESH_AND_REPROPOSE;
        }

        public boolean needsRefresh(long currentVersion) { return refresh && version != currentVersion; }

        public void reset() {
            pending = null;
            refresh = false;
        }
    }

    private static void requestExit() {
        var state = ClientCombatState.encounter();
        if (state == null) {
            if (startOperationId != null) exitAfterStart = true;
            return;
        }
        send(EncounterProtocol.IntentKind.EXIT, null, exits.request(state.version()));
    }

    private static void send(EncounterProtocol.IntentKind kind, UUID target) {
        send(kind, target, UUID.randomUUID());
    }

    private static void send(EncounterProtocol.IntentKind kind, UUID target, UUID operationId) {
        var state = ClientCombatState.encounter();
        if (kind == EncounterProtocol.IntentKind.START) {
            ClientPacketDistributor.sendToServer(EncounterProtocol.CombatIntent.start(operationId));
            return;
        }
        send(kind, target, operationId, state == null ? -1 : state.version());
    }

    private static void send(EncounterProtocol.IntentKind kind, UUID target, UUID operationId,
                             long expectedVersion) {
        var state = ClientCombatState.encounter();
        if (kind != EncounterProtocol.IntentKind.START && state == null) return;
        ClientPacketDistributor.sendToServer(new EncounterProtocol.CombatIntent(operationId,
            state == null ? null : state.generation(), state == null ? null : state.encounterId(),
            expectedVersion, kind, target));
    }

    private static void renderHud(GuiGraphicsExtractor graphics, net.minecraft.client.DeltaTracker delta) {
        var state = ClientCombatState.encounter();
        Minecraft game = Minecraft.getInstance();
        if (state == null || game.player == null || TacticalOverlay.isOpen() || !TacticalOverlay.hudVisible()) return;
        String phase = switch (state.phase()) {
            case CANDIDATE -> "Candidate";
            case ACTIVE -> "Active";
            case ENVIRONMENT -> "Environment";
            case ENDED -> "Ended";
        };
        boolean myTurn = game.player.getUUID().equals(state.current());
        graphics.text(game.font, "Tactiweave " + phase + "  round " + state.round()
            + (myTurn ? "  YOUR TURN" : ""), 8, 8, 0xFFFFFF);
        var member = state.members().stream().filter(m -> m.id().equals(game.player.getUUID())).findFirst().orElse(null);
        if (member != null) graphics.text(game.font, "Action " + member.actions() + "  Bonus " + member.bonusActions()
            + "  Follow-up attacks " + member.stepsLeft() + "  Move " + member.movementTicks() + "  Reaction " + member.reactions()
            + "  Env " + state.environmentRemaining(), 8, 20, 0xFFFFFF);
        graphics.text(game.font, START.getTranslatedKeyMessage().getString() + " start  "
            + EXIT.getTranslatedKeyMessage().getString() + " exit  "
            + MOVE.getTranslatedKeyMessage().getString() + " " + ClientTacticalPlan.phase() + "  "
            + ATTACK.getTranslatedKeyMessage().getString() + " attack  "
            + DASH.getTranslatedKeyMessage().getString() + " dash  "
            + END_TURN.getTranslatedKeyMessage().getString() + " end", 8, 32, 0xDDDDDD);
        graphics.text(game.font, DODGE.getTranslatedKeyMessage().getString() + "  "
            + DISENGAGE.getTranslatedKeyMessage().getString(), 8, 44, 0xDDDDDD);
        var status = ClientCombatState.latestStatus();
        if (status != null) {
            graphics.text(game.font, status.reason(),
                8, 68, status.accepted() ? 0xDDDDDD : 0xFF7777);
        }
    }
}
