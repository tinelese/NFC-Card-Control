package io.github.tinelese.nfccardcontrol;

import static io.github.tinelese.nfccardcontrol.LearningClueRows097Test.*;
import static org.junit.Assert.*;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ScrollView;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.hook.LearningProtocolBrowser;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;

/** Actual Activity -> controller -> provider -> in-place UI delivery, without selecting reader first. */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningReaderCount0912Test {
    private static final String FIRST = "observation:count0912", SECOND = "observation:other0912";
    private static final String READER = "protocol:count0912", OTHER = "protocol:other0912";
    private static final String AID = "A000000001";

    private static Object get(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    private static void frames() {
        for (int i = 0; i < 20; i++) Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
    }

    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> work = new ArrayDeque<>();
        @Override public void execute(Runnable command) { work.addLast(command); }
        void background() throws Exception {
            assertFalse("Expected a scheduled archive read", work.isEmpty());
            var worker = Executors.newSingleThreadExecutor();
            try { worker.submit(work.removeFirst()).get(5, TimeUnit.SECONDS); }
            finally { worker.shutdownNow(); assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS)); }
        }
        void one() throws Exception { background(); frames(); }
        void drain() throws Exception {
            int budget = 8;
            while (!work.isEmpty()) {
                assertTrue("Data delivery must not create a permanent polling loop", budget-- > 0);
                one();
            }
        }
    }

    private static final class Archive extends ContentProvider {
        final Map<String, Bundle> records = new HashMap<>();
        final List<String> requested = new ArrayList<>();
        String readerCode = "OK";
        String sourceCode = "OK";
        Archive() {
            records.put(FIRST, source(FIRST, READER)); records.put(SECOND, source(SECOND, OTHER));
            records.put(READER, protocol(READER, 5)); records.put(OTHER, protocol(OTHER, 5));
        }
        private static Bundle source(String id, String owner) {
            Bundle source = new Bundle();
            source.putString("id", id); source.putString("kind", "radio"); source.putString("name", "公司门禁");
            source.putString("status", "active"); source.putLong("revision", 4);
            source.putLong("wall", System.currentTimeMillis() - 1000);
            source.putBoolean("canRevoke", true); source.putBoolean("detailComplete", true);
            source.putString("protocolRefId", owner); source.putLong("protocolRefRevision", 5);
            source.putLong("protocolHistoryGeneration", 1); source.putLong("protocolHistoryRevision", 5);
            ArrayList<Bundle> wifi = new ArrayList<>(), bluetooth = new ArrayList<>();
            for (int i = 0; i < 32; i++) {
                String suffix = String.format(java.util.Locale.ROOT, "%02X", i);
                wifi.add(entry("wifi-" + i, "wifi:32:84:6A:91:0F:" + suffix, -1, "公司 Wi-Fi",
                        field("SSID", "公司 Wi-Fi"), field("BSSID", "32:84:6A:91:0F:" + suffix)));
                bluetooth.add(entry("bt-" + i, "bluetooth:AA:BB:CC:DD:EE:" + suffix, -1, "门口蓝牙",
                        field("设备名称", "门口蓝牙"), field("设备地址", "AA:BB:CC:DD:EE:" + suffix)));
            }
            source.putParcelableArrayList("clues", new ArrayList<>(List.of(
                    clue("wifi", wifi.toArray(Bundle[]::new)), clue("bluetooth", bluetooth.toArray(Bundle[]::new)),
                    clue("cell", entry("cell", "cell:460:00:1:2", -1, "服务基站", field("运营商", "中国移动"))))));
            return source;
        }
        private static Bundle protocol(String id, long revision) {
            Bundle raw = new Bundle();
            raw.putString("id", id); raw.putString("aid", AID); raw.putString("contact", id + ":contact");
            raw.putString("source", "MANUAL"); raw.putString("status", "active"); raw.putLong("revision", revision);
            raw.putLong("wall", System.currentTimeMillis() - 1000); raw.putLong("lastSeen", System.currentTimeMillis());
            raw.putBoolean("settled", true); raw.putBoolean("trialEligible", true);
            raw.putInt("eventCount", 23); raw.putBoolean("eventsTruncated", false);
            raw.putString("protocolEvents", "0:FIELD_ON;18:TRANSCEIVE:26;29:TRANSCEIVE:50;revision=" + revision);
            return LearningProtocolBrowser.record(raw, List.of(new SmartEngine.Card(AID, "公司门禁", true, "")));
        }
        @Override public Bundle call(String method, String operation, Bundle input) {
            assertEquals(Contract.RPC, method); assertEquals("learningRead", operation);
            assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            String id = input.getString("id"); requested.add(id);
            assertTrue("Only this visible record and its owner may be read", records.containsKey(id));
            Bundle result = new Bundle(); result.putInt("protocol", Contract.PROTOCOL);
            result.putLong("learningGeneration", 1);
            String code = id.startsWith("protocol:") ? readerCode : sourceCode;
            result.putString("code", code);
            if (code.equals("OK")) result.putBundle("row", new Bundle(records.get(id)));
            else result.putString("message", code.equals("NOT_FOUND") ? "存档已清空" : "读卡器暂不可用");
            return result;
        }
        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        @Override public String getType(Uri u) { return null; }
        @Override public Uri insert(Uri u, ContentValues v) { return null; }
        @Override public int delete(Uri u, String s, String[] a) { return 0; }
        @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
    }

    private static final class Fixture implements AutoCloseable {
        final ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        final ProbeController previous = app.controller();
        final String previousTheme = app.getSharedPreferences(Ui.PREFS, 0).getString("theme", "system");
        final boolean previousMaterial = app.getSharedPreferences(Ui.PREFS, 0).getBoolean("material", true);
        final Archive archive = new Archive();
        final Queue reads = new Queue();
        final ActivityController<MainActivity> life;
        final MainActivity activity;
        final LearningBrowserUi browser;
        Fixture(String theme, boolean material, float font) throws Exception {
            RuntimeEnvironment.setFontScale(font);
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).putBoolean("material", material).commit();
            ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, archive);
            Executor parked = ignored -> {};
            ProbeController controller = new ProbeController(app, parked, parked, parked, parked, parked,
                    parked, parked, parked, parked, reads, parked);
            controller.snapshot = UiRedesignTest.demo(); controller.connected = true;
            set(app, "controller", controller);
            life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible();
            activity = life.get(); browser = (LearningBrowserUi) get(activity, "learningBrowser");
            activity.navigate(LearningBrowserUi.recordRoute(FIRST), false);
            reads.one(); // Deliver the original record; its linked archive remains asynchronous.
        }
        View root() { return activity.getWindow().getDecorView(); }
        View tag(String tag) { View view = root().findViewWithTag(tag); assertNotNull(tag, view); return view; }
        void count(String kind, String expected) {
            assertNotNull("Expected " + kind + " count " + expected,
                    UiRedesignTest.findText(tag("learning-clue-tab:" + kind), expected));
        }
        void metadata() {
            Bundle snapshot = new Bundle(), row = new Bundle(archive.records.get(FIRST)); row.remove("clues");
            snapshot.putLong("learningGeneration", 1);
            snapshot.putParcelableArrayList("learningRows", new ArrayList<>(List.of(row)));
            browser.observeSnapshot(snapshot, LearningBrowserUi.recordRoute(FIRST));
        }
        void tapEdge(View target) {
            target.requestRectangleOnScreen(new Rect(0, 0, target.getWidth(), target.getHeight()), true); frames();
            assertTrue(target.getWidth() >= Ui.dp(activity, 48)); assertTrue(target.getHeight() >= Ui.dp(activity, 48));
            Matrix global = new Matrix(), rootGlobal = new Matrix(), inverse = new Matrix();
            target.transformMatrixToGlobal(global); root().transformMatrixToGlobal(rootGlobal);
            assertTrue(rootGlobal.invert(inverse));
            float[] point = {target.getWidth() - Ui.dp(activity, 3), target.getHeight() / 2f};
            global.mapPoints(point); inverse.mapPoints(point);
            long now = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, point[0], point[1], 0);
            MotionEvent up = MotionEvent.obtain(now, now + 12, MotionEvent.ACTION_UP, point[0], point[1], 0);
            try { root().dispatchTouchEvent(down); root().dispatchTouchEvent(up); }
            finally { down.recycle(); up.recycle(); }
            frames();
        }
        @Override public void close() throws Exception {
            life.close(); set(app, "controller", previous); RuntimeEnvironment.setFontScale(1f);
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", previousTheme)
                    .putBoolean("material", previousMaterial).commit();
        }
    }

    @Test public void openingRecordResolvesReaderCountBeforeAnyTabClickAndKeepsExistingViews() throws Exception {
        for (String theme : List.of("light", "dark")) for (boolean material : List.of(true, false))
                try (Fixture f = new Fixture(theme, material, 1f)) {
            f.count("wifi", "32"); f.count("bluetooth", "32"); f.count("cell", "1"); f.count("reader", "…");
            assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            assertEquals("Entering details must request its saved reader without selecting a tab", 1, f.reads.work.size());
            View tabs = f.tag("learning-clue-tabs:" + FIRST), reader = f.tag("learning-clue-tab:reader");
            View banner = f.tag("learning-record-banner:" + FIRST), evidence = f.tag("learning-evidence:" + FIRST);
            View action = f.tag("learning-revoke:" + FIRST); Object scroll = get(f.activity, "scroll");
            f.reads.drain();
            assertEquals(List.of(FIRST, READER), f.archive.requested);
            f.count("reader", "1"); assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            assertTrue(reader.getContentDescription().toString().contains("1 份协议存档"));
            assertNull("Twenty-three events are not twenty-three readers", UiRedesignTest.findText(reader, "23"));
            assertSame(tabs, f.tag("learning-clue-tabs:" + FIRST)); assertSame(reader, f.tag("learning-clue-tab:reader"));
            assertSame(banner, f.tag("learning-record-banner:" + FIRST)); assertSame(evidence, f.tag("learning-evidence:" + FIRST));
            assertSame(action, f.tag("learning-revoke:" + FIRST)); assertSame(scroll, get(f.activity, "scroll"));
            UiRedesignTest.capture(f.activity, "ui0912-count-" + theme + "-material-" + material);
            for (String kind : List.of("bluetooth", "cell", "reader", "wifi")) {
                f.tapEdge(f.tag("learning-clue-tab:" + kind));
                assertTrue(f.tag("learning-clue-tab:" + kind).isSelected()); f.count("reader", "1");
            }
            assertTrue("Tabs do not start additional reads", f.reads.work.isEmpty());
            assertEquals(List.of(FIRST, READER), f.archive.requested);
        }
    }

    @Test public void tabSwitchesDuringPendingReadDoNotCancelOrDuplicateTheCountRequest() throws Exception {
        try (Fixture f = new Fixture("light", true, 1f)) {
            for (int i = 0; i < 4; i++) for (String kind : List.of("bluetooth", "cell", "wifi"))
                f.browser.selectClue(FIRST, kind);
            assertEquals(1, f.reads.work.size()); f.reads.drain();
            assertEquals(List.of(FIRST, READER), f.archive.requested); f.count("reader", "1");
            assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
        }
    }

    @Test public void leavingBeforeBinderCancelsOldArchiveAndOnlyCountsTheNewRecord() throws Exception {
        try (Fixture f = new Fixture("light", true, 1f)) {
            f.activity.navigate(LearningBrowserUi.recordRoute(SECOND), false); f.reads.drain();
            assertEquals(List.of(FIRST, SECOND, OTHER), f.archive.requested);
            assertFalse(((Map<?, ?>) get(f.browser, "records")).containsKey(READER));
            f.count("reader", "1"); assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            assertNull(f.root().findViewWithTag("learning-evidence:" + FIRST));
        }
    }

    @Test public void responseAlreadyReturnedFromBinderCannotPolluteANewRecord() throws Exception {
        try (Fixture f = new Fixture("dark", true, 1f)) {
            f.reads.background(); // The old result is posted, but the UI has not accepted it.
            f.activity.navigate(LearningBrowserUi.recordRoute(SECOND), false); frames(); f.reads.drain();
            assertEquals(List.of(FIRST, READER, SECOND, OTHER), f.archive.requested);
            assertFalse(((Map<?, ?>) get(f.browser, "records")).containsKey(READER));
            f.count("reader", "1"); assertNotNull(f.tag("learning-evidence:" + SECOND));
        }
    }

    @Test public void newerReferenceSupersedesAnInFlightReadWhileWifiRemainsSelected() throws Exception {
        try (Fixture f = new Fixture("light", true, 1f)) {
            f.reads.background();
            f.archive.records.get(FIRST).putLong("protocolRefRevision", 6);
            f.archive.records.get(FIRST).putLong("protocolHistoryRevision", 6);
            f.archive.records.put(READER, Archive.protocol(READER, 6));
            f.metadata(); frames();
            f.count("reader", "…"); assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            f.reads.drain(); f.count("reader", "1");
            Bundle accepted = (Bundle) ((Map<?, ?>) get(f.browser, "records")).get(READER);
            assertEquals(6, accepted.getLong("revision"));
            assertEquals(List.of(FIRST, READER, FIRST, READER), f.archive.requested);
            assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
        }
    }

    @Test public void failedReadKeepsAnUnknownCountWithoutPollingUntilExplicitRetry() throws Exception {
        try (Fixture f = new Fixture("dark", true, 1f)) {
            f.archive.readerCode = "UNAVAILABLE"; f.reads.drain(); f.count("reader", "…");
            assertTrue(f.tag("learning-clue-tab:reader").getContentDescription().toString().contains("存档读取失败"));
            for (String kind : List.of("reader", "wifi", "cell", "reader")) f.browser.selectClue(FIRST, kind);
            f.browser.activate(LearningBrowserUi.recordRoute(FIRST)); f.reads.drain();
            assertEquals(List.of(FIRST, READER, FIRST), f.archive.requested);
            assertTrue(f.reads.work.isEmpty()); f.count("reader", "…");
            f.archive.readerCode = "OK"; f.tag("learning-reader-retry:" + FIRST).performClick(); f.reads.drain();
            f.count("reader", "1"); assertEquals(List.of(FIRST, READER, FIRST, READER), f.archive.requested);
        }
    }

    @Test public void confirmedMissingOrEmptyArchivesNeverBecomeAPlaceholderOne() throws Exception {
        for (String result : List.of("NOT_FOUND", "EMPTY")) try (Fixture f = new Fixture("light", true, 1f)) {
            if (result.equals("NOT_FOUND")) f.archive.readerCode = result;
            else f.archive.records.get(READER).putParcelableArrayList("clues", new ArrayList<Bundle>());
            f.reads.drain();
            assertNull(f.root().findViewWithTag("learning-clue-tab:reader"));
            assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            f.browser.activate(LearningBrowserUi.recordRoute(FIRST)); f.reads.drain();
            assertEquals(List.of(FIRST, READER, FIRST), f.archive.requested);
        }
    }

    @Test public void explicitReaderRetryWaitsForSourceRefreshAndRunsOnceEvenIfSourceFails() throws Exception {
        for (String sourceCode : List.of("OK", "UNAVAILABLE")) try (Fixture f = new Fixture("light", true, 1f)) {
            f.archive.readerCode = "UNAVAILABLE"; f.reads.drain();
            f.browser.selectClue(FIRST, "reader");
            f.activity.navigate(LearningBrowserUi.recordRoute(FIRST), false);
            assertEquals(1, f.reads.work.size());
            f.tag("learning-reader-retry:" + FIRST).performClick(); frames();
            assertNotNull(UiRedesignTest.findText(f.root(), "等待记录读取完成后重读读卡器资料"));
            assertNull(f.root().findViewWithTag("learning-reader-retry:" + FIRST));
            assertEquals("The source keeps the only submitted read", 1, f.reads.work.size());
            assertEquals(List.of(FIRST, READER), f.archive.requested);
            f.archive.sourceCode = sourceCode; f.archive.readerCode = "OK";
            f.reads.one();
            assertEquals(List.of(FIRST, READER, FIRST), f.archive.requested);
            assertEquals("The explicit retry is submitted after the source completes", 1, f.reads.work.size());
            f.reads.one(); f.count("reader", "1");
            assertEquals(List.of(FIRST, READER, FIRST, READER), f.archive.requested);
            assertNull(get(f.browser, "readerRetry")); assertTrue(f.reads.work.isEmpty());
        }
    }

    @Test public void navigationDropsAReaderRetryWaitingForItsSource() throws Exception {
        try (Fixture f = new Fixture("light", true, 1f)) {
            f.archive.readerCode = "UNAVAILABLE"; f.reads.drain();
            f.browser.selectClue(FIRST, "reader");
            f.activity.navigate(LearningBrowserUi.recordRoute(FIRST), false);
            f.tag("learning-reader-retry:" + FIRST).performClick();
            assertNotNull(get(f.browser, "readerRetry"));
            f.archive.readerCode = "OK";
            f.activity.navigate(LearningBrowserUi.recordRoute(SECOND), false);
            assertNull(get(f.browser, "readerRetry")); f.reads.drain();
            assertEquals(List.of(FIRST, READER, SECOND, OTHER), f.archive.requested);
            f.count("reader", "1"); assertNotNull(f.tag("learning-evidence:" + SECOND));
        }
    }

    @Test public void changedReferenceDropsWaitingRetryBeforeLoadingTheCurrentArchive() throws Exception {
        for (String change : List.of("owner", "revision", "generation", "removed"))
                try (Fixture f = new Fixture("dark", true, 1f)) {
            f.archive.readerCode = "UNAVAILABLE"; f.reads.drain();
            f.browser.selectClue(FIRST, "reader");
            f.activity.navigate(LearningBrowserUi.recordRoute(FIRST), false);
            f.tag("learning-reader-retry:" + FIRST).performClick();
            assertNotNull(get(f.browser, "readerRetry"));
            Bundle source = f.archive.records.get(FIRST);
            source.putLong("protocolHistoryRevision", 6);
            switch (change) {
                case "owner" -> source.putString("protocolRefId", OTHER);
                case "revision" -> {
                    source.putLong("protocolRefRevision", 6);
                    f.archive.records.put(READER, Archive.protocol(READER, 6));
                }
                case "generation" -> source.putLong("protocolHistoryGeneration", 2);
                case "removed" -> { source.remove("protocolRefId"); source.remove("protocolRefRevision"); }
            }
            f.metadata(); assertNull(change, get(f.browser, "readerRetry"));
            f.archive.readerCode = "OK"; f.reads.drain();
            if (change.equals("removed")) {
                assertEquals(List.of(FIRST, READER, FIRST), f.archive.requested);
                assertNull(f.root().findViewWithTag("learning-clue-tab:reader"));
            } else {
                assertEquals(List.of(FIRST, READER, FIRST, change.equals("owner") ? OTHER : READER), f.archive.requested);
                f.count("reader", "1");
            }
            assertTrue(f.reads.work.isEmpty());
        }
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi")
    public void countArrivalKeepsLargeFontReaderAndAdjacentTouchTargetsUsable() throws Exception {
        try (Fixture f = new Fixture("dark", true, 2f)) {
            View reader = f.tag("learning-clue-tab:reader"); f.reads.drain(); f.count("reader", "1");
            assertSame(reader, f.tag("learning-clue-tab:reader"));
            for (String kind : List.of("cell", "reader", "bluetooth", "wifi")) {
                f.tapEdge(f.tag("learning-clue-tab:" + kind));
                assertTrue(f.tag("learning-clue-tab:" + kind).isSelected());
            }
            ((ScrollView) get(f.activity, "scroll")).scrollTo(0, 0); frames();
            UiRedesignTest.capture(f.activity, "ui0912-count-dark-double-font");
            assertEquals(List.of(FIRST, READER), f.archive.requested);
        }
    }
}
