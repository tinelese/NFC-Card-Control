package io.github.tinelese.nfccardcontrol;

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
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowPopupMenu;
import io.github.tinelese.nfccardcontrol.core.Contract;

/** Archived evidence stays independent of live radio samples and remains reachable by whole rows. */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningBrowserUiTest {
    private static final String ID = "observation:visit-001";
    private static final String SAVED_BSSID = "48:11:22:33:44:55";
    private static final String SAVED_SSID = "North Gate Wi-Fi";

    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable job) { jobs.addLast(job); }
        void runOne() throws Exception {
            assertFalse("Expected a queued IPC operation", jobs.isEmpty());
            var worker = Executors.newSingleThreadExecutor();
            try { worker.submit(jobs.removeFirst()).get(5, TimeUnit.SECONDS); }
            finally {
                worker.shutdownNow();
                assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
            }
            UiInteractions072Test.idle(0);
        }
    }

    private static final class BrowserWallet extends ContentProvider {
        Bundle current = record(ID, "北门", "active");
        final ArrayList<Bundle> extraRows = new ArrayList<>();
        int groupReads, recordReads;
        @Override public Bundle call(String method, String operation, Bundle request) {
            assertEquals(Contract.RPC, method);
            assertNotSame("Learning RPC stays off the UI thread", Looper.getMainLooper(), Looper.myLooper());
            Bundle response = new Bundle();
            response.putInt("protocol", Contract.PROTOCOL);
            response.putString("code", "OK");
            response.putLong("learningGeneration", 1);
            if ("learningAction".equals(operation)) {
                current = record(ID, "北门", "revoked");
                current.putLong("revision", request.getLong("revision") + 1);
                response.putBundle("row", new Bundle(current));
                response.putString("message", "已撤销这条学习");
            } else if ("group".equals(request.getString("kind"))) {
                ++groupReads;
                ArrayList<Bundle> rows = new ArrayList<>(List.of(metadata(current)));
                for (Bundle row : extraRows) rows.add(metadata(row));
                response.putParcelableArrayList("rows", rows);
                response.putInt("total", rows.size());
                response.putInt("activeCount", (int) rows.stream()
                        .filter(row -> "active".equals(row.getString("status"))).count());
            } else {
                ++recordReads;
                response.putBundle("row", new Bundle(current));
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

    private static ProbeController controller(MainActivity activity, BrowserWallet provider,
            Queue reads, Queue mutations) {
        ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, provider);
        Executor parked = ignored -> {};
        ProbeController controller = new ProbeController((ProbeApp) activity.getApplication(),
                parked, parked, parked, parked, parked, parked, parked, parked, parked, reads, mutations);
        controller.snapshot = new Bundle();
        controller.snapshot.putString("generation", "browser-ui-test");
        controller.snapshot.putBundle("smart", snapshot(provider));
        return controller;
    }

    private static Bundle snapshot(BrowserWallet provider) {
        Bundle smart = new Bundle();
        smart.putLong("learningGeneration", 1);
        ArrayList<Bundle> rows = new ArrayList<>(List.of(metadata(provider.current)));
        for (Bundle row : provider.extraRows) rows.add(metadata(row));
        smart.putParcelableArrayList("learningRows", rows);
        smart.putInt("browserRadioCount", rows.size());
        smart.putInt("browserProtocolCount", 1);
        smart.putInt("browserPendingCount", 0);
        return smart;
    }

    @Test public void oldGroupRowCannotOpenAReusedIdAfterWalletReplacement() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            BrowserWallet wallet = new BrowserWallet(); Queue reads = new Queue(), actions = new Queue();
            ProbeController c = controller(life.get(), wallet, reads, actions);
            List<String> routes = new ArrayList<>();
            LearningBrowserUi browser = new LearningBrowserUi(life.get(), c, routes::add, () -> {});
            String group = LearningBrowserUi.groupRoute("radio");
            browser.observeSnapshot(c.snapshot.getBundle("smart"), group);
            browser.activate(group); reads.runOne();
            View displayed = tag(page(life.get(), browser, group), "browser-record:" + ID);
            assertNotNull(displayed);
            Bundle updated = new Bundle(c.snapshot); updated.putString("generation", "next-wallet");
            var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", Bundle.class);
            accept.setAccessible(true); accept.invoke(c, updated);
            displayed.performClick();
            assertTrue(routes.toString(), routes.isEmpty());
        }
    }

    @Test public void displayedRecordActionCannotMutateARevisionTheUserHasNotSeen() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            BrowserWallet wallet = new BrowserWallet(); Queue reads = new Queue(), actions = new Queue();
            ProbeController c = controller(life.get(), wallet, reads, actions);
            LearningBrowserUi browser = new LearningBrowserUi(life.get(), c, ignored -> {}, () -> {});
            String route = LearningBrowserUi.recordRoute(ID);
            seed(browser, wallet.current);
            View revoke = tag(page(life.get(), browser, route), "learning-revoke:" + ID);
            assertNotNull(revoke);
            Bundle newer = new Bundle(wallet.current);
            newer.putLong("revision", newer.getLong("revision") + 1);
            seed(browser, newer);
            revoke.performClick();
            assertTrue("old confirm cannot submit the unseen revision", actions.jobs.isEmpty());
            tag(page(life.get(), browser, route), "learning-revoke:" + ID).performClick();
            assertEquals(1, actions.jobs.size());
        }
    }

    @Test public void cachedRevocationImmediatelyRecountsRowsUsingActualParticipation() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            ProbeController controller = controller(activity, new BrowserWallet(), new Queue(), new Queue());
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, route -> {}, () -> {});
            Object group = state(browser, "group", "radio");
            Bundle active = record(ID, "Gate", "active");
            Bundle weak = record("other", "Other", "pending"); weak.putBoolean("participates", true);
            set(group, "rows", List.of(active, weak));
            set(group, "total", 2); set(group, "activeCount", 2);
            Method update = LearningBrowserUi.class.getDeclaredMethod("updateGroups", String.class, Bundle.class);
            update.setAccessible(true);
            Bundle revoked = record(ID, "Gate", "revoked"); revoked.putLong("revision", 5);
            update.invoke(browser, ID, revoked);
            assertEquals(2, field(group, "total"));
            assertEquals(1, field(group, "activeCount"));
        }
    }

    private static Bundle metadata(Bundle row) {
        Bundle metadata = new Bundle(row);
        metadata.remove("clues");
        return metadata;
    }

    private static Bundle record(String id, String name, String status) {
        Bundle row = new Bundle();
        row.putString("id", id);
        row.putString("kind", "radio");
        row.putString("name", name);
        row.putString("aid", "A000000001");
        row.putString("status", status);
        row.putString("summary", "现场关联已保存；刷卡结果未知");
        row.putString("detail", "保存了本次现场的无线线索，刷卡结果仍待独立确认");
        row.putLong("wall", 1794270600000L);
        row.putLong("revision", 4);
        row.putBoolean("canRevoke", status.equals("active") || status.equals("conflict"));
        row.putBoolean("canRestore", status.equals("revoked") || status.equals("conflict"));
        Bundle field = new Bundle();
        field.putString("label", "BSSID");
        field.putString("value", SAVED_BSSID);
        Bundle ssid = new Bundle();
        ssid.putString("label", "SSID");
        ssid.putString("value", SAVED_SSID);
        Bundle strength = new Bundle();
        strength.putString("label", "采样强度");
        strength.putString("value", "-63 dBm");
        Bundle entry = new Bundle();
        entry.putString("id", "ap:" + SAVED_BSSID);
        entry.putString("identity", "wifi:" + SAVED_BSSID);
        entry.putString("displayTitle", SAVED_BSSID);
        entry.putString("groupTitle", SAVED_SSID);
        entry.putLong("sampledWall", row.getLong("wall"));
        entry.putString("title", "Wi-Fi 线索 1");
        entry.putParcelableArrayList("fields", new ArrayList<>(List.of(ssid, field, strength)));
        Bundle wifi = new Bundle();
        wifi.putString("id", "wifi");
        wifi.putString("kind", "wifi");
        wifi.putString("title", "Wi-Fi");
        wifi.putString("summary", "1 条当时线索");
        wifi.putInt("count", 1);
        wifi.putParcelableArrayList("entries", new ArrayList<>(List.of(entry)));
        Bundle bluetooth = new Bundle();
        bluetooth.putString("id", "bluetooth");
        bluetooth.putString("kind", "bluetooth");
        bluetooth.putString("title", "蓝牙");
        bluetooth.putString("summary", "无当时线索");
        bluetooth.putInt("count", 0);
        bluetooth.putParcelableArrayList("entries", new ArrayList<>());
        row.putParcelableArrayList("clues", new ArrayList<>(List.of(wifi, bluetooth)));
        return row;
    }

    private static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private static void set(Object owner, String name, Object value) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(owner, value);
    }

    private static Object state(LearningBrowserUi browser, String kind, String id) throws Exception {
        Method method = LearningBrowserUi.class.getDeclaredMethod("state", String.class, String.class);
        method.setAccessible(true);
        return method.invoke(browser, kind, id);
    }

    @SuppressWarnings("unchecked")
    private static void seed(LearningBrowserUi browser, Bundle row) throws Exception {
        ((Map<String, Bundle>) field(browser, "records")).put(row.getString("id"), row);
        set(state(browser, "record", row.getString("id")), "loaded", true);
    }

    private static LinearLayout page(MainActivity activity, LearningBrowserUi browser, String route) throws Exception {
        LinearLayout root = Ui.column(activity);
        browser.render(root, route);
        ScrollView scroll = Ui.scroll(activity);
        scroll.setPadding(Ui.dp(activity, 16), 0, Ui.dp(activity, 16), 0);
        scroll.addView(root);
        activity.setContentView(scroll);
        UiRedesignTest.capture(activity, "browser-" + route.replace(':', '-'));
        assertTrue("Browser controls must be attached to a real window", root.isAttachedToWindow());
        return root;
    }

    private static View tag(View view, String tag) {
        if (tag.equals(view.getTag())) return view;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = tag(group.getChildAt(i), tag);
                if (found != null) return found;
            }
        return null;
    }

    private static int countTag(View view, String tag) {
        int count = tag.equals(view.getTag()) ? 1 : 0;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) count += countTag(group.getChildAt(i), tag);
        return count;
    }

    private static void tap(View view, float x, float y) {
        View root = view.getRootView();
        assertTrue("Pointer targets belong to the attached window", view.isAttachedToWindow());
        view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
        UiInteractions072Test.idle(32);
        Rect visible = new Rect();
        assertTrue("The target must actually be visible before tapping", view.getGlobalVisibleRect(visible));
        Matrix toGlobal = new Matrix(), rootToGlobal = new Matrix(), toRoot = new Matrix();
        view.transformMatrixToGlobal(toGlobal);
        root.transformMatrixToGlobal(rootToGlobal);
        assertTrue(rootToGlobal.invert(toRoot));
        float[] point = {x, y};
        toGlobal.mapPoints(point);
        toRoot.mapPoints(point);
        assertTrue(point[0] >= 0 && point[0] < root.getWidth());
        assertTrue(point[1] >= 0 && point[1] < root.getHeight());
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, point[0], point[1], 0);
        MotionEvent up = MotionEvent.obtain(now, now + 8, MotionEvent.ACTION_UP, point[0], point[1], 0);
        root.dispatchTouchEvent(down);
        root.dispatchTouchEvent(up);
        down.recycle();
        up.recycle();
        UiInteractions072Test.idle(32);
    }

    @Test public void frozenTabKeepsInlineProfileAndNeverUsesCurrentSignals() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            ProbeController controller = ((ProbeApp) activity.getApplication()).controller();
            Bundle smart = new Bundle();
            smart.putInt("wifiSignals", 91);
            smart.putString("ssid", "LIVE-NETWORK-MUST-NOT-APPEAR");
            controller.snapshot.putBundle("smart", smart);
            AtomicReference<String> opened = new AtomicReference<>();
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, opened::set, () -> {});
            seed(browser, record(ID, "北门", "active"));
            LinearLayout root = page(activity, browser, LearningBrowserUi.recordRoute(ID));
            View chip = tag(root, "learning-clue-tab:wifi");
            assertNotNull(chip);
            assertTrue(chip.getHeight() >= Ui.dp(activity, 48));
            assertTrue(chip.getWidth() >= Ui.dp(activity, 48));
            tap(chip, chip.getWidth() / 2f, chip.getHeight() / 2f);
            assertNull("Changing a clue type cannot add a navigation level", opened.get());
            assertTrue(chip.isSelected());
            assertNotNull(UiRedesignTest.findText(root, SAVED_BSSID));
            assertNotNull(UiRedesignTest.findText(root, SAVED_SSID));
            assertNotNull(UiRedesignTest.findText(root, "-63 dBm · "
                    + LearningClueRows.compactTime(1794270600000L, System.currentTimeMillis())));
            assertNull(UiRedesignTest.findText(root, "LIVE-NETWORK-MUST-NOT-APPEAR"));
        }
    }

    @Test public void zeroClueIsAbsentWithoutAnEmptyRoute() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            ProbeController controller = ((ProbeApp) activity.getApplication()).controller();
            AtomicReference<String> opened = new AtomicReference<>();
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, opened::set, () -> {});
            seed(browser, record(ID, "北门", "revoked"));
            LinearLayout root = page(activity, browser, LearningBrowserUi.recordRoute(ID));
            assertNotNull(UiRedesignTest.findText(root, "已撤销"));
            assertNull(tag(root, "learning-clue-tab:bluetooth"));
            browser.selectClue(ID, "bluetooth");
            assertNull(opened.get());
            assertTrue(tag(root, "learning-clue-tab:wifi").isSelected());
            assertNotNull("The current saved Wi-Fi stays visible", UiRedesignTest.findText(root, SAVED_BSSID));
        }
    }

    @Test public void revokedRecordsRemainSearchableAndTheWholeRowOpens() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            ProbeController controller = ((ProbeApp) activity.getApplication()).controller();
            AtomicReference<String> opened = new AtomicReference<>();
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, opened::set, () -> {});
            Bundle active = record(ID, "北门", "active");
            Bundle revoked = record("observation:visit-002", "车位", "revoked");
            Object list = state(browser, "group", "radio");
            set(list, "loaded", true);
            set(list, "rows", new ArrayList<>(List.of(active, revoked)));
            set(list, "total", 2);
            LinearLayout root = page(activity, browser, LearningBrowserUi.groupRoute("radio"));
            EditText query = (EditText) tag(root, "learning-search:radio");
            query.setText("车位");
            root = page(activity, browser, LearningBrowserUi.groupRoute("radio"));
            assertNull(UiRedesignTest.findText(root, "北门"));
            assertNotNull(UiRedesignTest.findText(root, "车位"));
            assertNotNull(UiRedesignTest.findText(root, "已撤销"));
            View row = tag(root, "browser-record:observation:visit-002");
            assertTrue(row.getHeight() >= Ui.dp(activity, 48));
            tap(row, row.getWidth() / 2f, row.getHeight() / 2f);
            assertEquals(LearningBrowserUi.recordRoute("observation:visit-002"), opened.get());
        }
    }

    @Test public void reviewFilterSeparatesConflictsFromReadOnlyObservations() {
        assertTrue(LearningBrowserUi.matches(record(ID, "北门", "conflict"), "", "conflict"));
        assertFalse(LearningBrowserUi.matches(record(ID, "北门", "conflict"), "", "pending"));
        assertFalse(LearningBrowserUi.matches(record(ID, "北门", "pending"), "", "conflict"));
        assertTrue(LearningBrowserUi.matches(record("pending:hash", "车位", "pending"), "车位", "pending"));
        assertFalse(LearningBrowserUi.matches(record(ID, "北门", "revoked"), "", "pending"));
        assertFalse(LearningBrowserUi.matches(record(ID, "北门", "trial"), "", "pending"));
        assertTrue(LearningBrowserUi.matches(record(ID, "北门", "trial"), "", "trial"));
    }

    @Test public void incompleteAndUnavailableDetailsKeepEvidenceReadOnly() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            ProbeController controller = ((ProbeApp) activity.getApplication()).controller();
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, route -> {}, () -> {});
            Bundle row = record(ID, "北门", "active");
            row.putBoolean("detailComplete", false);
            row.putString("detailError", "读卡器完整详情尚未同步");
            seed(browser, row);
            LinearLayout partial = page(activity, browser, LearningBrowserUi.recordRoute(ID));
            assertNotNull(UiRedesignTest.findText(partial, "读卡器完整详情尚未同步"));
            assertNotNull(UiRedesignTest.findText(partial, "重读完整详情"));
            assertNotNull(tag(partial, "learning-clue-tab:wifi"));
            assertNull(tag(partial, "learning-revoke:" + ID));
            row.putBoolean("detailComplete", true);
            set(state(browser, "record", ID), "loaded", false);
            set(state(browser, "record", ID), "message", "学习服务暂不可用");
            LinearLayout unavailable = page(activity, browser, LearningBrowserUi.recordRoute(ID));
            assertNotNull(tag(unavailable, "learning-clue-tab:wifi"));
            assertNull(tag(unavailable, "learning-revoke:" + ID));
        }
    }

    @Test public void clearGenerationDropsHistoricalCache() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            ProbeController controller = ((ProbeApp) activity.getApplication()).controller();
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, route -> {}, () -> {});
            Bundle before = new Bundle();
            before.putLong("learningGeneration", 10);
            browser.observeSnapshot(before, "learning");
            seed(browser, record(ID, "北门", "revoked"));
            assertFalse(((Map<?, ?>) field(browser, "records")).isEmpty());
            Bundle after = new Bundle();
            after.putLong("learningGeneration", 11);
            browser.observeSnapshot(after, "learning");
            assertTrue(((Map<?, ?>) field(browser, "records")).isEmpty());
            assertTrue(((Map<?, ?>) field(browser, "reads")).isEmpty());
            assertTrue(((Map<?, ?>) field(browser, "conflicts")).isEmpty());
        }
    }

    @Test @SuppressWarnings("unchecked")
    public void conflictShowsBothCardsAndKeepingItDoesNotChangeItsState() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            ProbeController controller = ((ProbeApp) activity.getApplication()).controller();
            AtomicReference<String> result = new AtomicReference<>();
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, result::set,
                    () -> {}, () -> result.set("back"));
            Bundle row = record(ID, "北门", "conflict");
            seed(browser, row);
            Bundle other = new Bundle();
            other.putString("id", "observation:other");
            other.putString("name", "公司");
            other.putString("aid", "A000000002");
            other.putString("reason", "共享的 Wi-Fi 线索");
            ((Map<String, List<Bundle>>) field(browser, "conflicts")).put(ID, List.of(other));
            LinearLayout page = page(activity, browser, LearningBrowserUi.recordRoute(ID));
            assertNotNull(UiRedesignTest.findText(page, "北门"));
            assertNotNull(UiRedesignTest.findText(page, "已有卡片：公司"));
            assertNotNull(UiRedesignTest.findText(page, "原因：共享的 Wi-Fi 线索"));
            assertNotNull(UiRedesignTest.findText(page, "撤销此次恢复"));
            View keep = UiRedesignTest.findText(page, "保持待复核");
            assertTrue(keep.getHeight() >= Ui.dp(activity, 48));
            keep.performClick();
            assertEquals("back", result.get());
            assertEquals("conflict", ((Map<String, Bundle>) field(browser, "records")).get(ID).getString("status"));
        }
    }

    @Test public void adaptingRecentRowsDoesNotSkipThoseMovedToMoreHistory() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            UiRedesignTest.setDemo(activity);
            ProbeController controller = ((ProbeApp) activity.getApplication()).controller();
            Bundle smart = UiState.child(controller.snapshot, "smart");
            ArrayList<Bundle> history = new ArrayList<>();
            for (int i = 0; i < 3; i++) history.add(record("observation:overflow-" + i, "记录 " + i, "active"));
            smart.putParcelableArrayList("learningRows", history);
            smart.putInt("browserRadioCount", 3);
            smart.putInt("browserProtocolCount", 0);
            smart.putInt("browserPendingCount", 0);
            FrameLayout host = (FrameLayout) field(activity, "host");
            host.layout(0, 0, Ui.dp(activity, 380), Ui.dp(activity, 400));
            set(activity, "learningExpanded", true);
            activity.navigate("learning", false);
            View body = ((ScrollView) field(activity, "scroll")).getChildAt(0);
            View recent = tag(body, "learning-recent");
            assertNotNull(recent);
            int shown = 0;
            for (int i = 0; i < 3; i++) {
                String tag = "learning-row:observation:overflow-" + i;
                if (tag(recent, tag) != null) ++shown;
                assertEquals("Every archived row remains reachable exactly once", 1, countTag(body, tag));
            }
            assertTrue("The fixture must exercise adaptive removal", shown > 0 && shown < 3);
            assertNotNull(tag(body, "learning-more"));
        }
    }

    @Test public void longOriginalValuesWrapWithoutTruncationOrSubstitution() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            ProbeController controller = ((ProbeApp) activity.getApplication()).controller();
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, route -> {}, () -> {});
            Bundle row = record(ID, "北门", "active");
            Bundle entry = UiState.rows(UiState.rows(row, "clues").get(0), "entries").get(0);
            ArrayList<Bundle> fields = new ArrayList<>(UiState.rows(entry, "fields"));
            String original = String.join(":", java.util.Collections.nCopies(32, "AB"));
            Bundle value = new Bundle();
            value.putString("label", "原始设备标识");
            value.putString("value", original);
            fields.add(value);
            entry.putParcelableArrayList("fields", fields);
            seed(browser, row);
            browser.selectClue(ID, "wifi");
            LinearLayout profile = page(activity, browser, LearningBrowserUi.recordRoute(ID));
            TextView rendered = (TextView) UiRedesignTest.findText(profile, original);
            assertNotNull(rendered);
            assertEquals(original, rendered.getText().toString());
            assertNull(rendered.getEllipsize());
            assertTrue("Long original identifiers must remain readable on multiple lines", rendered.getLineCount() > 1);
        }
    }

    @Test public void reconciledStatusButtonShowsItsMenuFromTheAttachedAnchor() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            ProbeController controller = ((ProbeApp) activity.getApplication()).controller();
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, route -> {}, () -> {});
            Object group = state(browser, "group", "radio");
            set(group, "loaded", true);
            set(group, "rows", new ArrayList<>(List.of(record(ID, "北门", "active"))));
            set(group, "total", 1);
            set(group, "activeCount", 1);
            LinearLayout attached = page(activity, browser, LearningBrowserUi.groupRoute("radio"));
            View anchor = tag(attached, "learning-status-filter:radio");
            LinearLayout next = Ui.column(activity);
            browser.render(next, LearningBrowserUi.groupRoute("radio"));
            View freshAnchor = tag(next, "learning-status-filter:radio");
            ViewGroup parent = (ViewGroup) attached.getParent();
            Ui.reconcile(parent, next);
            UiRedesignTest.capture(activity, "browser-reconciled-filter");
            assertSame("Data updates preserve the actual attached button", anchor,
                    tag(parent, "learning-status-filter:radio"));
            assertTrue(anchor.isAttachedToWindow());
            assertFalse("Fresh render objects are not valid popup anchors", freshAnchor.isAttachedToWindow());
            tap(anchor, anchor.getWidth() - Ui.dp(activity, 3), anchor.getHeight() / 2f);
            PopupMenu popup = ShadowPopupMenu.getLatestPopupMenu();
            assertNotNull("A real click after reconciliation must open the status menu", popup);
            android.view.MenuItem revoked = null;
            for (int i = 0; i < popup.getMenu().size(); i++)
                if ("已撤销".contentEquals(popup.getMenu().getItem(i).getTitle())) revoked = popup.getMenu().getItem(i);
            assertNotNull(revoked);
            assertTrue(popup.getMenu().performIdentifierAction(revoked.getItemId(), 0));
            assertEquals("revoked", ((Map<?, ?>) field(browser, "filters")).get("radio"));
            popup.dismiss();
        }
    }

    @Test public void returningToGroupBeforeActionCompletesRefreshesItOnce() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            ProbeApp app = (ProbeApp) activity.getApplication();
            BrowserWallet provider = new BrowserWallet();
            ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, provider);
            Queue reads = new Queue(), mutations = new Queue();
            Executor parked = ignored -> {};
            ProbeController controller = new ProbeController(app, parked, parked, parked, parked, parked,
                    parked, parked, parked, parked, reads, mutations);
            Bundle smart = new Bundle();
            smart.putLong("learningGeneration", 1);
            smart.putParcelableArrayList("learningRows", new ArrayList<>(List.of(new Bundle(provider.current))));
            controller.snapshot = new Bundle();
            controller.snapshot.putString("generation", "browser-ui-test");
            controller.snapshot.putBundle("smart", smart);
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, route -> {}, () -> {});
            seed(browser, new Bundle(provider.current));
            Object group = state(browser, "group", "radio");
            set(group, "loaded", true);
            set(group, "rows", new ArrayList<>(List.of(new Bundle(provider.current))));
            set(group, "total", 1);
            set(group, "activeCount", 1);
            LinearLayout detail = page(activity, browser, LearningBrowserUi.recordRoute(ID));
            View revoke = tag(detail, "learning-revoke:" + ID);
            tap(revoke, revoke.getWidth() / 2f, revoke.getHeight() / 2f);
            assertEquals(1, mutations.jobs.size());
            browser.activate(LearningBrowserUi.groupRoute("radio"));
            page(activity, browser, LearningBrowserUi.groupRoute("radio"));
            assertEquals(1, reads.jobs.size());
            mutations.runOne();
            assertTrue("Invalidating the visible group must schedule its replacement read",
                    (boolean) field(group, "loading"));
            reads.runOne();
            assertEquals("Only one fresh read follows the obsolete read", 1, reads.jobs.size());
            reads.runOne();
            assertTrue((boolean) field(group, "loaded"));
            assertFalse((boolean) field(group, "loading"));
            assertEquals("The obsolete executor task is cancelled before entering Binder", 1, provider.groupReads);
            assertTrue("Refreshing the result must not create a read loop", reads.jobs.isEmpty());
            LinearLayout refreshed = page(activity, browser, LearningBrowserUi.groupRoute("radio"));
            assertNotNull(UiRedesignTest.findText(refreshed, "参与匹配 0 · 全部记录 1"));
            assertNotNull(UiRedesignTest.findText(refreshed, "已撤销"));
        }
    }

    @Test public void associatedReaderTabShowsFrozenDataAndManagementOpensMatchingProtocolRecord() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            ProbeController controller = ((ProbeApp) activity.getApplication()).controller();
            AtomicReference<String> opened = new AtomicReference<>();
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, opened::set, () -> {});
            String protocolId = "protocol:same-contact-reader";
            Bundle reader = new Bundle();
            reader.putString("id", "reader");
            reader.putString("kind", "reader");
            reader.putString("title", "读卡器");
            reader.putString("recordId", protocolId);
            reader.putInt("count", 1);
            Bundle observation = record(ID, "北门", "active");
            observation.putString("protocolRefId", protocolId);
            observation.putLong("protocolRefRevision", 4);
            ArrayList<Bundle> observed = new ArrayList<>(UiState.rows(observation, "clues"));
            observed.add(reader);
            observation.putParcelableArrayList("clues", observed);
            seed(browser, observation);
            Bundle field = new Bundle();
            field.putString("label", "协议类型");
            field.putString("value", "ISO/IEC 14443 Type A");
            Bundle entry = new Bundle();
            entry.putString("title", "这次接触的读卡器");
            entry.putString("id", "reader-source");
            entry.putParcelableArrayList("fields", new ArrayList<>(List.of(field)));
            reader.putParcelableArrayList("entries", new ArrayList<>(List.of(entry)));
            Bundle frozenReader = new Bundle(reader);
            frozenReader.remove("recordId");
            frozenReader.putParcelableArrayList("entries", new ArrayList<>(List.of(entry)));
            Bundle protocol = record(protocolId, "北门", "active");
            protocol.putParcelableArrayList("clues", new ArrayList<>(List.of(frozenReader)));
            seed(browser, protocol);
            LinearLayout observationPage = page(activity, browser, LearningBrowserUi.recordRoute(ID));
            assertNotNull(UiRedesignTest.findText(observationPage, "撤销现场记录"));
            assertNotNull(UiRedesignTest.findText(observationPage, "现场记录与读卡器关联分别管理"));
            assertNull(UiRedesignTest.findText(observationPage, "撤销这条学习"));
            View chip = tag(observationPage, "learning-clue-tab:reader");
            tap(chip, chip.getWidth() / 2f, chip.getHeight() / 2f);
            assertNull("Reader details stay in their original observation", opened.get());
            LinearLayout detail = observationPage;
            View expandReader = tag(detail, "learning-clue-entry-toggle:reader:entry:reader-source");
            tap(expandReader, expandReader.getWidth() - Ui.dp(activity, 3), expandReader.getHeight() / 2f);
            assertTrue(((ExpansionLayout) tag(detail, "learning-clue-entry-fields:reader:entry:reader-source")).expanded);
            assertNotNull(UiRedesignTest.findText(detail, "ISO/IEC 14443 Type A"));
            assertNull(UiRedesignTest.findText(detail, SAVED_SSID));
            View manage = tag(detail, "learning-protocol-management:" + protocolId);
            assertNotNull(manage);
            assertTrue(manage.getHeight() >= Ui.dp(activity, 48));
            tap(manage, manage.getWidth() - Ui.dp(activity, 3), manage.getHeight() / 2f);
            assertEquals(LearningBrowserUi.recordRoute(protocolId), opened.get());
            LinearLayout protocolPage = page(activity, browser, opened.get());
            assertNotNull(UiRedesignTest.findText(protocolPage, "撤销协议关联"));
            assertNull(UiRedesignTest.findText(protocolPage, "撤销现场记录"));
            observation.putString("status", "revoked");
            observation.putBoolean("canRevoke", false);
            observation.putBoolean("canRestore", true);
            seed(browser, observation);
            assertNotNull(UiRedesignTest.findText(page(activity, browser, LearningBrowserUi.recordRoute(ID)),
                    "恢复现场记录"));
            protocol.putString("status", "revoked");
            protocol.putBoolean("canRevoke", false);
            protocol.putBoolean("canRestore", true);
            seed(browser, protocol);
            assertNotNull(UiRedesignTest.findText(page(activity, browser, LearningBrowserUi.recordRoute(protocolId)),
                    "恢复协议关联"));
        }
    }

    @Test public void reorderedGroupsKeepReadsButDistinctIdsWithCommasRefresh() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity a = life.get();
            BrowserWallet provider = new BrowserWallet();
            Queue reads = new Queue();
            var browser = new LearningBrowserUi(a, controller(a, provider, reads, new Queue()), route -> {}, () -> {});
            Object group = state(browser, "group", "radio");
            set(group, "loaded", true);
            String route = LearningBrowserUi.groupRoute("radio");
            Bundle smart = new Bundle();
            Bundle first = new Bundle(), second = new Bundle();
            first.putString("id", "observation:a"); second.putString("id", "observation:b, observation:c");
            smart.putParcelableArrayList("learningRows", new ArrayList<>(List.of(first, second)));
            browser.observeSnapshot(smart, route);
            smart.putParcelableArrayList("learningRows", new ArrayList<>(List.of(second, first)));
            browser.observeSnapshot(smart, route);
            assertTrue((boolean) field(group, "loaded"));
            first.putString("id", "observation:a, observation:b"); second.putString("id", "observation:c");
            browser.observeSnapshot(smart, route);
            assertFalse("Two different member lists must invalidate a loaded group", (boolean) field(group, "loaded"));
        }
    }

    @Test public void newSnapshotMemberRefreshesTheVisibleGroupWithoutAPollLoop() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            BrowserWallet provider = new BrowserWallet();
            Queue reads = new Queue();
            ProbeController controller = controller(activity, provider, reads, new Queue());
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, route -> {}, () -> {});
            Object group = state(browser, "group", "radio");
            set(group, "loaded", true);
            set(group, "rows", new ArrayList<>(List.of(new Bundle(provider.current))));
            set(group, "total", 1);
            set(group, "activeCount", 1);
            browser.observeSnapshot(snapshot(provider), LearningBrowserUi.groupRoute("radio"));
            page(activity, browser, LearningBrowserUi.groupRoute("radio"));
            UiInteractions072Test.idle(0);
            assertTrue("The first snapshot only seeds the membership key", reads.jobs.isEmpty());
            provider.extraRows.add(record("observation:new-arrival", "新记录", "active"));
            Bundle next = snapshot(provider);
            browser.observeSnapshot(next, LearningBrowserUi.groupRoute("radio"));
            browser.observeSnapshot(next, LearningBrowserUi.groupRoute("radio"));
            assertEquals("Old rows stay available while the replacement is scheduled", 1,
                    ((List<?>) field(group, "rows")).size());
            UiInteractions072Test.idle(0);
            assertEquals("Repeated identical snapshots coalesce to one read", 1, reads.jobs.size());
            reads.runOne();
            assertEquals(1, provider.groupReads);
            assertTrue((boolean) field(group, "loaded"));
            browser.observeSnapshot(next, LearningBrowserUi.groupRoute("radio"));
            UiInteractions072Test.idle(0);
            assertTrue("A settled group must not keep polling", reads.jobs.isEmpty());
            LinearLayout refreshed = page(activity, browser, LearningBrowserUi.groupRoute("radio"));
            assertNotNull(UiRedesignTest.findText(refreshed, "新记录"));
            assertNotNull(UiRedesignTest.findText(refreshed, "参与匹配 2 · 全部记录 2"));
        }
    }

    @Test public void sameObservationRevisionWithNewProtocolReferenceRefreshesOnlyItsDetail() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            BrowserWallet provider = new BrowserWallet();
            Queue reads = new Queue();
            ProbeController controller = controller(activity, provider, reads, new Queue());
            LearningBrowserUi browser = new LearningBrowserUi(activity, controller, route -> {}, () -> {});
            seed(browser, new Bundle(provider.current));
            Object group = state(browser, "group", "radio");
            set(group, "loaded", true);
            set(group, "rows", new ArrayList<>(List.of(new Bundle(provider.current))));
            long groupRequest = (long) field(group, "request");
            browser.observeSnapshot(snapshot(provider), LearningBrowserUi.recordRoute(ID));
            LinearLayout attached = page(activity, browser, LearningBrowserUi.recordRoute(ID));
            ViewGroup parent = (ViewGroup) attached.getParent();
            long originalRevision = provider.current.getLong("revision");
            provider.current.putString("protocolRefId", "protocol:late-reference");
            provider.current.putLong("protocolRefRevision", 2);
            Bundle reader = new Bundle();
            reader.putString("id", "reader"); reader.putString("kind", "reader");
            reader.putString("recordId", "protocol:late-reference"); reader.putInt("count", 1);
            Bundle event = new Bundle(), eventField = new Bundle();
            event.putString("title", "已保存的协议事件");
            eventField.putString("label", "协议类型"); eventField.putString("value", "ISO/IEC 14443 Type A");
            event.putParcelableArrayList("fields", new ArrayList<>(List.of(eventField)));
            reader.putParcelableArrayList("entries", new ArrayList<>(List.of(event)));
            ArrayList<Bundle> clues = new ArrayList<>(UiState.rows(provider.current, "clues"));
            clues.add(reader); provider.current.putParcelableArrayList("clues", clues);
            Bundle next = snapshot(provider);
            browser.observeSnapshot(next, LearningBrowserUi.recordRoute(ID));
            browser.observeSnapshot(next, LearningBrowserUi.recordRoute(ID));
            assertEquals(1, reads.jobs.size());
            assertTrue("A derived clue does not invalidate the group", (boolean) field(group, "loaded"));
            assertEquals(groupRequest, field(group, "request"));
            LinearLayout pending = Ui.column(activity);
            browser.render(pending, LearningBrowserUi.recordRoute(ID));
            Ui.reconcile(parent, pending);
            assertSame("Keep the attached detail body during its background refresh", attached, parent.getChildAt(0));
            assertNull("Cached details do not jump down for a new full-width spinner", tag(attached, "learning-loading"));
            assertNotNull("A saved reference keeps its entry while its details are pending",
                    UiRedesignTest.findText(tag(attached, "learning-clue-tab:reader"), "…"));
            assertNull("Metadata cannot invent a protocol detail before the owner responds",
                    UiRedesignTest.findText(attached, "ISO/IEC 14443 Type A"));
            reads.runOne();
            assertEquals(1, provider.recordReads);
            assertEquals(0, provider.groupReads);
            assertEquals(originalRevision, provider.current.getLong("revision"));
            LinearLayout ready = Ui.column(activity);
            browser.render(ready, LearningBrowserUi.recordRoute(ID));
            Ui.reconcile(parent, ready);
            UiRedesignTest.capture(activity, "browser-late-protocol-reference");
            assertSame(attached, parent.getChildAt(0));
            assertNotNull(UiRedesignTest.findText(tag(attached, "learning-clue-tab:reader"), "1"));
            assertTrue(reads.jobs.isEmpty());
        }
    }
}
