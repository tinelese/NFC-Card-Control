package io.github.tinelese.nfccardcontrol.hook;

import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Base64;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.SelectionCalibration;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Exercises actual model/source recovery; source only until an authorized cloud test run. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class SourceRecoveryUpgradeFlowTest {
    private static final String A = Review060RegressionTest.A, B = Review060RegressionTest.B;
    private static final String BOOT = "source-recovery-current-boot";
    private static final long WALL = 2000000000000L;
    private static final Map<String,Integer> RADIO = Map.of("w:opaque-one", -48, "b:opaque-two", -57);
    private final Review060RegressionTest fixture = new Review060RegressionTest();
    private SharedPreferences preferences;
    private long now;

    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowBinder.setCallingUid(android.os.Process.myUid());
        fixture.setup();
        now = SystemClock.elapsedRealtime();
        preferences = fixture.context.getSharedPreferences("audit060_model", 0);
        assertTrue(preferences.edit().clear()
            .putString("salt", Base64.encodeToString(new byte[32], Base64.NO_WRAP)).commit());
        // Startup has an empty live tracker. load() must actually restore the model before
        // loadSelectionSource() decides which independently persisted source is authoritative.
        Review060RegressionTest.set(fixture.smart, "visits", new VisitTracker(BOOT));
        Review060RegressionTest.set(fixture.smart, "wallClock", (LongSupplier)() -> WALL);
    }
    @After public void cleanup() { fixture.cleanup(); }

    private long pairedWall(long elapsed) { return WALL - (now - elapsed); }
    private VisitTracker.State state(String tag, String aid, EvidenceIdentity.Origin origin,
                                     long elapsed, long wall, String boot) {
        return new VisitTracker.State("visit:" + tag, "contact:" + tag, "episode:" + tag, aid, origin,
            elapsed - 200, elapsed - 100, wall, RADIO, new VisitTracker.ClockStamp(elapsed, wall, boot),
            new VisitTracker.Departure(RADIO, Map.of(), "", -1, false));
    }
    private VisitTracker.State paired(String tag, String aid, EvidenceIdentity.Origin origin, long elapsed) {
        return state(tag, aid, origin, elapsed, pairedWall(elapsed), BOOT);
    }
    private void writeModel(VisitTracker.State state) throws Exception {
        String encoded = LearningPersistence.write(new LearningPersistence.Data(
            List.of(), List.of(), List.of(), List.of(), 0, 0, state, null));
        assertTrue(preferences.edit().putString("model", encoded).commit());
        var decoded = LearningPersistence.readDetailed(preferences.getString("model", ""));
        assertEquals(0, decoded.rejectedRows());
        assertEquals(state, decoded.data().tracker());
    }
    private void writeCheckpoint(VisitTracker.State state) {
        assertTrue(SelectionSourceStore.save(preferences, state));
        var loaded = SelectionSourceStore.load(preferences);
        assertEquals(SelectionSourceStore.Status.VALID, loaded.status());
        assertEquals(state, loaded.state());
    }
    private VisitTracker.State recover() throws Exception {
        Method load = SmartCoordinator.class.getDeclaredMethod("load");
        load.setAccessible(true); load.invoke(fixture.smart);
        assertFalse("The real main-model load must not be bypassed by a storage error",
            (Boolean)Review060RegressionTest.get(fixture.smart, "modelReadBlocked"));
        return ((VisitTracker)Review060RegressionTest.get(fixture.smart, "visits")).snapshot();
    }
    private void assertSelection(VisitTracker.State actual, String aid, EvidenceIdentity.Origin origin) throws Exception {
        assertEquals(aid, actual.selectedAid());
        assertEquals(origin, actual.origin());
        assertEquals(origin, ((VisitTracker)Review060RegressionTest.get(fixture.smart, "visits")).origin());
    }

    @Test public void futureElapsedPassiveModelCannotReplaceValidModelCheckpoint() throws Exception {
        long future = now + 1000;
        writeModel(state("future-main", B, EvidenceIdentity.Origin.PASSIVE, future, pairedWall(future), BOOT));
        VisitTracker.State durable = paired("executed", A, EvidenceIdentity.Origin.MODEL, now - 4000);
        writeCheckpoint(durable);

        VisitTracker.State restored = recover();
        assertSelection(restored, A, EvidenceIdentity.Origin.MODEL);
        assertEquals(durable.episode(), restored.episode());
    }

    @Test public void wrongWallPassiveModelCannotReplaceValidModelCheckpoint() throws Exception {
        long newer = now - 1000;
        // The elapsed value appears newer, but the wall pair has drifted by a full minute.
        writeModel(state("wrong-wall-main", B, EvidenceIdentity.Origin.PASSIVE,
            newer, pairedWall(newer) - 60000, BOOT));
        VisitTracker.State durable = paired("executed", A, EvidenceIdentity.Origin.MODEL, now - 4000);
        writeCheckpoint(durable);

        VisitTracker.State restored = recover();
        assertSelection(restored, A, EvidenceIdentity.Origin.MODEL);
        assertEquals(durable.episode(), restored.episode());
    }

    @Test public void genuinelyNewerMainModelWithBothValidClockPairsKeepsItsCurrentCardAndSource() throws Exception {
        VisitTracker.State current = paired("later-passive-visit", B, EvidenceIdentity.Origin.PASSIVE, now - 1000);
        writeModel(current);
        writeCheckpoint(paired("older-execution", A, EvidenceIdentity.Origin.MODEL, now - 4000));

        VisitTracker.State restored = recover();
        assertSelection(restored, B, EvidenceIdentity.Origin.PASSIVE);
        assertEquals(current.episode(), restored.episode());
        assertEquals(current.clock(), restored.clock());
    }

    @Test public void genuinelyNewerCheckpointWithBothValidClockPairsReplacesOlderMainModel() throws Exception {
        writeModel(paired("older-passive-visit", B, EvidenceIdentity.Origin.PASSIVE, now - 4000));
        VisitTracker.State durable = paired("newer-execution", A, EvidenceIdentity.Origin.MODEL, now - 1000);
        writeCheckpoint(durable);

        VisitTracker.State restored = recover();
        assertSelection(restored, A, EvidenceIdentity.Origin.MODEL);
        assertEquals(durable.episode(), restored.episode());
        assertEquals(durable.clock(), restored.clock());
    }

    @Test public void crossBootLargerElapsedCannotEraseModelRestriction() throws Exception {
        writeModel(paired("current-boot-passive", B, EvidenceIdentity.Origin.PASSIVE, now - 1000));
        long older = now - 4000;
        VisitTracker.State durable = state("previous-boot-execution", A, EvidenceIdentity.Origin.MODEL,
            older, pairedWall(older), "source-recovery-previous-boot");
        writeCheckpoint(durable);

        VisitTracker.State restored = recover();
        assertSelection(restored, A, EvidenceIdentity.Origin.MODEL);
        assertEquals(durable.episode(), restored.episode());
        assertEquals("RF continuity must not survive a different boot", "", restored.contact());
    }

    @Test public void crossBootPassiveAndManualConflictBecomesUnattributed() throws Exception {
        writeModel(paired("current-boot-passive", B, EvidenceIdentity.Origin.PASSIVE, now - 1000));
        long older = now - 4000;
        writeCheckpoint(state("previous-boot-manual", A, EvidenceIdentity.Origin.MANUAL,
            older, pairedWall(older), "source-recovery-previous-boot"));

        assertSelection(recover(), B, EvidenceIdentity.Origin.UNATTRIBUTED);
    }

    @Test public void equalElapsedConflictingOriginsCannotRestorePassiveEvenForTheSameCard() throws Exception {
        long at = now - 1000;
        writeModel(paired("passive-main", B, EvidenceIdentity.Origin.PASSIVE, at));
        writeCheckpoint(paired("manual-checkpoint", B, EvidenceIdentity.Origin.MANUAL, at));

        assertSelection(recover(), B, EvidenceIdentity.Origin.UNATTRIBUTED);
    }

    @Test public void equalElapsedConflictingCardsKeepTheModelRestriction() throws Exception {
        long at = now - 1000;
        writeModel(paired("passive-main", B, EvidenceIdentity.Origin.PASSIVE, at));
        VisitTracker.State durable = paired("execution-checkpoint", A, EvidenceIdentity.Origin.MODEL, at);
        writeCheckpoint(durable);

        VisitTracker.State restored = recover();
        assertSelection(restored, A, EvidenceIdentity.Origin.MODEL);
        assertEquals(durable.episode(), restored.episode());
    }

    @Test public void corruptCheckpointCannotLeaveTheRecoveredMainModelPassive() throws Exception {
        writeModel(paired("passive-main", B, EvidenceIdentity.Origin.PASSIVE, now - 1000));
        String corrupt = "{broken-source-checkpoint";
        assertTrue(preferences.edit().putString(SelectionSourceStore.KEY, corrupt).commit());
        assertEquals(SelectionSourceStore.Status.CORRUPT, SelectionSourceStore.load(preferences).status());

        assertSelection(recover(), B, EvidenceIdentity.Origin.UNATTRIBUTED);
        assertEquals("Recovery must preserve the damaged payload for diagnosis", corrupt,
            preferences.getString(SelectionSourceStore.KEY, ""));
    }
    @Test public void emptyModelAndCorruptCheckpointCannotBecomePassiveAtInitialization() throws Exception {
        preferences.edit().remove("model").putString(SelectionSourceStore.KEY,"{damaged-current-checkpoint").commit();
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED,recover().origin());
        assertEquals(SelectionSourceStore.Status.CORRUPT,SelectionSourceStore.load(preferences).status());
    }
    @Test public void missingCheckpointShapeDoesNotRestoreItsHistoricalSource() throws Exception {
        writeCheckpoint(paired("source",A,EvidenceIdentity.Origin.EXPLORATION,now-1000));
        org.json.JSONObject root=new org.json.JSONObject(preferences.getString(SelectionSourceStore.KEY,""));
        root.getJSONObject("tracker").remove("sparse");
        preferences.edit().remove("model").putString(SelectionSourceStore.KEY,root.toString()).commit();
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED,recover().origin());
    }
    @Test public void oldOrMalformedCalibrationCannotBlockCurrentSnapshotPersistence() throws Exception {
        writeModel(paired("current-model",B,EvidenceIdentity.Origin.PASSIVE,now-1000));
        String valid=CalibrationPersistence.encode(new SelectionCalibration().snapshot());
        for(String invalid:java.util.List.of(new org.json.JSONObject(valid).put("version",SelectionCalibration.SNAPSHOT_VERSION-1).toString(),"{broken-calibration")) {
            boolean upgradesAssociations = !preferences.contains("association_policy");
            preferences.edit().putString("calibration_v2",invalid).commit();recover();
            assertFalse((Boolean)Review060RegressionTest.get(fixture.smart,"calibrationReadBlocked"));
            if (upgradesAssociations) {
                assertEquals(1, preferences.getInt("association_policy", 0));
                assertEquals(CalibrationPersistence.decode(valid), CalibrationPersistence.decode(preferences.getString("calibration_v2","")));
            } else assertFalse(preferences.contains("calibration_v2"));
            java.lang.reflect.Method save=SmartCoordinator.class.getDeclaredMethod("save");save.setAccessible(true);
            assertEquals(Boolean.TRUE, save.invoke(fixture.smart));
            assertEquals(CalibrationPersistence.decode(valid), CalibrationPersistence.decode(preferences.getString("calibration_v2","")));
        }
    }

    @Test public void malformedAssociationPolicyStillRepairsWithoutBlockingSave() throws Exception {
        writeModel(paired("current-model", B, EvidenceIdentity.Origin.PASSIVE, now - 1000));
        preferences.edit().putString("association_policy", "1").commit();
        recover();
        assertEquals(1, preferences.getInt("association_policy", 0));
        java.lang.reflect.Method save = SmartCoordinator.class.getDeclaredMethod("save");
        save.setAccessible(true); assertEquals(Boolean.TRUE, save.invoke(fixture.smart));
    }
}
