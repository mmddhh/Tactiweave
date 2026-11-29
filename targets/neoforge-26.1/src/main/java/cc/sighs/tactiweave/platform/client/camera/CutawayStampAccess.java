package cc.sighs.tactiweave.platform.client.camera;

/** Pure-value provenance carried from the captured render region to its uploaded mesh. */
public interface CutawayStampAccess {
    record Stamp(CutawayMask mask, long section) {}
    Stamp tactiweave$cutawayStamp();
    void tactiweave$cutawayStamp(Stamp stamp);
}
