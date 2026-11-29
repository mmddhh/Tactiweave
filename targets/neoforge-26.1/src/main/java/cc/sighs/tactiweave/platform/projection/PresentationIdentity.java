package cc.sighs.tactiweave.platform.projection;

import java.util.UUID;

/** Transient instance identity, never persisted or used as an execution permit. */
public interface PresentationIdentity {
    UUID tactiweave$presentationInstance();
}
