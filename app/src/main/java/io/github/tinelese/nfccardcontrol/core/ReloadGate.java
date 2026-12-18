package io.github.tinelese.nfccardcontrol.core;

/** No generation may retire with a Binder request or posted main-thread call still alive. */
public final class ReloadGate {
    private int active;
    private boolean retired;
    public synchronized boolean enter() {
        if (retired) return false;
        active++;
        return true;
    }
    public synchronized void leave() {
        if (active <= 0) throw new IllegalStateException("unbalanced lifecycle");
        active--;
    }
    public synchronized boolean retire() {
        return retireWhen(() -> true);
    }
    /** Check extra lifecycle state only after all registered producers have finished. */
    public synchronized boolean retireWhen(java.util.function.BooleanSupplier ready) {
        if (active != 0 || !ready.getAsBoolean()) return false;
        retired = true;
        return true;
    }
}
