package io.github.tinelese.nfccardcontrol;

import static io.github.tinelese.nfccardcontrol.LearningClueRows097Test.*;
import static org.junit.Assert.*;

import android.graphics.Matrix;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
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
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

/** Real record viewport interactions: no extra route, no lost inline state, full raw text. */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningBrowser097Test {
    private static final String ID = "observation:browser097";
    private static final String AP = "32:84:6A:91:0F:C2";
    private static final String WIFI_KEY = "wifi:identity:wifi:" + AP;
    private static final String BT_KEY = "bluetooth:identity:bluetooth:01";
    private static final String RAW = "F0:".repeat(180) + "完整原始字段结尾";

    private static Bundle record(boolean withLocation) {
        Bundle row = new Bundle();
        row.putString("id", ID); row.putString("name", "北门"); row.putString("kind", "radio");
        row.putString("status", "active"); row.putLong("wall", 1794386760000L);
        row.putLong("revision", 4); row.putBoolean("canRevoke", true);
        Bundle wifi = clue("wifi", entry("ap", "wifi:" + AP, 100, AP,
                field("SSID", "NorthGate-WiFi"), field("BSSID", AP), field("信号强度", "-54 dBm"),
                field("单项采样时间", "2026-11-11 16:46:00"), field("原始协议资料", RAW)));
        Bundle bluetooth = clue("bluetooth", entry("bt", "bluetooth:01", 100,
                "Reader peripheral · AA:BB:CC:DD:EE:00", field("设备地址", "AA:BB:CC:DD:EE:00"),
                field("原始广播", RAW)));
        Bundle reader = clue("reader", entry("reader", "", -1, "保存的协议事件",
                field("事件总数", "23"), field("原生协议事件", RAW)));
        reader.putInt("count", 23); reader.putInt("eventCount", 23);
        reader.putString("recordId", "protocol:reader097");
        ArrayList<Bundle> clues = new ArrayList<>(List.of(wifi, bluetooth, clue("cell"), reader));
        if (withLocation) clues.add(clue("location", entry("location", "", 100, "北门附近",
                field("纬度", "31.123456789"), field("经度", "121.123456789"))));
        row.putParcelableArrayList("clues", clues);
        return row;
    }

    private static Object value(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true);
        return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true);
        field.set(owner, value);
    }
    @SuppressWarnings("unchecked")
    private static void seed(LearningBrowserUi browser, Bundle row) throws Exception {
        ((Map<String, Bundle>) value(browser, "records")).put(row.getString("id"), row);
        Method state = LearningBrowserUi.class.getDeclaredMethod("state", String.class, String.class);
        state.setAccessible(true);
        Object read = state.invoke(browser, "record", row.getString("id"));
        set(read, "loaded", true); set(read, "hasData", true); set(read, "loading", false);
    }

    private static void frames() {
        for (int i = 0; i < 20; i++)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
    }

    private static final class Fixture implements AutoCloseable {
        final ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        final ProbeController previous = app.controller();
        final ActivityController<MainActivity> life;
        final MainActivity activity;
        final LearningBrowserUi browser;
        Fixture(boolean location) throws Exception {
            Executor parked = ignored -> {};
            ProbeController controller = new ProbeController(app, parked, parked, parked, parked, parked,
                    parked, parked, parked, parked, parked, parked);
            set(app, "controller", controller);
            life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible();
            activity = life.get(); browser = (LearningBrowserUi) value(activity, "learningBrowser");
            seed(browser, record(location));
            activity.navigate(LearningBrowserUi.groupRoute("radio"), false);
            openRecord();
        }
        void openRecord() throws Exception {
            Method detail = MainActivity.class.getDeclaredMethod("detail", String.class);
            detail.setAccessible(true); detail.invoke(activity, LearningBrowserUi.recordRoute(ID));
            frames();
        }
        View root() { return activity.getWindow().getDecorView(); }
        View tag(String key) {
            View view = root().findViewWithTag(key);
            assertNotNull("Expected actual attached control: " + key, view);
            return view;
        }
        ScrollView scroll() throws Exception { return (ScrollView) value(activity, "scroll"); }
        void reveal(View target) {
            target.requestRectangleOnScreen(new Rect(0, 0, target.getWidth(), target.getHeight()), true);
            frames();
        }
        @Override public void close() throws Exception {
            life.close(); set(app, "controller", previous);
        }
    }

    private static void tap(View target, boolean edge) {
        assertTrue(target.isAttachedToWindow());
        View root = target.getRootView();
        Matrix global = new Matrix(), rootGlobal = new Matrix(), rootInverse = new Matrix();
        target.transformMatrixToGlobal(global); root.transformMatrixToGlobal(rootGlobal);
        assertTrue(rootGlobal.invert(rootInverse));
        float[] point = {edge ? target.getWidth() - Ui.dp(target.getContext(), 3) : target.getWidth() / 2f,
                target.getHeight() / 2f};
        global.mapPoints(point); rootInverse.mapPoints(point);
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, point[0], point[1], 0);
        MotionEvent up = MotionEvent.obtain(now, now + 12, MotionEvent.ACTION_UP, point[0], point[1], 0);
        try { root.dispatchTouchEvent(down); root.dispatchTouchEvent(up); }
        finally { down.recycle(); up.recycle(); }
        frames();
    }

    @Test public void groupEditsPreserveUnrelatedListsAndReorderChangedDuplicates() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        LearningBrowserUi browser = new LearningBrowserUi(app, app.controller(), route -> {}, () -> {});
        Method state = LearningBrowserUi.class.getDeclaredMethod("state", String.class, String.class);
        state.setAccessible(true);
        Object radio = state.invoke(browser, "group", "radio");
        Object other = state.invoke(browser, "group", "other");
        Object pending = state.invoke(browser, "group", "pending");
        Bundle a = new Bundle(); a.putString("id", "a"); a.putLong("wall", 1);
        Bundle b = new Bundle(); b.putString("id", "b"); b.putLong("wall", 2);
        Method fill = radio.getClass().getDeclaredMethod("setRows", ArrayList.class, boolean.class);
        fill.setAccessible(true);
        fill.invoke(radio, new ArrayList<>(List.of(b, a, a)), false);
        fill.invoke(other, new ArrayList<>(List.of(b)), false);
        Object kept = value(other, "rows");
        Bundle updated = new Bundle(a); updated.putLong("wall", 3); updated.putString("status", "conflict");
        updated.putBoolean("participates", true); updated.putLong("revision", 2);
        Method update = LearningBrowserUi.class.getDeclaredMethod("updateGroups", String.class, Bundle.class);
        update.setAccessible(true); update.invoke(browser, "a", updated);
        assertEquals(List.of(updated, updated, b), value(radio, "rows"));
        assertEquals(2, value(radio, "activeCount"));
        assertEquals(List.of(updated), value(pending, "rows"));
        assertEquals(1, value(pending, "activeCount"));
        Bundle revoked = new Bundle(updated); revoked.putString("status", "revoked");
        revoked.putBoolean("participates", false); revoked.putLong("revision", 3);
        update.invoke(browser, "a", revoked);
        assertEquals(List.of(), value(pending, "rows"));
        assertEquals(0, value(radio, "activeCount"));
        assertSame(kept, value(other, "rows"));
    }

    @Test public void switchingTypesRetainsRecordViewportAndTheActualBackStack() throws Exception {
        try (Fixture f = new Fixture(false)) {
            Object stack = value(f.activity, "back");
            int depth = ((java.util.Deque<?>) stack).size();
            ScrollView viewport = f.scroll();
            View banner = f.tag("learning-record-banner:" + ID);
            View evidence = f.tag("learning-evidence:" + ID);
            View revoke = f.tag("learning-revoke:" + ID);
            for (String kind : List.of("bluetooth", "reader", "wifi")) {
                View tab = f.tag("learning-clue-tab:" + kind);
                f.reveal(tab); tap(tab, true);
                assertEquals(LearningBrowserUi.recordRoute(ID), value(f.activity, "page"));
                assertEquals(depth, ((java.util.Deque<?>) stack).size());
                assertSame(viewport, f.scroll());
                assertSame(banner, f.tag("learning-record-banner:" + ID));
                assertSame(evidence, f.tag("learning-evidence:" + ID));
                assertSame(revoke, f.tag("learning-revoke:" + ID));
                assertTrue(f.tag("learning-clue-tab:" + kind).isSelected());
            }
            View dockBack = (View) value(f.activity, "dockBack");
            tap(dockBack, true);
            assertEquals(LearningBrowserUi.groupRoute("radio"), value(f.activity, "page"));
            f.openRecord();
            assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
        }
    }

    @Test public void inlineRawFieldsAndSelectedTabSurviveSwitchingReconciliationAndStateSave() throws Exception {
        try (Fixture f = new Fixture(false)) {
            ExpansionLayout wifi = (ExpansionLayout) f.tag("learning-clue-entry-fields:" + WIFI_KEY);
            assertTrue("The first observation opens with the record", wifi.expanded);
            f.browser.selectClue(ID, "bluetooth"); frames();
            View bluetooth = f.tag("learning-clue-entry-toggle:" + BT_KEY);
            f.reveal(bluetooth); tap(bluetooth, true);
            assertTrue(((ExpansionLayout) f.tag("learning-clue-entry-fields:" + BT_KEY)).expanded);
            f.browser.selectClue(ID, "wifi"); frames();
            assertTrue(((ExpansionLayout) f.tag("learning-clue-entry-fields:" + WIFI_KEY)).expanded);
            f.browser.selectClue(ID, "bluetooth"); frames();
            assertTrue(((ExpansionLayout) f.tag("learning-clue-entry-fields:" + BT_KEY)).expanded);
            LinearLayout fresh = Ui.column(f.activity);
            f.browser.render(fresh, LearningBrowserUi.recordRoute(ID));
            View current = f.tag("learning-evidence:" + ID);
            Ui.update(current, fresh.findViewWithTag("learning-evidence:" + ID));
            View rebound = f.tag("learning-clue-entry-toggle:" + BT_KEY);
            f.reveal(rebound); tap(rebound, false);
            assertFalse("Reconciled decorative children must not swallow a collapse tap",
                    ((ExpansionLayout) f.tag("learning-clue-entry-fields:" + BT_KEY)).expanded);
            tap(rebound, true);
            Bundle saved = new Bundle(); f.browser.save(saved);
            LearningBrowserUi recreated = new LearningBrowserUi(f.activity, f.app.controller(), route -> {}, () -> {});
            recreated.restore(saved); seed(recreated, record(false));
            LinearLayout restored = Ui.column(f.activity);
            recreated.render(restored, LearningBrowserUi.recordRoute(ID));
            assertTrue(restored.findViewWithTag("learning-clue-tab:bluetooth").isSelected());
            assertTrue(((ExpansionLayout) restored.findViewWithTag("learning-clue-entry-fields:" + BT_KEY)).expanded);
        }
    }

    @Test public void emptyTypesCannotDrillAndReaderBadgeDoesNotClaimTwentyThreeReaders() throws Exception {
        try (Fixture f = new Fixture(false)) {
            assertNull(f.root().findViewWithTag("learning-clue-tab:location"));
            assertNull(f.root().findViewWithTag("learning-clue-tab:cell"));
            f.browser.selectClue(ID, "cell");
            assertTrue(f.tag("learning-clue-tab:wifi").isSelected());
            assertEquals(LearningBrowserUi.recordRoute(ID), value(f.activity, "page"));
            View reader = f.tag("learning-clue-tab:reader");
            assertNotNull(UiRedesignTest.findText(reader, "1"));
            assertTrue(reader.getContentDescription().toString().contains("1 份协议存档"));
            assertNull(UiRedesignTest.findText(reader, "23"));
            f.browser.selectClue(ID, "reader"); frames();
            assertNotNull(UiRedesignTest.findText(f.root(), "保存了 23 个协议事件"));
            assertTrue(f.tag("learning-protocol-management:protocol:reader097").isClickable());
            assertFalse(LearningBrowserUi.handles("learning_clue:old:wifi"));
        }
    }

    @Test public void returningFromShorterTypeRestoresLongTypeScrollAfterLayout() throws Exception {
        try (Fixture f = new Fixture(false)) {
            f.scroll().scrollTo(0, Ui.dp(f.activity, 240)); frames();
            int saved = f.scroll().getScrollY();
            assertTrue(saved > 0);
            f.browser.selectClue(ID, "bluetooth"); frames();
            assertTrue("Collapsed Bluetooth contents are shorter than expanded raw Wi-Fi",
                    f.scroll().getScrollY() < saved);
            f.browser.selectClue(ID, "wifi"); frames();
            assertEquals(saved, f.scroll().getScrollY());
        }
    }

    @Test public void entirelyEmptyArchiveStaysOnRecordWithNoDisabledLocationSegment() throws Exception {
        try (Fixture f = new Fixture(false)) {
            Bundle empty = record(false);
            empty.putParcelableArrayList("clues", new ArrayList<Bundle>());
            seed(f.browser, empty);
            f.activity.navigate(LearningBrowserUi.recordRoute(ID), false); frames();
            assertNotNull(UiRedesignTest.findText(f.root(), "未保存线索"));
            assertNull(f.root().findViewWithTag("learning-clue-tab:location"));
            for (String kind : List.of("wifi", "bluetooth", "cell", "reader")) {
                assertNull(f.root().findViewWithTag("learning-clue-tab:" + kind));
            }
            assertNull(f.root().findViewWithTag("learning-clue-tabs:" + ID));
            assertEquals(LearningBrowserUi.recordRoute(ID), value(f.activity, "page"));
        }
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi")
    public void largeFontKeepsSegmentsAndRowEdgesUsableAndRawTextUnabridged() throws Exception {
        RuntimeEnvironment.setFontScale(1.5f);
        try (Fixture f = new Fixture(true)) {
            for (String kind : List.of("wifi", "bluetooth", "reader", "location")) {
                View tab = f.tag("learning-clue-tab:" + kind);
                assertTrue(tab.getWidth() >= Ui.dp(f.activity, 48));
                assertTrue(tab.getHeight() >= Ui.dp(f.activity, 48));
                f.reveal(tab); tap(tab, true);
                assertTrue(f.tag("learning-clue-tab:" + kind).isSelected());
            }
            f.browser.selectClue(ID, "wifi"); frames();
            View header = f.tag("learning-clue-entry-toggle:" + WIFI_KEY);
            assertTrue(header.getHeight() >= Ui.dp(f.activity, 48));
            TextView text = (TextView) UiRedesignTest.findText(f.root(), RAW);
            assertNotNull(text); assertEquals(RAW, text.getText().toString());
            assertNull(text.getEllipsize()); assertTrue(text.getLineCount() > 1);
            f.reveal(text);
            assertTrue(f.scroll().getScrollY() > 0);
            View dock = (View) value(f.activity, "dock");
            Rect rawArea = new Rect(), dockArea = new Rect();
            assertTrue(text.getGlobalVisibleRect(rawArea)); assertTrue(dock.getGlobalVisibleRect(dockArea));
            assertTrue(rawArea.bottom <= dockArea.top);
            f.reveal(header); tap(header, true);
            assertFalse(((ExpansionLayout) f.tag("learning-clue-entry-fields:" + WIFI_KEY)).expanded);
        } finally { RuntimeEnvironment.setFontScale(1f); }
    }
}
