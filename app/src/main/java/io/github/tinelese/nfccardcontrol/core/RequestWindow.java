package io.github.tinelese.nfccardcontrol.core;

/** Merge a burst, but never delay a passive-to-active upgrade. No timers. */
public final class RequestWindow {
    public static final long MERGE_MS = 1000;
    private long last = -1;
    private boolean active;
    public boolean shouldSend(long now, boolean wantsScan) {
        return last < 0 || now < last || now - last >= MERGE_MS || (wantsScan && !active);
    }
    public boolean send(long now, boolean wantsScan) {
        if (!shouldSend(now, wantsScan)) return false;
        last = now; active = wantsScan; return true;
    }
    public void clear() { last = -1; active = false; }
}
