package io.github.tinelese.nfccardcontrol.hook;

import android.content.Intent;
import android.view.View;
import android.view.ViewTreeObserver;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.WalletShortcut;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;

/** Main thread only. The wallet owns the page and the controller owns activation. */
final class SwipePage implements ViewTreeObserver.OnWindowFocusChangeListener, View.OnAttachStateChangeListener, ViewTreeObserver.OnGlobalLayoutListener {
    private final WeakReference<Object> fragment;
    private final WeakReference<View> stack;
    private final String adapterType;
    private String shown = "";
    private long shownTap = -1, rememberedTap = -1;
    private String remembered = "";
    private int shownPosition = -1, shownCount;
    private WeakReference<Object> shownAdapter;
    private Bindings bindings;
    private record Bindings(Method move,Method finish,Method bind,Method balance,Method keys,
                            Method car,Method layer,Method access) {}
    void listChanged() { shownTap = -1; }
    boolean live() { return fragment.get() != null && stack.get() != null && !detached; }
    private volatile boolean detached;
    private final Runnable attached;
    private final boolean automatic;
    boolean automatic() { return automatic; }
    private boolean released;
    private Runnable pending;

    void release() {
        released = true;
        detached = true;
        cancel();
        View view = stack.get();
        if (view != null) view.removeOnAttachStateChangeListener(this);
    }
    void cancel() {
        View view = stack.get();
        if (view != null && pending != null) {
            ViewTreeObserver observer = view.getViewTreeObserver();
            if (observer.isAlive()) {
                observer.removeOnWindowFocusChangeListener(this);
                observer.removeOnGlobalLayoutListener(this);
            }
        }
        pending = null;
    }
    @Override public void onViewDetachedFromWindow(View view) { detached = true; cancel(); }
    @Override public void onViewAttachedToWindow(View view) {
        if (released || view != stack.get()) return;
        detached = false;
        if (pending == null) attached.run(); else onWindowFocusChanged(view.hasWindowFocus());
    }
    @Override public void onGlobalLayout() { onWindowFocusChanged(true); }
    @Override public void onWindowFocusChanged(boolean focused) {
        if (!focused || pending == null) return;
        View view = stack.get();
        if (view == null || !view.isAttachedToWindow() || !view.hasWindowFocus() || !view.isShown()) return;
        Runnable work = pending;
        cancel();
        work.run();
    }

    private SwipePage(Object owner, View view, String type, Runnable onAttach, boolean automatic) {
        this.automatic = automatic;
        attached = onAttach;
        fragment = new WeakReference<>(owner);
        stack = new WeakReference<>(view);
        adapterType = type;
        view.addOnAttachStateChangeListener(this);
    }

