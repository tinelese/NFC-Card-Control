package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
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

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class Protocol0922FlowTest {
    private static final String A = "0102030405", B = "060708090A";
    private ProtocolDecision0913FlowTest fixture;
    private ReaderRuntime reader;
    private static ReaderProfileMatcher.Event rx(int command, long at) {
        return new ReaderProfileMatcher.Event(command < 256 ? 101 : 103, 25, at, command);
    }
    private static List<ReaderProfileMatcher.Event> template() {
        return List.of(rx(0x26, 0), rx(0x1602c, 4817), rx(0x26, 9604), rx(0x1602c, 11285));
    }
    @Before public void setup() throws Exception {
        fixture = new ProtocolDecision0913FlowTest(); fixture.setup(); reader = (ReaderRuntime)get(fixture, "reader");
        rows().add(new ReaderProfileMatcher.Profile(B, template(), false, System.currentTimeMillis(),
            "old:B", EvidenceIdentity.Origin.EXPLORATION, true));
    }
    @After public void cleanup() { if (fixture != null) fixture.cleanup(); }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> rows() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
    }
    private void command(int command, long at) {
        byte[] data = command < 256 ? new byte[]{(byte)command} : new byte[]{0x60, (byte)command};
        byte[] packet = Repair065Test.packet(25, command < 256 ? 1 : 3, data, at);
        ShadowSystemClock.advanceBy(Duration.ofMillis(10));
        reader.nativeVendor(packet.length, packet, SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
    }
    @Test public void onlySeparateContinuingDiscoveryMeasurementsOfferOneHeldTrial() throws Exception {
        rows().clear();
        reader.nativeField(true,SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
        command(0x26,100); assertFalse((Boolean)get(reader,"discoveryOffered"));
        ShadowSystemClock.advanceBy(Duration.ofMillis(1010));
        command(0x26,100); assertFalse((Boolean)get(reader,"discoveryOffered"));
        command(0x52,1010100); assertTrue((Boolean)get(reader,"discoveryOffered"));
        command(0x1602c,1015000); assertFalse((Boolean)get(reader,"discoveryOffered"));
        command(0x26,2200000); assertFalse((Boolean)get(reader,"discoveryOffered"));
    }
    private Bundle candidate() {
        return ProtocolDecision0913FlowTest.Broker.events.stream().filter(b -> "CANDIDATE".equals(b.getString("type")))
            .reduce((a, b) -> b).orElseThrow();
    }
    @Test public void repeatedSameRequestAndRepollCanOpenBeforeHciOnFirstContact() throws Exception {
        rows().clear(); reader.nativeField(true,SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
        command(0x52,100);
        for (int i = 0; i < 3; i++) {
            command(0x16027,1000+i*400000);
            assertFalse((Boolean)get(reader,"discoveryOffered"));
            ShadowSystemClock.advanceBy(Duration.ofMillis(380));
            command(0x52,400100+i*400000);
        }
        assertTrue((Boolean)get(reader,"discoveryOffered"));
        command(0x16028,1250000); assertFalse((Boolean)get(reader,"discoveryOffered"));
    }
    private void opaque(int tech, long micros) {
        byte[] packet = Repair065Test.packet(25, tech, new byte[]{0}, micros);
        reader.nativeVendor(packet.length, packet, SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void delayedRxInShortOffCountsTowardCleanCyclesButOnlyOnCanOffer() throws Exception {
        rows().clear(); reader.nativeField(true,SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
        command(0x52,100); command(0x16027,1000); command(0x52,2000);
        ShadowSystemClock.advanceBy(Duration.ofMillis(610));
        reader.nativeField(false,SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
        command(0x16027,615000); command(0x52,625000);
        assertFalse((boolean)get(reader,"discoveryOffered"));
        reader.nativeField(true,SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
        command(0x52,635000);
        assertTrue((boolean)get(reader,"discoveryOffered"));
    }
    @Test public void recurringOpaqueMetadataSurvivesTheOfferButANewKindRevokesIt() throws Exception {
        rows().clear(); reader.nativeField(true,SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
        command(0x52,100);
        for (int i = 0; i < 3; i++) {
            opaque(4,500+i*400000);
            command(0x16027,1000+i*400000);
            opaque(4,2000+i*400000);
            ShadowSystemClock.advanceBy(Duration.ofMillis(380)); command(0x52,400100+i*400000);
        }
        assertTrue((Boolean)get(reader,"discoveryOffered"));
        opaque(4,1200500);
        command(0x16027,1201000); opaque(4,1202000);
        assertTrue((Boolean)get(reader,"discoveryOffered"));
        opaque(5,1203000); assertFalse((Boolean)get(reader,"discoveryOffered"));
    }
    @Test public void metadataAloneCannotTurnEarlierRetriesIntoAHeldTrial() throws Exception {
        rows().clear(); reader.nativeField(true,SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
        command(0x52,100);
        for (int i = 0; i < 3; i++) {
            command(0x16027,200+i*10000);
            command(0x52,300+i*10000);
        }
        ShadowSystemClock.advanceBy(Duration.ofMillis(1050));
        byte[] tx = Repair065Test.packet(8,3,new byte[]{1},1100000);
        reader.nativeVendor(tx.length,tx,SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
        assertFalse((Boolean)get(reader,"discoveryOffered"));
        command(0x52,1120000); assertTrue((Boolean)get(reader,"discoveryOffered"));
    }
    @Test public void changingOperandsCannotQualifyEvenWithManyRepolls() throws Exception {
        rows().clear(); reader.nativeField(true,SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
        command(0x52,100);
        for (int i = 0; i < 5; i++) {
            command(0x16027+i,1000+i*400000);
            ShadowSystemClock.advanceBy(Duration.ofMillis(380)); command(0x52,400100+i*400000);
        }
        assertFalse((Boolean)get(reader,"discoveryOffered"));
    }
    private void first() throws Exception {
        command(0x26, 48036); command(0x1602c, 52893);
        assertTrue(candidate().getBoolean("requestComplete")); assertFalse(candidate().getBoolean("evidenceReady"));
        assertEquals(B, candidate().getString("value")); assertTrue((Boolean)get(reader, "qualifiedFirstRequestUnit"));
    }
    @Test public void laterBadTimingRevokesTheOriginalLeaseAndPublicTailCannotRestoreIt() throws Exception {
        first(); long epoch = (Long)get(reader, "requestEpoch");
        command(0x26, 57680); command(0x1602c, 59938); // 2258us instead of the stored 1681us
        assertFalse(candidate().getBoolean("requestComplete")); assertEquals("", get(reader, "qualifiedRequestAid"));
        assertTrue((Long)get(reader, "requestEpoch") > epoch);
        assertEquals("TIMING_OR_SEQUENCE", ((ReaderProfileMatcher.RequestDecision)get(reader, "requestDecision")).reason().name());
        command(0x26, 61000); assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(1, rows().size()); assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
    @Test public void newlyKnownUnconfirmedRivalRevokesTrialOnPublicUpdate() throws Exception {
        first(); long epoch = (Long)get(reader, "requestEpoch");
        var rival = new ArrayList<>(template()); rival.set(3, rx(0x1602d, 11285));
        rows().add(new ReaderProfileMatcher.Profile(A, rival, false, System.currentTimeMillis(),
            "old:A", EvidenceIdentity.Origin.UNATTRIBUTED, false));
        command(0x26, 57680);
        assertFalse(candidate().getBoolean("requestComplete")); assertFalse(candidate().getBoolean("evidenceReady"));
        assertEquals("", get(reader, "qualifiedRequestAid")); assertTrue((Long)get(reader, "requestEpoch") > epoch);
        assertEquals(Set.of(A, B), Set.copyOf(candidate().getStringArrayList("requestConflicts")));
        assertEquals(2, rows().size()); assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
}
