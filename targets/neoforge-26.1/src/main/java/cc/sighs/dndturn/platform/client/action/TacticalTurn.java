package cc.sighs.dndturn.platform.client.action;

import java.util.UUID;

final class TacticalTurn {
    private TacticalTurn() {}

    static UUID turnOwner;

    static long turnRound = -1;

    static boolean observeTurn(UUID current, long round) {
        boolean changed = !java.util.Objects.equals(turnOwner, current) || turnRound != round;
        turnOwner = current; turnRound = round;
        return changed;
    }

    static void reset() {
        turnOwner = null;
        turnRound = -1;
    }
}
