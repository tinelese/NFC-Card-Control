package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.RfSession;
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import java.lang.reflect.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class ReviewRegressionTest {
    private static Object get(Object target, String name) throws Exception {
        Field f=target.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(target);
    }
    private static void set(Object target, String name, Object value) throws Exception {
        Field f=target.getClass().getDeclaredField(name); f.setAccessible(true); f.set(target,value);
    }
    public static class Card { public String getAid() { return "A"; } }
    @Test public void pendingNativeDeliveryMustNotBecomeAllowedAcrossReload() throws Exception {
        WalletRuntime old=new WalletRuntime(getClass().getClassLoader());
        set(old.smart,"enabled",true); set(old.smart,"tapSerial",1L);
        set(old.smart,"deliveryTap",1L); set(old.smart,"deliveryAid","A");
        RfSession rf=(RfSession)get(old.smart,"rfSession");
        long now=SystemClock.elapsedRealtime(); rf.begin(now); assertTrue(rf.claim(now)); rf.transaction();
        NfcModule module=new NfcModule(); set(module,"runtime",old);
        HotReloadingParam reload=(HotReloadingParam)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{HotReloadingParam.class},(p,m,a)->null);
        boolean accepted=module.onHotReloading(reload);
        WalletRuntime replacement=new WalletRuntime(getClass().getClassLoader());
        boolean delivered=replacement.smart.deliverChoice(new Card());
        System.out.println("reloadAccepted="+accepted+", staleNativeDeliveryAllowed="+delivered);
        assertFalse("A pending callback after TRANSACTION must be blocked or reload must be deferred",accepted && delivered);
    }
    private static class EmptyServices extends ContextWrapper {
        int reads;
        EmptyServices(Context c) { super(c); }
        @Override public Object getSystemService(String name) { reads++; return null; }
    }
    @Test public void clearMustInvalidateCollectorBurstWindow() throws Exception {
        EmptyServices c=new EmptyServices(RuntimeEnvironment.getApplication());
        SystemEnvironment collector=new SystemEnvironment(c);
        try {
            set(collector,"reply",new ResultReceiver(null));
            Method collect=SystemEnvironment.class.getDeclaredMethod("collect",boolean.class); collect.setAccessible(true);
            collect.invoke(collector,false);
            assertTrue(((Bundle)get(collector,"packet")).containsKey("capturedAt"));
            BroadcastReceiver receiver=(BroadcastReceiver)get(collector,"receiver");
            receiver.onReceive(c,new Intent(EnvironmentProvider.REQUEST).putExtra("clear",true));
            shadowOf(((Handler)get(collector,"handler")).getLooper()).idle();
            set(collector,"reply",new ResultReceiver(null));
            collect.invoke(collector,false);
            Bundle packet=(Bundle)get(collector,"packet");
            System.out.println("afterClearPassiveReads="+get(collector,"passiveReads")+", hasCaptureTime="+packet.containsKey("capturedAt"));
            assertTrue("Immediate collection after clear must produce a new observation",packet.containsKey("capturedAt"));
        } finally { assertTrue(collector.retire()); }
    }
}
