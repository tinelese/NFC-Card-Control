package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class CellCapture0964Test {
    private static Object component(Object captured, String name) throws Exception {
        Method m = captured.getClass().getDeclaredMethod(name); m.setAccessible(true); return m.invoke(captured);
    }
    private static Object capture(SmartCoordinator smart, Bundle packet, long at) throws Exception {
        Method m = SmartCoordinator.class.getDeclaredMethod("capturePacket", Bundle.class, Set.class, long.class);
        m.setAccessible(true); return m.invoke(smart, packet, Set.of(), at);
    }
    @Test public void measuredWeakLteReachesFrozenFrameWithOriginalClockAndRawIdentity() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300));
        long now = SystemClock.elapsedRealtime(), sampled = now - 100;
        Bundle signals = new Bundle(), times = new Bundle(), packet = new Bundle();
        CellEnvironment.read(List.of(CellCallbackFlowTest.cell(sampled, 1234, -140)), signals, times, packet, now, "callback");
        assertEquals(1, packet.getInt("cellCount"));
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times); packet.putLong("at", now);
        WalletRuntime wallet = new WalletRuntime(getClass().getClassLoader());
        try {
            set(wallet.smart, "salt", new byte[32]); Object captured = capture(wallet.smart, packet, now);
            SmartEngine.Frame frame = (SmartEngine.Frame) component(captured, "frame");
            assertEquals(1, frame.signals().size()); String key = frame.signals().keySet().iterator().next();
            assertTrue(key.startsWith("t:")); assertEquals(Integer.valueOf(-140), frame.signals().get(key));
            assertEquals(Long.valueOf(sampled), frame.observed().get(key));
            assertFalse(MemoryPolicy.validSignals(frame.signals()));
            @SuppressWarnings("unchecked") Map<String,Map<String,String>> raw = (Map<String,Map<String,String>>)component(captured, "rawDetails");
            assertEquals("1234", raw.get(key).get("cellId")); assertEquals("LTE", raw.get(key).get("networkType"));
        } finally { wallet.clear(); }
    }
    @Test public void expiredStrongRowsCannotDisplaceFreshWeakWifiAtCapacity() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300));
        long now = SystemClock.elapsedRealtime();
        Bundle packet = FrameCapture097Test.packet(Map.of("w:fresh", -110), now, "current");
        for (int i = 0; i < 127; i++) {
            String key = "w:expired" + i;
            packet.getBundle("signals").putInt(key, -30);
            packet.getBundle("signalTimes").putLong(key, now - 90001);
        }
        WalletRuntime wallet = new WalletRuntime(getClass().getClassLoader());
        try {
            set(wallet.smart, "salt", new byte[32]);
            Object captured = capture(wallet.smart, packet, now);
            SmartEngine.Frame frame = (SmartEngine.Frame) component(captured, "frame");
            assertEquals(List.of(-110), List.copyOf(frame.signals().values()));
            assertEquals(List.of(now), List.copyOf(frame.observed().values()));
            assertTrue(((Map<?,?>) component(captured, "rawDetails")).containsKey(frame.signals().keySet().iterator().next()));
        } finally { wallet.clear(); }
    }

    @Test public void unnamedOptionalRowsDoNotDiscardValidWifiAndItsOriginalDetails() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300));
        long now = SystemClock.elapsedRealtime();
        Bundle packet = FrameCapture097Test.packet(Map.of("w:site", -64), now, "office");
        packet.getBundle("signals").putInt(null, -40);
        packet.getBundle("signalTimes").putLong(null, now);
        packet.getBundle("signalDetails").getBundle("w:site").putString(null, "bad");
        Bundle aliases = new Bundle(); aliases.putString(null, "bad"); aliases.putString("w:site", "office");
        packet.putBundle("wifiAliases", aliases);
        Bundle ble = new Bundle(); ble.putString(null, "bad"); packet.putBundle("bleAliases", ble);
        WalletRuntime wallet = new WalletRuntime(getClass().getClassLoader());
        try {
            set(wallet.smart, "salt", new byte[32]);
            Object captured = capture(wallet.smart, packet, now);
            SmartEngine.Frame frame = (SmartEngine.Frame) component(captured, "frame");
            assertEquals(2, frame.signals().size());
            String ap = frame.signals().keySet().stream().filter(k -> k.startsWith("w:")).findFirst().orElseThrow();
            Map<?,?> details = (Map<?,?>) component(captured, "rawDetails");
            assertEquals("office", ((Map<?,?>) details.get(ap)).get("label"));
        } finally { wallet.clear(); }
    }

    @Test public void cellularRangeDoesNotWidenWifiOrBluetoothAdmission() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300)); long now = SystemClock.elapsedRealtime();
        Map<String,Integer> values = Map.of("t:lower", -150, "t:upper", -21, "t:too-low", -151, "t:too-high", -20,
            "w:invalid", -140, "b:invalid", -140, "w:valid", -127);
        Bundle packet = FrameCapture097Test.packet(values, now, "range");
        WalletRuntime wallet = new WalletRuntime(getClass().getClassLoader());
        try {
            set(wallet.smart, "salt", new byte[32]);
            SmartEngine.Frame frame = (SmartEngine.Frame)component(capture(wallet.smart, packet, now), "frame");
            assertEquals(3, frame.signals().size());
            assertEquals(Set.of(-150, -21, -127), new HashSet<>(frame.signals().values()));
            assertEquals(2, frame.signals().keySet().stream().filter(k -> k.startsWith("t:")).count());
        } finally { wallet.clear(); }
    }
}
