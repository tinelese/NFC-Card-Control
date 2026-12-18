package io.github.tinelese.nfccardcontrol.hook;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Looper;
import io.github.tinelese.nfccardcontrol.core.DailyLearning;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Persisted reference children await the new native protocol authority after reload. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class ReferenceAuthority0917Test {
    private ReferenceRetirement091Test flow;

    @Before public void setup() throws Exception {
        flow = new ReferenceRetirement091Test(); flow.setup(); call("seed", new Class<?>[0]);
    }
    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = ReferenceRetirement091Test.class.getDeclaredMethod(name, types); method.setAccessible(true);
        try { return method.invoke(flow, args); }
        catch (InvocationTargetException error) {
            if (error.getCause() instanceof Error assertion) throw assertion;
            if (error.getCause() instanceof Exception failure) throw failure;
            throw error;
        }
    }
    private SmartEngine engine() throws Exception { return (SmartEngine)get(flow, "engine"); }
    private SmartEngine.Evaluation evaluation() throws Exception { return (SmartEngine.Evaluation)call("evaluation", new Class<?>[0]); }
    private void reconcile(Bundle authority) throws Exception { call("reconcile", new Class<?>[]{Bundle.class}, authority); }
    private SharedPreferences stored() throws Exception { return (SharedPreferences)get(flow, "stored"); }
    private Object lease() throws Exception {
        Object lease = lease(Set.of("0102030405")); assertNotNull(lease); return lease;
    }
    private Object lease(Set<String> relevant) throws Exception {
        Method method = SmartCoordinator.class.getDeclaredMethod("readerAuthorityLease", Set.class); method.setAccessible(true);
        return method.invoke(get(flow, "smart"), relevant);
    }
    private boolean current(Object lease) throws Exception {
        Method method = SmartCoordinator.class.getDeclaredMethod("readerAuthorityCurrent", lease.getClass()); method.setAccessible(true);
        return (Boolean)method.invoke(get(flow, "smart"), lease);
    }

    @Test public void reloadWithoutCurrentNativeAuthorityKeepsSavedDataButCannotSelectFromItsReferences() throws Exception {
        Bundle authority = new Bundle(ReferenceRetirement091Test.Broker.state);
        String disk = stored().getString("model", ""); List<SmartEngine.Sample> samples = List.copyOf(engine().samples);
        int pending = ((DailyLearning)get(flow, "daily")).tentative.size();
        ReferenceRetirement091Test.Broker.state = new Bundle(); call("open", new Class<?>[]{boolean.class}, true);
        assertFalse(evaluation().decision().change());
        assertEquals(samples, engine().samples); assertEquals(disk, stored().getString("model", ""));
        assertEquals(pending, ((DailyLearning)get(flow, "daily")).tentative.size());
        reconcile(authority); call("assertReferenceSelectable", new Class<?>[0]);
    }

    @Test public void oldProtocolFormatCannotAuthorizeOrRetireNewlyGatedChildrenAndCurrentEmptyRetiresOnlyReferences() throws Exception {
        Bundle valid = new Bundle(ReferenceRetirement091Test.Broker.state);
        Bundle legacy = new Bundle(valid); legacy.putInt("readerMemorySchema", 7);
        String disk = stored().getString("model", ""); List<SmartEngine.Sample> samples = List.copyOf(engine().samples);
        reconcile(legacy);
        assertFalse(evaluation().decision().change()); assertEquals(samples, engine().samples);
        assertEquals(disk, stored().getString("model", ""));
        Bundle empty = new Bundle(valid); empty.putLong("readerLearningRevision", valid.getLong("readerLearningRevision") + 1);
        empty.putParcelableArrayList("readerLearningRows", new java.util.ArrayList<Bundle>());
        reconcile(empty); call("assertReferenceRetired", new Class<?>[0]);
        assertTrue(engine().samples.stream().anyMatch(sample -> sample.identity().referenceId().isEmpty()));
        reconcile(valid);
        assertFalse("An earlier complete snapshot cannot restore revoked reference authority", evaluation().decision().change());
        assertEquals(Map.of(), get(get(flow, "smart"), "readerReferenceAuthority"));
    }

    @Test public void aNewPublisherCannotReuseTheQueuedAuthorityEvenWithIdenticalGenerationRevisionAndRows() throws Exception {
        Object lease = lease(); assertTrue(current(lease));
        Bundle replacement = new Bundle(ReferenceRetirement091Test.Broker.state);
        replacement.putString("readerLearningEpoch", "replacement-native-publisher");
        replacement.putLong("readerLearningStarted", replacement.getLong("readerLearningStarted") + 1);
        ReferenceRetirement091Test.Broker.state = replacement;
        assertFalse(current(lease));
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(current(lease));
        call("assertReferenceSelectable", new Class<?>[0]);
    }

    @Test public void finalAuthorityReadQueuesRetirementOnTheOwnerWithoutMutatingModelOnTheControllerThread() throws Exception {
        Object lease = lease(); List<SmartEngine.Sample> samples = List.copyOf(engine().samples);
        String disk = stored().getString("model", "");
        ReferenceRetirement091Test.Broker.state = new Bundle();
        assertFalse(current(lease));
        call("assertReferenceSelectable", new Class<?>[0]);
        assertEquals(samples, engine().samples); assertEquals(disk, stored().getString("model", ""));
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(evaluation().decision().change());
        assertEquals(samples, engine().samples); assertEquals(disk, stored().getString("model", ""));
    }

    @Test public void anActiveUnconfirmedRowCannotStandInForTheWithdrawnTeacherFromTheSameContact() throws Exception {
        Bundle prior = new Bundle(ReferenceRetirement091Test.Broker.state);
        Bundle parent = new Bundle(prior.<Bundle>getParcelableArrayList("readerLearningRows").get(0));
        Bundle withdrawn = new Bundle(parent); withdrawn.putString("status", "withdrawn"); withdrawn.putLong("revision", 2);
        Bundle weak = new Bundle(parent); weak.putString("id", "observation:" + parent.getString("id"));
        weak.putString("collection", "observedProfiles");
        weak.putString("source", "EXPLORATION"); weak.putBoolean("settled", false); weak.putBoolean("trialEligible", true);
        weak.putLong("revision", 2);
        Bundle current = new Bundle(prior); current.putLong("readerLearningRevision", 2);
        current.putParcelableArrayList("readerLearningRows", new java.util.ArrayList<>(List.of(withdrawn, weak)));
        reconcile(current); call("assertReferenceRetired", new Class<?>[0]);
        Bundle restored = new Bundle(prior); restored.putLong("readerLearningRevision", 3);
        reconcile(restored); call("assertReferenceRetired", new Class<?>[0]);
    }

    @Test public void aFusedCompetitorsReferenceRequiresAuthorityEvenWhenTheSelectedCardsSamplesAreIndependent() throws Exception {
        assertNull("The independent card alone needs no reference IPC", lease(Set.of("0102030406")));
        Object conflict = lease(Set.of("0102030405", "0102030406")); assertNotNull(conflict); assertTrue(current(conflict));
        Bundle authority = new Bundle(ReferenceRetirement091Test.Broker.state);
        authority.putLong("readerLearningRevision", authority.getLong("readerLearningRevision") + 1);
        authority.putParcelableArrayList("readerLearningRows", new java.util.ArrayList<Bundle>());
        ReferenceRetirement091Test.Broker.state = authority;
        assertFalse("Removing a competing scene's teacher invalidates the old fused proof", current(conflict));
    }
}
