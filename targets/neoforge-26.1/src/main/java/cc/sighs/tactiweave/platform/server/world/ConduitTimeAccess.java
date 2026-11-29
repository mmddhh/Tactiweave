package cc.sighs.tactiweave.platform.server.world;

import java.util.UUID;

/** Runtime-only rebasing of vanilla's non-persisted ambient sound deadline. */
public interface ConduitTimeAccess {
    void tactiweave$rebaseAmbient(long worldTime, long projectedTime, UUID domain);
}
