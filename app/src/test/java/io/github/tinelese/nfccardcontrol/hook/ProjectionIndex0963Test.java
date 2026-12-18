package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class ProjectionIndex0963Test {
    private static final long WALL = 2_000_000_000_000L;
    private static final Map<String,Integer> RADIO = Map.of("w:one", -50);
    private final SmartEngine engine = new SmartEngine();
    private final ObservationLedger ledger = new ObservationLedger();
    private final DailyLearning daily = new DailyLearning();
    private static SmartEngine.Frame frame() { return new SmartEngine.Frame(RADIO, Set.of(), 1000, 9); }
    private static EvidenceIdentity identity(String contact, String measurement) {
        return new EvidenceIdentity(contact, "visit", measurement, "episode", EvidenceIdentity.Origin.MANUAL,
            Map.of("w:one", "scan"));
    }
    private static SmartEngine.Sample sample(String aid, EvidenceIdentity source, long wall) {
        return new SmartEngine.Sample(aid, RADIO, 9, wall, false, true, true, source);
    }
    private LearningBrowserModel.State state() {
        return new LearningBrowserModel.State(ledger, engine, daily, List.of(
            new SmartEngine.Card("A", "公司", true, ""), new SmartEngine.Card("B", "小区", true, "")), WALL + 100);
    }
    @Test public void lookupKeepsCardContactMeasurementAndWallSeparate() {
        var source = identity("contact", "measurement");
        var visit = ledger.record("first", "A", frame(), WALL, false, false, source);
        var owned = sample("A", source.withOrigin(EvidenceIdentity.Origin.NATIVE_RESULT), WALL);
        var otherCard = sample("B", source, WALL);
        var otherTime = sample("A", source, WALL + 1);
        var otherContact = sample("A", identity("other", "measurement"), WALL);
        var otherMeasurement = sample("A", identity("contact", "other"), WALL);
        engine.samples.addAll(List.of(owned, otherCard, otherTime, otherContact, otherMeasurement));
        Set<String> ids = new HashSet<>();
        for (Bundle row : LearningBrowserModel.groupRows(state(), "radio")) ids.add(row.getString("id"));
        assertEquals(Set.of(LearningBrowserModel.observationId(visit), LearningBrowserModel.sampleId(otherCard),
            LearningBrowserModel.sampleId(otherTime), LearningBrowserModel.sampleId(otherContact),
            LearningBrowserModel.sampleId(otherMeasurement)), ids);
        assertNull(LearningBrowserModel.metadata(state(), LearningBrowserModel.sampleId(owned)));
        assertEquals(5, LearningBrowserModel.overview(state()).radioCount());
    }
    @Test public void missingIdsDoNotMergeUnknownSampleIntoUnrelatedHistory() {
        for (var source : List.of(EvidenceIdentity.unknown(), identity("contact", ""), identity("", "measurement"))) {
            ledger.visits.clear(); engine.samples.clear();
            var visit = ledger.record("unknown", "A", frame(), WALL, false, false, source);
            var sample = sample("A", source, WALL); engine.samples.add(sample);
            assertNotNull(LearningBrowserModel.metadata(state(), LearningBrowserModel.sampleId(sample)));
            assertNotNull(LearningBrowserModel.metadata(state(), LearningBrowserModel.observationId(visit)));
        }
    }
    @Test public void pendingDeduplicationAndNextReadFollowCurrentEvidence() {
        var source = identity("contact", "measurement");
        var visit = ledger.record("original", "A", frame(), WALL, false, false, source);
        engine.samples.add(sample("A", source, WALL));
        daily.tentative.add(new DailyLearning.Observation("A", frame(), WALL, false, source));
        daily.tentative.add(new DailyLearning.Observation("A", frame(), WALL + 1, false, source));
        assertEquals(1, LearningBrowserModel.overview(state()).radioCount());
        assertEquals(0, LearningBrowserModel.overview(state()).pendingCount());
        assertEquals(2, LearningBrowserModel.historyRows(state()).size());
        engine.samples.clear();
        assertEquals(0, LearningBrowserModel.overview(state()).radioCount());
        assertEquals(0, LearningBrowserModel.overview(state()).pendingCount());
        assertEquals(2, LearningBrowserModel.historyRows(state()).size());
        ledger.revoke(visit.recordId(), visit.revision(), "用户撤销", WALL + 2);
        engine.samples.add(sample("A", source, WALL));
        assertEquals(0, LearningBrowserModel.overview(state()).radioCount());
        assertEquals("revoked", LearningBrowserModel.metadata(state(), LearningBrowserModel.observationId(visit)).getString("status"));
    }
}
