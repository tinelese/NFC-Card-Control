package io.github.tinelese.nfccardcontrol.core;

/** One short decision window per RF field. Parsed completion stops selection; an unclassified exchange only defers it briefly. */
public final class RfSession {
    private long started = -1, suspendedAt = -1;
    private boolean active, claimed, completed, suspended;
    public static final long EXCHANGE_QUIET_MS = 200;
    private long window = 600, exchangeAt = -1, firstExchangeAt = -1;
    public synchronized boolean begin(long now) {
        if (active) return false; // duplicate RF_ON never manufactures a new physical field
        started = now; exchangeAt = -1; firstExchangeAt = -1; window = 600; active = true; claimed = false; completed = false; suspended = false; return true;
    }
    public synchronized void readerCandidate(long now) {
        // OEM reader recognition can take several RF cycles; only its completed batch can extend this window.
        if (active && !completed && !claimed && now >= started && now-started <= 5000) window=5000;
    }
    /** A fresh, externally verified retry after a completed activation may open
     * one more bounded attempt. Unknown HCI alone cannot call this transition. */
    public synchronized boolean retryEvidence(long now) {
        if (!active || suspended || completed || now < started || now-started > 30000) return false;
        claimed = false; window = Math.min(30000, now-started+1500); return true;
    }
    public synchronized String blocked(long now) {
        if (!active) return "已离场";
        if (suspended) return "感应信号已消失，等待确认移开";
        if (completed) return "交易早于选卡提交";
        if (claimed) return "本次已提交候选";
        if (quietLeft(now) > 0) return "等待协议交换静默";
        if (now < started || now - started > window) return "选卡窗口已过期";
        return "";
    }
    public synchronized void finish() { active = false; notifyAll(); }
    public synchronized void suspend() { suspended = true; suspendedAt = -1; }
    public synchronized void suspend(long observedAt) { suspended = true; suspendedAt = observedAt; }
    public synchronized void resume() { suspended = false; notifyAll(); }
    /** The caller has proved this is the same native contact and a short physical RF gap.
     * Delivery lag may have fired finish(), but must not create another claim or deadline.
     */
    public synchronized boolean resumeContact(long observedAt) {
        if (started < 0 || observedAt < started) return false;
        active = true; suspended = false; notifyAll(); return true;
    }
    public synchronized void transaction() { completed = true; }
    public synchronized void exchange(long now) {
        if (active && !completed) { exchangeAt = now; if (firstExchangeAt < 0) firstExchangeAt = now; }
    }
    private long quietLeft(long now) {
        // OPlus bounds default-card observation. Repeated unknown HCI cannot starve an RF-guarded switch forever.
        return exchangeAt < 0 ? 0 : Math.max(0, Math.min(EXCHANGE_QUIET_MS - (now - exchangeAt), 500 - (now - firstExchangeAt)));
    }
    public synchronized long retryDelay(long now) {
        if (!active || completed || claimed || now < started || now - started > window) return 0;
        return quietLeft(now);
    }
    public synchronized boolean canDeliver(long now) {
        return active && !suspended && claimed && !completed && quietLeft(now) == 0 && now >= started && now - started <= window;
    }
    /** -1 cancels stale work; positive delays an already claimed guarded delivery. */
    public synchronized long deliveryWait(long now) {
        if (!active || suspended || !claimed || completed || now < started || now - started > window) return -1;
        return quietLeft(now);
    }
    /** A held trial may wait for the same physical contact, but never deliver while OFF.
     * Source time bounds the wait even if the debounce handler is delayed. */
    public synchronized long heldDeliveryWait(long now, long maxOffMs) {
        if (!active || !claimed || completed || now < started || now-started > window) return -1;
        if (suspended) return suspendedAt < 0 || now < suspendedAt || now-suspendedAt >= maxOffMs
            ? -1 : maxOffMs-(now-suspendedAt);
        return quietLeft(now);
    }
    public synchronized boolean claim(long now) {
        if (!blocked(now).isEmpty()) return false;
        claimed = true; return true;
    }
    /** Only the owner of a request proven not to have reached activate() may release it. */
    public synchronized void releaseUnexecuted() { claimed = false; }
    public synchronized String deliveryBlock(long now) {
        if (!active) return "感应会话已结束";
        if (suspended) return "感应信号已消失";
        if (!claimed) return "没有有效的切卡预留";
        if (completed) return "本次交易已明确结束";
        if (now < started || now - started > window) return "选卡窗口已过期";
        if (quietLeft(now) > 0) return "协议交换尚未静默";
        return "";
    }
}
