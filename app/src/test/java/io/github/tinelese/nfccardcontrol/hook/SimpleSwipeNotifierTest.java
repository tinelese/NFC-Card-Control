package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.ReloadGate;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import java.time.Duration;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class SimpleSwipeNotifierTest {
    public static class Card { private final String aid; Card(String value) { aid=value; } public String getAid() { return aid; } }
    public static class Hci {}
    public static class Availability { static boolean value; public static boolean a(Context c) { return value; } }
    public static class Charging { static int value; public static int a() { return value; } }
    public static class Island {
        static int calls; static Object lastEvent;
        public static void e(Context c, Card card, Hci event) { calls++; lastEvent=event; }
    }
    private static class Host implements SimpleSwipeNotifier.Host {
        boolean enabled = true; long contact=1, started=SystemClock.elapsedRealtime(); String current="A", pending="";
        public boolean enabled() { return enabled; } public Context context() { return RuntimeEnvironment.getApplication(); }
        public long contact() { return contact; } public long started() { return started; }
        public String current() { return current; } public String pending() { return pending; }
        public boolean eligible(String aid) { return aid.equals("A") || aid.equals("B"); }
        public Object card(String aid) { return new Card(aid); }
    }
    private Host host; private SimpleSwipeNotifier notifier; private ReloadGate gate;
    @Before public void setup() {
        host=new Host(); gate=new ReloadGate(); Availability.value=true; Charging.value=0; Island.calls=0; Island.lastEvent=new Object();
        notifier=new SimpleSwipeNotifier(new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch(name) {
                    case "f5.m" -> Availability.class;
                    case "com.miui.tsmclient.util.n" -> Charging.class;
                    case "com.miui.tsmclient.util.l3" -> Island.class;
                    case "com.miui.tsmclient.entity.CardInfo" -> Card.class;
                    case "com.miui.tsmclient.hcievent.HciEventInfo" -> Hci.class;
                    default -> super.loadClass(name);
                };
            }
        },gate,host);
    }
    @After public void cleanup() { notifier.close(); }
    private void settle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800)); }
    private void exchange(String aid) { notifier.exchange(aid,SystemClock.elapsedRealtime()); }
    private java.util.Map<?,?> pending() throws Exception {
        var field = SimpleSwipeNotifier.class.getDeclaredField("pending"); field.setAccessible(true);
        return (java.util.Map<?,?>) field.get(notifier);
    }
    @Test public void lastEligibleExchangeStillPublishesButExpiredOpportunityQueuesNothing() throws Exception {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9250));
        exchange("A"); assertEquals(1, pending().size());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(750)); assertEquals(1, Island.calls);
        host.contact++; host.started = SystemClock.elapsedRealtime();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9251));
        exchange("A"); assertTrue(pending().isEmpty()); settle(); assertEquals(1, Island.calls);
    }
    @Test public void staleDequeuedTaskCannotPublishOrReleaseReplacementForSameAid() throws Exception {
        exchange("A"); Runnable old = (Runnable)pending().get("A");
        notifier.cancelPending(); exchange("A");
        Object current = pending().get("A"); assertNotSame(old, current);
        old.run(); assertEquals(0, Island.calls); assertSame(current, pending().get("A"));
        settle(); assertEquals(1, Island.calls);
    }
    @Test public void rawTargetExchangeRestoresOnlyNotificationWithNullResult() {
        exchange("A"); settle(); assertEquals(1,Island.calls); assertNull(Island.lastEvent);
        assertEquals(1,notifier.status().getLong("islandFallback"));
        for(int i=0;i<10;i++) exchange("A"); settle(); assertEquals(1,Island.calls);
    }
    @Test public void activationAloneNeverRequestsAResultNotification() {
        host.current="B"; settle(); assertEquals(0,Island.calls);
    }
    @Test public void nativePublishedNotificationSuppressesFallbackAndAllowsRealHciUpgrade() {
        exchange("A"); assertTrue(notifier.allowPublication(new Card("A"),null)); notifier.published(new Card("A"));
        settle(); assertEquals(0,Island.calls);
        assertFalse(notifier.allowPublication(new Card("A"),null));
        assertTrue(notifier.allowPublication(new Card("A"),new Hci()));
    }
    @Test public void nativePublicationActuallyRemovesTimerAndLaterExchangeDoesNotRecreateIt() throws Exception {
        var f=SimpleSwipeNotifier.class.getDeclaredField("pending");f.setAccessible(true);
        var h=SimpleSwipeNotifier.class.getDeclaredField("main");h.setAccessible(true);
        exchange("A");
        Runnable task=(Runnable)((java.util.Map<?,?>)f.get(notifier)).get("A");
        assertTrue(((Handler)h.get(notifier)).hasCallbacks(task));
        notifier.published(new Card("A"));
        assertFalse(((Handler)h.get(notifier)).hasCallbacks(task));
        exchange("A");assertTrue(((java.util.Map<?,?>)f.get(notifier)).isEmpty());
        settle();assertEquals(0,Island.calls);
    }
    @Test public void transientUnavailableUiCanRetryOnAnotherRealExchangeInSameContact() {
        Availability.value=false;exchange("A");settle();assertEquals(0,Island.calls);
        Availability.value=true;settle();assertEquals("No polling while waiting",0,Island.calls);
        exchange("A");settle();assertEquals(1,Island.calls);
        exchange("A");settle();assertEquals(1,Island.calls);
    }
    @Test public void cancellingPendingNotificationDoesNotDisableFutureContact() {
        exchange("A");notifier.cancelPending();settle();assertEquals(0,Island.calls);
        host.contact++;host.started=SystemClock.elapsedRealtime();host.current="B";
        exchange("B");settle();assertEquals(1,Island.calls);
    }
    @Test public void oldCardImageCallbackCannotOverwriteNewTargetNotification() {
        exchange("A"); host.pending="B";
        assertFalse(notifier.allowPublication(new Card("A"),null));
        host.current="B"; exchange("B"); settle(); assertEquals(1,Island.calls);
        notifier.published(new Card("B")); assertFalse(notifier.allowPublication(new Card("A"),new Hci()));
    }
    @Test public void newContactAndRetirementInvalidateQueuedFallbacks() {
        exchange("A"); host.contact++; settle(); assertEquals(0,Island.calls);
        exchange("A"); assertTrue(gate.retire()); settle(); assertEquals(0,Island.calls);
    }
    @Test public void unavailableNativeUiAndChargingDoNotForceAnIsland() {
        Availability.value=false; exchange("A"); settle(); assertEquals(0,Island.calls);
        host.contact++; Availability.value=true; Charging.value=1; exchange("A"); settle(); assertEquals(0,Island.calls);
    }
    @Test public void protectedTrafficDisabledModuleAndCloseKeepNativeBehavior() {
        exchange("BANK"); settle(); assertEquals(0,Island.calls);
        assertTrue(notifier.allowPublication(new Card("BANK"),new Hci()));
        exchange("A"); host.enabled=false; settle(); assertEquals(0,Island.calls);
        assertTrue(notifier.allowPublication(new Card("B"),null));
        host.enabled=true; host.contact++; exchange("A"); notifier.close(); settle(); assertEquals(0,Island.calls);
    }
    @Test public void staleOrFutureExchangeDoesNotWakeScreen() {
        notifier.exchange("A",SystemClock.elapsedRealtime()+1); settle(); assertEquals(0,Island.calls);
        notifier.exchange("A",host.started-1); settle(); assertEquals(0,Island.calls);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11)); exchange("A"); settle(); assertEquals(0,Island.calls);
    }
}
