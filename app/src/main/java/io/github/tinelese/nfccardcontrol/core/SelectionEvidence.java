package io.github.tinelese.nfccardcontrol.core;

/** Separates UI selection from a fresh native completion and raw SE readback. */
public final class SelectionEvidence {
    private SelectionEvidence() {}
    public static boolean nativeConfirmed(String target, String selected, String eventAid,
                                          String operation, int result, long eventSeq, long baseline) {
        return target != null && !target.isEmpty() && target.equalsIgnoreCase(selected)
                && target.equalsIgnoreCase(eventAid) && "ENABLE_PAY".equals(operation)
                && result == 0 && eventSeq > baseline;
    }
}
