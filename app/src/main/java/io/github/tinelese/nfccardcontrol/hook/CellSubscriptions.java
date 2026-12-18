package io.github.tinelese.nfccardcontrol.hook;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import android.telephony.CellInfo;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executor;

/** Subscription ownership stays local; the radio identities sent to the model contain no SIM ID. */
@SuppressLint("MissingPermission")
final class CellSubscriptions {
    // Refresh on real active work before the 120s usability boundary, without a timer/poll.
    static final long REFRESH_AGE_MS = 90000;
    private static final long REQUEST_RETRY_MS = 30000;
    interface Changed { void changed(String source, boolean measurement); }
    private record Binding(int id, int slot, int card, int port) {
        static Binding of(SubscriptionInfo info) {
            return new Binding(info.getSubscriptionId(), info.getSimSlotIndex(), info.getCardId(), info.getPortIndex());
        }
    }
    static final class Owner {
        final Binding binding;
        final long epoch;
        final TelephonyManager phone;
        private TelephonyCallback callback;
        private boolean listening, hasSnapshot;
        private List<CellInfo> cells;
        private long at = -1, comparedGlobal, requestedAt = -1, registerAt = -1;
        private String status = "待注册";
        Owner(Binding binding, long epoch, TelephonyManager phone) {
            this.binding = binding; this.epoch = epoch; this.phone = phone;
        }
        int subscriptionId() { return binding.id(); }
    }
    private final Context context;
    private final Executor executor;
    private final Changed changed;
    private final Map<Integer, Owner> owners = new TreeMap<>();
    private TelephonyManager globalPhone;
    private SubscriptionManager subscriptions;
    private SubscriptionManager.OnSubscriptionsChangedListener subscriptionListener;
    private boolean active, watching, listKnown, hasInventory;
    private long epoch, monitorAt = -1, globalSerial;
    private boolean globalReadAttempted;
    private List<CellInfo> globalCells;
    private String listStatus = "尚未注册", watchStatus = "", globalStatus = "尚未读取";

    CellSubscriptions(Context context, Executor executor, Changed changed) {
        this.context = context; this.executor = executor; this.changed = changed;
    }

    void monitor() {
        long now = SystemClock.elapsedRealtime();
        if (active && watching && listKnown && owners.values().stream().allMatch(owner -> owner.listening)) return;
        if (monitorAt >= 0 && now - monitorAt < 30000) return;
        monitorAt = now; active = true;
        try {
            globalPhone = context.getSystemService(TelephonyManager.class);
            subscriptions = context.getSystemService(SubscriptionManager.class);
            if (subscriptions == null) { listKnown = false; listStatus = "订阅服务不可用"; return; }
            if (!watching) {
                ++epoch;
                subscriptionListener = new SubscriptionManager.OnSubscriptionsChangedListener() {
                    private final java.util.concurrent.atomic.AtomicBoolean queued = new java.util.concurrent.atomic.AtomicBoolean();
                    @Override public void onSubscriptionsChanged() {
                        // These callbacks carry no data. Read the latest full list once,
                        // and admit another notification as soon as the read begins.
                        if (!queued.compareAndSet(false, true)) return;
                        try {
                            executor.execute(() -> {
                                queued.set(false);
                                if (active && subscriptionListener == this) refresh(false);
                            });
                        } catch (RuntimeException rejected) {
                            queued.set(false);
                            throw rejected;
                        }
                    }
                };
                try {
                    // The listener itself queues the owned work once, including callbacks
                    // delivered synchronously during registration or from a Binder thread.
                    subscriptions.addOnSubscriptionsChangedListener(Runnable::run, subscriptionListener);
                    watching = true; watchStatus = "";
                } catch (RuntimeException e) { watchStatus = "订阅监听失败：" + error(e); }
            }
            refresh(true);
        } catch (RuntimeException e) { listKnown = false; listStatus = "订阅服务失败：" + error(e); }
    }

    private void unavailable(String status) {
        boolean publish = listKnown || !status.equals(listStatus);
        listKnown = false;
        listStatus = status;
        if (publish) changed.changed("订阅清单未知", false);
    }

