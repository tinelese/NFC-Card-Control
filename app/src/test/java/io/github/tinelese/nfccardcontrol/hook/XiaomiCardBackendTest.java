package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.os.*;
import java.util.*;
import java.util.concurrent.Executor;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class XiaomiCardBackendTest {
    public interface Api { boolean o3(Intent intent); }
    public static class Stub { public static Api d4(IBinder binder) { return (Api) binder; } }
    // Deliberately private: invoking its public method via its public interface must still work.
    private static class PrivateService extends Binder implements Api {
        int calls; Intent request;
        @Override public boolean o3(Intent intent) { calls++; request = intent; return true; }
    }
    public static class Card extends SimpleSwipeFlowTest.Card {
        static boolean secure;
        Card(String aid) { super(aid); }
        public String getCardId(){return "card-"+aid;}
        @Override public boolean isSecure() { return secure; }
        public boolean isQrBankCard() { return false; }
        public boolean isBLECarKeyCard() { return false; }
        public Terminal getTerminal() { return new Terminal(); }
    }
    public static class Terminal { static int reads; public Map<String, State> getCardActivationState(String aid) { reads++;return Map.of(aid, new State()); } }
    public static class State { public byte[] toBytes() { return new byte[]{7, 1}; } }
    public static class Manager {
        public static Manager getInstance(Context c) { return new Manager(); }
        public List<Card> getLocalCards() { return List.of(new Card("A00001")); }
    }
    public static class Prefs { static String selected; public static void v(Context c, Card card, boolean landscape) { selected=card.aid; }
        static final Map<String,String> recent=new java.util.HashMap<>();static int writes;
        public static String j(Context c,String key,String fallback){return recent.getOrDefault(key,fallback);}
        public static void r(Context c,String key,String value){writes++;recent.put(key,value);}
    }
    @Test public void chipConfirmedSelectionUpdatesWalletBeforeReopeningOnlyOnce()throws Exception {
        BindingContext c=new BindingContext();WalletRuntime wallet=new WalletRuntime(host);Prefs.recent.clear();Prefs.writes=0;
        try(var session=new XiaomiCardBackend(c,host,wallet).connect("A00001")){
            assertTrue(session.activate());assertTrue(Prefs.recent.isEmpty());session.verify();session.verify();
            assertEquals(Map.of("key_last_card","card-A00001","key_last_mifare_card","A00001"),Prefs.recent);
            assertEquals(2,Prefs.writes);
        }
    }
    @Test public void nativeChoiceWinsBeforeDelayedRead()throws Exception {
        BindingContext c=new BindingContext();WalletRuntime wallet=new WalletRuntime(host);Prefs.recent.clear();Prefs.writes=0;
        try(var session=new XiaomiCardBackend(c,host,wallet).connect("A00001")){
            assertTrue(session.activate());wallet.smart.activation("ABCD",0,"ENABLE_PAY");session.verify();
            assertTrue(Prefs.recent.isEmpty());assertEquals(0,Prefs.writes);
        }
    }
    private static class BindingContext extends ContextWrapper {
        boolean allow = true, nullBinding; int binds, unbinds; Intent intent;
        PrivateService service = new PrivateService();
        BindingContext() { super(RuntimeEnvironment.getApplication()); }
        @Override public Context getApplicationContext() { return this; }
        @Override public boolean bindService(Intent i, int flags, Executor callback, ServiceConnection connection) {
            binds++; intent = i;
            if (!allow) return false;
            callback.execute(() -> { if (nullBinding) connection.onNullBinding(i.getComponent()); else connection.onServiceConnected(i.getComponent(), service); });
            return true;
        }
        @Override public void unbindService(ServiceConnection connection) { unbinds++; }
    }
    private final ClassLoader host = new ClassLoader(getClass().getClassLoader()) {
        @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
            return switch (name) {
                case "com.miui.tsmclient.service.a2" -> Api.class;
                case "com.miui.tsmclient.service.a2$a" -> Stub.class;
                case "com.miui.tsmclient.entity.CardInfoManager" -> Manager.class;
                case "com.miui.tsmclient.entity.CardInfo" -> Card.class;
                case "com.miui.tsmclient.util.w2" -> Prefs.class;
                default -> super.loadClass(name);
            };
        }
    };
    @Before public void setup() { Card.secure = false;Terminal.reads=0;Prefs.selected="old"; }
    @Test public void realConnectionCallsPublicInterfaceOnPrivateBinderWithoutPageOrUnlock() throws Exception {
        BindingContext c = new BindingContext(); WalletRuntime runtime = new WalletRuntime(host);
        org.robolectric.Shadows.shadowOf(c.getSystemService(android.app.KeyguardManager.class)).setKeyguardLocked(true);
        try (ActivationController.Session session = new XiaomiCardBackend(c, host, runtime).connect("A00001")) {
            assertEquals("com.miui.tsmclient.service.InternalDaemonService", c.intent.getComponent().getClassName());
            assertTrue(session.activate()); assertEquals(1, c.service.calls);
            assertTrue(c.service.request.getBooleanExtra("guardRF", false));
            assertEquals("A00001", ((Card) c.service.request.getParcelableExtra("card_info")).aid);
            assertEquals("ACTIVATED", session.verify().getString("chipState"));
        }
        assertEquals(1, c.binds); assertEquals(1, c.unbinds);
    }
    @Test public void nullBindingIsUnboundAndNeverExecutes() throws Exception {
        BindingContext c = new BindingContext(); c.nullBinding = true;
        assertThrows(IllegalStateException.class, () -> new XiaomiCardBackend(c, host, new WalletRuntime(host)).connect("A00001"));
        assertEquals(1, c.unbinds); assertEquals(0, c.service.calls);
    }
    @Test public void bindRejectionIsNotMistakenForAConnection() {
        BindingContext c = new BindingContext(); c.allow = false;
        assertThrows(IllegalStateException.class, () -> new XiaomiCardBackend(c, host, new WalletRuntime(host)).connect("A00001"));
        assertEquals(0, c.unbinds); assertEquals(0, c.service.calls);
    }
    @Test public void secureCardCannotEnterHeadlessBackendEvenWhenUnlocked() {
        Card.secure = true; BindingContext c = new BindingContext();
        assertThrows(SecurityException.class, () -> new XiaomiCardBackend(c, host, new WalletRuntime(host)).connect("A00001"));
        assertEquals(0, c.binds);
    }
    @Test public void securityFlagIsRecheckedAfterBinding() throws Exception {
        BindingContext c = new BindingContext();
        try (ActivationController.Session session = new XiaomiCardBackend(c, host, new WalletRuntime(host)).connect("A00001")) {
            Card.secure = true; assertThrows(SecurityException.class, session::activate);
        }
        assertEquals(0, c.service.calls); assertEquals(1, c.unbinds);
    }
    @Test public void passiveDaemonRecordSynchronizesDefaultWithoutOpeningChip() throws Exception {
        BindingContext c=new BindingContext();
        android.provider.Settings.Secure.putString(c.getContentResolver(),"TSM_CARD_ACTIVATE_RECORD","A00001,MIFARE,123456");
        try(ActivationController.Session session=new XiaomiCardBackend(c,host,new WalletRuntime(host)).connect("A00001")) {
            assertTrue(session.activate());Bundle result=session.observe();
            assertTrue(result.getBoolean("nativeRecordMatches"));assertTrue(result.getBoolean("walletCacheUpdated"));
            assertEquals("A00001",Prefs.selected);assertEquals(0,Terminal.reads);
        }
    }
    @Test public void conflictingDaemonRecordCannotOverwriteNewerNativeChoice() throws Exception {
        BindingContext c=new BindingContext();
        android.provider.Settings.Secure.putString(c.getContentResolver(),"TSM_CARD_ACTIVATE_RECORD","A00002,MIFARE,123456");
        try(ActivationController.Session session=new XiaomiCardBackend(c,host,new WalletRuntime(host)).connect("A00001")) {
            Bundle result=session.observe();assertFalse(result.getBoolean("nativeRecordMatches"));
            assertEquals("old",Prefs.selected);assertEquals(0,Terminal.reads);
        }
    }
}
