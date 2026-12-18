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
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.tinelese.nfccardcontrol.core.Contract;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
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

/** Native viewport coverage for compact tabs and the actual asynchronous reference lifecycle. */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class UiLearning099Test {
    private static final String ID = "observation:ui099", PROTOCOL = "protocol:ui099";
    private static final String AP = "32:84:6A:91:0F:C2", OTHER = "32:84:6A:91:0F:C3";
    private static final String WIFI_KEY = "wifi:identity:wifi:" + AP;

    private static Object get(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    private static void frames() {
        for (int i = 0; i < 20; i++) Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
    }
    private static int countText(View view, String value) {
        int result = view instanceof TextView text && value.contentEquals(text.getText()) ? 1 : 0;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) result += countText(group.getChildAt(i), value);
        return result;
    }

    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> work = new ArrayDeque<>();
        @Override public void execute(Runnable command) { work.addLast(command); }
        void one() throws Exception {
            assertFalse(work.isEmpty());
            var worker = Executors.newSingleThreadExecutor();
            try { worker.submit(work.removeFirst()).get(5, TimeUnit.SECONDS); }
            finally { worker.shutdownNow(); assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS)); }
            frames();
        }
        void drain() throws Exception {
            int budget = 8;
            while (!work.isEmpty()) {
                assertTrue("A read result cannot start an automatic retry loop", budget-- > 0);
                one();
            }
        }
    }

    private static final class Archive extends ContentProvider {
        Bundle source = new Bundle(), protocol = new Bundle();
        String protocolCode = "OK";
        String fullTime;
        int protocolReads;
        Archive(boolean reader) {
            long wall = System.currentTimeMillis() - 60000;
            fullTime = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.CHINA)
                    .format(new java.util.Date(wall));
            source.putString("id", ID); source.putString("name", "北门"); source.putString("kind", "radio");
            source.putString("status", "active"); source.putLong("wall", wall); source.putLong("revision", 4);
            source.putBoolean("detailComplete", true); source.putBoolean("canRevoke", true);
            Bundle wifi = clue("wifi", entry("ap", "wifi:" + AP, wall, AP,
                    field("SSID", "NorthGate-WiFi"), field("BSSID", AP), field("信号强度", "-54 dBm"),
                    field("单项采样时间", fullTime)),
                    entry("other", "wifi:" + OTHER, wall + 1000, OTHER,
                    field("SSID", "NorthGate-WiFi"), field("BSSID", OTHER), field("信号强度", "-68 dBm")));
            Bundle bluetooth = clue("bluetooth", entry("bt", "bluetooth:01", wall, "Beacon · AA:BB:CC:DD:EE:FF",
                    field("设备名称", "Door beacon"), field("设备地址", "AA:BB:CC:DD:EE:FF")));
            Bundle location = clue("location", entry("location", "", -1, "北门附近",
                    field("纬度", "31.123456789"), field("经度", "121.123456789")));
            source.putParcelableArrayList("clues", new ArrayList<>(List.of(wifi, bluetooth, clue("cell"), location)));
            if (reader) {
                // The owner has identified a saved record but its event count and body are not loaded.
                source.putString("protocolRefId", PROTOCOL); source.putLong("protocolRefRevision", 5);
            }
            protocol.putString("id", PROTOCOL); protocol.putLong("revision", 5);
            protocol.putBoolean("detailComplete", true);
            protocol.putParcelableArrayList("clues", new ArrayList<>(List.of(clue("reader",
                    entry("trace", "", -1, "协议事件", field("原始协议数据", "00A4040005A000000001"))))));
        }
        @Override public Bundle call(String method, String operation, Bundle input) {
            assertEquals(Contract.RPC, method); assertEquals("learningRead", operation);
            assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            Bundle result = new Bundle(); result.putInt("protocol", Contract.PROTOCOL);
            result.putString("code", "OK"); result.putLong("learningGeneration", 1);
            String id = input.getString("id");
            if (ID.equals(id)) result.putBundle("row", new Bundle(source));
            else {
                assertEquals(PROTOCOL, id); ++protocolReads;
                result.putString("code", protocolCode);
                if (protocolCode.equals("OK")) result.putBundle("row", new Bundle(protocol));
                else result.putString("message", protocolCode.equals("NOT_FOUND") ? "存档已清空" : "读卡器暂不可用");
            }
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
        final TimeZone zone = TimeZone.getDefault();
        final String theme = app.getSharedPreferences(Ui.PREFS, 0).getString("theme", "system");
        final boolean material = app.getSharedPreferences(Ui.PREFS, 0).getBoolean("material", true);
        final Queue reads = new Queue();
        final Archive archive;
        final ActivityController<MainActivity> life;
        final MainActivity activity;
        final LearningBrowserUi browser;
        Fixture(String theme, float font, boolean material, boolean reader) throws Exception {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
            RuntimeEnvironment.setFontScale(font);
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).putBoolean("material", material).commit();
            archive = new Archive(reader);
            ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, archive);
            Executor parked = ignored -> {};
            ProbeController controller = new ProbeController(app, parked, parked, parked, parked, parked,
                    parked, parked, parked, parked, reads, parked);
            controller.snapshot = UiRedesignTest.demo(); controller.connected = true;
            set(app, "controller", controller);
            life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible();
            activity = life.get(); browser = (LearningBrowserUi) get(activity, "learningBrowser");
            activity.navigate(LearningBrowserUi.recordRoute(ID), false);
            // Stop after source delivery so each scenario controls the already requested attachment.
            if (reader) reads.one(); else reads.drain();
        }
        View root() { return activity.getWindow().getDecorView(); }
        View tag(String key) { View view = root().findViewWithTag(key); assertNotNull(key, view); return view; }
        void refresh() throws Exception { browser.activate(LearningBrowserUi.recordRoute(ID)); reads.drain(); }
        void tap(View target) {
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
        void capture(String name) throws Exception {
            ((ScrollView) get(activity, "scroll")).scrollTo(0, 0); frames(); UiRedesignTest.capture(activity, name);
        }
        @Override public void close() throws Exception {
            life.close(); set(app, "controller", previous); RuntimeEnvironment.setFontScale(1f); TimeZone.setDefault(zone);
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).putBoolean("material", material).commit();
        }
    }

    @Test public void savedTypesUseOneLineWholeTabsAndOneContentTitleInBothThemes() throws Exception {
        for (String theme : List.of("light", "dark")) try (Fixture f = new Fixture(theme, 1f, true, false)) {
            assertEquals(1, countText(f.root(), "Wi-Fi")); assertEquals(0, countText(f.root(), "线索"));
            assertEquals(2, countText(f.root(), "NorthGate-WiFi"));
            assertNull(f.root().findViewWithTag("learning-clue-tab:cell"));
            assertNull(f.root().findViewWithTag("learning-clue-tab:reader"));
            ViewGroup tabs = (ViewGroup) f.tag("learning-clue-tabs:" + ID);
            assertEquals(3, tabs.getChildCount());
            for (String kind : List.of("wifi", "bluetooth", "location")) {
                LinearLayout tab = (LinearLayout) f.tag("learning-clue-tab:" + kind);
                assertEquals(LinearLayout.HORIZONTAL, tab.getOrientation()); assertEquals(2, tab.getChildCount());
                assertTrue(tab.getContentDescription().toString().contains(kind.equals("wifi") ? "Wi-Fi" : kind.equals("bluetooth") ? "蓝牙" : "定位"));
                f.tap(tab); assertTrue(f.tag("learning-clue-tab:" + kind).isSelected());
            }
            f.browser.selectClue(ID, "wifi"); frames();
            assertEquals(0, countText(f.tag("learning-clue-entry-toggle:" + WIFI_KEY), AP));
            assertNotNull(UiRedesignTest.findText(f.tag("learning-clue-entry-fields:" + WIFI_KEY), AP));
            assertNotNull(UiRedesignTest.findText(f.tag("learning-clue-entry-fields:" + WIFI_KEY), f.archive.fullTime));
            f.capture("ui099-record-" + theme);
        }
    }

    @Test public void pendingReferenceSurvivesFailureAndOnlyConfirmedEmptyRemovesIt() throws Exception {
        try (Fixture f = new Fixture("light", 1f, true, true)) {
            View evidence = f.tag("learning-evidence:" + ID), banner = f.tag("learning-record-banner:" + ID);
            assertNotNull(UiRedesignTest.findText(f.tag("learning-clue-tab:reader"), "…"));
            f.archive.protocolCode = "UNAVAILABLE";
            f.browser.selectClue(ID, "reader");
            assertTrue(f.tag("learning-clue-tab:reader").getContentDescription().toString().contains("正在加载存档"));
            f.browser.selectClue(ID, "wifi"); f.reads.drain();
            assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            f.browser.selectClue(ID, "reader"); frames();
            assertTrue(f.reads.work.isEmpty()); assertEquals(1, f.archive.protocolReads);
            assertNotNull(UiRedesignTest.findText(f.root(), "读卡器暂不可用"));
            assertEquals(1, countText(f.root(), "读卡器"));
            f.capture("ui099-reader-unavailable");
            f.archive.protocolCode = "OK";
            f.archive.protocol.putParcelableArrayList("clues", new ArrayList<Bundle>());
            f.tag("learning-reader-retry:" + ID).performClick(); f.reads.drain();
            assertNull(f.root().findViewWithTag("learning-clue-tab:reader"));
            assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            assertSame(evidence, f.tag("learning-evidence:" + ID)); assertSame(banner, f.tag("learning-record-banner:" + ID));
            assertNotNull(f.tag("learning-revoke:" + ID)); assertEquals(2, f.archive.protocolReads);
        }
    }

    @Test public void missingReferenceDisappearsAndNewerOwnerRevisionCanRestoreIt() throws Exception {
        try (Fixture f = new Fixture("light", 1f, true, true)) {
            f.archive.protocolCode = "NOT_FOUND"; f.browser.selectClue(ID, "reader"); f.reads.drain();
            assertNull(f.root().findViewWithTag("learning-clue-tab:reader"));
            assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            f.refresh(); assertNull(f.root().findViewWithTag("learning-clue-tab:reader"));
            assertEquals(1, f.archive.protocolReads);
            f.archive.source.putLong("protocolRefRevision", 6); f.archive.protocol.putLong("revision", 6);
            f.archive.protocolCode = "OK";
            f.browser.activate(LearningBrowserUi.recordRoute(ID)); f.reads.one();
            assertNotNull(f.tag("learning-clue-tab:reader"));
            assertEquals("The new reference loads before selecting its tab", 1, f.reads.work.size());
            f.browser.selectClue(ID, "reader");
            assertTrue("Starting revision 6 must not relabel revision 5's NOT_FOUND as current",
                    f.tag("learning-clue-tab:reader").isSelected());
            assertTrue(f.tag("learning-clue-tab:reader").getContentDescription().toString().contains("正在加载存档"));
            assertNotNull(UiRedesignTest.findText(f.root(), "正在读取读卡器资料"));
            f.reads.drain();
            assertEquals(2, f.archive.protocolReads);
            assertNotNull(UiRedesignTest.findText(f.tag("learning-clue-tab:reader"), "1"));
            assertTrue(f.tag("learning-clue-tab:reader").isSelected());
        }
    }

    @Test public void incompleteEmptyDetailsKeepTheReferenceUntilAnExplicitRetrySucceeds() throws Exception {
        try (Fixture f = new Fixture("light", 1f, true, true)) {
            Bundle complete = new Bundle(f.archive.protocol);
            f.archive.protocol.putBoolean("detailComplete", false);
            f.archive.protocol.putString("detailError", "读卡器资料尚未完整同步");
            f.archive.protocol.putParcelableArrayList("clues", new ArrayList<Bundle>());
            f.browser.selectClue(ID, "reader"); f.reads.drain();
            assertTrue(f.tag("learning-clue-tab:reader").isSelected());
            assertNotNull(UiRedesignTest.findText(f.tag("learning-clue-tab:reader"), "…"));
            assertNotNull(UiRedesignTest.findText(f.root(), "读卡器资料尚未完整同步"));
            f.browser.selectClue(ID, "wifi"); f.browser.selectClue(ID, "reader");
            assertTrue(f.reads.work.isEmpty());
            f.archive.protocol = complete;
            f.tag("learning-reader-retry:" + ID).performClick(); f.reads.drain();
            assertNotNull(UiRedesignTest.findText(f.tag("learning-clue-tab:reader"), "1"));
            assertEquals(2, f.archive.protocolReads);
        }
    }

    @Test public void aNewProtocolGenerationDoesNotInheritAnOldMissingOrEmptyResult() throws Exception {
        for (String previous : List.of("NOT_FOUND", "EMPTY")) try (Fixture f = new Fixture("light", 1f, true, true)) {
            Bundle complete = new Bundle(f.archive.protocol);
            f.archive.source.putLong("protocolHistoryGeneration", 1);
            f.archive.source.putLong("protocolHistoryRevision", 1);
            if (previous.equals("NOT_FOUND")) f.archive.protocolCode = "NOT_FOUND";
            else f.archive.protocol.putParcelableArrayList("clues", new ArrayList<Bundle>());
            Bundle snapshot = new Bundle(); snapshot.putLong("learningGeneration", 1);
            Bundle metadata = new Bundle(f.archive.source); metadata.remove("clues");
            snapshot.putParcelableArrayList("learningRows", new ArrayList<>(List.of(metadata)));
            f.browser.observeSnapshot(snapshot, LearningBrowserUi.recordRoute(ID));
            // Navigation owns the read; no reader-tab action is needed for either generation.
            f.reads.drain();
            assertNull(f.root().findViewWithTag("learning-clue-tab:reader"));
            f.archive.source.putLong("protocolHistoryGeneration", 2);
            f.archive.source.putLong("protocolHistoryRevision", 0);
            f.archive.protocolCode = "OK"; f.archive.protocol = complete; f.refresh();
            assertNotNull("A reused ID/revision belongs to the new archive", f.tag("learning-clue-tab:reader"));
            f.browser.selectClue(ID, "reader"); f.reads.drain();
            assertTrue(f.tag("learning-clue-tab:reader").isSelected());
            assertNotNull(UiRedesignTest.findText(f.tag("learning-clue-tab:reader"), "1"));
            assertEquals(2, f.archive.protocolReads);
        }
    }

    @Test public void authoritativeReferenceRemovalAlsoHidesCachedAttachmentWhileSourceRefreshes() throws Exception {
        try (Fixture f = new Fixture("light", 1f, true, true)) {
            f.archive.source.putLong("protocolHistoryGeneration", 1);
            f.archive.source.putLong("protocolHistoryRevision", 1);
            ArrayList<Bundle> clues = new ArrayList<>(UiState.rows(f.archive.source, "clues"));
            Bundle reference = clue("reader"); reference.putString("recordId", PROTOCOL); clues.add(reference);
            f.archive.source.putParcelableArrayList("clues", clues); f.refresh();
            f.browser.selectClue(ID, "reader"); f.reads.drain();
            Bundle removed = new Bundle(f.archive.source); removed.remove("clues"); removed.remove("protocolRefId");
            removed.remove("protocolRefRevision"); removed.putLong("protocolHistoryRevision", 2);
            Bundle snapshot = new Bundle(); snapshot.putLong("learningGeneration", 1);
            snapshot.putParcelableArrayList("learningRows", new ArrayList<>(List.of(removed)));
            f.browser.observeSnapshot(snapshot, LearningBrowserUi.recordRoute(ID)); frames();
            assertNull(f.root().findViewWithTag("learning-clue-tab:reader"));
            assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            f.reads.drain();
            assertNull("An older full response cannot restore a removed reference", f.root().findViewWithTag("learning-clue-tab:reader"));
        }
    }

    @Test public void allEmptyArchiveHasOneNeutralStateAndNoTypeStrip() throws Exception {
        try (Fixture f = new Fixture("dark", 1f, true, false)) {
            f.archive.source.putParcelableArrayList("clues", new ArrayList<>(List.of(
                    clue("wifi"), clue("bluetooth"), clue("cell"), clue("reader"), clue("location"))));
            f.refresh();
            assertNull(f.root().findViewWithTag("learning-clue-tabs:" + ID));
            assertEquals(1, countText(f.root(), "未保存线索"));
            assertNotNull(f.tag("learning-revoke:" + ID));
            f.capture("ui099-empty-dark");
        }
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi")
    public void doubleFontRapidSwitchesKeepExpandedFieldsAndFullTouchTargets() throws Exception {
        for (boolean material : List.of(true, false)) try (Fixture f = new Fixture("dark", 2f, material, false)) {
            View evidence = f.tag("learning-evidence:" + ID), banner = f.tag("learning-record-banner:" + ID);
            Object viewport = get(f.activity, "scroll");
            for (int i = 0; i < 8; i++) {
                f.browser.selectClue(ID, "bluetooth"); f.browser.selectClue(ID, "location"); f.browser.selectClue(ID, "wifi");
            }
            frames(); assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            assertSame(evidence, f.tag("learning-evidence:" + ID)); assertSame(banner, f.tag("learning-record-banner:" + ID));
            assertSame(viewport, get(f.activity, "scroll"));
            for (String kind : List.of("bluetooth", "location", "wifi")) {
                f.tap(f.tag("learning-clue-tab:" + kind)); assertTrue(f.tag("learning-clue-tab:" + kind).isSelected());
            }
            assertTrue(((ExpansionLayout) f.tag("learning-clue-entry-fields:" + WIFI_KEY)).expanded);
            f.tap(f.tag("learning-clue-entry-toggle:" + WIFI_KEY));
            assertFalse(((ExpansionLayout) f.tag("learning-clue-entry-fields:" + WIFI_KEY)).expanded);
            f.tap(f.tag("learning-clue-entry-toggle:" + WIFI_KEY));
            assertTrue(((ExpansionLayout) f.tag("learning-clue-entry-fields:" + WIFI_KEY)).expanded);
            TextView raw = (TextView) UiRedesignTest.findText(f.root(), f.archive.fullTime);
            assertNotNull(raw); assertNull(raw.getEllipsize());
            f.capture("ui099-record-double-font-material-" + material);
        }
    }
}