    private void refresh(boolean retryFailed) {
        if (!active) return;
        Map<Integer, Binding> listed = new TreeMap<>();
        try {
            // Includes hidden active opportunistic subscriptions, unlike getActiveSubscriptionInfoList().
            List<SubscriptionInfo> complete = subscriptions.getCompleteActiveSubscriptionInfoList();
            if (complete == null) { unavailable("完整订阅清单为null"); return; }
            for (SubscriptionInfo info : complete) {
                if (info == null || !SubscriptionManager.isValidSubscriptionId(info.getSubscriptionId())) {
                    unavailable("完整订阅清单含无效项"); return;
                }
                Binding binding = Binding.of(info);
                Binding previous = listed.put(binding.id(), binding);
                if (previous != null && !previous.equals(binding)) {
                    unavailable("完整订阅清单冲突"); return;
                }
            }
        } catch (RuntimeException e) {
            // An unavailable list does not mean that every SIM was removed.
            unavailable("完整订阅清单失败：" + error(e)); return;
        }
        boolean previousInventory = hasInventory, previouslyKnown = listKnown;
        hasInventory = true;
        listKnown = true; listStatus = listed.isEmpty() ? "无活动订阅" : "完整活动订阅已读取";
        boolean modified = false;
        for (Iterator<Owner> it = owners.values().iterator(); it.hasNext();) {
            Owner owner = it.next();
            if (!owner.binding.equals(listed.get(owner.subscriptionId()))) {
                it.remove(); unregister(owner); modified = true;
            }
        }
        for (Binding binding : listed.values()) {
            Owner owner = owners.get(binding.id());
            boolean created = owner == null;
            if (created || retryFailed && owner.phone == null && SystemClock.elapsedRealtime() - owner.registerAt >= 30000) {
                TelephonyManager bound = null;
                try { if (globalPhone != null) bound = globalPhone.createForSubscriptionId(binding.id()); }
                catch (RuntimeException ignored) { /* Registration status below exposes the unavailable owner. */ }
                owner = new Owner(binding, ++epoch, bound); owners.put(binding.id(), owner); modified = true; created = true;
            }
            if (!owner.listening && (created || retryFailed)) register(owner);
        }
        // An actual topology change invalidates any anonymous comparison from the previous topology.
        if (modified && previousInventory) { globalCells = null; globalReadAttempted = false; globalSerial++; }
        // Android may repeat an unchanged inventory immediately after registration.
        // Real cell observations arrive through accept(), independently of this list.
        if (modified || !previouslyKnown || retryFailed) changed.changed("订阅列表更新", false);
    }

    private void register(Owner owner) {
        long now = SystemClock.elapsedRealtime();
        if (owner.registerAt >= 0 && now - owner.registerAt < 30000) return;
        owner.registerAt = now;
        if (owner.phone == null) { owner.status = "电话服务不可用"; return; }
        final long registration = owner.epoch;
        final class CellsChanged extends TelephonyCallback implements TelephonyCallback.CellInfoListener {
            @Override public void onCellInfoChanged(List<CellInfo> cells) {
                List<CellInfo> copy = cells == null ? null : new ArrayList<>(cells);
                executor.execute(() -> {
                    if (current(owner) && owner.listening && owner.callback == this && owner.epoch == registration)
                        accept(owner, copy, "订阅监听回调");
                });
            }
        }
        owner.callback = new CellsChanged();
        try {
            owner.phone.registerTelephonyCallback(Runnable::run, owner.callback);
            owner.listening = true; owner.status = "已注册";
        } catch (RuntimeException e) { owner.status = "注册失败：" + error(e); }
    }

    boolean current(Owner owner) {
        return active && owner != null && owners.get(owner.subscriptionId()) == owner;
    }

    void accept(Owner owner, List<CellInfo> cells, String source) {
        if (!current(owner)) return;
        long now = SystemClock.elapsedRealtime();
        owner.cells = CellEnvironment.retainNewerMeasurements(cells, owner.cells, now);
        compareGlobal(owner, now);
        owner.at = now;
        // A null response is unavailable data, whereas [] is a completed empty snapshot.
        owner.hasSnapshot = cells != null;
        changed.changed(source + " " + owner.subscriptionId(), true);
    }

    private void compareGlobal(Owner owner, long now) {
        if (owner.comparedGlobal == globalSerial) return;
        owner.cells = CellEnvironment.retainNewerMeasurements(owner.cells, globalCells, now);
        // Consume even on empty/invalid input: a removed cell cannot reappear from an old seed.
        owner.comparedGlobal = globalSerial;
    }

    List<Owner> missing(long now, Set<Owner> pending) {
        if (!active || !listKnown) return List.of();
        List<Owner> selected = new ArrayList<>();
        for (Owner owner : owners.values()) {
            if (pending.contains(owner) || owner.phone == null || owner.hasSnapshot
                    && CellEnvironment.hasRecentMeasurement(owner.cells, now, REFRESH_AGE_MS)) continue;
            // Only coalesce optional refreshes of still-usable data. An empty/error/expired
            // result must not impose a 30s denial on the next real NFC request.
            if (owner.hasSnapshot && CellEnvironment.hasUsableMeasurement(owner.cells, now)
                    && owner.requestedAt >= 0 && now >= owner.requestedAt
                    && now - owner.requestedAt < REQUEST_RETRY_MS) continue;
            selected.add(owner);
        }
        // Freeze one opportunity per current missing owner. Replies never extend this list
        // or schedule a retry; a later real request is required for another opportunity.
        for (Owner owner : selected) owner.requestedAt = now;
        return List.copyOf(selected);
    }

