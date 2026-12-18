package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.res.Configuration;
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
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.tinelese.nfccardcontrol.core.Contract;
import java.lang.reflect.Field;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;

/** Full Activity screenshots: deterministic synthetic archives, real routes, chrome and widgets. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-notnight-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningBrowserRenderTest {
    private static final String ACTIVE = "observation:render-active";
    private static final String EXISTING = "observation:render-existing";
    private static final String REVOKED = "observation:render-revoked";
    private static final String CONFLICT = "observation:render-conflict";
    private static final String PROTOCOL = "protocol:render-reader";
    private static final long WALL = Instant.parse("2026-11-10T08:46:00Z").toEpochMilli();
    private static final String[] ROUTES = {
        LearningBrowserUi.recordRoute(ACTIVE), LearningBrowserUi.recordRoute(ACTIVE),
        LearningBrowserUi.groupRoute("radio"), LearningBrowserUi.recordRoute(CONFLICT)
    };
    private static final String[] NAMES = {"record", "record-wifi-expanded", "group-history", "restore-conflict"};

    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable job) { jobs.addLast(job); }
        void drain() throws Exception {
            int remaining = 12;
            while (!jobs.isEmpty()) {
                assertTrue("Rendering must not start an unbounded read loop", --remaining >= 0);
                var worker = Executors.newSingleThreadExecutor();
                try { worker.submit(jobs.removeFirst()).get(5, TimeUnit.SECONDS); }
                finally {
                    worker.shutdownNow();
                    assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
                }
                frames(1);
            }
        }
    }

    private static Bundle field(String label, String value) {
        Bundle field = new Bundle();
        field.putString("label", label); field.putString("value", value);
        return field;
    }

    private static Bundle entry(String title, Bundle... fields) {
        Bundle entry = new Bundle(); entry.putString("title", title);
        entry.putParcelableArrayList("fields", new ArrayList<>(List.of(fields)));
        return entry;
    }

    private static Bundle clue(String kind, String title, Bundle... entries) {
        Bundle clue = new Bundle();
        clue.putString("id", kind); clue.putString("kind", kind); clue.putString("title", title);
        clue.putInt("count", entries.length); clue.putString("summary", entries.length + " 项当时线索");
        clue.putParcelableArrayList("entries", new ArrayList<>(List.of(entries)));
        return clue;
    }

    private static ArrayList<Bundle> scene() {
        Bundle wifi = clue("wifi", "Wi-Fi",
                entry("观察 1", field("SSID", "NorthGate-WiFi"), field("BSSID", "32:84:6A:91:0F:C2"),
                        field("信号强度", "-54 dBm"), field("采样时间", "2026-11-10 16:46:02")),
                entry("观察 2", field("SSID", "NorthGate-WiFi"), field("BSSID", "32:84:6A:91:0F:C3"),
                        field("信号强度", "-68 dBm"), field("采样时间", "2026-11-10 16:46:03")));
        int apIndex = 0;
        for (Bundle ap : UiState.rows(wifi, "entries")) {
            String address = "32:84:6A:91:0F:C" + (2 + apIndex);
            ap.putString("id", "ap:" + address); ap.putString("identity", "wifi:" + address);
            ap.putString("groupTitle", "NorthGate-WiFi"); ap.putString("displayTitle", address);
            ap.putLong("sampledWall", WALL + 2000 + (apIndex++ * 1000L));
        }
        Bundle bluetooth = clue("bluetooth", "蓝牙", entry("门厅蓝牙设备",
                field("设备名", "NorthGate Beacon"), field("MAC", "7C:31:42:53:64:75"),
                field("信号强度", "-63 dBm"), field("采样时间", "2026-11-10 16:46:02")));
        Bundle cell = clue("cell", "基站", entry("记录时的服务基站",
                field("网络类型", "LTE"), field("MCC / MNC", "460 / 00"),
                field("基站编号", "178263041"), field("TAC", "31008")));
        Bundle reader = clue("reader", "读卡器");
        return new ArrayList<>(List.of(wifi, bluetooth, cell, reader));
    }

    private static Bundle record(String id, String name, String aid, String status, long wall) {
        Bundle row = new Bundle();
        row.putString("id", id); row.putString("kind", id.startsWith("protocol:") ? "protocol" : "radio");
        row.putString("name", name); row.putString("aid", aid); row.putString("status", status);
        row.putString("summary", "Wi-Fi · 蓝牙 · 基站 · 读卡器");
        row.putString("detail", "保留原记录的现场观察");
        row.putLong("wall", wall); row.putLong("revision", 3);
        row.putBoolean("detailComplete", true);
        row.putBoolean("canRevoke", !status.equals("revoked"));
        row.putBoolean("canRestore", status.equals("revoked") || status.equals("conflict"));
        row.putParcelableArrayList("clues", scene());
        return row;
    }

    private static Bundle metadata(Bundle row) {
        Bundle result = new Bundle(row); result.remove("clues"); result.remove("conflicts");
        return result;
    }

    private static final class Archive extends ContentProvider {
        final Map<String, Bundle> records = new LinkedHashMap<>();
        final ArrayList<Bundle> history = new ArrayList<>();
        int mutations;
        Archive() {
            Bundle active = record(ACTIVE, "北门", "A000000001", "active", WALL);
            active.putString("protocolRefId", PROTOCOL); active.putLong("protocolRefRevision", 3);
            Bundle existing = record(EXISTING, "公司", "A000000002", "active", WALL - 1800000);
            Bundle revoked = record(REVOKED, "公司", "A000000002", "revoked", WALL - 86400000);
            Bundle conflict = record(CONFLICT, "北门", "A000000001", "conflict", WALL - 172800000);
            conflict.putString("reason", "共享 Wi-Fi 线索：NorthGate-WiFi");
            Bundle other = metadata(existing); other.putString("reason", "共享 Wi-Fi 线索：NorthGate-WiFi");
            conflict.putParcelableArrayList("conflicts", new ArrayList<>(List.of(other)));
            Bundle protocol = record(PROTOCOL, "北门", "A000000001", "active", WALL);
            Bundle protocolClue = clue("reader", "读卡器",
                    entry("同一次接触的协议观察", field("协议类型", "ISO/IEC 14443 Type A"),
                            field("选择响应", "04 00 08"), field("设备标识", "04:35:A7:18:2B:6C:80"),
                            field("原始协议数据", "00 A4 04 00 07 A0 00 00 00 03 10 10"),
                            field("采样时间", "2026-11-10 16:46:02")));
            protocolClue.putInt("eventCount", 23); protocolClue.putInt("count", 23);
            protocol.putParcelableArrayList("clues", new ArrayList<>(List.of(protocolClue)));
            Bundle linkedReader = new Bundle(protocolClue); linkedReader.putString("recordId", PROTOCOL);
            ArrayList<Bundle> activeClues = new ArrayList<>(UiState.rows(active, "clues"));
            activeClues.removeIf(item -> "reader".equals(item.getString("kind")));
            activeClues.add(linkedReader); active.putParcelableArrayList("clues", activeClues);
            for (Bundle row : List.of(active, existing, revoked, conflict, protocol))
                records.put(row.getString("id"), row);
            for (Bundle row : List.of(active, existing, revoked, conflict)) history.add(metadata(row));
        }
        Bundle snapshot() {
            Bundle result = UiRedesignTest.demo();
            result.putString("generation", "render-wallet"); result.putInt("protocol", Contract.PROTOCOL);
            Bundle smart = result.getBundle("smart");
            smart.putLong("learningGeneration", 1);
            smart.putInt("browserRadioCount", 2); smart.putInt("browserProtocolCount", 1);
            smart.putInt("browserPendingCount", 1);
            ArrayList<Bundle> recent = new ArrayList<>(history);
            recent.sort(java.util.Comparator.comparingLong(row -> row.getLong("wall")));
            smart.putParcelableArrayList("learningRows", recent);
            return result;
        }
        @Override public Bundle call(String method, String operation, Bundle input) {
            assertEquals(Contract.RPC, method);
            assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            if (!"learningRead".equals(operation)) {
                ++mutations;
                throw new AssertionError("Render fixtures must not execute a learning mutation: " + operation);
            }
            Bundle response = new Bundle();
            response.putInt("protocol", Contract.PROTOCOL); response.putString("code", "OK");
            response.putLong("learningGeneration", 1);
            if ("group".equals(input.getString("kind"))) {
                response.putParcelableArrayList("rows", new ArrayList<>(history));
                response.putInt("total", history.size()); response.putInt("activeCount", 2);
            } else {
                Bundle row = records.get(input.getString("id"));
                assertNotNull("The route must resolve to a frozen archive entry", row);
                response.putBundle("row", new Bundle(row));
                response.putParcelableArrayList("conflicts", new ArrayList<>(UiState.rows(row, "conflicts")));
            }
            return response;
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
        final TimeZone previousZone = TimeZone.getDefault();
        final String previousTheme = app.getSharedPreferences(Ui.PREFS, 0).getString("theme", "system");
        final boolean previousMaterial = app.getSharedPreferences(Ui.PREFS, 0).getBoolean("material", true);
        final Field owner;
        final Archive archive = new Archive();
        final Queue reads = new Queue();
        final ActivityController<MainActivity> life;
        final MainActivity activity;
        Fixture(String theme, float font) throws Exception {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
            RuntimeEnvironment.setFontScale(font);
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).putBoolean("material", true).commit();
            ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, archive);
            Executor parked = ignored -> {};
            ProbeController controller = new ProbeController(app, parked, parked, parked, parked, parked,
                    parked, parked, parked, parked, reads, parked);
            controller.snapshot = archive.snapshot(); controller.connected = true;
            owner = ProbeApp.class.getDeclaredField("controller"); owner.setAccessible(true); owner.set(app, controller);
            life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible();
            activity = life.get();
            assertEquals(theme.equals("dark"), Ui.dark(activity));
        }
        void open(String route, String basename) throws Exception {
            activity.navigate(route, false);
            reads.drain();
            finishCapture(route, basename);
        }
        void openRecord(String id, String kind, boolean expandAll, String basename) throws Exception {
            String route = LearningBrowserUi.recordRoute(id);
            activity.navigate(route, false);
            reads.drain();
            ((LearningBrowserUi) value(activity, "learningBrowser")).selectClue(id, kind);
            if (expandAll) {
                ArrayList<View> toggles = new ArrayList<>();
                collectToggles(activity.getWindow().getDecorView(), toggles);
                for (View toggle : toggles) if (!toggle.isSelected()) toggle.performClick();
            }
            frames(20);
            finishCapture(route, basename);
        }
        void openScreen(int index, String basename) throws Exception {
            if (index <= 1) openRecord(ACTIVE, "wifi", index == 1, basename);
            else open(ROUTES[index], basename);
        }
        private void finishCapture(String route, String basename) throws Exception {
            viewport(activity).scrollTo(0, 0);
            frames(2);
            UiRedesignTest.capture(activity, basename);
            assertEquals(route, value(activity, "page"));
            assertChrome(activity);
            assertEquals(0, archive.mutations);
        }
        @Override public void close() throws Exception {
            life.close(); owner.set(app, previous);
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", previousTheme)
                    .putBoolean("material", previousMaterial).commit();
            RuntimeEnvironment.setFontScale(1f); TimeZone.setDefault(previousZone);
        }
    }

    private static Object value(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true);
        return field.get(owner);
    }
    private static void frames(int count) {
        for (int i = 0; i < count; i++)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
    }
    private static ScrollView viewport(MainActivity activity) throws Exception {
        return (ScrollView) value(activity, "scroll");
    }
    private static View tagged(MainActivity activity, String tag) {
        View result = activity.getWindow().getDecorView().findViewWithTag(tag);
        assertNotNull("Expected actual Activity control " + tag, result);
        return result;
    }
    private static void minimumTarget(View target) {
        assertTrue("Target remains clickable", target.isClickable());
        assertTrue("Target belongs to the real window", target.isAttachedToWindow());
        assertTrue("Target height must be at least 48dp", target.getHeight() >= Ui.dp(target.getContext(), 48));
        assertTrue("Target width must be at least 48dp", target.getWidth() >= Ui.dp(target.getContext(), 48));
    }
    private static void assertChrome(MainActivity activity) throws Exception {
        View dock = (View) value(activity, "dock"), back = (View) value(activity, "dockBack");
        minimumTarget(back);
        assertEquals(1, value(activity, "selectedTab"));
        ViewGroup tabs = (ViewGroup) value(activity, "tabs");
        assertEquals(3, tabs.getChildCount());
        for (int i = 0; i < tabs.getChildCount(); i++) minimumTarget(tabs.getChildAt(i));
        Rect area = new Rect(), dockArea = new Rect();
        assertTrue(viewport(activity).getGlobalVisibleRect(area));
        assertTrue(dock.getGlobalVisibleRect(dockArea));
        assertTrue("The production scroll viewport stays above the Dock", area.bottom <= dockArea.top);
        for (String label : List.of("返回", "卡片", "学习", "设置"))
            assertNotNull(UiRedesignTest.findText(dock, label));
        ViewGroup body = (ViewGroup) viewport(activity).getChildAt(0);
        TextView title = (TextView) ((ViewGroup) body.getChildAt(0)).getChildAt(0);
        int[] titlePosition = new int[2], hostPosition = new int[2];
        title.getLocationOnScreen(titlePosition);
        ((View) value(activity, "host")).getLocationOnScreen(hostPosition);
        assertEquals("The actual header retains the common left inset", hostPosition[0] + Ui.dp(activity, 10),
                titlePosition[0] + title.getPaddingLeft());
    }
    private static void reveal(MainActivity activity, View target, boolean clickable) throws Exception {
        if (clickable) minimumTarget(target);
        target.requestRectangleOnScreen(new Rect(0, 0, target.getWidth(), target.getHeight()), true);
        frames(4);
        Rect visible = new Rect(), dock = new Rect();
        assertTrue(target.getGlobalVisibleRect(visible));
        assertTrue("The entire target remains visible after scrolling", visible.height() >= target.getHeight() - 2);
        assertTrue(((View) value(activity, "dock")).getGlobalVisibleRect(dock));
        assertTrue("The Dock does not cover the bottom entry", visible.bottom <= dock.top);
    }
    private static TextView lastText(View view) {
        if (view instanceof ViewGroup group)
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                TextView text = lastText(group.getChildAt(i)); if (text != null) return text;
            }
        return view instanceof TextView text ? text : null;
    }
    private static void collectToggles(View view, List<View> result) {
        if (view.getTag() instanceof String tag && tag.startsWith("learning-clue-entry-toggle:")) result.add(view);
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) collectToggles(group.getChildAt(i), result);
    }
    private static void tapEdge(MainActivity activity, View target) {
        View root = activity.getWindow().getDecorView();
        Matrix toGlobal = new Matrix(), rootToGlobal = new Matrix(), toRoot = new Matrix();
        target.transformMatrixToGlobal(toGlobal); root.transformMatrixToGlobal(rootToGlobal);
        assertTrue(rootToGlobal.invert(toRoot));
        float[] point = {target.getWidth() - Ui.dp(activity, 3), target.getHeight() / 2f};
        toGlobal.mapPoints(point); toRoot.mapPoints(point);
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, point[0], point[1], 0);
        MotionEvent up = MotionEvent.obtain(now, now + 8, MotionEvent.ACTION_UP, point[0], point[1], 0);
        try { root.dispatchTouchEvent(down); root.dispatchTouchEvent(up); }
        finally { down.recycle(); up.recycle(); }
        frames(2);
    }

    private void fullScreens(String theme) throws Exception {
        try (Fixture fixture = new Fixture(theme, 1f)) {
            for (int i = 0; i < ROUTES.length; i++) {
                fixture.openScreen(i, "learning-browser-native-" + theme + "-" + NAMES[i]);
                View root = fixture.activity.getWindow().getDecorView();
                if (i == 0) {
                    minimumTarget(tagged(fixture.activity, "learning-clue-tab:wifi"));
                    assertNotNull(UiRedesignTest.findText(root, "撤销现场记录"));
                } else if (i == 1) {
                    assertNotNull(UiRedesignTest.findText(root, "NorthGate-WiFi"));
                    assertNotNull(UiRedesignTest.findText(root, "32:84:6A:91:0F:C2"));
                    assertNotNull(UiRedesignTest.findText(root, "32:84:6A:91:0F:C3"));
                } else if (i == 2) {
                    assertNotNull(UiRedesignTest.findText(root, "已撤销"));
                    assertNotNull(UiRedesignTest.findText(root, "参与匹配 2 · 全部记录 4"));
                } else {
                    assertNotNull(UiRedesignTest.findText(root, "恢复存在冲突"));
                    assertNotNull(UiRedesignTest.findText(root, "已有卡片：公司"));
                    assertNotNull(UiRedesignTest.findText(root, "保持待复核"));
                    assertNotNull(UiRedesignTest.findText(root, "撤销此次恢复"));
                }
            }
        }
    }

    private void compactScreens(String theme, float font, String size) throws Exception {
        try (Fixture fixture = new Fixture(theme, font)) {
            for (int i = 0; i < ROUTES.length; i++) {
                String basename = "learning-browser-native-compact-" + theme + "-" + size + "-" + NAMES[i];
                fixture.openScreen(i, basename + "-top");
                ScrollView scroll = viewport(fixture.activity);
                assertTrue("Small-screen " + NAMES[i] + " must remain scrollable", scroll.canScrollVertically(1));
                View target = switch (i) {
                    case 0 -> tagged(fixture.activity, "learning-revoke:" + ACTIVE);
                    case 1 -> lastText(tagged(fixture.activity, "learning-observations:" + ACTIVE + ":wifi"));
                    case 2 -> tagged(fixture.activity, "browser-record:" + CONFLICT);
                    default -> tagged(fixture.activity, "learning-revoke:" + CONFLICT);
                };
                assertNotNull(target);
                reveal(fixture.activity, target, i != 1);
                assertTrue("The lower content was reached by scrolling", scroll.getScrollY() > 0);
                UiRedesignTest.capture(fixture.activity, basename + "-bottom");
                assertChrome(fixture.activity);
                reveal(fixture.activity, target, i != 1);
            }
            String name = "learning-browser-native-compact-" + theme + "-" + size + "-protocol-management";
            fixture.openRecord(ACTIVE, "reader", true, name + "-top");
            View manage = tagged(fixture.activity, "learning-protocol-management:" + PROTOCOL);
            reveal(fixture.activity, manage, true);
            UiRedesignTest.capture(fixture.activity, name + "-bottom");
            tapEdge(fixture.activity, manage); fixture.reads.drain();
            assertEquals("The unobscured lower entry reaches the actual management route",
                    LearningBrowserUi.recordRoute(PROTOCOL), value(fixture.activity, "page"));
            assertEquals(0, fixture.archive.mutations);
        }
    }

    @Test public void lightFullActivityScreens() throws Exception { fullScreens("light"); }
    @Test @Config(qualifiers = "w412dp-h932dp-night-xhdpi")
    public void darkFullActivityScreens() throws Exception {
        assertEquals(Configuration.UI_MODE_NIGHT_YES, RuntimeEnvironment.getApplication().getResources()
                .getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK);
        fullScreens("dark");
    }
    @Test @Config(qualifiers = "w360dp-h740dp-notnight-xhdpi")
    public void compactLightFont13KeepsBottomEntriesAboveDock() throws Exception { compactScreens("light", 1.3f, "f13"); }
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi")
    public void compactDarkFont15KeepsBottomEntriesAboveDock() throws Exception { compactScreens("dark", 1.5f, "f15"); }
}
