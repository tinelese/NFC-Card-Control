package io.github.tinelese.nfccardcontrol;

import static io.github.tinelese.nfccardcontrol.LearningClueRows097Test.*;
import static org.junit.Assert.*;

import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

/** Archived collection explanations stay selectable without manufacturing radio observations. */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningCollection0915Test {
    private static final String ID = "observation:collection0915", OWNER = "protocol:collection0915";
    private static final String UNKNOWN = "当时采集状态未记录";

    private static Bundle collection(String kind, String status, Bundle... details) {
        Bundle clue = clue(kind);
        clue.putString("collectionStatus", status);
        clue.putParcelableArrayList("collectionDetails", new ArrayList<>(List.of(details)));
        return clue;
    }
    private static Bundle record(boolean legacy) {
        Bundle row = new Bundle(); row.putString("id", ID); row.putString("name", "北门");
        row.putString("kind", "radio"); row.putString("status", "active"); row.putLong("wall", 1794386760000L);
        row.putLong("revision", 1); row.putBoolean("detailComplete", true); row.putBoolean("canRevoke", true);
        Bundle wifi = collection("wifi", legacy ? UNKNOWN : "当时扫描尚未完成",
            field("采集时间", legacy ? "未记录" : "2026-11-14 12:30:00"));
        Bundle bluetooth = collection("bluetooth", legacy ? UNKNOWN : "当时蓝牙未开启",
            field("蓝牙状态", legacy ? "未记录" : "关闭"));
        Bundle cell = collection("cell", legacy ? UNKNOWN : "当时未取得基站结果",
            field("采集结果", legacy ? "未记录" : "无可用结果"));
        Bundle reader = clue("reader", entry("reader", "", -1, "保存的协议事件", field("协议资料", "52 / 60 07")));
        reader.putString("recordId", OWNER); reader.putInt("count", 23); reader.putInt("eventCount", 23);
        row.putParcelableArrayList("clues", new ArrayList<>(List.of(wifi, bluetooth, cell, reader)));
        return row;
    }
    private static Object get(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    @SuppressWarnings("unchecked")
    private static void seed(LearningBrowserUi browser, Bundle record) throws Exception {
        ((Map<String, Bundle>)get(browser, "records")).put(ID, record);
        Method state = LearningBrowserUi.class.getDeclaredMethod("state", String.class, String.class); state.setAccessible(true);
        Object read = state.invoke(browser, "record", ID);
        set(read, "loaded", true); set(read, "hasData", true); set(read, "loading", false);
    }
    private static void frames() {
        for (int i = 0; i < 20; i++) Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
    }
    private static int tagged(View view, String prefix) {
        int count = view.getTag() instanceof String tag && tag.startsWith(prefix) ? 1 : 0;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) count += tagged(group.getChildAt(i), prefix);
        return count;
    }
    private static final class Fixture implements AutoCloseable {
        final ProbeApp app = (ProbeApp)RuntimeEnvironment.getApplication();
        final ProbeController previous = app.controller();
        final ActivityController<MainActivity> life;
        final MainActivity activity;
        final LearningBrowserUi browser;
        int scheduledReads;
        Fixture(Bundle record) throws Exception {
            Executor parked = ignored -> {}, reads = ignored -> scheduledReads++;
            ProbeController controller = new ProbeController(app, parked, parked, parked, parked, parked,
                parked, parked, parked, parked, reads, parked);
            set(app, "controller", controller);
            life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible();
            activity = life.get(); browser = (LearningBrowserUi)get(activity, "learningBrowser"); seed(browser, record);
            activity.navigate(LearningBrowserUi.recordRoute(ID), false); frames();
        }
        View root() { return activity.getWindow().getDecorView(); }
        View tag(String key) { View view = root().findViewWithTag(key); assertNotNull(key, view); return view; }
        void click(String key) { assertTrue(tag(key).performClick()); frames(); }
        void count(String kind, String count) { assertNotNull(UiRedesignTest.findText(tag("learning-clue-tab:" + kind), count)); }
        @Override public void close() throws Exception { life.close(); set(app, "controller", previous); }
    }

    @Test public void allZeroWirelessTypesRemainSelectableWithoutChangingRecordActionsOrReaderCount() throws Exception {
        Bundle archived = record(false);
        try (Fixture f = new Fixture(archived)) {
            assertTrue("An actual protocol archive remains the initial selection", f.tag("learning-clue-tab:reader").isSelected());
            View banner = f.tag("learning-record-banner:" + ID), revoke = f.tag("learning-revoke:" + ID);
            f.count("reader", "1");
            for (String kind : List.of("wifi", "bluetooth", "cell")) {
                f.count(kind, "0"); f.click("learning-clue-tab:" + kind);
                assertTrue(f.tag("learning-clue-tab:" + kind).isSelected());
                assertNotNull(UiRedesignTest.findText(f.tag("learning-collection-state:" + kind), "当时采集状态"));
                assertEquals(0, tagged(f.tag("learning-evidence:" + ID), "learning-clue-entry:"));
                assertSame(banner, f.tag("learning-record-banner:" + ID)); assertSame(revoke, f.tag("learning-revoke:" + ID));
                assertEquals(LearningBrowserUi.recordRoute(ID), get(f.activity, "page"));
            }
            f.click("learning-clue-tab:reader"); f.count("reader", "1");
            assertNotNull(UiRedesignTest.findText(f.root(), "保存了 23 个协议事件"));
            assertNull(f.root().findViewWithTag("learning-collection-state:reader"));
            for (Bundle clue : UiState.rows(archived, "clues")) if (!clue.getString("kind").equals("reader")) {
                assertEquals(0, clue.getInt("count")); assertTrue(UiState.rows(clue, "entries").isEmpty());
            }
        }
    }

    @Test public void legacyZeroSnapshotsSayUnrecordedWithoutGuessingWhyTheyAreEmpty() throws Exception {
        try (Fixture f = new Fixture(record(true))) {
            for (String kind : List.of("wifi", "bluetooth", "cell")) {
                f.click("learning-clue-tab:" + kind); f.count(kind, "0");
                View state = f.tag("learning-collection-state:" + kind);
                assertNotNull(UiRedesignTest.findText(state, UNKNOWN));
                assertNull(UiRedesignTest.findText(state, "当时蓝牙未开启"));
                assertNull(UiRedesignTest.findText(state, "权限不足"));
            }
        }
    }

    @Test public void collectionDetailsExpandIndependentlyAndSurviveTypeSwitchAndSavedState() throws Exception {
        Bundle record = record(false);
        try (Fixture f = new Fixture(record)) {
            f.click("learning-clue-tab:wifi");
            assertFalse(((ExpansionLayout)f.tag("learning-collection-details:wifi")).expanded);
            f.click("learning-collection-toggle:wifi");
            assertTrue(((ExpansionLayout)f.tag("learning-collection-details:wifi")).expanded);
            assertNotNull(UiRedesignTest.findText(f.tag("learning-collection-details:wifi"), "2026-11-14 12:30:00"));
            f.click("learning-clue-tab:bluetooth");
            assertFalse(((ExpansionLayout)f.tag("learning-collection-details:bluetooth")).expanded);
            f.click("learning-clue-tab:wifi"); assertTrue(((ExpansionLayout)f.tag("learning-collection-details:wifi")).expanded);
            Bundle saved = new Bundle(); f.browser.save(saved);
            LearningBrowserUi restored = new LearningBrowserUi(f.activity, f.app.controller(), ignored -> {}, () -> {});
            restored.restore(saved); seed(restored, record); LinearLayout page = Ui.column(f.activity);
            restored.render(page, LearningBrowserUi.recordRoute(ID));
            assertTrue(page.findViewWithTag("learning-clue-tab:wifi").isSelected());
            assertTrue(((ExpansionLayout)page.findViewWithTag("learning-collection-details:wifi")).expanded);
            assertEquals(0, tagged(page, "learning-clue-entry:"));
        }
    }

    @Test public void aNonemptyRadioKeepsItsRealCountAndIndependentCollectionExplanation() throws Exception {
        Bundle record = record(false), wifi = UiState.rows(record, "clues").get(0);
        Bundle ap = entry("ap", "wifi:AA:BB:CC:DD:EE:FF", 100, "Office", field("SSID", "Office"));
        wifi.putParcelableArrayList("entries", new ArrayList<>(List.of(ap))); wifi.putInt("count", 1);
        try (Fixture f = new Fixture(record)) {
            f.count("wifi", "1"); assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            assertNotNull(UiRedesignTest.findText(f.tag("learning-collection-state:wifi"), "当时扫描尚未完成"));
            assertEquals(1, tagged(f.tag("learning-evidence:" + ID), "learning-clue-entry:"));
            f.click("learning-collection-toggle:wifi");
            f.count("wifi", "1"); assertEquals(1, tagged(f.tag("learning-evidence:" + ID), "learning-clue-entry:"));
        }
    }

    @Test public void missingCollectionMetadataOnAnExistingObservationDoesNotInventAStatus() throws Exception {
        Bundle record = record(false), wifi = UiState.rows(record, "clues").get(0);
        wifi.remove("collectionStatus"); wifi.remove("collectionDetails");
        wifi.putParcelableArrayList("entries", new ArrayList<>(List.of(entry("ap", "wifi:old", 100, "Office", field("SSID", "Office")))));
        try (Fixture f = new Fixture(record)) {
            f.count("wifi", "1"); assertNotNull(UiRedesignTest.findText(f.tag("learning-collection-state:wifi"), UNKNOWN));
            assertNull(f.root().findViewWithTag("learning-collection-toggle:wifi"));
        }
    }

    @Test public void selectingEmptyWirelessStatusDoesNotChangeTheLinkedReaderLoadingBadgeOrStartMoreReads() throws Exception {
        Bundle record = record(false), reader = UiState.rows(record, "clues").get(3);
        reader.putParcelableArrayList("entries", new ArrayList<>());
        record.putString("protocolRefId", OWNER); record.putLong("protocolRefRevision", 1); record.putLong("protocolHistoryGeneration", 1);
        try (Fixture f = new Fixture(record)) {
            f.count("reader", "…"); int scheduled = f.scheduledReads;
            for (String kind : List.of("wifi", "bluetooth", "cell")) {
                f.click("learning-clue-tab:" + kind); f.count(kind, "0"); f.count("reader", "…");
            }
            assertEquals("Viewing archived collection metadata must not schedule a new reader read", scheduled, f.scheduledReads);
            assertTrue(UiState.rows(reader, "entries").isEmpty()); assertEquals(23, reader.getInt("eventCount"));
        }
    }
}