    private boolean ready(Owner owner, long now) {
        // A successful bound request is a real owner snapshot even if passive registration failed.
        return owner.hasSnapshot && now >= owner.at && now - owner.at <= 120000;
    }

    void read(Bundle signals, Bundle times, Bundle diagnostics, long now, boolean refreshGlobal) {
        int ready = 0;
        for (Owner owner : owners.values()) if (ready(owner, now)) ready++;
        boolean complete = active && watching && listKnown && !owners.isEmpty() && ready == owners.size();
        List<CellInfo> projected;
        String source;
        String mode = complete ? "owners" : "global";
        if (complete) {
            projected = new ArrayList<>();
            for (Owner owner : owners.values()) { compareGlobal(owner, now); projected.addAll(owner.cells); }
            source = "订阅合并缓存";
        } else {
            if (refreshGlobal || !globalReadAttempted) readGlobal(now);
            // Binder may return a measurement made after this collection began. Validate
            // against the completed read, while retaining the CellInfo's own native clock.
            now = Math.max(now, SystemClock.elapsedRealtime());
            List<CellInfo> known = new ArrayList<>();
            for (Owner owner : owners.values()) if (owner.cells != null) known.addAll(owner.cells);
            // A full-radio cache owns its own membership. Only common identities may take a newer
            // owner measurement; an anonymous cache is never unioned with partial owner snapshots.
            projected = CellEnvironment.retainNewerMeasurements(globalCells, known, now);
            source = "全局缓存回退（" + fallbackReason(ready) + "）· " + globalStatus;
            if (active && listKnown && !CellEnvironment.hasUsableMeasurement(projected, now)) {
                List<CellInfo> partial = new ArrayList<>();
                for (Owner owner : owners.values()) if (ready(owner, now) && owner.cells != null)
                    partial.addAll(owner.cells);
                if (CellEnvironment.hasUsableMeasurement(partial, now)) {
                    // A missing SIM callback cannot hide another SIM's measured cells. Do not
                    // union anonymous membership or claim that the unknown subscriptions are empty.
                    projected = partial; mode = "partial";
                    source = "部分订阅实测（" + ready + "/" + owners.size() + "），其余未知 · " + globalStatus;
                }
            }
        }
        CellEnvironment.read(projected, signals, times, diagnostics, Math.max(now, SystemClock.elapsedRealtime()), source);
        diagnostics.putString("cellSourceMode", mode);
        diagnostics.putInt("cellOwnerCount", owners.size()); diagnostics.putInt("cellOwnerReady", ready);
    }

    private void readGlobal(long now) {
        // Failure/null is an attempted read too. Passive callbacks must not retry the same failed
        // binder read; a normal collection or topology change explicitly permits the next attempt.
        globalReadAttempted = true;
        try {
            if (globalPhone == null) globalPhone = context.getSystemService(TelephonyManager.class);
            if (globalPhone == null) { globalStatus = "电话服务不可用"; return; }
            List<CellInfo> cells = globalPhone.getAllCellInfo();
            if (cells == null) { globalStatus = "读取为null"; return; }
            List<CellInfo> copy = new ArrayList<>(cells);
            // Repeated reads of the platform cache cannot roll back a newer local measurement.
            globalCells = CellEnvironment.retainNewerMeasurements(copy, globalCells, Math.max(now, SystemClock.elapsedRealtime()));
            globalSerial++; globalStatus = "只读全radio缓存";
        } catch (RuntimeException e) { globalStatus = "读取失败：" + error(e); }
    }

    private String fallbackReason(int ready) {
        if (!listKnown || owners.isEmpty()) return listStatus;
        if (!watching) return watchStatus;
        return "订阅快照就绪 " + ready + "/" + owners.size();
    }

    String status() {
        StringBuilder result = new StringBuilder(listStatus);
        if (!watchStatus.isEmpty()) result.append(" · ").append(watchStatus);
        for (Owner owner : owners.values()) result.append(" · 订阅 ").append(owner.subscriptionId())
            .append(":").append(owner.status).append(owner.hasSnapshot ? " / 已应答" : " / 待快照");
        return result.toString();
    }

    void stop() {
        active = false; epoch++;
        if (subscriptions != null && watching) try { subscriptions.removeOnSubscriptionsChangedListener(subscriptionListener); }
        catch (RuntimeException ignored) {}
        watching = false; subscriptionListener = null;
        for (Owner owner : owners.values()) unregister(owner);
        owners.clear(); globalCells = null; globalReadAttempted = false; globalSerial++;
        monitorAt = -1; listKnown = false; hasInventory = false; listStatus = "已停止"; watchStatus = "";
    }

    private void unregister(Owner owner) {
        boolean registered = owner.listening; owner.listening = false;
        if (registered && owner.phone != null) try { owner.phone.unregisterTelephonyCallback(owner.callback); }
        catch (RuntimeException ignored) {}
        owner.cells = null; owner.hasSnapshot = false;
    }
    private static String error(Throwable error) { return error.getClass().getSimpleName(); }
}
