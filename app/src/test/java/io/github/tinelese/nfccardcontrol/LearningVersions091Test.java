package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.UiLifecycle091Test.*;

import android.os.Bundle;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningVersions091Test {
    private static Bundle reference(long observation, long protocol) {
        Bundle row = row(A, observation, "active");
        if (protocol > 0) {
            row.putString("protocolRefId", B); row.putLong("protocolRefRevision", protocol);
            row.putString("summary", "已保存协议关联 " + protocol);
        } else row.putString("summary", "原始无线线索");
        return row;
    }

    private static Bundle projection(long observation, long protocol, long generation, long revision) {
        Bundle row = reference(observation, protocol);
        row.putLong("protocolHistoryGeneration", generation);
        row.putLong("protocolHistoryRevision", revision);
        return row;
    }

    private static void completeLinkedRead(Fixture f, String... expectedReads) throws Exception {
        assertEquals("The source completion schedules exactly one linked archive read", 1, f.reads.jobs.size());
        f.reads.runOne();
        assertEquals(List.of(expectedReads), f.wallet.reads);
        assertTrue("The linked reply must not poll or refresh the source again", f.reads.jobs.isEmpty());
    }

    @Test public void olderAndMissingReferenceSnapshotsCannotRestartACompletedDetailRead() throws Exception {
        Fixture f = new Fixture(); LearningBrowserUi browser = f.browser(() -> {});
        String route = LearningBrowserUi.recordRoute(A);
        f.wallet.rows.put(A, reference(4, 2));
        browser.observeSnapshot(smart(reference(4, 1)), route);
        browser.activate(route); f.reads.runOne();
        completeLinkedRead(f, A, B);
        for (int i = 0; i < 6; i++) {
            browser.observeSnapshot(smart(reference(4, i % 2)), route);
            idle(0);
            assertTrue("A stale summary must not cause another detail call", f.reads.jobs.isEmpty());
            assertEquals(2, cached(browser, A).getLong("protocolRefRevision"));
            assertEquals("已保存协议关联 2", cached(browser, A).getString("summary"));
        }
        assertEquals(List.of(A, B), f.wallet.reads);
        f.wallet.rows.put(A, reference(4, 3));
        browser.observeSnapshot(smart(reference(4, 3)), route);
        browser.observeSnapshot(smart(reference(4, 3)), route);
        assertEquals(1, f.reads.jobs.size()); f.reads.runOne();
        assertEquals(3, cached(browser, A).getLong("protocolRefRevision"));
        completeLinkedRead(f, A, B, A, B);
    }

    @Test public void oldGroupMetadataCannotEraseAReferenceButFullReadCanConfirmRemoval() throws Exception {
        Fixture f = new Fixture(); LearningBrowserUi browser = f.browser(() -> {});
        String route = LearningBrowserUi.recordRoute(A);
        f.wallet.rows.put(A, reference(4, 2));
        browser.activate(route); f.reads.runOne();
        completeLinkedRead(f, A, B);
        Method remember = LearningBrowserUi.class.getDeclaredMethod("remember", Bundle.class);
        remember.setAccessible(true);
        remember.invoke(browser, reference(4, 0));
        assertEquals(2, cached(browser, A).getLong("protocolRefRevision"));
        assertTrue(f.reads.jobs.isEmpty());
        f.wallet.rows.put(A, reference(4, 0));
        browser.activate(route); f.reads.runOne();
        assertEquals("", cached(browser, A).getString("protocolRefId", ""));
        assertEquals(List.of(A, B, A), f.wallet.reads); assertTrue(f.reads.jobs.isEmpty());
    }

    @Test public void fullRepliesCannotDowngradeTheSameProtocolReference() throws Exception {
        Fixture f = new Fixture(); LearningBrowserUi browser = f.browser(() -> {});
        String route = LearningBrowserUi.recordRoute(A);
        f.wallet.rows.put(A, reference(4, 2)); browser.activate(route); f.reads.runOne();
        completeLinkedRead(f, A, B);
        f.wallet.rows.put(A, reference(4, 1)); browser.activate(route); f.reads.runOne();
        assertEquals(2, cached(browser, A).getLong("protocolRefRevision"));
        assertEquals(List.of(A, B, A), f.wallet.reads);
        assertTrue(f.reads.jobs.isEmpty());
    }

    @Test public void newObservationVersionAndLearningGenerationCanDropAnOldReference() throws Exception {
        Fixture f = new Fixture(); LearningBrowserUi browser = f.browser(() -> {});
        String route = LearningBrowserUi.recordRoute(A);
        browser.observeSnapshot(smart(reference(4, 2)), route);
        f.wallet.rows.put(A, reference(4, 2)); browser.activate(route); f.reads.runOne();
        completeLinkedRead(f, A, B);
        f.wallet.rows.put(A, reference(5, 0));
        browser.observeSnapshot(smart(reference(5, 0)), route); f.reads.runOne();
        assertEquals("", cached(browser, A).getString("protocolRefId", ""));
        f.wallet.rows.put(A, reference(5, 3)); browser.activate(route); f.reads.runOne();
        assertEquals(1, f.reads.jobs.size());
        Bundle cleared = smart(); cleared.putLong("learningGeneration", 2);
        browser.observeSnapshot(cleared, "settings");
        assertNull(cached(browser, A));
        f.reads.runOne(); // The obsolete executor job releases its lane without entering Binder.
        assertEquals(List.of(A, B, A, A), f.wallet.reads); assertTrue(f.reads.jobs.isEmpty());
    }

    @Test public void newerProjectionCanRemoveAReferenceAndOlderSnapshotsCannotResurrectIt() throws Exception {
        Fixture f = new Fixture(); LearningBrowserUi browser = f.browser(() -> {});
        String route = LearningBrowserUi.recordRoute(A);
        f.wallet.rows.put(A, projection(4, 2, 7, 20));
        browser.activate(route); f.reads.runOne();
        completeLinkedRead(f, A, B);
        browser.observeSnapshot(smart(projection(4, 0, 7, 19)), route);
        browser.observeSnapshot(smart(reference(4, 0)), route);
        assertEquals(B, cached(browser, A).getString("protocolRefId"));
        assertTrue(f.reads.jobs.isEmpty());
        f.wallet.rows.put(A, projection(4, 0, 7, 21));
        browser.observeSnapshot(smart(projection(4, 0, 7, 21)), route); f.reads.runOne();
        assertEquals("", cached(browser, A).getString("protocolRefId", ""));
        for (int i = 0; i < 4; i++) {
            browser.observeSnapshot(smart(i % 2 == 0 ? projection(4, 2, 7, 20) : reference(4, 2)), route);
            assertEquals("", cached(browser, A).getString("protocolRefId", ""));
            assertEquals(21, cached(browser, A).getLong("protocolHistoryRevision"));
            assertTrue(f.reads.jobs.isEmpty());
        }
        f.wallet.rows.put(A, projection(4, 1, 8, 1));
        browser.observeSnapshot(smart(projection(4, 1, 8, 1)), route); f.reads.runOne();
        assertEquals(8, cached(browser, A).getLong("protocolHistoryGeneration"));
        assertEquals(1, cached(browser, A).getLong("protocolRefRevision"));
        completeLinkedRead(f, A, B, A, A, B);
    }

    @Test public void notificationMetadataPreservesProjectionProofWithoutFrozenDetails() throws Exception {
        Fixture f = new Fixture();
        f.wallet.rows.put(A, projection(4, 2, 7, 20));
        f.controller.learningAction(A, "revoke", 4, ignored -> {}); f.actions.runOne();
        Bundle metadata = f.controller.learningUpdatesAfter(0).get(0).metadata();
        assertEquals(7, metadata.getLong("protocolHistoryGeneration"));
        assertEquals(20, metadata.getLong("protocolHistoryRevision"));
        assertFalse(metadata.containsKey("clues"));
    }

    @Test public void walletReplacementWithSameLearningGenerationDropsHistoricalCachedDetail() throws Exception {
        Fixture f=new Fixture(); LearningBrowserUi browser=f.browser(()->{});
        f.controller.snapshot.putString("generation","wallet-a");
        browser.observeSnapshot(smart(),"settings");
        browser.openRecord(row(A,7,"active")); assertNotNull(cached(browser,A));
        f.controller.snapshot.putString("generation","wallet-b");
        browser.observeSnapshot(smart(),"settings");
        assertNull(cached(browser,A));
        browser.openRecord(row(A,1,"pending"));
        assertEquals(1,cached(browser,A).getLong("revision"));
    }

    @Test public void sameRevisionTimestampCardAndAvailableActionsReachCachedLearningRows() throws Exception {
        Fixture f=new Fixture(); LearningBrowserUi browser=f.browser(()->{});
        Bundle previous=row(A,2,"active"); previous.putLong("wall",100);
        previous.putBoolean("canRevoke",true); previous.putString("aid","A000000001");
        browser.openRecord(previous); browser.observeSnapshot(smart(previous),"settings");
        Bundle revised=new Bundle(previous); revised.putLong("wall",200);
        browser.observeSnapshot(smart(revised),"settings"); assertEquals(200,cached(browser,A).getLong("wall"));
        revised.putString("aid","A000000002");
        browser.observeSnapshot(smart(revised),"settings"); assertEquals("A000000002",cached(browser,A).getString("aid"));
        revised.putBoolean("canRevoke",false); revised.putBoolean("canRestore",true);
        browser.observeSnapshot(smart(revised),"settings"); assertFalse(cached(browser,A).getBoolean("canRevoke"));
        assertTrue(cached(browser,A).getBoolean("canRestore"));
    }

    @Test public void olderFullRecordCannotEnableActionsOnAnUnverifiedNewerSummary() throws Exception {
        Fixture f=new Fixture(); LearningBrowserUi browser=f.browser(()->{});
        Bundle summary=row(A,7,"active"); summary.putBoolean("canRevoke",true);
        browser.openRecord(summary);
        f.wallet.rows.put(A,row(A,4,"active"));
        browser.activate(LearningBrowserUi.recordRoute(A)); f.reads.runOne();
        var layout=new android.widget.LinearLayout(f.app);
        browser.render(layout,LearningBrowserUi.recordRoute(A));
        action(browser,A,"revoke");
        assertTrue(f.actions.jobs.isEmpty());
        assertNotNull(UiRedesignTest.findText(layout,"重新读取"));
        f.wallet.rows.put(A,summary);
        browser.activate(LearningBrowserUi.recordRoute(A)); f.reads.runOne();
        action(browser,A,"revoke");
        assertEquals(1,f.actions.jobs.size());
    }


    @Test public void restoredClueSelectionBelongsToItsOriginalLearningStore() {
        Fixture fixture = new Fixture();
        LearningBrowserUi original = fixture.browser(() -> {});
        Bundle view = new Bundle(), clues = new Bundle(), queries = new Bundle();
        clues.putString(A, "wifi");
        queries.putString("radio", "门口");
        view.putBundle("learningSelectedClues", clues);
        view.putBundle("learningQueries", queries);
        original.restore(view);
        fixture.controller.snapshot.putString("generation", "first");
        original.observeSnapshot(smart(), "settings");
        Bundle saved = new Bundle();
        original.save(saved);
        for (int change = 0; change < 3; change++) {
            LearningBrowserUi restored = fixture.browser(() -> {});
            restored.restore(saved);
            fixture.controller.snapshot.putString("generation", change == 2 ? "second" : "first");
            Bundle current = smart();
            if (change == 1) current.putLong("learningGeneration", 2);
            restored.observeSnapshot(current, "settings");
            Bundle after = new Bundle();
            restored.save(after);
            assertEquals(change == 0, after.getBundle("learningSelectedClues").containsKey(A));
            assertEquals("门口", after.getBundle("learningQueries").getString("radio"));
        }
    }
}
