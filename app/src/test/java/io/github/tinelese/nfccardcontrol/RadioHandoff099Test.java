package io.github.tinelese.nfccardcontrol;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.Contract;
import java.time.Duration;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
public class RadioHandoff099Test {
    private EnvironmentProvider provider;
    @Before public void setup() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(200));
        PackageInfo info = new PackageInfo(); info.packageName = Contract.WALLET;
        info.applicationInfo = new ApplicationInfo(); info.applicationInfo.packageName = Contract.WALLET;
        info.applicationInfo.uid = 1027;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
        ShadowBinder.setCallingUid(1027);
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
    }
    private ResultReceiver request() {
        provider.call("request", null, new Bundle());
        var broadcasts = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        ResultReceiver reply = broadcasts.get(broadcasts.size() - 1).getParcelableExtra("reply", ResultReceiver.class);
        assertNotNull(reply); return reply;
    }
    private static Bundle packet(String key, int level, long sampled) {
        Bundle packet = new Bundle(), signals = new Bundle(), times = new Bundle(), ids = new Bundle();
        signals.putInt(key, level); times.putLong(key, sampled); ids.putString(key, "native:" + key + ":" + sampled);
        packet.putLong("at", SystemClock.elapsedRealtime()); packet.putBundle("signals", signals);
        packet.putBundle("signalTimes", times); packet.putBundle("signalMeasurements", ids); return packet;
    }
    private void send(ResultReceiver receiver, Bundle packet) {
        receiver.send(0, packet); shadowOf(Looper.getMainLooper()).idle();
    }
    private Bundle peek() { return provider.call("peek", null, null); }
    private Bundle causal(long cutoff) {
        Bundle query = new Bundle(); query.putLong("cutoff", cutoff); return provider.call("causalBefore", null, query);
    }
    private static void advance() { ShadowSystemClock.advanceBy(Duration.ofMillis(1000)); }
    @Test public void liveStreamContinuesUntilReplacementEndpointActuallyAnswers() {
        ResultReceiver original = request(); send(original, packet("w:first", -55, SystemClock.elapsedRealtime()));
        advance(); ResultReceiver replacement = request();
        send(original, packet("w:in-transit", -50, SystemClock.elapsedRealtime()));
        assertTrue(peek().getBundle("signals").containsKey("w:in-transit"));
        send(replacement, new Bundle());
        send(original, packet("w:retired", -45, SystemClock.elapsedRealtime()));
        assertFalse(peek().getBundle("signals").containsKey("w:retired"));
        send(replacement, packet("w:replacement", -60, SystemClock.elapsedRealtime()));
        assertTrue(peek().getBundle("signals").containsKey("w:replacement"));
    }
    @Test public void rapidReplacementsTransferOwnershipMonotonicallyByActualResponses() {
        ResultReceiver first = request(); send(first, packet("w:first", -55, SystemClock.elapsedRealtime()));
        advance(); ResultReceiver second = request(); advance(); ResultReceiver third = request();
        send(second, packet("w:second", -50, SystemClock.elapsedRealtime()));
        assertTrue(peek().getBundle("signals").containsKey("w:second"));
        send(first, packet("w:first-stale", -45, SystemClock.elapsedRealtime()));
        assertTrue(peek().getBundle("signals").containsKey("w:second"));
        send(third, packet("w:third", -55, SystemClock.elapsedRealtime()));
        send(second, packet("w:second-stale", -45, SystemClock.elapsedRealtime()));
        assertTrue(peek().getBundle("signals").containsKey("w:third"));
    }
    @Test public void clearRevokesBothCurrentAndInTransitRepliesAndBlocksAnOlderHciProjection() {
        ResultReceiver first = request(); long hci = SystemClock.elapsedRealtime();
        send(first, packet("w:before", -55, hci)); advance(); ResultReceiver pending = request();
        provider.call("clear", null, null);
        send(first, packet("w:old", -45, hci)); send(pending, packet("w:pending", -45, hci));
        assertNull(peek().getBundle("signals"));
        ResultReceiver current = request(); send(current, packet("w:after-clear", -50, hci));
        assertTrue(causal(hci).isEmpty());
        assertTrue(peek().getBundle("signals").containsKey("w:after-clear"));
    }
    @Test public void collectorRestartCannotCombineEpochsOrAcceptARetiredCollectorAgain() {
        ResultReceiver receiver = request(); long hci = SystemClock.elapsedRealtime();
        Bundle first = packet("w:first-epoch", -55, hci); first.putString("collectorSession", "epoch-a");
        first.putLong("collectorStartedAt", hci - 1000); send(receiver, first);
        advance();
        Bundle next = packet("w:next-epoch", -50, hci + 500); next.putString("collectorSession", "epoch-b");
        next.putLong("collectorStartedAt", hci + 1); send(receiver, next);
        assertTrue(causal(hci).isEmpty());
        send(receiver, first);
        assertTrue(peek().getBundle("signals").containsKey("w:next-epoch"));
        assertEquals("epoch-b", peek().getString("collectorSession"));
    }
    @Test public void aLatePreHciMeasurementCarriesItsActualReceiptThroughTheProvider() {
        ResultReceiver receiver = request(); long hci = SystemClock.elapsedRealtime();
        send(receiver, packet("c:connection", -45, hci));
        ShadowSystemClock.advanceBy(Duration.ofMillis(100));
        send(receiver, packet("b:measured-before", -55, hci - 1));
        Bundle result = causal(hci);
        assertTrue(result.getBoolean("collectorConnected")); assertTrue(result.getBoolean("causalProjection"));
        assertEquals(hci + 100, result.getBundle("signalReceivedTimes").getLong("b:measured-before"));
        assertEquals(hci - 1, result.getBundle("signalTimes").getLong("b:measured-before"));
        assertFalse(result.getBundle("sampledSignals").getBoolean("c:connection"));
    }
    @Test public void theFirstCollectorCannotBackfillAnEventBeforeItStarted() {
        long hci = SystemClock.elapsedRealtime();
        advance(); ResultReceiver receiver = request();
        Bundle data = packet("w:earlier-platform-cache", -50, hci - 1);
        data.putString("collectorSession", "newly-started"); data.putLong("collectorStartedAt", hci + 1);
        send(receiver, data);
        assertTrue(peek().getBundle("signals").containsKey("w:earlier-platform-cache"));
        assertTrue(causal(hci).isEmpty());
    }
    private Bundle epochPacket(String session, long started, String key) {
        Bundle value = packet(key, -56, SystemClock.elapsedRealtime());
        value.putString("collectorSession", session);
        value.putLong("collectorStartedAt", started);
        return value;
    }
    @Test public void firstNamedHandshakeInvalidatesUnattributedLiveRowsAsWellAsHistory() {
        ResultReceiver receiver = request(); long start = SystemClock.elapsedRealtime();
        send(receiver, packet("w:unknown", -50, start));
        advance();
        Bundle hello = new Bundle(); hello.putString("collectorSession", "named");
        hello.putLong("collectorStartedAt", start + 10); send(receiver, hello);
        assertTrue(causal(start).isEmpty());
        assertNull(peek().getBundle("signals"));
        assertEquals("named", peek().getString("collectorSession"));
    }
    @Test public void previouslyUnseenOlderCollectorCannotRetireCurrentOrStealItsReply() {
        ResultReceiver active = request(); long now = SystemClock.elapsedRealtime();
        send(active, epochPacket("current", now - 100, "w:active"));
        advance(); ResultReceiver next = request();
        send(next, epochPacket("delayed", now - 200, "w:stale"));
        send(active, epochPacket("current", now - 100, "w:still-current"));
        assertEquals("current", peek().getString("collectorSession"));
        assertTrue(peek().getBundle("signals").containsKey("w:still-current"));
        send(next, epochPacket("new", now + 1, "w:adopted"));
        assertTrue(peek().getBundle("signals").containsKey("w:adopted"));
    }
    @Test public void sameSessionCannotMoveItsStartTimeBackwardsAndClaimTheNextReply() {
        ResultReceiver first = request(); long at = SystemClock.elapsedRealtime();
        send(first, epochPacket("a", at - 20, "w:current")); advance();
        ResultReceiver second = request(); send(second, epochPacket("a", at - 40, "w:bad-stamp"));
        send(first, epochPacket("a", at - 20, "w:ongoing"));
        assertTrue(peek().getBundle("signals").containsKey("w:ongoing"));
        send(second, epochPacket("b", at - 20, "w:same-tick"));
        assertTrue(peek().getBundle("signals").containsKey("w:same-tick"));
    }
    @Test public void collectorOlderThanTheRetirementListCannotResumeAfterManyRestarts() {
        long first = SystemClock.elapsedRealtime() - 100;
        ResultReceiver receiver = request();
        for (int n = 0; n < 20; n++) send(receiver, epochPacket("s" + n, first + n, "w:" + n));
        send(receiver, epochPacket("s0", first, "w:delayed"));
        assertEquals("s19", peek().getString("collectorSession"));
        assertTrue(causal(SystemClock.elapsedRealtime()).getBundle("signals").containsKey("w:19"));
    }
    @Test public void malformedCollectorIdentityCannotReplaceCurrentReadings() {
        ResultReceiver receiver = request(); long at = SystemClock.elapsedRealtime();
        send(receiver, epochPacket("live", at - 1, "w:live"));
        send(receiver, epochPacket("   ", at, "w:bad"));
        Bundle invalid = epochPacket("x", at, "w:bad"); invalid.putInt("collectorSession", 4);
        send(receiver, invalid);
        assertEquals("live", peek().getString("collectorSession"));
        assertTrue(peek().getBundle("signals").containsKey("w:live"));
    }
    @Test public void expiredPacketKeepsOnlyPermittedDiagnosticsEvenOnRepeatedPeeks() {
        ResultReceiver receiver = request(); long now = SystemClock.elapsedRealtime();
        Bundle data = epochPacket("owner",now-100,"w:first");
        data.putString("wifiScanStatus","completed"); data.putString("extra-local","private-data");
        send(receiver,data);
        ShadowSystemClock.advanceBy(Duration.ofMillis(90000));
        assertNotNull(peek().getBundle("signals"));
        ShadowSystemClock.advanceBy(Duration.ofMillis(1));
        for(int i=0;i<2;i++) {
            Bundle status = peek();
            assertFalse(status.containsKey("at")); assertFalse(status.containsKey("extra-local"));
            assertFalse(status.containsKey("signals")); assertEquals("owner",status.getString("collectorSession"));
            assertTrue(status.getBoolean("collectorConnected")); assertEquals("completed",status.getString("wifiScanStatus"));
        }
        send(receiver,epochPacket("owner",now-100,"w:next"));
        assertTrue(peek().getBundle("signals").containsKey("w:next"));
    }
    @Test public void anonymousRowsCannotDisplaceNamedCollectorOrClaimNextEndpoint() {
        ResultReceiver owner = request(); long at = SystemClock.elapsedRealtime();
        send(owner,epochPacket("owner",at-20,"w:first")); advance();
        ResultReceiver next = request(); send(next,packet("w:anonymous",-44,SystemClock.elapsedRealtime()));
        send(owner,epochPacket("owner",at-20,"w:next"));
        assertEquals("owner",peek().getString("collectorSession"));
        assertTrue(peek().getBundle("signals").containsKey("w:next"));
    }
    @Test public void anonymousHandshakeCannotRetireNamedStreamOrOverwriteItsDiagnostics() {
        ResultReceiver live=request(); long start=SystemClock.elapsedRealtime()-10;
        send(live,epochPacket("named",start,"w:first")); advance();
        ResultReceiver pending=request(); Bundle stale=new Bundle(); stale.putString("collectorError","stale");
        send(pending,stale); send(live,epochPacket("named",start,"w:live"));
        assertFalse(peek().containsKey("collectorError"));
        assertTrue(peek().getBundle("signals").containsKey("w:live"));
        send(pending,epochPacket("next",start+1,"w:next"));
        assertTrue(peek().getBundle("signals").containsKey("w:next"));
    }
}
