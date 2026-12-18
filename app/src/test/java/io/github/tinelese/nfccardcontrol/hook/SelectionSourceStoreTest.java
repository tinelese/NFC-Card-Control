package io.github.tinelese.nfccardcontrol.hook;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

/** Source-only coverage until the next authorized cloud test run. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class SelectionSourceStoreTest {
    private static final long WALL = 2000000000000L;
    private static final Map<String,Integer> RADIO = Map.of("w:opaque-one", -52, "b:opaque-two", -60);
    private SharedPreferences preferences;

    @Before public void setup() {
        preferences = RuntimeEnvironment.getApplication().getSharedPreferences("selection_source_test", 0);
        assertTrue(preferences.edit().clear().commit());
    }
    private static VisitTracker.State source(EvidenceIdentity.Origin origin) {
        return new VisitTracker.State("visit", "contact", "request", "B", origin, 1000, 1100, WALL,
            RADIO, new VisitTracker.ClockStamp(1200, WALL, "boot-a"),
            new VisitTracker.Departure(RADIO, Map.of(), "", -1, false));
    }
    private static String model(VisitTracker.State state) throws Exception {
        return LearningPersistence.write(new LearningPersistence.Data(
            List.of(), List.of(), List.of(), List.of(), 0, 0, state, null));
    }
    private void expectCorruptUnchanged(String encoded) {
        assertTrue(preferences.edit().putString(SelectionSourceStore.KEY, encoded).commit());
        SelectionSourceStore.LoadResult result = SelectionSourceStore.load(preferences);
        assertEquals(SelectionSourceStore.Status.CORRUPT, result.status());
        assertNull(result.state());
        assertEquals(encoded, preferences.getString(SelectionSourceStore.KEY, null));
    }

    @Test public void absenceIsExplicitAndDoesNotCreatePassiveState() {
        var result = SelectionSourceStore.load(preferences);
        assertEquals(SelectionSourceStore.Status.ABSENT, result.status());
        assertNull(result.state());
        assertFalse(preferences.contains(SelectionSourceStore.KEY));
    }

    @Test public void everySelectionOriginRoundTripsWithoutChangingClocksOrIdentity() {
        for (EvidenceIdentity.Origin origin : EvidenceIdentity.Origin.values()) {
            if (origin == EvidenceIdentity.Origin.READER_REFERENCE) continue;
            VisitTracker.State before = source(origin);
            assertTrue(SelectionSourceStore.save(preferences, before));
            var loaded = SelectionSourceStore.load(preferences);
            assertEquals(SelectionSourceStore.Status.VALID, loaded.status());
            assertEquals(before, loaded.state());
        }
    }

    @Test public void readerReferenceCannotReplaceOrRestoreASelectionSource() throws Exception {
        assertTrue(SelectionSourceStore.save(preferences, source(EvidenceIdentity.Origin.MODEL)));
        String previous = preferences.getString(SelectionSourceStore.KEY, null);
        assertFalse(SelectionSourceStore.save(preferences, source(EvidenceIdentity.Origin.READER_REFERENCE)));
        assertEquals(previous, preferences.getString(SelectionSourceStore.KEY, null));
        JSONObject invalid = new JSONObject(previous);
        invalid.getJSONObject("tracker").put("origin", "READER_REFERENCE");
        var decoded = LearningPersistence.readDetailed(invalid.toString());
        assertNull(decoded.data().tracker()); assertEquals(1, decoded.rejectedRows()); assertEquals(0, decoded.trackerRejections());
        expectCorruptUnchanged(invalid.toString());
    }

    @Test public void sourceSurvivesReloadWhenQueuedModelSaveNeverRuns() throws Exception {
        VisitTracker tracker = new VisitTracker("boot-a");
        SmartEngine.Frame frame = new SmartEngine.Frame(RADIO, Set.of(), 1000, 18);
        tracker.begin("contact", "B", frame, 1000, WALL, false);
        String oldModel = model(tracker.snapshot());
        assertTrue(preferences.edit().putString("model", oldModel).commit());

        tracker.selected("B", "request", EvidenceIdentity.Origin.MODEL, 1200, WALL + 200);
        VisitTracker.State executed = tracker.snapshot();
        assertTrue(SelectionSourceStore.save(preferences, executed));
        AtomicBoolean modelSaveRan = new AtomicBoolean();
        Handler queue = new Handler(Looper.getMainLooper());
        Runnable pendingSave = () -> {
            modelSaveRan.set(true);
            try { preferences.edit().putString("model", model(executed)).commit(); }
            catch (Exception invalid) { throw new AssertionError(invalid); }
        };
        assertTrue(queue.post(pendingSave));
        // A quiescent hot reload removes delayed work before its gate lease is acquired.
        queue.removeCallbacks(pendingSave);

        SharedPreferences reopened = RuntimeEnvironment.getApplication().getSharedPreferences("selection_source_test", 0);
        assertFalse(modelSaveRan.get());
        assertEquals(oldModel, reopened.getString("model", null));
        var loaded = SelectionSourceStore.load(reopened);
        assertEquals(SelectionSourceStore.Status.VALID, loaded.status());
        assertEquals(executed, loaded.state());
        VisitTracker restored = new VisitTracker("boot-a");
        assertTrue(restored.restore(loaded.state(), 1300, WALL + 300));
        assertEquals(EvidenceIdentity.Origin.MODEL, restored.origin());
        assertFalse(restored.identity("measurement", null).supportsMatureSupport());
    }

    @Test public void malformedMissingTrackerAndUnknownVersionAreCorrupt() throws Exception {
        expectCorruptUnchanged("{");
        expectCorruptUnchanged("");
        expectCorruptUnchanged("{}");
        expectCorruptUnchanged(new JSONObject(model(source(EvidenceIdentity.Origin.MODEL))).put("version", 999).toString());
        JSONObject unknownOrigin = new JSONObject(model(source(EvidenceIdentity.Origin.MODEL)));
        unknownOrigin.getJSONObject("tracker").put("origin", "UNRECOGNIZED");
        expectCorruptUnchanged(unknownOrigin.toString());
    }

    @Test public void damagedAuxiliaryClockKeepsValidSourceHeaderButCannotRestoreContinuity() throws Exception {
        JSONObject damaged = new JSONObject(model(source(EvidenceIdentity.Origin.MODEL)));
        damaged.getJSONObject("tracker").getJSONObject("clock").put("wall", "invalid");
        var salvaged = LearningPersistence.readDetailed(damaged.toString());
        assertNotNull(salvaged.data().tracker());
        assertEquals(1, salvaged.rejectedRows()); assertEquals(1, salvaged.trackerRejections());
        String encoded = damaged.toString();
        assertTrue(preferences.edit().putString(SelectionSourceStore.KEY, encoded).commit());
        var loaded = SelectionSourceStore.load(preferences);
        assertEquals(SelectionSourceStore.Status.VALID, loaded.status());
        assertEquals(EvidenceIdentity.Origin.MODEL, loaded.state().origin());
        assertEquals("request", loaded.state().episode()); assertEquals("B", loaded.state().selectedAid());
        assertEquals(VisitTracker.ClockStamp.unknown(), loaded.state().clock());
        VisitTracker live = new VisitTracker("boot-a"); assertTrue(live.restore(loaded.state(), 1300, WALL + 100));
        assertFalse(live.timeQualified()); assertEquals(-1, live.snapshot().on());
        assertEquals(EvidenceIdentity.Origin.MODEL, live.origin()); assertEquals("request", live.snapshot().episode());
        assertEquals(encoded, preferences.getString(SelectionSourceStore.KEY, null));
    }

    @Test public void auxiliaryTrackerLossCannotHideDamagedRowsCountersOrScenes() throws Exception {
        for (String fault : List.of("sample", "counter", "scenes")) {
            JSONObject damaged = new JSONObject(model(source(EvidenceIdentity.Origin.MODEL)));
            damaged.getJSONObject("tracker").getJSONObject("clock").put("wall", "invalid");
            switch (fault) {
                case "sample" -> damaged.put("s", new JSONArray().put(false));
                case "counter" -> damaged.put("auto", "invalid");
                case "scenes" -> damaged.put("scenes", "invalid");
            }
            var decoded = LearningPersistence.readDetailed(damaged.toString());
            assertEquals(fault, 1, decoded.trackerRejections()); assertEquals(fault, 2, decoded.rejectedRows());
            assertNotNull(decoded.data().tracker()); assertTrue(decoded.data().samples().isEmpty());
            expectCorruptUnchanged(damaged.toString());
        }
    }

    @Test public void missingDepartureProofShapeIsNotRecoveredAsACurrentSource() throws Exception {
        JSONObject root = new JSONObject(model(source(EvidenceIdentity.Origin.EXPLORATION)));
        JSONObject departure = root.getJSONObject("tracker").getJSONObject("departure");
        departure.put("candidate", new JSONObject(Map.of("w:away", -51, "b:away", -60)))
            .put("measurement", "legacy-aggregate").put("at", 1150).put("confirmed", true);
        departure.remove("measurements"); departure.remove("observed"); root.getJSONObject("tracker").remove("sparse");
        String encoded = root.toString();
        assertTrue(preferences.edit().putString(SelectionSourceStore.KEY, encoded).commit());
        var decoded = LearningPersistence.readDetailed(encoded);
        assertEquals(1,decoded.rejectedRows());assertEquals(0,decoded.trackerRejections());assertNull(decoded.data().tracker());
        var loaded=SelectionSourceStore.load(preferences);assertEquals(SelectionSourceStore.Status.CORRUPT,loaded.status());assertNull(loaded.state());
    }

    @Test public void invalidSourceHeaderNeverCountsAsAuxiliaryTrackerLoss() throws Exception {
        JSONObject root = new JSONObject(model(source(EvidenceIdentity.Origin.MODEL)));
        root.getJSONObject("tracker").remove("episode");
        root.getJSONObject("tracker").getJSONObject("clock").put("wall", "invalid");
        var decoded = LearningPersistence.readDetailed(root.toString());
        assertEquals(0, decoded.trackerRejections()); assertEquals(1, decoded.rejectedRows()); assertNull(decoded.data().tracker());
        expectCorruptUnchanged(root.toString());
    }

    @Test public void embeddedModelDataCannotMasqueradeAsSourceCheckpoint() throws Exception {
        JSONObject withRow = new JSONObject(model(source(EvidenceIdentity.Origin.MODEL)));
        withRow.put("s", new JSONArray().put(new JSONObject().put("a", "A").put("r", new JSONObject(RADIO))
            .put("h", 18).put("at", WALL)));
        expectCorruptUnchanged(withRow.toString());
        JSONObject badRow = new JSONObject(model(source(EvidenceIdentity.Origin.MODEL)));
        badRow.put("s", new JSONArray().put(false));
        expectCorruptUnchanged(badRow.toString());
        expectCorruptUnchanged(new JSONObject(model(source(EvidenceIdentity.Origin.MODEL))).put("auto", 1).toString());
    }

    @Test public void invalidStateNeverReplacesPreviouslyCommittedSource() {
        VisitTracker.State before = source(EvidenceIdentity.Origin.MODEL);
        assertTrue(SelectionSourceStore.save(preferences, before));
        String encoded = preferences.getString(SelectionSourceStore.KEY, null);
        VisitTracker.State invalid = new VisitTracker.State(before.visit(), before.contact(), before.episode(),
            before.selectedAid(), before.origin(), before.on(), before.off(), before.wall(), before.scene(),
            new VisitTracker.ClockStamp(1200, -1, "boot-a"), before.departure());
        assertFalse(SelectionSourceStore.save(preferences, invalid));
        assertFalse(SelectionSourceStore.save(preferences, null));
        assertEquals(encoded, preferences.getString(SelectionSourceStore.KEY, null));
    }

    @Test public void failedCommitRestoresPreviousSourceEvenAfterCacheMutation() {
        VisitTracker.State before = source(EvidenceIdentity.Origin.MODEL);
        assertTrue(SelectionSourceStore.save(preferences, before));
        String encoded = preferences.getString(SelectionSourceStore.KEY, null);
        CommitFault fault = new CommitFault(preferences, false);
        assertFalse(SelectionSourceStore.save(fault.preferences, source(EvidenceIdentity.Origin.MANUAL)));
        assertEquals(2, fault.commits);
        assertEquals(encoded, preferences.getString(SelectionSourceStore.KEY, null));
        assertEquals(before, SelectionSourceStore.load(preferences).state());
        assertEquals(0, fault.applies);
    }

    @Test public void failedFirstWriteRestoresAbsenceAndStillReportsFailure() {
        CommitFault fault = new CommitFault(preferences, false);
        assertFalse(SelectionSourceStore.save(fault.preferences, source(EvidenceIdentity.Origin.EXPLORATION)));
        assertFalse(preferences.contains(SelectionSourceStore.KEY));
        assertEquals(SelectionSourceStore.Status.ABSENT, SelectionSourceStore.load(preferences).status());
        assertEquals(2, fault.commits);
    }

    @Test public void exceptionAfterCacheMutationAlsoRestoresPreviousSource() {
        VisitTracker.State before = source(EvidenceIdentity.Origin.EXPLORATION);
        assertTrue(SelectionSourceStore.save(preferences, before));
        CommitFault fault = new CommitFault(preferences, true);
        assertFalse(SelectionSourceStore.save(fault.preferences, source(EvidenceIdentity.Origin.MANUAL)));
        assertEquals(before, SelectionSourceStore.load(preferences).state());
        assertEquals(2, fault.commits);
    }

    @Test public void wrongPreferenceTypeAndUnreadableStorageAreNotAbsence() {
        assertTrue(preferences.edit().putInt(SelectionSourceStore.KEY, 17).commit());
        assertEquals(SelectionSourceStore.Status.CORRUPT, SelectionSourceStore.load(preferences).status());
        assertFalse(SelectionSourceStore.save(preferences, source(EvidenceIdentity.Origin.MODEL)));
        assertEquals(17, preferences.getInt(SelectionSourceStore.KEY, -1));
        assertEquals(SelectionSourceStore.Status.CORRUPT, SelectionSourceStore.load(null).status());
        assertFalse(SelectionSourceStore.save(null, source(EvidenceIdentity.Origin.MODEL)));
    }

    /** Commit deliberately changes backing state before failure, as an Android cache can do. */
    private static final class CommitFault {
        final SharedPreferences preferences;
        int commits, applies;
        CommitFault(SharedPreferences backing, boolean throwAfterFirstCommit) {
            preferences = (SharedPreferences) Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("edit")) return invoke(method, backing, args);
                    SharedPreferences.Editor editor = backing.edit();
                    return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                        new Class<?>[]{SharedPreferences.Editor.class}, (editorProxy, editorMethod, editorArgs) -> {
                            if (editorMethod.getName().equals("commit")) {
                                commits++;
                                Object result = invoke(editorMethod, editor, editorArgs);
                                if (commits == 1) {
                                    if (throwAfterFirstCommit) throw new IllegalStateException("Injected storage failure");
                                    return false;
                                }
                                return result;
                            }
                            if (editorMethod.getName().equals("apply")) applies++;
                            Object result = invoke(editorMethod, editor, editorArgs);
                            return result == editor ? editorProxy : result;
                        });
                });
        }
        private static Object invoke(Method method, Object receiver, Object[] args) throws Throwable {
            try { return method.invoke(receiver, args); }
            catch (InvocationTargetException exception) { throw exception.getCause(); }
        }
    }
}
