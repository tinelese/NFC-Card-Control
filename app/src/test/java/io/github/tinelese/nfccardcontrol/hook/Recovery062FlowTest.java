package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Recovery062FlowTest {
    private final Review060RegressionTest f=new Review060RegressionTest();
    public static class NotAvailable { public static boolean a(Context c){return false;} }
    public static class Cache extends Review060RegressionTest.Prefs {
        static String selected;
        public static void v(Context c,SimpleSwipeFlowTest.Card card,boolean landscape){selected=card.aid;}
    }
    @Before public void setup() throws Exception {
        f.setup();Cache.selected=A;
        ClassLoader parent=(ClassLoader)get(f.smart,"loader");
        set(f.smart,"loader",new ClassLoader(parent){
            @Override public Class<?> loadClass(String name)throws ClassNotFoundException{
                return switch(name){
                    case "f5.m" -> NotAvailable.class;
                    case "com.miui.tsmclient.util.w2" -> Cache.class;
                    case "com.miui.tsmclient.entity.CardInfo" -> SimpleSwipeFlowTest.Card.class;
                    default -> parent.loadClass(name);
                };
            }
        });
    }
    @After public void cleanup(){f.cleanup();}
    @Test public void completingRequestMustNotDiscardQueuedNativeCacheSynchronization() throws Exception {
        set(f.smart,"expectedAuto",B);f.smart.activation(B,0,"ENABLE_PAY");
        set(f.smart,"expectedAuto","");f.idle();
        assertEquals(B,Cache.selected);
    }
    @Test public void secondTapStillExecutesWhenXiaomiUiAvailabilityReturnsFalse() throws Exception {
        AtomicInteger calls=new AtomicInteger();
        ActivationController controller=new ActivationController(f.context.getSharedPreferences("recovery062",0),f.wallet.gate,aid->new ActivationController.Session(){
            public boolean activate(){calls.incrementAndGet();return true;}
            public Bundle verify(){return new Bundle();}
            public void close(){}
        },"test");set(f.wallet,"activationController",controller);
        long now=SystemClock.elapsedRealtime();TapExplorer explorer=(TapExplorer)get(f.smart,"explorer");
        explorer.begin(now,A,(SmartEngine.Frame)get(f.smart,"frame"),false);explorer.transaction();explorer.off(now);
        ((RfSession)get(f.smart,"rfSession")).finish();set(f.smart,"rfActive",false);f.waitMs(500);
        f.smart.nfcIntent(f.context,new Intent("com.miui.nfc.action.RF_ON"));f.idle();f.waitMs(TapExplorer.RETRY_OBSERVE_MS);
        ((ExecutorService)get(controller,"worker")).submit(()->{}).get(5,TimeUnit.SECONDS);f.idle();
        assertFalse((Boolean)get(f.smart,"simpleTap"));assertEquals(1,calls.get());
    }
    @Test public void disappearingProtocolFeatureCannotResetShortRetryWithSameCell() {
        TapExplorer explorer=new TapExplorer();
        var old=new SmartEngine.Frame(Map.of("r:previous",-40,"t:region",-92),Set.of(),1000,9);
        var next=new SmartEngine.Frame(Map.of("t:region",-96),Set.of(),3000,9);
        explorer.begin(1000,A,old,false);explorer.transaction();explorer.off(2000);explorer.begin(3000,A,next,false);
        assertEquals(B,explorer.next(3350,A,List.of(A,B),next,false,false));
    }
    @Test public void rfPopupGuardOnlyOwnsOrdinarySimpleSwipeFallback() throws Exception {
        android.provider.Settings.Secure.putInt(f.context.getContentResolver(),"key_simple_card_swipe_switch",1);
        Intent rf=new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET)
            .putExtra("event_source","key_rf_on").putExtra("event_source_type","com.miui.nfc.action.RF_ON");
        assertTrue(f.smart.suppressRfPopup("RF_ON",rf));
        assertFalse(f.smart.suppressRfPopup("TRANSACTION",rf));
        assertFalse(f.smart.suppressRfPopup("RF_ON",new Intent(rf).putExtra("event_source","double_click_power")));
        set(f.smart,"actual","protected");assertFalse(f.smart.suppressRfPopup("RF_ON",rf));
        set(f.smart,"actual",A);set(f.smart,"manualUntil",SystemClock.elapsedRealtime()+1000);assertTrue(f.smart.suppressRfPopup("RF_ON",rf));
        set(f.smart,"manualUntil",0L);android.provider.Settings.Secure.putInt(f.context.getContentResolver(),"key_simple_card_swipe_switch",0);
        assertFalse(f.smart.suppressRfPopup("RF_ON",rf));
    }
    @Test public void newerManualChoiceWinsOverQueuedCacheUpdate() throws Exception {
        set(f.smart,"expectedAuto",B);f.smart.activation(B,0,"ENABLE_PAY");
        // A manual intent alone is not an observed hardware state. Its successful native
        // callback must supersede B before B's already queued cache synchronization runs.
        f.smart.manual(A);f.smart.activation(A,0,"ENABLE_PAY");f.idle();
        assertEquals(A,f.smart.cardState().aid());assertEquals(A,Cache.selected);
    }
}