    static SwipePage open(ClassLoader loader, Object owner, Intent intent, Runnable onAttach) throws Exception {
        if (owner == null || intent == null) return null;
        String source = intent.getStringExtra("event_source");
        boolean rf = "key_rf_on".equals(source) && "com.miui.nfc.action.RF_ON".equals(intent.getStringExtra("event_source_type"));
        boolean power = "double_click_power".equals(source) && !intent.hasExtra("event_source_type");
        if ((!rf && !power) || !WalletShortcut.DOUBLE_CLICK.equals(intent.getAction())
                || !Contract.WALLET.equals(intent.getPackage()) || intent.getData() != null || intent.getSelector() != null
                || intent.hasExtra("aid") || intent.hasExtra("card_group_id") || intent.hasExtra("selected_card")
                || intent.hasExtra("com.miui.nfc.extras.AID") || intent.hasExtra("com.miui.nfc.extras.DATA")
                || intent.hasExtra("extra_hci_event_info") || (intent.hasExtra("need_auth")
                && !Boolean.FALSE.equals(intent.getExtras().get("need_auth")))) return null;
        var component = intent.getComponent();
        if (component != null && (!Contract.WALLET.equals(component.getPackageName())
                || !(Contract.WALLET+".ui.quick.DoubleClickActivity").equals(component.getClassName()))) return null;
        Object view = Reflect.fieldByType(owner,loader.loadClass(WalletRuntime.STACK).getName());
        return view instanceof View stack ? new SwipePage(owner,stack,loader.loadClass(WalletRuntime.ADAPTER).getName(),onAttach,rf) : null;
    }
    boolean owns(Object owner) { return owner != null && fragment.get() == owner; }
    private static Method method(Object target,String name,Class<?>... types) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name,types);
        method.setAccessible(true);
        return method;
    }
    boolean display(ClassLoader loader, String aid, long tap, boolean submitted, BooleanSupplier valid, Runnable onReady) throws Exception {
        Object owner = fragment.get(); View view = stack.get();
        if (owner == null || view == null || detached || !valid.getAsBoolean()) return false;
        if (!view.isAttachedToWindow() || !view.hasWindowFocus() || !view.isShown()) {
            if (pending == null) {
                pending = onReady;
                view.getViewTreeObserver().addOnWindowFocusChangeListener(this);
                view.getViewTreeObserver().addOnGlobalLayoutListener(this);
            }
            return false;
        }
        cancel();
        if (!view.isShown()) return false;
        Object adapter = Reflect.fieldByType(view,adapterType);
        if (adapter == null) return false;
        int selected = (Integer)Reflect.call(view,"getSelectedCardPosition");
        boolean waiting = (Boolean)Reflect.call(view,"I");
        int count = (Integer)Reflect.call(adapter,"getCount");
        if (count <= 0) return false;
        if (!waiting && selected == shownPosition && shownTap == tap && shown.equals(aid)
                && shownCount == count && shownAdapter != null && shownAdapter.get() == adapter
                && (!submitted || rememberedTap == tap && remembered.equals(aid))) return false;
        int target = -1;
        Object selectedCard = null;
        for (int i=0;i<count;i++) {
            Object item = Reflect.call(adapter,"getItem",new Class<?>[]{int.class},i);
            if (item == null) continue;
            Object card = Reflect.call(item,"a");
            if (card == null || !aid.equalsIgnoreCase((String)Reflect.call(card,"getAid"))) continue;
            if (target >= 0 || !XiaomiCardBackend.eligible(card)) return false;
            target = i;
            selectedCard = card;
        }
        if (target < 0) return false;
        // Resolve the full UI contract before touching the stack. M changes its
        // visible position without the second activation issued by N / P.
        if (bindings == null) bindings = new Bindings(method(view,"M",int.class),method(owner,"M6",boolean.class),
                method(owner,"b9"),method(owner,"W6",boolean.class),method(owner,"Y6",boolean.class),
                method(owner,"X6",boolean.class),method(owner,"t8"),method(owner,"n8",boolean.class));
        if (!valid.getAsBoolean() || !view.hasWindowFocus() || !view.isAttachedToWindow()
                || !view.isShown() || adapter != Reflect.fieldByType(view,adapterType)) return false;
        boolean refresh = waiting || selected != target || !shown.equals(aid)
                || shownPosition != target || shownAdapter != null && shownAdapter.get() != adapter;
        if (refresh) {
            // M is a no-op at an unchanged index. Finish the native waiting
            // animation by laying out that card without a selection callback.
            Method settle = waiting && selected == target ? method(view,"y") : null;
            if (waiting) bindings.finish.invoke(owner,false);
            if (selected != target) bindings.move.invoke(view,target);
            else if (settle != null) settle.invoke(view);
            bindings.bind.invoke(owner);
            bindings.balance.invoke(owner,true); bindings.keys.invoke(owner,true); bindings.car.invoke(owner,true);
            bindings.layer.invoke(owner); bindings.access.invoke(owner,true);
        }
        // Mirror only the presenter's last-used bookkeeping. S8 also starts
        // another hardware activation and must not be invoked here.
        if (submitted && (rememberedTap != tap || !remembered.equals(aid)) && valid.getAsBoolean()
                && view.hasWindowFocus() && view.isAttachedToWindow() && view.isShown()
                && adapter == Reflect.fieldByType(view,adapterType)
                && target == (Integer)Reflect.call(view,"getSelectedCardPosition")) {
            Object presenter=Reflect.fieldByType(owner,loader.loadClass("com.miui.tsmclient.presenter.m0").getName());
            if (presenter != null && valid.getAsBoolean()) {
                Reflect.call(presenter,"changeLastUsedCard",new Class<?>[]{loader.loadClass("com.miui.tsmclient.entity.CardInfo")}, selectedCard);
                rememberedTap = tap; remembered = aid;
            }
        }
        shown = aid; shownTap = tap; shownPosition = target; shownCount = count;
        shownAdapter = new WeakReference<>(adapter);
        return refresh;
    }
}
