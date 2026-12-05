package cc.sighs.tactiweave.platform.client.presentation;

/** Client-only marker: a creeper is inside its tactical fuse and should keep flashing. */
public interface PrimedCreeperState {
    void tactiweave$primed(boolean value);
    boolean tactiweave$primed();
}
