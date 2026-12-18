package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Conservative repeated-tap exploration. Only RF_OFF can arm a subsequent attempt. */
public final class TapExplorer {
    public static final long ROUND_MS = 45000, RETAP_MS = 12000, MIN_OFF_MS = 350, RETRY_OBSERVE_MS = 350;
    private long started = -1, offAt = -1, tapAt = -1, observeUntil = -1;
    private boolean active, ended, successful, selected, retry;
    private String protectedAid = "";
    private long protectedTap = -1;
    private int recoveryRounds;
    private SmartEngine.Frame anchor;
    private final Set<String> tried = new LinkedHashSet<>();
    private String reason = "等待靠近";
    private String continuity = "等待靠近";
    public synchronized void reset() {
        started = offAt = tapAt = observeUntil = -1; active = ended = successful = selected = retry = false;
        anchor = null; tried.clear(); continuity = reason = "等待靠近";
        clearProtection(); recoveryRounds = 0;
    }
    public synchronized void begin(long now, String current, SmartEngine.Frame environment, boolean manual) {
        if (active) return;
        String restart = started < 0 ? "首次靠近" : offAt < 0 ? "缺少真实离场"
            : now - offAt < MIN_OFF_MS ? "离场间隔不足350ms" : now - offAt > RETAP_MS ? "离场超过12秒"
            : now - started > ROUND_MS ? "超过45秒一轮" : "";
        if (restart.isEmpty() && fresh(anchor, now) && fresh(environment, now)
                && !sameScene(anchor.current(now), environment.current(now))) restart = "现场明确变化";
        boolean continuing = restart.isEmpty() && now >= started;
        if (restart.isEmpty() && !continuing) restart = "已结束";
        if (!continuing) { reset(); started = now; anchor = environment; }
        // An unknown transaction is not an accepted-card label and does not finish the round.
        retry = continuing && !successful && !manual;
        // User priority is owned by the coordinator and applies to a contact, not an endless round.
        ended = successful || manual;
        active = true; selected = false; tapAt = now; offAt = -1;
        // This is a source-time deadline for this physical contact, not another grace contact.
        observeUntil = retry ? now + RETRY_OBSERVE_MS : -1;
        clearProtection();
        if (!current.isEmpty()) tried.add(current);
        // A manual choice owns this attempt. An unknown result may still be retried after removal.
        reason = successful ? "收到明确成功解析，本轮已结束" : manual ? "本次手动优先"
            : retry ? "再次靠近，结果未知，可继续尝试" : restart;
        continuity = reason;
    }
    public synchronized void off(long now) { if (active) { active = false; offAt = now; } }
    /** Restore a delayed RF_ON already proven to belong to this physical contact.
     * This does not re-enter begin(), reset an attempt, or grant another selection.
     */
    public synchronized boolean resumeContact(long observedAt) {
        if (started < 0 || tapAt < 0 || observedAt < tapAt) return false;
        active = true; offAt = -1; return true;
    }
    public synchronized void transaction() { reason = "检测到协议交换，结果未知；不会结束再次尝试"; }
    public synchronized void success() { successful = true; ended = true; observeUntil = -1; clearProtection(); transaction(); reason = "收到明确成功解析，停止探索"; }
    public synchronized void observe(SmartEngine.Frame environment, long now) {
        if (active && !selected && anchor != null && anchor.signals().isEmpty() && fresh(environment, now))
            anchor = environment;
    }
    public synchronized void cancel() { ended = true; retry = false; observeUntil = -1; clearProtection(); reason = "用户选择或卡状态变化，停止探索"; }
    public synchronized void attempted(String aid) { if (!aid.isEmpty()) {
        selected = true; tried.add(aid); observeUntil = -1; clearProtection();
    } }
    /** The caller qualifies concrete evidence from this contact; history and score alone grant nothing.
     * An empty candidate preserves an existing contact decision, while another target supersedes it.
     */
    public synchronized boolean protectCurrent(long now, String current, String candidate, boolean qualified) {
        if (!active || !retry || ended || selected || now < tapAt || current.isEmpty()) return false;
        if (!candidate.isEmpty() && !candidate.equals(current)) { clearProtection(); return false; }
        if (protectedTap == tapAt && current.equals(protectedAid)) {
            reason = "本次感应保持当前卡；候选波动不重新启动探索";
            return true;
        }
        clearProtection();
        if (!qualified || !candidate.equals(current)) return false;
        protectedTap = tapAt; protectedAid = current;
        reason = "当前卡有本次具体协议请求支持，保留本次；门控结果仍未知";
        return true;
    }
    private void clearProtection() { protectedTap = -1; protectedAid = ""; }
    public synchronized void failure() { clearProtection(); observeUntil = -1; }
    /** Original source-time cutoff for this active re-tap; resumption cannot renew it. */
    public synchronized long retryObservationDeadline() {
        return active && retry && !ended && !selected ? observeUntil : -1;
    }
    /** Only exploration waits. A concrete candidate may be submitted through the RF guard immediately.
     * Duplicate callbacks and same-contact resumption never move this deadline forward.
     */
    public synchronized long retryObservationDelay(long now) {
        long deadline = retryObservationDeadline();
        if (now < tapAt || deadline < 0) return 0;
        return Math.max(0, deadline - now);
    }
    public synchronized String next(long now, String current, List<String> accessCards, SmartEngine.Frame environment,
                                    boolean manual, boolean confident) {
        return next(now,current,accessCards,environment,manual,confident,Set.of());
    }
    public synchronized String next(long now,String current,List<String> accessCards,SmartEngine.Frame environment,
                                    boolean manual,boolean confident,Set<String> excluded) {
        if (!active || !retry || ended || selected || manual || confident
                || protectedTap == tapAt && current.equals(protectedAid)
                || now < tapAt || now - tapAt > 5000
                || fresh(anchor, now) && fresh(environment, now) && !sameScene(anchor.current(now), environment.current(now))
                || !accessCards.contains(current)) return "";
        if (retryObservationDelay(now) > 0) { reason = "再次靠近，短暂等待本次具体协议候选"; return ""; }
        tried.retainAll(accessCards);
        if (accessCards.size() < 2) { reason = "没有其他普通门禁卡"; return ""; }
        String first = null;
        for (String aid : accessCards) {
            if (aid.equals(current) || excluded.contains(aid)) continue;
            if (first == null) first = aid;
            if (!tried.contains(aid)) {
                reason = "再次靠近候选已就绪；此前结果未知，并未判为失败"; return aid;
            }
        }
        if (first == null) { reason = "其余普通卡均已被本次条件排除"; return ""; }
        // A further deliberate physical contact starts a recovery pass. No timer cycles cards.
        tried.clear(); tried.add(current); recoveryRounds++;
        reason = "再次靠近候选已就绪；此前结果未知，并未判为失败";
        return first;
    }
    /** A caller-owned fresh retry lease, not a timer. Never recycle exhausted
     * candidates inside a physical contact or turn an attempt into a label. */
    public synchronized String nextHeld(String current, List<String> ordered, Set<String> excluded, boolean preselected) {
        if (!active || successful || ended && !preselected || !ordered.contains(current)) return "";
        tried.retainAll(ordered); tried.add(current);
        for (String aid : ordered) if (!tried.contains(aid) && !excluded.contains(aid)) return aid;
        return "";
    }
    public synchronized void releasePreselection() { if (!successful) ended = false; }
    public synchronized boolean retrying() { return retry && !ended; }
    public synchronized boolean holding(long now) { return started >= 0 && now >= started && now - started <= ROUND_MS; }
    public synchronized String reason() { return reason; }
    public synchronized String continuityReason() { return continuity; }
    public synchronized int attempts() { return tried.size(); }
    public synchronized int recoveryRounds() { return recoveryRounds; }
    /** Short retry continuity, not a reader identity or training label. BLE discovery may add/remove many keys. */
    static boolean sameScene(SmartEngine.Frame a, SmartEngine.Frame b) {
        if (a == null || b == null) return false;
        // Protocol templates are acquired after entry and may change with the currently selected card.
        // Their absence/change cannot reset an already observed physical re-tap.
        Map<String,Integer> left = new HashMap<>(a.signals()), right = new HashMap<>(b.signals());
        left.keySet().removeIf(k -> k.startsWith("r:")); right.keySet().removeIf(k -> k.startsWith("r:"));
        if (left.isEmpty() || right.isEmpty()) return true;
        if (SmartEngine.similarity(left, right) >= .65) return true;
        Set<String> leftStrong = strongRadios(left), rightStrong = strongRadios(right);
        if (leftStrong.size() >= 2 && rightStrong.size() >= 2 && Collections.disjoint(leftStrong, rightStrong)) return false;
        int stableBle = 0;
        for (var entry : a.signals().entrySet()) {
            Integer other = b.signals().get(entry.getKey());
            // Cellular dBm has a different scale. Shared identity only supports short continuity.
            if (other != null && entry.getKey().startsWith("t:")) return true;
            if (other == null || Math.abs(entry.getValue() - other) > 12 || Math.min(entry.getValue(), other) < -80) continue;
            if (entry.getKey().startsWith("w:")) return true;
            if (entry.getKey().startsWith("b:")) stableBle++;
        }
        if (stableBle >= 2) return true;
        // Several strong, disjoint transmitters are positive evidence of a different place.
        // A single roaming AP or a missing BLE scan is still insufficient to reset retry continuity.
        // Missing scans / roaming do not prove movement. Only independent location evidence resets a short re-tap.
        return a.near().isEmpty() || b.near().isEmpty() || !Collections.disjoint(a.near(), b.near());
    }
    private static Set<String> strongRadios(Map<String,Integer> signals) {
        Set<String> result = new HashSet<>();
        signals.forEach((k,v) -> { if ((k.startsWith("w:") || k.startsWith("b:")) && v >= -75) result.add(k); });
        return result;
    }
    public static boolean fresh(SmartEngine.Frame frame, long now) {
        if (frame == null) return false;
        for (String key : frame.signals().keySet()) {
            if ((key.startsWith("w:") || key.startsWith("b:") || key.startsWith("r:") || key.startsWith("t:"))
                    && frame.signalCurrent(key, now)) return true;
        }
        return false;
    }
}
