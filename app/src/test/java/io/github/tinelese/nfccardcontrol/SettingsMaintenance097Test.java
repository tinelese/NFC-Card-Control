package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.Intent;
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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

import org.junit.After;
import org.junit.Before;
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
import org.robolectric.shadows.ShadowChoreographer;

/** The reduced settings flow keeps one diagnostic copy action and the existing reset contract. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class SettingsMaintenance097Test {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable job) { jobs.addLast(job); }
    }

    private ProbeApp app;
    private ProbeController controller, original;
    private Field controllerField;
    private final Queue wallet = new Queue(), copies = new Queue();

    @Before public void setup() throws Exception {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        app = (ProbeApp) RuntimeEnvironment.getApplication();
        original = app.controller();
        controller = new ProbeController(app, wallet, new Queue(), new Queue(), new Queue(),
                new Queue(), new Queue(), new Queue(), copies, new Queue(), new Queue(), new Queue());
        controller.snapshot = UiRedesignTest.demo();
        controller.connected = true;
        controllerField = ProbeApp.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        controllerField.set(app, controller);
        app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", "light")
                .putBoolean("material", true).commit();
        HyperMaterial.testBackend(new HyperMaterial.Backend() {
            @Override public void enable(View view, int radius, boolean dark) {}
            @Override public void clear(View view) {}
        });
        HyperMaterial.testSystemReader(new Queue(), context -> new HyperMaterial.SystemState(true, 0));
    }

    @After public void cleanup() throws Exception {
        HyperMaterial.testBackend(null);
        controllerField.set(app, original);
    }

    @Test public void revisitingLearningRecordPreservesBackOrderAfterRecreation() throws Exception {
        String a = LearningBrowserUi.recordRoute("observation:a"), b = LearningBrowserUi.recordRoute("protocol:b");
        Bundle saved = new Bundle();
        try (var life = activity()) {
            MainActivity screen = life.get();
            screen.navigate("learning", false);
            var detail = MainActivity.class.getDeclaredMethod("detail", String.class);
            detail.setAccessible(true);
            for (String route : List.of(a, b, a)) detail.invoke(screen, route);
            life.saveInstanceState(saved);
        }
        try (var life = Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible()) {
            var goBack = MainActivity.class.getDeclaredMethod("goBack"); goBack.setAccessible(true);
            for (String route : List.of(b, a, "learning")) {
                goBack.invoke(life.get());
                assertEquals(route, field(life.get(), "page"));
            }
        }
    }

    @Test public void refreshedEditableSearchKeepsItsOwnNativeTextActions() {
        try (var life = activity()) {
            MainActivity screen = life.get();
            var attached = new android.widget.EditText(screen);
            var draft = new android.widget.EditText(screen);
            int[] forwarded = {0};
            draft.setOnLongClickListener(view -> { forwarded[0]++; return true; });
            attached.setText("ABC"); draft.setText("ABC");
            attached.setSingleLine(); draft.setSingleLine();
            screen.setContentView(attached);
            Ui.update(attached, draft);
            attached.requestFocus();
            attached.performLongClick();
            assertEquals("long press must stay with the attached editable", 0, forwarded[0]);
            attached.selectAll();
            assertEquals(0, attached.getSelectionStart());
            assertEquals(3, attached.getSelectionEnd());
        }
    }

    @Test public void editorOnlyReceivesFeedbackAndExpiryWhileOtherPagesStillReceiveData() {
        List<String> events = new ArrayList<>();
        Runnable editor = () -> events.add("editor");
        Runnable page = () -> events.add("page");
        controller.observeFeedback(editor, true);
        for (int i = 0; i < 12; i++) {
            controller.changed();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        assertTrue(events.toString(), events.isEmpty());
        controller.subscribe(page);
        controller.changed();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(List.of("page"), events);
        events.clear();
        controller.changed();
        controller.tasks.notice("编辑已完成");
        controller.changed();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(List.of("page", "editor"), events);
        controller.unsubscribe(page);
        events.clear();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(4250));
        assertEquals(List.of("editor"), events);
        assertFalse(controller.tasks.visible());
        controller.observeFeedback(editor, false);
    }

    @Test public void chooserKeepsCardContentWhenOnlyRefreshProgressOrHiddenCardChanges() throws Exception {
        Bundle visible = new Bundle();
        visible.putString("aid", "A000010203"); visible.putString("name", "普通卡");
        visible.putBoolean("independent", true); visible.putBoolean("canSwipe", true);
        Bundle managed = new Bundle();
        managed.putString("aid", "A000040506"); managed.putString("name", "钱包卡片");
        controller.snapshot = new Bundle();
        controller.snapshot.putParcelableArrayList("cards", new ArrayList<>(List.of(visible, managed)));
        try (var life = Robolectric.buildActivity(CardActivity.class).create().start().resume().visible()) {
            CardActivity a = life.get();
            String key = (String) field(a, "renderedSignature");
            long task = controller.tasks.begin("refresh", "正在刷新");
            frames(1);
            assertSame(key, field(a, "renderedSignature"));
            managed.putString("name", "钱包卡片改名");
            controller.connected = !controller.connected;
            controller.changed(); frames(1);
            assertSame(key, field(a, "renderedSignature"));
            controller.tasks.finish("refresh", task, "刷新完成");
            visible.putString("name", "刷卡用");
            controller.changed(); frames(1);
            assertNotEquals(key, field(a, "renderedSignature"));
            assertNotNull(UiRedesignTest.findText(a.findViewById(android.R.id.content), "刷卡用"));
            controller.snapshot.putString("defaultAid", managed.getString("aid"));
            controller.changed(); frames(1);
            assertNotNull(UiRedesignTest.findText(a.findViewById(android.R.id.content), "钱包卡片改名"));
        }
    }

    @Test public void diagnosticsRetainStatusAndTimelineWithOnlyTheRequestedOperations() throws Exception {
        try (var life = activity()) {
            MainActivity activity = life.get();
            activity.navigate("settings", false);
            View settings = body(activity);
            assertNotNull(UiRedesignTest.findText(settings, "关于"));
            assertNull(UiRedesignTest.findText(settings, "NFC 卡片控制 · " + BuildConfig.VERSION_NAME));
            click(settings, "诊断与维护");
            frames(20);
            assertEquals("diagnostics", field(activity, "page"));
            View maintenance = body(activity);
            assertEquals("Status, last request and the two diagnostic operations remain", 4, clickables(maintenance));
            for (String label : List.of("查看连接与刷卡过程", "卡片服务已连接", "系统框架", "NFC 服务",
                    "小米智能卡", "智能卡后台", "最近一次切卡", "公司", "服务已接受 · 读卡器结果未知",
                    "模块 " + BuildConfig.VERSION_NAME + " · API 102"))
                assertNotNull(label, UiRedesignTest.findText(maintenance, label));
            assertEquals(4, texts(maintenance, "已加载"));
            assertNotNull(UiRedesignTest.findText(maintenance, "查看完整诊断"));
            assertNotNull(UiRedesignTest.findText(maintenance, "清空学习数据"));
            assertNoRemovedControls(maintenance);
            assertEquals(0, copies.jobs.size());
            assertEquals(0, wallet.jobs.size());
            UiRedesignTest.capture(activity, "097-maintenance-light");
            click(maintenance, "卡片服务已连接");
            frames(20);
            assertEquals("raw", field(activity, "page"));
            assertFalse("Status opens details without silently refreshing", controller.tasks.active("refresh"));
        }
    }

    private String observedKey(MainActivity activity) throws Exception {
        ((Runnable) field(activity, "observer")).run();
        return (String) field(activity, "renderedPageKey");
    }

    @Test public void settingsKeepsControlsOnCardChangeAndReflectsRealSwitchChanges() throws Exception {
        try (var life = activity()) {
            MainActivity a = life.get();
            a.navigate("settings", false);
            String before = observedKey(a);
            controller.cards().get(0).putString("name", "卡片已改名");
            assertEquals(before, observedKey(a));
            controller.snapshot.putBoolean("simpleSwipeKnown", false);
            assertNotEquals(before, observedKey(a));
            assertNotNull(UiRedesignTest.findText(body(a), "连接后读取小米开关"));
        }
    }

    @Test public void acceptedPowerToggleAndIndependentFeedbackKeepVisibleCardControls() throws Exception {
        try (var life = activity()) {
            MainActivity a = life.get();
            a.navigate("settings", false);
            String initial = observedKey(a);
            controller.pendingPowerEntry = app.getSharedPreferences("controller_ui", 0).getBoolean("powerEntry", true);
            assertEquals(initial, observedKey(a));
            a.navigate("cards", false);
            String cards = observedKey(a);
            long task = controller.tasks.begin("copy", "正在复制");
            assertEquals(cards, observedKey(a));
            controller.tasks.finish("copy", task, "已复制");
            assertEquals(cards, observedKey(a));
            assertEquals(View.VISIBLE, ((View) field(a, "feedback")).getVisibility());
        }
    }

    @Test public void diagnosticsIgnoresTraceChurnButUpdatesConnectionAgeAndTargets() throws Exception {
        try (var life = activity()) {
            MainActivity a = life.get();
            a.navigate("diagnostics", false);
            String before = observedKey(a);
            controller.snapshot.putString("chipRaw", "fresh frame");
            assertEquals(before, observedKey(a));
            controller.snapshotAt = SystemClock.elapsedRealtime();
            assertNotEquals(before, observedKey(a));
            assertNotNull(UiRedesignTest.findText(body(a), "刚刚更新"));
            controller.snapshot.getBundle("injectionUi").putString("system", "等待系统应答");
            observedKey(a);
            assertNotNull(UiRedesignTest.findText(body(a), "等待系统应答"));
        }
    }

    @Test public void timelineRebuildsForVisibleHistoryClocksNamesAndDecisionText() throws Exception {
        try (var life = activity()) {
            MainActivity a = life.get();
            Bundle control = controller.snapshot.getBundle("control");
            ArrayList<Bundle> history = new ArrayList<>();
            for (int i = 0; i < 9; i++) {
                Bundle row = new Bundle();
                row.putString("source", "record " + i);
                row.putString("aid", "A000000002");
                history.add(row);
            }
            control.putParcelableArrayList("history", history);
            a.navigate("timeline", false);
            String before = observedKey(a);
            history.get(0).putString("source", "outside shown window");
            assertEquals(before, observedKey(a));
            history.get(1).putString("source", "visible update");
            String updated = observedKey(a);
            assertNotEquals(before, updated);
            controller.cards().get(1).putString("name", "另一张卡");
            assertNotEquals(updated, observedKey(a));
            assertNotNull(UiRedesignTest.findText(body(a), "另一张卡"));
            Bundle last = control.getBundle("last");
            updated = observedKey(a);
            last.putLong("hciAt", 835);
            assertNotEquals(updated, observedKey(a));
            last.putString("decisionSource", "新的依据");
            observedKey(a);
            assertNotNull(UiRedesignTest.findText(body(a), "新的依据"));
        }
    }

    @Test public void preparedDiagnosticExportWaitsForTheOwningWindowToResume() throws Exception {
        Queue files = new Queue();
        var export = new DiagnosticExport(app, controller.tasks, new android.os.Handler(Looper.getMainLooper()), files);
        Field slot = ProbeController.class.getDeclaredField("diagnosticExport");
        slot.setAccessible(true);
        slot.set(controller, export);
        try (var owner = activity(); var other = activity()) {
            MainActivity a = owner.get();
            a.navigate("raw", false);
            click(body(a), "导出诊断文本");
            owner.pause().stop();
            assertEquals(1, files.jobs.size());
            files.jobs.remove().run(); frames(3);
            assertNull("A stopped Activity must not open another app",
                    Shadows.shadowOf(a).getNextStartedActivityForResult());
            other.pause().resume(); frames(2);
            assertNull(Shadows.shadowOf(other.get()).getNextStartedActivityForResult());
            owner.restart().start().resume(); frames(2);
            var picker = Shadows.shadowOf(a).getNextStartedActivityForResult();
            assertNotNull(picker);
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.intent.getAction());
            owner.pause().resume(); frames(2);
            assertNull(Shadows.shadowOf(a).getNextStartedActivityForResult());
            a.onActivityResult(picker.requestCode, android.app.Activity.RESULT_CANCELED, null);
            assertFalse(controller.tasks.active("diagnosticExport"));
        }
    }

    @Test public void processRestoresVerifiedPreparedExportBeforeOrAfterResume() throws Exception {
        for (boolean resumeFirst : new boolean[]{false, true}) {
            Queue files = new Queue();
            var handler = new android.os.Handler(Looper.getMainLooper());
            var stage = new DiagnosticExport(app, new UiTasks(handler, () -> {}), handler, files);
            Bundle saved = new Bundle();
            try (var original = Robolectric.buildActivity(android.app.Activity.class).setup()) {
                stage.start(original.get(), "ready document");
                files.jobs.remove().run(); frames(3);
                assertNotNull(Shadows.shadowOf(original.get()).getNextStartedActivityForResult());
                stage.save(original.get(), saved);
                // Same completed private file and digest, checkpointed before opening the picker.
                String token = saved.getString("diagnosticExportToken");
                assertNotNull(token);
                saved.remove("diagnosticExportToken");
                saved.putString("diagnosticExportPreparing", token);
                stage.detach(original.get());
            }
            Field slot = ProbeController.class.getDeclaredField("diagnosticExport");
            slot.setAccessible(true);
            slot.set(controller, new DiagnosticExport(app, controller.tasks, handler, files));
            try (var owner = Robolectric.buildActivity(MainActivity.class).create(saved)) {
                MainActivity a = owner.get();
                if (resumeFirst) owner.start().resume().visible();
                assertNull(Shadows.shadowOf(a).getNextStartedActivityForResult());
                assertEquals("Recheck the staged bytes before launching", 1, files.jobs.size());
                files.jobs.remove().run(); frames(3);
                if (!resumeFirst) {
                    assertNull(Shadows.shadowOf(a).getNextStartedActivityForResult());
                    owner.start().resume().visible();
                }
                var picker = Shadows.shadowOf(a).getNextStartedActivityForResult();
                assertNotNull(picker);
                a.onActivityResult(picker.requestCode, android.app.Activity.RESULT_CANCELED, null);
                while (!files.jobs.isEmpty()) files.jobs.remove().run();
                assertFalse(controller.tasks.active("diagnosticExport"));
            }
        }
    }

    @Test public void firstCollectorHandshakeUpdatesAnEmptyLearningBanner() throws Exception {
        Bundle smart = new Bundle();
        controller.snapshot.putBundle("smart", smart);
        try (var life = activity()) {
            MainActivity a = life.get();
            a.navigate("learning", false);
            assertNotNull(UiRedesignTest.findText(body(a), "等待连接"));
            smart.putBoolean("collectorConnected", true);
            observedKey(a);
            assertNotNull(UiRedesignTest.findText(body(a), "正在积累经验"));
        }
    }

    @Test public void collapsedLearningLocationBadgeFollowsTheSwitchInDefaultCardMode() throws Exception {
        Bundle smart = controller.snapshot.getBundle("smart");
        smart.putString("quickCardMode", "DEFAULT");
        smart.putBoolean("locationEnabled", false);
        try (var life = activity()) {
            MainActivity a = life.get(); a.navigate("learning", false);
            assertNull(UiRedesignTest.findText(body(a), "定位 · 已开启"));
            smart.putBoolean("locationEnabled", true);
            observedKey(a);
            assertNotNull(UiRedesignTest.findText(body(a), "定位 · 已开启"));
            smart.putBoolean("locationEnabled", false);
            observedKey(a);
            assertNull(UiRedesignTest.findText(body(a), "定位 · 已开启"));
        }
    }

    @Test public void sameRevisionLearningRowsKeepNameAndRecordIdBoundaries() throws Exception {
        Bundle smart = controller.snapshot.getBundle("smart");
        Bundle row = new Bundle();
        row.putString("name", "北门"); row.putString("id", "observation:Aobservation:B");
        smart.putParcelableArrayList("learningRows", new ArrayList<>(List.of(row)));
        try (var life = activity()) {
            MainActivity a = life.get(); a.navigate("learning", false);
            assertNotNull(body(a).findViewWithTag("learning-row:observation:Aobservation:B"));
            row.putString("name", "北门observation:A"); row.putString("id", "observation:B");
            observedKey(a);
            assertNotNull(body(a).findViewWithTag("learning-row:observation:B"));
            assertNotNull(UiRedesignTest.findText(body(a), "北门observation:A"));
        }
    }

    private static String displayedReport(MainActivity activity) throws Exception {
        TextView report = body(activity).findViewWithTag("diagnostic-report");
        return report.getText().toString();
    }

    @Test public void rotatingRetainsTheReportUntilExplicitRefresh() throws Exception {
        controller.snapshot.putString("chipRaw", "report-at-open");
        try (var life = activity()) {
            life.get().navigate("raw", false);
            String frozen = displayedReport(life.get());
            assertTrue(frozen.contains("report-at-open"));
            controller.snapshot.putString("chipRaw", "report-after-open");
            try (var next = UiResponsiveness081Test.recreateWithPausedFrames(life)) {
                assertEquals(frozen, displayedReport(next.get()));
                click(body(next.get()), "刷新诊断文本");
                assertTrue(displayedReport(next.get()).contains("report-after-open"));
            }
        }
    }

    @Test public void clearingInAnotherWindowUpdatesTheFrozenReport() throws Exception {
        clearFromOtherWindow(true);
    }

    @Test public void failedClearInAnotherWindowPreservesTheFrozenReport() throws Exception {
        clearFromOtherWindow(false);
    }

    private void clearFromOtherWindow(boolean succeeds) throws Exception {
        controller.snapshot.putString("chipRaw", "old-window-report");
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
                io.github.tinelese.nfccardcontrol.core.Contract.AUTHORITY, new UiLifecycle091Test.Wallet() {
                    @Override public Bundle call(String method, String op, Bundle input) {
                        assertEquals("clearDiagnostics", op);
                        Bundle reply = UiRedesignTest.demo();
                        reply.putInt("protocol", io.github.tinelese.nfccardcontrol.core.Contract.PROTOCOL);
                        reply.putString("code", succeeds ? "OK" : "ERROR");
                        reply.putString("chipRaw", "cleared-window-report");
                        return reply;
                    }
                });
        try (var reader = activity(); var writer = activity()) {
            reader.get().navigate("raw", false);
            writer.get().navigate("raw", false);
            String old = displayedReport(reader.get());
            assertTrue(old.contains("old-window-report"));
            click(body(writer.get()), "清空诊断文本");
            assertEquals(1, wallet.jobs.size());
            Thread rpc = new Thread(wallet.jobs.remove());
            rpc.start(); rpc.join(5000);
            assertFalse(rpc.isAlive());
            frames(6);
            assertFalse(controller.tasks.active("clearDiagnostics"));
            if (succeeds) {
                assertTrue(displayedReport(writer.get()).contains("cleared-window-report"));
                assertTrue(displayedReport(reader.get()).contains("cleared-window-report"));
            } else assertEquals(old, displayedReport(reader.get()));
        }
    }

    @Test public void completeReportOwnsTheOnlyCopyAndCopiesTheDisplayedSnapshotUnchanged() throws Exception {
        controller.snapshot.putString("chipRaw", "original-frame-A0B1C2D3");
        try (var life = activity()) {
            MainActivity activity = life.get();
            for (String route : List.of("settings", "diagnostics", "timeline", "about", "licenses")) {
                activity.navigate(route, false);
                assertEquals(route, 0, texts(body(activity), "复制诊断结果"));
            }
            activity.navigate("diagnostics", false);
            click(body(activity), "查看完整诊断");
            frames(20);
            assertEquals("raw", field(activity, "page"));
            View reportPage = body(activity);
            assertEquals(1, texts(reportPage, "复制诊断结果"));
            String expected = controller.report();
            TextView report = (TextView) UiRedesignTest.findText(reportPage, expected);
            assertNotNull(report);
            assertTrue(report.isTextSelectable());
            assertTrue(report.getText().toString().contains("original-frame-A0B1C2D3"));
            click(reportPage, "复制诊断结果");
            assertTrue(controller.tasks.active("copy"));
            assertEquals(1, copies.jobs.size());
            controller.snapshot.putString("chipRaw", "later-frame");
            copies.jobs.removeFirst().run();
            frames(2);
            ClipboardManager clipboard = app.getSystemService(ClipboardManager.class);
            assertNotNull(clipboard.getPrimaryClip());
            assertEquals(expected, clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            assertFalse(controller.tasks.active("copy"));
            assertEquals("诊断结果已复制", controller.tasks.text);
        }
    }

    @Test public void clearRowEdgesKeepCancellationAndOneAsynchronousConfirmation() throws Exception {
        try (var life = activity()) {
            MainActivity activity = life.get();
            activity.navigate("diagnostics", false);
            frames(4);
            View clear = UiRedesignTest.findDescription(body(activity), "清空学习数据");
            tapEdge(activity, clear, false);
            AlertDialog dialog = (AlertDialog) field(activity, "activeDialog");
            assertTrue(dialog.isShowing());
            assertEquals("清空本模块学习数据？", Shadows.shadowOf(dialog).getTitle().toString());
            assertEquals("无线指纹与使用顺序将被删除，无法恢复。小米原有卡片和位置保持不变。",
                    ((TextView) dialog.findViewById(android.R.id.message)).getText().toString());
            assertTrue(wallet.jobs.isEmpty());
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            assertTrue(wallet.jobs.isEmpty());
            assertFalse(controller.tasks.active("clearLearning"));
            tapEdge(activity, clear, true);
            dialog = (AlertDialog) field(activity, "activeDialog");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            frames(2);
            UiTasks.Task running = controller.tasks.running.get("clearLearning");
            assertNotNull("The async controller posts task state on its worker lane", running);
            long commandStarted = running.started();
            assertTrue(controller.tasks.active("clearLearning"));
            assertEquals(1, wallet.jobs.size());
            assertEquals("正在清空学习数据", controller.tasks.text);
            assertEquals("Brief commands retain the existing progress grace period",
                    View.GONE, ((View) field(activity, "feedback")).getVisibility());
            // Check both sides of the 160 ms boundary while the command stays queued.
            long beforeReveal = commandStarted + 159 - SystemClock.elapsedRealtime();
            assertTrue("The initial frames remain inside the grace period", beforeReveal > 0);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(beforeReveal));
            assertEquals(159L, SystemClock.elapsedRealtime() - commandStarted);
            assertTrue(controller.tasks.active("clearLearning"));
            assertEquals(1, wallet.jobs.size());
            assertEquals(View.GONE, ((View) field(activity, "feedback")).getVisibility());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1));
            assertEquals(160L, SystemClock.elapsedRealtime() - commandStarted);
            assertTrue(controller.tasks.active("clearLearning"));
            assertEquals(1, wallet.jobs.size());
            assertEquals(View.VISIBLE, ((View) field(activity, "feedback")).getVisibility());
            assertEquals("diagnostics", field(activity, "page"));
        }
    }

    @Test public void completeDiagnosticRowEdgesAndDockBackFollowTheTwoPageHierarchy() throws Exception {
        try (var life = activity()) {
            MainActivity activity = life.get();
            activity.navigate("settings", false);
            click(body(activity), "诊断与维护");
            frames(20);
            click(body(activity), "公司");
            frames(20);
            assertEquals("timeline", field(activity, "page"));
            for (String text : List.of("切卡时间线", "本次执行", "请求已接收", "开始执行", "原生激活事件",
                    "服务返回", "观察到协议交换", "原生停用事件", "芯片回读", "本次未读取", "选择依据"))
                assertNotNull(text, UiRedesignTest.findText(body(activity), text));
            assertEquals(0, texts(body(activity), "复制诊断结果"));
            tapEdge(activity, (View) field(activity, "dockBack"), true);
            frames(20);
            assertEquals("diagnostics", field(activity, "page"));
            for (boolean right : new boolean[] {false, true}) {
                View open = UiRedesignTest.findDescription(body(activity), "查看完整诊断");
                tapEdge(activity, open, right);
                frames(20);
                assertEquals("raw", field(activity, "page"));
                tapEdge(activity, (View) field(activity, "dockBack"), right);
                frames(20);
                assertEquals("diagnostics", field(activity, "page"));
            }
            tapEdge(activity, (View) field(activity, "dockBack"), true);
            frames(20);
            assertEquals("settings", field(activity, "page"));
            click(body(activity), "关于");
            frames(20);
            assertEquals("about", field(activity, "page"));
            assertTrue(((LinearLayout) field(activity, "tabs")).getChildAt(2).isSelected());
            tapEdge(activity, (View) field(activity, "dockBack"), false);
            frames(20);
            assertEquals("settings", field(activity, "page"));
            assertEquals(1, ((ViewGroup) field(activity, "host")).getChildCount());
        }
    }

    @Test public void aboutUsesActualBuildAndTheRequestedIdentityInBothThemes() throws Exception {
        for (String theme : List.of("light", "dark")) {
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).commit();
            try (var life = activity()) {
                MainActivity activity = life.get();
                activity.navigate("about", false);
                View about = body(activity);
                for (String text : List.of("NFC 卡片控制", "版本 " + BuildConfig.VERSION_NAME,
                        "作者", "tinelese", "GitHub", AboutUi.AUTHOR_URL, "版本说明", "开源许可"))
                    assertNotNull(text, UiRedesignTest.findText(about, text));
                for (String removed : List.of("NFC 场景学习与卡片管理工具", "项目信息", "数据保存", "系统信息", "设备"))
                    assertNull(removed, UiRedesignTest.findText(about, removed));
                assertEquals("The profile, local release notes and licenses are actions", 3, clickables(about));
                UiRedesignTest.capture(activity, "097-about-" + theme);
                assertTextFits(about);
                activity.navigate("diagnostics", false);
                UiRedesignTest.capture(activity, "097-maintenance-" + theme);
                assertTextFits(body(activity));
                activity.navigate("licenses", false);
                click(body(activity), "libxposed Service");
                frames(20);
                UiRedesignTest.capture(activity, "097-licenses-" + theme);
                assertNotNull(body(activity).findViewWithTag("license-original:service"));
            }
        }
    }

    @Test public void obsoleteSavedPagesAndBackEntriesCannotReopenRemovedMaintenanceScreens() throws Exception {
        for (String retired : List.of("advanced")) {
            Bundle saved = new Bundle();
            saved.putString("page", retired);
            saved.putStringArrayList("back", new ArrayList<>(List.of("settings", "diagnostics", retired)));
            try (var life = Robolectric.buildActivity(MainActivity.class).create(saved)) {
                MainActivity activity = life.get();
                assertEquals("settings", field(activity, "page"));
                assertTrue(((ArrayDeque<?>) field(activity, "back")).isEmpty());
                assertNotNull(UiRedesignTest.findText(body(activity), "关于"));
            }
        }
        Bundle saved = new Bundle();
        saved.putString("page", "raw");
        saved.putStringArrayList("back", new ArrayList<>(List.of("settings", "diagnostics", "advanced")));
        try (var life = Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible()) {
            MainActivity activity = life.get();
            frames(20);
            assertEquals(List.of("settings", "diagnostics"),
                    new ArrayList<>((ArrayDeque<?>) field(activity, "back")));
            tapEdge(activity, (View) field(activity, "dockBack"), true);
            frames(20);
            assertEquals("diagnostics", field(activity, "page"));
            assertNoRemovedControls(body(activity));
        }
    }

    @Test public void authorProfileUsesTheExactPersonalUrlInTheSystemBrowser() throws Exception {
        try (var life = activity()) {
            MainActivity activity = life.get();
            activity.navigate("about", false);
            assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
            click(body(activity), "GitHub");
            Intent opened = Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull(opened);
            assertEquals(Intent.ACTION_VIEW, opened.getAction());
            assertEquals("https://github.com/tinelese", opened.getDataString());
            assertEquals("about", field(activity, "page"));
        }
    }

    @Test public void modernModuleDescriptionIsAnApplicationResource() throws Exception {
        var info = app.getPackageManager().getApplicationInfo(app.getPackageName(), 0);
        assertNotEquals(0, info.descriptionRes);
        assertEquals("根据刷卡场景，自动切换小米钱包中的 NFC 卡片。", info.loadDescription(app.getPackageManager()).toString());
    }

    @Test public void licensesExpandTheVerifiedLocalOriginalWithoutLeavingThePage() throws Exception {
        byte[] bytes;
        try (var input = app.getAssets().open("licenses/libxposed-102.0.0-LICENSE.txt")) {
            bytes = input.readAllBytes();
        }
        StringBuilder hash = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes))
            hash.append(String.format("%02x", value & 0xff));
        assertEquals("c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4", hash.toString());
        String original = new String(bytes, StandardCharsets.UTF_8);
        try (var life = activity()) {
            MainActivity activity = life.get();
            activity.navigate("about", false);
            click(body(activity), "开源许可");
            frames(20);
            assertEquals("licenses", field(activity, "page"));
            View page = body(activity);
            assertNotNull(UiRedesignTest.findText(page, "libxposed Service"));
            assertNotNull(UiRedesignTest.findText(page, "libxposed Interface"));
            assertEquals(2, texts(page, "102.0.0 · Apache License 2.0"));
            assertNull(UiRedesignTest.findText(page, "libxposed API"));
            assertNull(UiRedesignTest.findText(page, "Gradle"));
            assertNull(page.findViewWithTag("license-original:service"));
            assertNotNull(UiRedesignTest.findText(page, BuildConfig.VERSION_NAME + " · Apache License 2.0 with Commons Clause"));
            assertNull(page.findViewWithTag("license-original:project"));
            click(page, "NFC 卡片控制"); frames(20);
            assertEquals(original, ((TextView)page.findViewWithTag("license-original:project")).getText().toString());
            String clause = ((TextView)page.findViewWithTag("license-notice:project")).getText().toString();
            assertTrue(clause.contains("Licensor: tinelese") && clause.contains("License: Apache License 2.0")
                    && clause.contains("right to Sell the Software"));
            for (String id : List.of("service", "interface")) {
                click(page, id.equals("service") ? "libxposed Service" : "libxposed Interface");
                frames(20);
                assertEquals("licenses", field(activity, "page"));
                assertTrue(((ExpansionLayout) page.findViewWithTag("license-body:" + id)).expanded);
                TextView displayed = page.findViewWithTag("license-original:" + id);
                assertEquals(original, displayed.getText().toString());
                assertTrue(displayed.isTextSelectable());
                TextView notice = page.findViewWithTag("license-notice:" + id);
                assertTrue(notice.getText().toString().contains("io.github.libxposed:" + id + ":102.0.0"));
                ScrollView legal = page.findViewWithTag("license-scroll:" + id);
                legal.scrollTo(0, legal.getChildAt(0).getHeight());
                assertTrue("The complete original can be scrolled to its end", legal.getScrollY() > 0);
            }
            assertNull("Reading bundled notices opens no browser", Shadows.shadowOf(activity).getNextStartedActivity());
            Bundle saved = new Bundle();
            activity.onSaveInstanceState(saved);
            assertTrue(saved.getStringArrayList("licenseExpanded").containsAll(List.of("project", "service", "interface")));
            tapEdge(activity, (View) field(activity, "dockBack"), true);
            frames(20);
            assertEquals("about", field(activity, "page"));
            click(body(activity), "开源许可");
            frames(20);
            assertTrue(((ExpansionLayout) body(activity).findViewWithTag("license-body:service")).expanded);
            assertTrue(((ExpansionLayout) body(activity).findViewWithTag("license-body:project")).expanded);
            click(body(activity), "libxposed Service");
            frames(20);
            assertFalse(((ExpansionLayout) body(activity).findViewWithTag("license-body:service")).expanded);
            assertEquals("licenses", field(activity, "page"));
            UiRedesignTest.capture(activity, "097-licenses-light");
        }
    }

    @Test public void learningPagesIgnoreCardChurnAndKeepVisibleUpdates() throws Exception {
        Bundle smart = controller.snapshot.getBundle("smart");
        try (var life = activity()) {
            MainActivity a = life.get();
            int noise = 0, visible = 0;
            for (String page : List.of("learning", "learning_detail", LearningBrowserUi.groupRoute("radio"))) {
                a.navigate(page, false);
                String previous = observedKey(a);
                for (int i = 0; i < 12; i++) {
                    controller.cards().get(0).putString("name", page + i);
                    controller.snapshot.putString("chipRaw", page + i);
                    String next = observedKey(a);
                    if (!next.equals(previous)) noise++;
                    previous = next;
                }
                if (!LearningBrowserUi.handles(page)) {
                    for (int i = 0; i < 4; i++) {
                        smart.putInt("wifiSignals", 100 + i);
                        String next = observedKey(a);
                        if (!next.equals(previous)) visible++;
                        previous = next;
                        assertNotNull(UiRedesignTest.findText(body(a), "Wi-Fi · " + (100 + i)));
                    }
                }
            }
            System.out.printf("DAILY learning unrelated=%d visible=%d%n", noise, visible);
            assertEquals(8, visible);
            assertEquals(0, noise);
        }
    }

    @Test public void metadataOnlyUpdateOpensLatestRecordWithoutReplacingItsRow() throws Exception {
        Bundle smart = controller.snapshot.getBundle("smart");
        String id = "observation:door";
        Bundle row = new Bundle();
        row.putString("id", id); row.putString("name", "门口"); row.putLong("revision", 1);
        smart.putParcelableArrayList("learningRows", new ArrayList<>(List.of(row)));
        try (var life = activity()) {
            MainActivity a = life.get(); a.navigate("learning", false);
            String before = observedKey(a);
            View original = body(a).findViewWithTag("learning-row:" + id);
            Bundle next = new Bundle(row); next.putLong("revision", 2);
            next.putString("protocolRefId", "protocol:latest");
            smart.putParcelableArrayList("learningRows", new ArrayList<>(List.of(next)));
            String after = observedKey(a);
            assertTrue(original.performClick());
            var browser = field(a, "learningBrowser");
            var records = (java.util.Map<?, ?>) field(browser, "records");
            assertEquals("protocol:latest", ((Bundle) records.get(id)).getString("protocolRefId"));
            assertEquals(before, after);
        }
    }

    @Test public void resultExpiryUsesRemainingVisibleTimeAndPreservesPendingTasks() throws Exception {
        UiTasks tasks = controller.tasks;
        var main = (android.os.Handler) field(tasks, "main");
        Runnable expire = (Runnable) field(tasks, "expire");
        Runnable one = () -> {}, two = () -> {};
        int background = 0;
        for (int i = 0; i < 100; i++) {
            tasks.notice("结果 " + i);
            if (main.hasCallbacks(expire)) background++;
        }
        controller.subscribe(one); controller.subscribe(two);
        assertTrue(main.hasCallbacks(expire));
        controller.unsubscribe(one); assertTrue(main.hasCallbacks(expire));
        controller.unsubscribe(two);
        long until = tasks.visibleUntil;
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2700));
        controller.subscribe(two); assertEquals(until, tasks.visibleUntil); assertTrue(main.hasCallbacks(expire));
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(until - SystemClock.elapsedRealtime() + 1));
        assertFalse(tasks.visible()); assertFalse(main.hasCallbacks(expire));
        controller.unsubscribe(two);
        long id = tasks.begin("export", "正在导出");
        tasks.notice("另一个任务已完成"); assertTrue(main.hasCallbacks(expire));
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(4250));
        assertTrue(tasks.pending); assertEquals("正在导出", tasks.text);
        tasks.finish("export", id, "已完成");
        System.out.printf("DAILY feedback background_scheduled=%d of=100%n", background);
        assertEquals(0, background); assertFalse(main.hasCallbacks(expire));
    }

    private ActivityController<MainActivity> activity() {
        var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible();
        frames(6);
        return life;
    }

    private static Object field(Object owner, String name) throws Exception {
        return UiInteractions072Test.field(owner, name);
    }

    private static View body(MainActivity activity) throws Exception {
        return ((ScrollView) field(activity, "scroll")).getChildAt(0);
    }

    private static void frames(int count) {
        for (int i = 0; i < count; i++)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
    }

    private static void click(View root, String label) {
        View view = UiRedesignTest.findText(root, label);
        while (view != null && !view.isClickable())
            view = view.getParent() instanceof View parent ? parent : null;
        assertNotNull("Visible action: " + label, view);
        assertTrue(view.performClick());
    }

    private static void assertNoRemovedControls(View root) {
        for (String label : List.of("复制诊断结果", "刷新卡片与连接", "更新后热重载", "高级维护",
                "申请作用域", "检查 Root 权限", "打开小米刷卡页", "核验当前卡",
                "仅重启智能卡进程", "连接", "验证", "重启与重置"))
            assertNull("Removed control: " + label, UiRedesignTest.findText(root, label));
    }

    private static int clickables(View view) {
        int count = view.isClickable() ? 1 : 0;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) count += clickables(group.getChildAt(i));
        return count;
    }

    private static int texts(View view, String value) {
        int count = view instanceof TextView text && value.contentEquals(text.getText()) ? 1 : 0;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) count += texts(group.getChildAt(i), value);
        return count;
    }

    private static void assertTextFits(View view) {
        if (view.getVisibility() == View.GONE) return;
        if (view instanceof TextView text && text.getText().length() > 0) {
            int width = text.getWidth() - text.getCompoundPaddingLeft() - text.getCompoundPaddingRight();
            assertTrue("Measured text space: " + text.getText(), width > 0);
            assertNotNull(text.getLayout());
            for (int line = 0; line < text.getLineCount(); line++)
                assertTrue("Text remains inside its row: " + text.getText(),
                        text.getLayout().getLineMax(line) <= width + 2);
            assertTrue("All text lines remain visible: " + text.getText(),
                    text.getLayout().getHeight() <= text.getHeight()
                            - text.getCompoundPaddingTop() - text.getCompoundPaddingBottom() + 2);
        }
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) assertTextFits(group.getChildAt(i));
    }

    private static void tapEdge(MainActivity activity, View target, boolean right) {
        assertNotNull(target);
        assertTrue("The complete row is the click target", target.isClickable());
        assertTrue(target.getWidth() > 0 && target.getHeight() > 0);
        target.requestRectangleOnScreen(new Rect(0, 0, target.getWidth(), target.getHeight()), true);
        frames(4);
        View decor = activity.getWindow().getDecorView();
        float inset = Ui.dp(activity, 3);
        float[] point = {right ? target.getWidth() - inset : inset, target.getHeight() / 2f};
        Matrix targetToGlobal = new Matrix();
        target.transformMatrixToGlobal(targetToGlobal);
        targetToGlobal.mapPoints(point);
        Matrix decorToGlobal = new Matrix(), globalToDecor = new Matrix();
        decor.transformMatrixToGlobal(decorToGlobal);
        assertTrue(decorToGlobal.invert(globalToDecor));
        globalToDecor.mapPoints(point);
        assertTrue(point[0] >= 0 && point[0] < decor.getWidth());
        assertTrue(point[1] >= 0 && point[1] < decor.getHeight());
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, point[0], point[1], 0);
        MotionEvent up = MotionEvent.obtain(now, now + 8, MotionEvent.ACTION_UP, point[0], point[1], 0);
        try {
            decor.dispatchTouchEvent(down);
            decor.dispatchTouchEvent(up);
        } finally {
            down.recycle();
            up.recycle();
        }
        frames(2);
    }

    @Test public void chooserRefreshIndicatorFollowsWorkWhenCardDataStaysTheSame() throws Exception {
        try (var life = Robolectric.buildActivity(CardActivity.class).create().start().resume().visible()) {
            CardActivity a = life.get();
            ViewGroup row = a.findViewById(android.R.id.content).findViewWithTag("action:refresh");
            ViewGroup indicator = (ViewGroup) row.getChildAt(row.getChildCount() - 1);
            assertEquals(View.INVISIBLE, indicator.getChildAt(1).getVisibility());
            row.performClick();
            frames(3);
            assertTrue(controller.tasks.active("refresh"));
            assertEquals(View.VISIBLE, indicator.getChildAt(1).getVisibility());
            long id = controller.tasks.running.get("refresh").id();
            controller.tasks.finish("refresh", id, "完成");
            frames(3);
            assertEquals(View.INVISIBLE, indicator.getChildAt(1).getVisibility());
        }
    }

    @Test public void tappingDisplayedLearningRowResolvesMovedRecordById() throws Exception {
        Bundle smart = controller.snapshot.getBundle("smart");
        String id = "observation:door";
        Bundle original = new Bundle(); original.putString("id",id); original.putLong("revision",1);
        smart.putParcelableArrayList("learningRows",new ArrayList<>(List.of(original)));
        try (var life = activity()) {
            MainActivity a=life.get(); a.navigate("learning",false);
            View target=body(a).findViewWithTag("learning-row:"+id);
            Bundle newer = new Bundle(original); newer.putLong("revision",2); newer.putString("name","最新名称");
            Bundle appended = new Bundle(); appended.putString("id","observation:other");
            smart.putParcelableArrayList("learningRows",new ArrayList<>(List.of(newer,appended)));
            assertTrue(target.performClick());
            var records = (java.util.Map<?, ?>) field(field(a,"learningBrowser"),"records");
            assertEquals(2,((Bundle) records.get(id)).getLong("revision"));
            assertEquals("最新名称",((Bundle) records.get(id)).getString("name"));
        }
    }

    @Test public void learningTapAfterClearCannotOpenAReusedIdFromANewStore() throws Exception {
        Bundle smart=controller.snapshot.getBundle("smart");
        Bundle row = new Bundle(); row.putString("id","observation:reused"); row.putString("name","旧记录");
        smart.putParcelableArrayList("learningRows",new ArrayList<>(List.of(row)));
        try (var life = activity()) {
            MainActivity a=life.get(); a.navigate("learning",false);
            View old=body(a).findViewWithTag("learning-row:observation:reused");
            smart.putLong("learningGeneration",smart.getLong("learningGeneration")+1);
            Bundle next=new Bundle(row); next.putString("name","新记录");
            smart.putParcelableArrayList("learningRows",new ArrayList<>(List.of(next)));
            assertTrue(old.performClick());
            assertEquals("learning",field(a,"page"));
            observedKey(a);
            assertNotNull(UiRedesignTest.findText(body(a),"新记录"));
            assertTrue(body(a).findViewWithTag("learning-row:observation:reused").performClick());
            assertEquals(LearningBrowserUi.recordRoute("observation:reused"),field(a,"page"));
        }
    }

    @Test public void blankCompletionReleasesTheSpinnerAndKeepsOtherResults() {
        UiTasks tasks=controller.tasks;
        for (String result : new String[]{null, "", "  "}) {
            long id=tasks.begin("test", "处理中");
            tasks.finish("test",id,result);
            assertFalse(tasks.active("test")); assertFalse(tasks.pending);
            assertNotEquals("处理中", tasks.text);
        }
        long id=tasks.begin("older","旧任务");
        tasks.notice("刚收到的结果"); tasks.finish("older",id," ");
        assertEquals("刚收到的结果",tasks.text); assertFalse(tasks.pending);
    }


    @Test public void rowLeavingRecentWindowCanOpenArchiveWithoutSeedingObsoleteDetails() throws Exception {
        Bundle smart = controller.snapshot.getBundle("smart");
        String id = "observation:archived";
        Bundle row = new Bundle();
        row.putString("id", id);
        row.putString("name", "已过时的内容");
        smart.putParcelableArrayList("learningRows", new ArrayList<>(List.of(row)));
        try (var life = activity()) {
            MainActivity a = life.get();
            a.navigate("learning", false);
            View displayed = body(a).findViewWithTag("learning-row:" + id);
            smart.putParcelableArrayList("learningRows", new ArrayList<>());
            assertTrue(displayed.performClick());
            assertEquals(LearningBrowserUi.recordRoute(id), field(a, "page"));
            var records = (java.util.Map<?, ?>) field(field(a, "learningBrowser"), "records");
            assertFalse(records.containsKey(id));
            assertNotNull(body(a).findViewWithTag("learning-loading"));
        }
    }

    private void acceptWallet(String generation) throws Exception {
        Bundle snapshot = new Bundle(controller.snapshot);
        snapshot.putString("generation", generation);
        var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", Bundle.class);
        accept.setAccessible(true); accept.invoke(controller, snapshot);
    }

    @Test public void confirmationCannotClearAnotherWalletEvenAfterSwitchingBack() throws Exception {
        try (var life = activity()) {
            MainActivity screen = life.get(); screen.navigate("diagnostics", false);
            UiRedesignTest.findDescription(body(screen), "清空学习数据").performClick();
            AlertDialog dialog = (AlertDialog) field(screen, "activeDialog");
            acceptWallet("other-wallet"); acceptWallet("test");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); frames(2);
            assertTrue(wallet.jobs.isEmpty());
            assertFalse(controller.tasks.active("clearLearning"));
        }
    }

    @Test public void manualLearningRechecksCardEligibilityAtConfirmation() throws Exception {
        try (var life = activity()) {
            MainActivity screen = life.get(); screen.navigate("learning_detail", false);
            click(body(screen), "补充现场学习");
            AlertDialog chooser = (AlertDialog) field(screen, "activeDialog");
            chooser.getListView().performItemClick(chooser.getListView().getChildAt(0), 0, 0);
            frames(2);
            AlertDialog dialog = (AlertDialog) field(screen, "activeDialog");
            assertNotSame(chooser, dialog);
            controller.cards().get(0).putBoolean("secure", true);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); frames(2);
            assertTrue(wallet.jobs.isEmpty());
            assertFalse(controller.tasks.active("learnExplicit"));
        }
    }

    @Test public void choosingFromAnotherWalletCannotOpenANewLearningConfirmation() throws Exception {
        try (var life = activity()) {
            MainActivity screen = life.get(); screen.navigate("learning_detail", false);
            click(body(screen), "补充现场学习");
            AlertDialog chooser = (AlertDialog) field(screen, "activeDialog");
            acceptWallet("replacement");
            chooser.getListView().performItemClick(chooser.getListView().getChildAt(0), 0, 0);
            frames(2);
            assertSame(chooser, field(screen, "activeDialog"));
            assertTrue(wallet.jobs.isEmpty());
        }
    }

    @Test public void learningHistoryClickCannotRebindAcrossRoundTripWalletChange() throws Exception {
        Bundle row = UiLifecycle091Test.row("observation:reused", 1, "active");
        controller.snapshot.getBundle("smart").putParcelableArrayList("learningRows", new ArrayList<>(List.of(row)));
        try (var life = activity()) {
            MainActivity screen = life.get(); screen.navigate("learning", false);
            View original = body(screen).findViewWithTag("learning-row:observation:reused");
            acceptWallet("other-wallet"); acceptWallet("test");
            assertTrue(original.performClick());
            assertEquals("learning", field(screen, "page"));
        }
    }

    @Test public void settingsCanOpenWithMistypedTheme() throws Exception {
        app.getSharedPreferences(Ui.PREFS, 0).edit().putInt("theme", 9).commit();
        try (var life = activity()) {
            life.get().navigate("settings", false);
            assertEquals("system", Ui.theme(app));
        }
    }

    @Test public void textMaterialSettingKeepsExplicitOffWithoutBlockingStartup() throws Exception {
        app.getSharedPreferences(Ui.PREFS, 0).edit().putString("material", "false").commit();
        try (var life = activity()) {
            life.get().navigate("settings", false);
            assertFalse(Ui.material(app));
        }
    }

}
