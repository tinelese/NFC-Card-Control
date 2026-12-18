package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import android.telephony.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import java.lang.reflect.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.robolectric.Shadows.shadowOf;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36, shadows=CellTestSubscriptions.class)
public class CellCallbackFlowTest {
    private SystemEnvironment collector;
    private TelephonyManager phone;
    private Object get(String name) throws Exception { Field f=SystemEnvironment.class.getDeclaredField(name);f.setAccessible(true);return f.get(collector); }
    private void set(String name,Object value) throws Exception { Field f=SystemEnvironment.class.getDeclaredField(name);f.setAccessible(true);f.set(collector,value); }
    private void invoke(String name) throws Exception { Method m=SystemEnvironment.class.getDeclaredMethod(name);m.setAccessible(true);m.invoke(collector); }
    private void idle(){try { shadowOf(((Handler)get("handler")).getLooper()).idle(); } catch(Exception e){throw new AssertionError(e);} }
    static CellInfoLte cell(long at,int id,int rsrp) {
        return CellInfoLteBuilder.newBuilder().setTimeStampNanos(at*1000000)
            .setCellIdentity(CellIdentityLteBuilder.newBuilder().setMcc("460").setMnc("00").setTac(1).setCi(id).build())
            .setCellSignalStrength(CellSignalStrengthLteBuilder.newBuilder().setRsrp(rsrp).build()).build();
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(300));
        phone=CellTestSubscriptions.activateSingle(RuntimeEnvironment.getApplication());
        collector=new SystemEnvironment(RuntimeEnvironment.getApplication());
        shadowOf(((Handler)get("handler")).getLooper()).pause();
        set("reply",new ResultReceiver(new Handler(Looper.getMainLooper())));
        invoke("monitorCells");idle();
        CellTestSubscriptions.listener(phone);
    }
    @After public void cleanup(){assertTrue(collector.retire());}
    @Test public void callbackDataReplacesOnlyCellsEvenWhenCacheIsEmptyAndBleIsRunning() throws Exception {
        shadowOf(phone).setAllCellInfo(List.of());
        long now=SystemClock.elapsedRealtime();Bundle packet=new Bundle(),signals=new Bundle(),times=new Bundle();
        signals.putInt("w:old",-55);times.putLong("w:old",now-20000);signals.putInt("t:obsolete",-80);times.putLong("t:obsolete",now-10000);
        packet.putBundle("signals",signals);packet.putBundle("signalTimes",times);set("packet",packet);set("scanning",true);
        var callback=CellTestSubscriptions.listener(phone);callback.onCellInfoChanged(List.of(cell(now-500,2,-90)));idle();
        Bundle actual=(Bundle)get("packet");assertEquals(1,actual.getInt("cellCount"));
        assertEquals(-90,actual.getBundle("signals").getInt("t:lte:460:00:1:2"));assertFalse(actual.getBundle("signals").containsKey("t:obsolete"));
        assertEquals(now-20000,actual.getBundle("signalTimes").getLong("w:old"));
        set("scanning",false);
    }
    @Test public void emptyNullInvalidAndExpiredListsProduceDistinctDiagnostics() {
        long now=SystemClock.elapsedRealtime();Bundle signals=new Bundle(),times=new Bundle(),out=new Bundle();
        CellEnvironment.read(null,signals,times,out,now,"callback");assertEquals(-1,out.getInt("cellReceived"));
        CellEnvironment.read(List.of(),signals,times,out,now,"callback");assertEquals(0,out.getInt("cellReceived"));
        CellEnvironment.read(List.of(cell(now-121000,1,-80),cell(now-1000,Integer.MAX_VALUE,-80),cell(now-1000,2,-90)),signals,times,out,now,"callback");
        assertEquals(3,out.getInt("cellReceived"));assertEquals(1,out.getInt("cellStale"));assertEquals(1,out.getInt("cellInvalid"));assertEquals(1,out.getInt("cellCount"));
        assertEquals(1000,out.getLong("cellAge"));
    }
    @Test public void missingCacheRequestsUpdateOnceAndConsumesReturnedCells() throws Exception {
        shadowOf(phone).setCallbackCellInfos(List.of(cell(SystemClock.elapsedRealtime(),2,-90)));
        long before=(long)get("cellCallbacks");
        invoke("requestCellsIfMissing");idle();assertEquals(1,((Bundle)get("packet")).getInt("cellCount"));
        long at=(Long)get("cellUpdateAt");invoke("requestCellsIfMissing");assertEquals(at,get("cellUpdateAt"));
        assertEquals(before+1,get("cellCallbacks"));
    }
    @Test public void callbackAfterStopDoesNotRepopulateClearedEnvironment() throws Exception {
        var callback=CellTestSubscriptions.listener(phone);long before=(long)get("cellCallbacks");
        callback.onCellInfoChanged(List.of(cell(SystemClock.elapsedRealtime(),2,-90)));invoke("stopCells");idle();
        assertEquals(before,get("cellCallbacks"));
        assertFalse(((Bundle)get("packet")).getBundle("signals").containsKey("t:lte:460:00:1:2"));
    }
    @Test public void callbackFromPreviousRegistrationCannotOverwriteRestartedListener() throws Exception {
        var old=CellTestSubscriptions.listener(phone);
        invoke("stopCells");invoke("monitorCells");idle();
        var current=CellTestSubscriptions.listener(phone);assertNotSame(old,current);
        current.onCellInfoChanged(List.of(cell(SystemClock.elapsedRealtime(),3,-80)));idle();
        long callbacks=(long)get("cellCallbacks");
        old.onCellInfoChanged(List.of(cell(SystemClock.elapsedRealtime(),2,-90)));idle();
        assertEquals(callbacks,get("cellCallbacks"));
        Bundle signals=((Bundle)get("packet")).getBundle("signals");
        assertTrue(signals.containsKey("t:lte:460:00:1:3"));assertFalse(signals.containsKey("t:lte:460:00:1:2"));
    }
}
