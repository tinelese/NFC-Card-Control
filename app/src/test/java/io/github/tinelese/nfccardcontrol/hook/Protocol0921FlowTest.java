package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;

/** Real parser/runtime diagnostic path. Public-field padding and wrong-timing
 * continuations are synthetic; the company template and 4848us first pair are
 * copied from the 0.9.20 export, whose middle 40/41 events were not exported. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class Protocol0921FlowTest {
    private static final String A = "0102030405", B = "060708090A";
    private ProtocolDecision0913FlowTest fixture;
    private ReaderRuntime reader;
    @Before public void setup() throws Exception {
        fixture = new ProtocolDecision0913FlowTest(); fixture.setup(); reader = (ReaderRuntime)get(fixture, "reader");
        @SuppressWarnings("unchecked") var observed = (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
        observed.add(new ReaderProfileMatcher.Profile(B, List.of(rx(0x26, 0), rx(0x1602c, 4817),
            rx(0x26, 9604), rx(0x1602c, 11285)), false, System.currentTimeMillis(),
            "prior:company", EvidenceIdentity.Origin.EXPLORATION, true));
        observed.add(new ReaderProfileMatcher.Profile(A, List.of(rx(0x52, 0), rx(0x16027, 4690)), false,
            System.currentTimeMillis(), "prior:vehicle", EvidenceIdentity.Origin.EXPLORATION, true));
    }
    @After public void cleanup() { if (fixture != null) fixture.cleanup(); }
    private static ReaderProfileMatcher.Event rx(int command, long micros) {
        return new ReaderProfileMatcher.Event(command == 0x26 || command == 0x52 ? 101 : 103, 25, micros, command);
    }
    private static byte[] command(int command, long micros) {
        byte[] data = command < 256 ? new byte[]{(byte)command} : new byte[]{0x60, (byte)command};
        return Repair065Test.packet(25, command < 256 ? 1 : 3, data, micros);
    }
    private static byte[] marker(int kind, long micros) { return Repair065Test.packet(kind, 0, new byte[0], micros); }
    private void batch(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(); out.writeBytes(new byte[]{0, 0, 0, 49, 32, 0});
        for (byte[] part : parts) out.write(part, 6, part.length - 6);
        byte[] packet = out.toByteArray(); ShadowSystemClock.advanceBy(Duration.ofMillis(10));
        reader.nativeVendor(packet.length, packet, SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
    }
    private Bundle status() throws Exception {
        Method publish = ReaderRuntime.class.getDeclaredMethod("publish", boolean.class); publish.setAccessible(true);
        publish.invoke(reader, true); return ProtocolDecision0913FlowTest.Broker.status;
    }
    @SuppressWarnings("unchecked") private List<String> stages() throws Exception {
        return new ArrayList<>((ArrayDeque<String>)get(reader, "requestDecisionTrace"));
    }
    private String lastStage() throws Exception { var rows = stages(); return rows.get(rows.size() - 1); }
    private void firstPair() {
        batch(marker(16, 0), command(0x26, 45012), command(0x1602c, 49860));
    }
    @Test public void earlyUnitTrialRevokesOnAddedAccessWithWrongTimingAndRecordsEveryGap() throws Exception {
        firstPair(); assertEquals("FIRST_REQUEST_UNIT_TRIAL", status().getString("readerRequestReason"));
        int before = stages().size();
        batch(command(0x26, 54742), command(0x1602c, 57000));
        assertEquals("TIMING_OR_SEQUENCE", status().getString("readerRequestReason"));
        assertTrue(stages().size() > before);
        String detail = lastStage();
        assertTrue(detail.contains("请求2项/含请求1段"));
        assertTrue(detail.contains("1602c+4848,101/25:26+4882,103/25:1602c+2258"));
        assertFalse((Boolean)get(reader, "candidateRequestComplete"));
    }
    @Test public void sameTimingRejectionRecordsARealSplitWithoutSplicingItsIntervals() throws Exception {
        firstPair(); int before = stages().size();
        batch(marker(17, 51000), marker(16, 52000), command(0x26, 54742), command(0x1602c, 56428));
        assertEquals("TIMING_OR_SEQUENCE", status().getString("readerRequestReason"));
        assertTrue(stages().size() > before); String detail = lastStage();
        assertTrue(detail.contains("请求2项/含请求2段"));
        assertTrue(detail.contains("1602c+4848];|16[101/25:26@54742,103/25:1602c+1686"));
        assertFalse((Boolean)get(reader, "candidateRequestComplete"));
    }
    @Test public void middleRequestSurvivesPublicFieldNoiseInTheBoundedDiagnostic() throws Exception {
        List<byte[]> parts = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            parts.add(marker(16, i * 1000)); parts.add(command(0x26, i * 1000 + 100)); parts.add(marker(17, i * 1000 + 200));
        }
        parts.add(marker(16, 10000)); parts.add(command(0x26, 11000)); parts.add(command(0x1602c, 15848));
        parts.add(marker(17, 16000));
        for (int i = 0; i < 8; i++) {
            parts.add(marker(16, 20000 + i * 1000)); parts.add(command(0x26, 20100 + i * 1000)); parts.add(marker(17, 20200 + i * 1000));
        }
        batch(parts.toArray(byte[][]::new)); String detail = lastStage();
        assertTrue(detail.contains("52项/请求1项/含请求1段/省略外围50项"));
        assertTrue(detail.contains("|16[101/25:26@11000,103/25:1602c+4848]"));
        assertEquals("FIRST_REQUEST_UNIT_TRIAL", status().getString("readerRequestReason"));
        assertTrue(detail.length() <= 1800); assertTrue((Boolean)get(reader, "candidateRequestComplete"));
        int before = stages().size(); batch(marker(16, 40000), command(0x26, 40100), marker(17, 40200));
        assertEquals("Public-only updates must not repeat a rejection stage", before, stages().size());
    }
    @Test public void completeMeasuredFourCommandsStillQualifyWithoutConfirmation() throws Exception {
        firstPair(); assertTrue((Boolean)get(reader, "candidateRequestComplete"));
        batch(command(0x26, 54742), command(0x1602c, 56428));
        assertEquals("EXACT_MATCH", status().getString("readerRequestReason"));
        assertTrue((Boolean)get(reader, "candidateRequestComplete")); assertFalse((Boolean)get(reader, "candidateEvidenceReady"));
        assertEquals(B, get(reader, "qualifiedRequestAid"));
    }
}
