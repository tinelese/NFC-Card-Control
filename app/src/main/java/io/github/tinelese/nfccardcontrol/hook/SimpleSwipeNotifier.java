package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.ReloadGate;
import java.util.*;

/** Restores Xiaomi's notification only. Never calls activation, result parsers or learning callbacks. */
final class SimpleSwipeNotifier {
    private static final long CONTACT_MS = 10000, FALLBACK_DELAY_MS = 750;
    interface Host {
        boolean enabled();
        Context context();
        long contact();
        long started();
        String current();
        String pending();
        boolean eligible(String aid);
        Object card(String aid);
    }
    private final ClassLoader loader;
    private final ReloadGate gate;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> scheduled = new HashSet<>();
    private final Map<String,Runnable> pending = new HashMap<>();
    private long scheduledContact = -1;
    private volatile long publishedContact = -1, nativePublications, fallbackRequests, suppressed;
    private volatile String publishedAid = "", state = "等待普通门禁交易";
    private volatile boolean closed;
    SimpleSwipeNotifier(ClassLoader loader, ReloadGate gate, Host host) {
        this.loader = loader; this.gate = gate; this.host = host;
    }
    private boolean recent(long now) { return host.contact() > 0 && now >= host.started() && now - host.started() <= CONTACT_MS; }
    private String target() { return host.pending().isEmpty() ? host.current() : host.pending(); }
    private boolean ready(String aid, long contact, long now) {
        return !closed && host.enabled() && host.context() != null && contact == host.contact() && recent(now)
            && host.eligible(aid) && aid.equals(host.current()) && aid.equals(target());
    }
    synchronized void exchange(String aid, long at) {
        long contact = host.contact(), now = SystemClock.elapsedRealtime();
        long started = host.started();
        if (closed || contact <= 0 || at < started || at > now || now - at > 3000
                || now - started > CONTACT_MS - FALLBACK_DELAY_MS
                || !host.enabled() || !host.eligible(aid) || !aid.equals(target())) return;
        if (publishedContact == contact && aid.equals(publishedAid)) return;
        if (scheduledContact != contact) { cancelPending(); scheduledContact = contact; }
        if (!scheduled.add(aid)) return;
        // Let Xiaomi's parsed HCI path publish first; raw HCI may never produce that path.
        Runnable task = new Runnable() { @Override public void run() {
            synchronized (SimpleSwipeNotifier.this) {
                if (pending.get(aid) != this) return;
                if (!gate.enter()) { pending.remove(aid); scheduled.remove(aid); return; }
            }
            boolean requested = false;
            try {
                if (!ready(aid, contact, SystemClock.elapsedRealtime())) { state = "旧感应或目标已变化，未补发"; return; }
                if (publishedContact == contact && aid.equals(publishedAid)) { state = "原生简洁通知已发布，无需补发"; return; }
                Context context = host.context();
                if (!(Boolean) Reflect.call(loader.loadClass("f5.m"), "a", new Class<?>[]{Context.class}, context)) {
                    state = "小米简洁通知当前不可用（前台/锁屏支持/权限/开关），未强制显示"; return;
                }
                if ((Integer) Reflect.call(loader.loadClass("com.miui.tsmclient.util.n"), "a") > 0) {
                    state = "无线充电中，沿用原生简洁通知限制"; return;
                }
                Object card = host.card(aid);
                if (card == null) { state = "目标卡已移除，未补发"; return; }
                fallbackRequests++;
                Reflect.call(loader.loadClass("com.miui.tsmclient.util.l3"), "e", new Class<?>[]{Context.class,
                    loader.loadClass("com.miui.tsmclient.entity.CardInfo"), loader.loadClass("com.miui.tsmclient.hcievent.HciEventInfo")}, context, card, null);
                requested = true;
                state = "已请求小米原生简洁通知（交易已观察，非门控确认）";
            } catch (Exception e) { state = "简洁通知补发失败：" + e.getClass().getSimpleName(); }
            finally {
                synchronized (SimpleSwipeNotifier.this) {
                    // A transient unavailable/changed state may be retried on a new real
                    // exchange. Never schedule polling just to force the notification.
                    if (pending.remove(aid, this) && !requested && scheduledContact == contact
                            && !(publishedContact == contact && aid.equals(publishedAid))) scheduled.remove(aid);
                }
                gate.leave();
            }
        }};
        pending.put(aid, task);
        if (!main.postDelayed(task, FALLBACK_DELAY_MS)) { pending.remove(aid); scheduled.remove(aid); }
    }
    private String aid(Object card) {
        try { return String.valueOf(Reflect.call(card, "getAid")).toUpperCase(Locale.ROOT); }
        catch (Exception e) { return ""; }
    }
    /** Runs at Xiaomi's actual publish method, after its asynchronous card-art loading. */
    boolean allowPublication(Object card, Object hci) {
        String aid = aid(card);
        if (closed || !host.enabled() || !host.eligible(aid) || !recent(SystemClock.elapsedRealtime())) return true;
        if (!aid.equals(target())) { suppressed++; state = "忽略旧卡异步通知，目标已变化"; return false; }
        if (hci == null && publishedContact == host.contact() && aid.equals(publishedAid)) {
            suppressed++; state = "同次感应通知已发布，合并重复空结果通知"; return false;
        }
        return true;
    }
    synchronized void published(Object card) {
        String aid = aid(card);
        if (!closed && host.enabled() && host.eligible(aid) && aid.equals(target()) && recent(SystemClock.elapsedRealtime())) {
            publishedContact = host.contact(); publishedAid = aid; nativePublications++;
            Runnable task = pending.remove(aid);
            if (task != null) main.removeCallbacks(task);
            state = "小米简洁通知发布方法已执行；系统界面呈现待实机确认";
        }
    }
    Bundle status() {
        Bundle b = new Bundle(); b.putLong("islandPublished", nativePublications); b.putLong("islandFallback", fallbackRequests);
        b.putString("islandAid", publishedAid); b.putLong("islandContact", publishedContact);
        b.putLong("islandSuppressed", suppressed); b.putString("islandState", state); return b;
    }
    synchronized void cancelPending() {
        for (Runnable task : pending.values()) main.removeCallbacks(task);
        pending.clear(); scheduled.clear(); scheduledContact = -1;
    }
    synchronized void close() { closed = true; cancelPending(); main.removeCallbacksAndMessages(null); }
}
