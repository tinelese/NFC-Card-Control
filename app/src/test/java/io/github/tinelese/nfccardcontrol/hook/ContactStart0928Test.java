package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import static io.github.tinelese.nfccardcontrol.hook.FrameCapture097Test.*;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static org.junit.Assert.*;

/** Native RF/candidate ingress while contact initialization is queued or inside Provider IPC. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class ContactStart0928Test {
    private final FrameCapture097Test.Rig rig = new FrameCapture097Test.Rig();
    public static class Broker extends FrameCapture097Test.Broker {
        static Runnable duringPeek;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("peek".equals(method) && duringPeek != null) {
                Runnable callback = duringPeek; duringPeek = null; callback.run();
            }
            return super.call(method, arg, extras);
        }
    }
    @Before public void setup() throws Exception {
        rig.setup(); Broker.duringPeek = null;
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        Broker.receive(packet(RADIOS, now(), "contact-start"));
    }
    @After public void cleanup() { Broker.duringPeek = null; rig.close(); }
    private void candidate() {
        Bundle value = event("CANDIDATE", B, rig.contact, now()), scores = new Bundle();
        value.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        scores.putInt(B, 95); value.putBundle("matches", scores);
        value.putLong("revision", 1); value.putLong("readerLearningGeneration", 0);
        value.putBoolean("evidenceReady", false); value.putBoolean("requestComplete", true);
        value.putStringArrayList("requestConflicts", new ArrayList<>()); value.putLong("requestConflictAt", -1);
        value.putStringArrayList("requestEligible", Review060RegressionTest.requestEligible(rig.smart, true));
        value.putLong("requestQualifiedAt", now()); value.putLong("requestObservedAt", now()); value.putLong("requestEpoch", 0);
        value.putString("scene", ""); value.putString("measurement", "protocol:" + rig.contact);
        value.putString("detail", "complete current request");
        Review060RegressionTest.Broker.candidate = value;
        rig.smart.nativeEvent(value);
    }
    private void beginQueued() {
        rig.contact = "contact-start-0928";
        rig.smart.nativeEvent(event("RF_ON", "", rig.contact, now()));
    }
    private void assertReady() throws Exception {
        assertEquals(get(rig.smart, "tapSerial"), get(rig.smart, "contactReadySerial"));
        assertEquals(rig.smart.status().toString(), List.of(B), rig.activations);
        assertEquals(EvidenceIdentity.Origin.MODEL, ((VisitTracker)get(rig.smart, "visits")).snapshot().origin());
    }
    @Test public void queuedContactDoesNotAdmitCandidateUntilInitializationFinishes() throws Exception {
        beginQueued(); candidate();
        assertNotEquals(get(rig.smart, "tapSerial"), get(rig.smart, "contactReadySerial"));
        assertEquals(Integer.valueOf(1), rig.smart.chooseForReader(null, null));
        assertTrue(rig.activations.isEmpty());
        rig.fixture.idle(); assertReady();
    }
    @Test public void providerReentryCannotExecuteBeforeVisitSourceAndModelOriginSurvivesHci() throws Exception {
        Broker.duringPeek = () -> {
            candidate();
            try {
                assertEquals("The old handled flag is already set at this unsafe boundary",
                    get(rig.smart, "tapSerial"), get(rig.smart, "handledTap"));
                assertNotEquals(get(rig.smart, "tapSerial"), get(rig.smart, "contactReadySerial"));
                // An already-dispatched selection can reenter during a Provider call.
                Method forward = SmartCoordinator.class.getDeclaredMethod("forwardChoice", Object.class);
                forward.setAccessible(true); forward.invoke(rig.smart, new Object[]{null});
                assertTrue("No backend submission before visits.begin/source persistence", rig.activations.isEmpty());
            } catch (Exception error) { throw new AssertionError(error); }
        };
        beginQueued(); rig.fixture.idle(); assertReady();
        advance(10); rig.hci(B, now()); rig.finish();
        assertEquals(1, rig.ledger().visits.size());
        assertEquals(EvidenceIdentity.Origin.MODEL, rig.ledger().visits.get(0).identity().origin());
        assertTrue("A prediction cannot create its own association training sample", rig.engine().samples.isEmpty());
        assertFalse(rig.smart.status().getString("eventTrace", "").contains("外部激活改变当前卡"));
    }
}
