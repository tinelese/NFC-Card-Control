package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.os.SystemClock;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayDeque;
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
import org.robolectric.shadows.ShadowSettings;

/** Dispatches pointer coordinates through attached parents, including their scroll/transforms. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class HitRegions081Test {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable job) { jobs.add(job); }
    }

    private ProbeApp app;
    private ProbeController controller, original;
    private Field controllerField;
    private final Queue wallet = new Queue(), environment = new Queue();

    @Before public void setup() throws Exception {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        app = (ProbeApp) RuntimeEnvironment.getApplication();
        original = app.controller();
        controller = new ProbeController(app, wallet, new Queue(), new Queue(),
                new Queue(), new Queue(), new Queue(), new Queue(), new Queue(), environment);
        controller.snapshot = UiRedesignTest.demo();
        controller.connected = true;
        controllerField = ProbeApp.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        controllerField.set(app, controller);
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

    private static Object field(Object owner, String name) throws Exception {
        return UiInteractions072Test.field(owner, name);
    }

    private static void frames(int count) {
        for (int i = 0; i < count; i++)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
    }

    private static float[] pointIn(View root, View target, float x, float y) {
        assertTrue("Target has a measured hit rectangle", target.getWidth() > 0 && target.getHeight() > 0);
        Matrix targetToGlobal = new Matrix();
        target.transformMatrixToGlobal(targetToGlobal);
        float[] point = {x, y};
        targetToGlobal.mapPoints(point);
        Matrix rootToGlobal = new Matrix(), globalToRoot = new Matrix();
        root.transformMatrixToGlobal(rootToGlobal);
        assertTrue(rootToGlobal.invert(globalToRoot));
        globalToRoot.mapPoints(point);
        assertTrue("Pointer remains inside the displayed root: x=" + point[0],
                point[0] >= 0 && point[0] < root.getWidth());
        assertTrue("Pointer remains inside the displayed root: y=" + point[1],
                point[1] >= 0 && point[1] < root.getHeight());
        return point;
    }

    private static void tap(View root, View target, float x, float y) {
        float[] point = pointIn(root, target, x, y);
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, point[0], point[1], 0);
        MotionEvent up = MotionEvent.obtain(now, now + 8, MotionEvent.ACTION_UP, point[0], point[1], 0);
        try {
            root.dispatchTouchEvent(down);
            root.dispatchTouchEvent(up);
        } finally {
            down.recycle();
            up.recycle();
        }
        frames(2);
    }

    private static void tapCenter(View root, View target) {
        tap(root, target, target.getWidth() / 2f, target.getHeight() / 2f);
    }

    private static FrameLayout show(ActivityController<Activity> life, View child) {
        Activity activity = life.get();
        FrameLayout root = new FrameLayout(activity);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(activity, 350), -2);
        lp.leftMargin = Ui.dp(activity, 24);
        lp.topMargin = Ui.dp(activity, 100);
        root.addView(child, lp);
        activity.setContentView(root);
        life.start().resume().visible();
        frames(6);
        return root;
    }

    private static CompoundButton switchIn(LinearLayout row) {
        return (CompoundButton) row.getChildAt(row.getChildCount() - 1);
    }

    @Test public void reboundActionLabelsAndIconsNeverBecomeInvisibleTouchConsumers() throws Exception {
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            int[] calls = {0};
            LinearLayout row = Ui.action(activity, "refresh", "刷新环境", "现场环境信息", () -> calls[0]++);
            FrameLayout root = show(life, row);
            View originalIcon = row.getChildAt(0);
            View originalLabel = UiRedesignTest.findText(row, "刷新环境");
            for (int rebind = 0; rebind < 5; rebind++) {
                Ui.update(row, Ui.action(activity, "refresh", "刷新环境", "现场环境信息", () -> calls[0]++));
                frames(2);
                assertSame(originalIcon, row.getChildAt(0));
                assertSame(originalLabel, UiRedesignTest.findText(row, "刷新环境"));
                tapCenter(root, originalIcon);
                assertEquals("Icon tap still reaches its row after rebind " + rebind, rebind * 3 + 1, calls[0]);
                tapCenter(root, originalLabel);
                assertEquals("Label tap still reaches its row after rebind " + rebind, rebind * 3 + 2, calls[0]);
                tap(root, row, row.getWidth() / 2f, Ui.dp(activity, 3));
                assertEquals(rebind * 3 + 3, calls[0]);
                assertFalse(originalIcon.isClickable());
                assertFalse(originalIcon.isLongClickable());
                assertFalse(originalLabel.isClickable());
                assertFalse(originalLabel.isLongClickable());
            }
        }
    }

    @Test public void toggleIconLabelWhitespaceAndSwitchEachToggleTheAttachedControlOnceAfterRebinding() throws Exception {
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            int[] oldCalls = {0}, currentCalls = {0};
            LinearLayout row = Ui.toggle(activity, "layers", "高级材质", "", false, true,
                    value -> oldCalls[0]++);
            FrameLayout root = show(life, row);
            CompoundButton attached = switchIn(row);
            LinearLayout fresh = Ui.toggle(activity, "layers", "高级材质", "", false, true,
                    value -> currentCalls[0]++);
            Ui.update(row, fresh);
            frames(2);
            assertSame(attached, switchIn(row));
            View label = UiRedesignTest.findText(row, "高级材质");
            View icon = row.getChildAt(0);
            View[] targets = {icon, label, row, attached};
            for (int i = 0; i < targets.length; i++) {
                boolean expected = !attached.isChecked();
                if (targets[i] == row) tap(root, row, row.getWidth() / 2f, Ui.dp(activity, 3));
                else tapCenter(root, targets[i]);
                assertEquals("Exactly one callback for target " + i, i + 1, currentCalls[0]);
                assertEquals(expected, attached.isChecked());
                assertEquals(0, oldCalls[0]);
                assertNotNull("The visible switch owns its animation", field(attached, "motion"));
            }
            Ui.update(row, Ui.toggle(activity, "layers", "高级材质", "", attached.isChecked(), false,
                    value -> currentCalls[0]++));
            frames(2);
            tapCenter(root, row.getChildAt(0));
            tapCenter(root, attached);
            assertEquals("Disabled rows and switches cannot submit callbacks", 4, currentCalls[0]);
        }
    }

    @Test public void refreshButtonVisibleEdgesAndDrawnLeadingIconShareOneHitRectangle() throws Exception {
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            int[] clicks = {0};
            Button button = Ui.actionButton(life.get(), "refresh", "刷新卡片", () -> clicks[0]++);
            FrameLayout root = show(life, button);
            float inset = Ui.dp(life.get(), 2), middleX = button.getWidth() / 2f, middleY = button.getHeight() / 2f;
            float[][] points = {{inset, middleY}, {button.getWidth() - inset, middleY},
                    {middleX, inset}, {middleX, button.getHeight() - inset}};
            for (int i = 0; i < points.length; i++) {
                tap(root, button, points[i][0], points[i][1]);
                assertEquals("Visible edge " + i + " accepts the tap", i + 1, clicks[0]);
                frames(10);
            }
            Bitmap rendered = Bitmap.createBitmap(button.getWidth(), button.getHeight(), Bitmap.Config.ARGB_8888);
            try {
                button.draw(new Canvas(rendered));
            } finally {
                rendered.recycle();
            }
            Drawable leading = (Drawable) field(button, "leading");
            Rect glyph = leading.getBounds();
            assertFalse("The leading glyph was actually drawn", glyph.isEmpty());
            tap(root, button, glyph.exactCenterX(), glyph.exactCenterY());
            assertEquals(5, clicks[0]);
            frames(10);
            tap(root, button, -Ui.dp(life.get(), 5), middleY);
            assertEquals("Outside the displayed button must not activate it", 5, clicks[0]);
            button.setTranslationX(Ui.dp(life.get(), 10));
            button.setScaleX(.92f);
            button.setScaleY(.92f);
            tap(root, button, button.getWidth() - inset, middleY);
            assertEquals("The transformed visible edge keeps the same action", 6, clicks[0]);
        }
    }

    private ActivityController<MainActivity> mainActivity() {
        var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible();
        frames(6);
        return life;
    }

    private static View textAction(View root, String label) {
        View action = UiRedesignTest.findText(root, label);
        while (action != null && !action.isClickable())
            action = action.getParent() instanceof View parent ? parent : null;
        assertNotNull("Visible action: " + label, action);
        return action;
    }

    private static void reveal(MainActivity activity, View target) throws Exception {
        assertTrue("Action was measured before scrolling", target.getWidth() > 0 && target.getHeight() > 0);
        target.requestRectangleOnScreen(new Rect(0, 0, target.getWidth(), target.getHeight()), true);
        frames(4);
        View root = activity.getWindow().getDecorView();
        Rect visible = new Rect();
        assertTrue("Scrolled action remains visible", target.getGlobalVisibleRect(visible));
        assertTrue("The full action height fits the scroll viewport", visible.height() >= target.getHeight() - 2);
        View dock = (View) field(activity, "dock");
        float bottom = pointIn(root, target, target.getWidth() / 2f, target.getHeight())[1];
        float dockTop = pointIn(root, dock, dock.getWidth() / 2f, 0)[1];
        assertTrue("The Dock must not cover the visible action", bottom <= dockTop);
    }

    private void expandLearning(MainActivity activity) throws Exception {
        activity.navigate("learning", false);
        frames(4);
        View root = activity.getWindow().getDecorView();
        View expand = textAction(root, "查看学习详情");
        reveal(activity, expand);
        tap(root, expand, expand.getWidth() - Ui.dp(activity, 3), expand.getHeight() / 2f);
        frames(20);
        assertEquals(true, field(activity, "learningExpanded"));
    }

    @Test public void mainCardsThumbnailNameWhitespaceAndButtonUseTheAttachedActionExactlyOnce() throws Exception {
        try (var life = mainActivity()) {
            MainActivity activity = life.get();
            View root = activity.getWindow().getDecorView();
            LinearLayout originalRow = root.findViewWithTag("card:A000000002");
            assertNotNull(originalRow);
            Button originalButton = (Button) originalRow.getChildAt(originalRow.getChildCount() - 1);
            int[] invocations = {0};
            for (int region = 0; region < 4; region++) {
                LinearLayout row = root.findViewWithTag("card:A000000002");
                assertSame("Live snapshots keep the displayed card row", originalRow, row);
                Button button = (Button) row.getChildAt(row.getChildCount() - 1);
                assertSame(originalButton, button);
                Runnable actualAction = (Runnable) button.getTag(R.id.ui_click_action);
                Ui.click(button, () -> { invocations[0]++; actualAction.run(); });
                reveal(activity, row);
                if (region == 0) tapCenter(root, row.getChildAt(0));
                else if (region == 1) tapCenter(root, UiRedesignTest.findText(row, "小区"));
                else if (region == 2) tap(root, row, row.getWidth() / 2f, Ui.dp(activity, 3));
                else tap(root, button, button.getWidth() - Ui.dp(activity, 3), button.getHeight() / 2f);
                assertEquals("One attached button action for card region " + region, region + 1, invocations[0]);
                assertEquals("A000000002", field(controller, "target"));
                assertTrue(controller.busy);
                assertEquals("Repeated card taps cannot submit another physical command", 1, wallet.jobs.size());
                // Force the next snapshot rebind to replace the callback while retaining both views.
                app.getSharedPreferences(Ui.PREFS, 0).edit().putBoolean("material", region % 2 == 0).apply();
                controller.changed();
                frames(4);
            }
        }
    }

    @Test public void mainCardsDisabledRowsCannotActivateThroughThumbnailOrLabel() throws Exception {
        controller.cards().get(1).putBoolean("canSwipe", false);
        try (var life = mainActivity()) {
            MainActivity activity = life.get();
            View root = activity.getWindow().getDecorView();
            LinearLayout row = root.findViewWithTag("card:A000000002");
            reveal(activity, row);
            tapCenter(root, row.getChildAt(0));
            tapCenter(root, UiRedesignTest.findText(row, "小区"));
            tap(root, row, row.getWidth() / 2f, Ui.dp(activity, 3));
            tapCenter(root, row.getChildAt(row.getChildCount() - 1));
            assertFalse(controller.busy);
            assertTrue(wallet.jobs.isEmpty());
            assertFalse(controller.tasks.active("select"));
        }
    }

    @Test public void mainCardsProtectedRowKeepsTheNativeSelectionAndValidationPath() throws Exception {
        controller.cards().get(1).putBoolean("independent", false);
        controller.cards().get(1).putBoolean("secure", true);
        try (var life = mainActivity()) {
            MainActivity activity = life.get();
            View root = activity.getWindow().getDecorView();
            LinearLayout row = root.findViewWithTag("card:A000000002");
            assertNotNull(UiRedesignTest.findText(row, "需在小米页面验证"));
            reveal(activity, row);
            tapCenter(root, UiRedesignTest.findText(row, "小区"));
            assertEquals("A000000002", field(controller, "target"));
            assertTrue(controller.busy);
            assertEquals("Native selection retains its own path rather than issuing an independent control id", "",
                    field(controller, "outstandingControl"));
            assertEquals(1, wallet.jobs.size());
        }
    }

    @Test public void learningInlineEdgeWorksDuringExpansionAndRefreshEdgeDispatchesAfterScroll() throws Exception {
        try (var life = mainActivity()) {
            MainActivity activity = life.get();
            activity.navigate("learning", false);
            frames(4);
            View root = activity.getWindow().getDecorView();
            View link = textAction(root, "查看学习详情");
            reveal(activity, link);
            tap(root, link, link.getWidth() - Ui.dp(activity, 3), link.getHeight() / 2f);
            ExpansionLayout inline = root.findViewWithTag("learning-inline");
            assertTrue(((android.animation.ValueAnimator) field(inline, "motion")).isStarted());
            link = textAction(root, "收起学习详情");
            tap(root, link, link.getWidth() - Ui.dp(activity, 3), link.getHeight() / 2f);
            assertEquals(false, field(activity, "learningExpanded"));
            frames(20);
            expandLearning(activity);
            View refresh = textAction(root, "刷新环境");
            reveal(activity, refresh);
            tap(root, refresh, refresh.getWidth() - Ui.dp(activity, 3), refresh.getHeight() / 2f);
            assertTrue(controller.tasks.active("smartRefresh"));
            assertEquals(1, environment.jobs.size());
            assertTrue(wallet.jobs.isEmpty());
            assertFalse("Environment refresh does not occupy card operations", controller.busy);
            assertEquals("learning", field(activity, "page"));
        }
    }

    @Test public void learningRecordOuterEdgeOpensDetailsWithoutStartingAnOperation() throws Exception {
        try (var life = mainActivity()) {
            MainActivity activity = life.get();
            activity.navigate("learning", false);
            frames(4);
            View root = activity.getWindow().getDecorView();
            View record = textAction(root, "等待更多独立观察");
            String recordId = ((String) record.getTag()).substring("learning-row:".length());
            reveal(activity, record);
            tap(root, record, record.getWidth() - Ui.dp(activity, 3), record.getHeight() / 2f);
            assertEquals(LearningBrowserUi.recordRoute(recordId), field(activity, "page"));
            View heading = UiRedesignTest.findText(root, "学习记录详情");
            assertNotNull("The outer-edge tap opens the current record detail heading", heading);
            assertTrue(heading.isAttachedToWindow());
            assertTrue(heading.getGlobalVisibleRect(new Rect()));
            assertNotNull("The destination retains the selected archived record's identity",
                    root.findViewWithTag("learning-record-banner:" + recordId));
            assertNull(field(activity, "activeDialog"));
            assertFalse("Reading archived evidence does not occupy card operations", controller.busy);
            assertTrue(wallet.jobs.isEmpty());
            assertTrue(environment.jobs.isEmpty());
        }
    }

    @Test public void learningButtonAndDialogCoordinatesReachExplicitLearningOnlyAfterConfirmation() throws Exception {
        try (var life = mainActivity()) {
            MainActivity activity = life.get();
            expandLearning(activity);
            View root = activity.getWindow().getDecorView();
            View learn = textAction(root, "补充现场学习");
            reveal(activity, learn);
            tap(root, learn, Ui.dp(activity, 3), learn.getHeight() / 2f);
            AlertDialog choose = (AlertDialog) field(activity, "activeDialog");
            assertNotNull(choose);
            frames(4);
            View option = choose.getListView().getChildAt(0);
            assertNotNull(option);
            assertFalse("A chooser label must not consume its ListView's tap", option.isClickable());
            assertFalse("A chooser label must not become a long-click target", option.isLongClickable());
            float[] listPoint = pointIn(choose.getListView(), option, option.getWidth() / 2f, option.getHeight() / 2f);
            assertEquals("The displayed option maps to the first adapter row", 0,
                    choose.getListView().pointToPosition((int) listPoint[0], (int) listPoint[1]));
            assertTrue(choose.getListView().getAdapter().isEnabled(0));
            assertTrue(wallet.jobs.isEmpty());
            tapCenter(choose.getWindow().getDecorView(), option);
            // AbsListView dispatches item clicks after its platform-configured pressed-state delay.
            frames((ViewConfiguration.getPressedStateDuration() + 15) / 16 + 2);
            AlertDialog confirm = (AlertDialog) field(activity, "activeDialog");
            assertNotSame(choose, confirm);
            assertTrue(wallet.jobs.isEmpty());
            Button submit = confirm.getButton(AlertDialog.BUTTON_POSITIVE);
            tap(confirm.getWindow().getDecorView(), submit,
                    submit.getWidth() - Ui.dp(activity, 3), submit.getHeight() / 2f);
            assertTrue(controller.tasks.active("learnExplicit"));
            assertEquals(1, wallet.jobs.size());
            assertFalse(controller.tasks.active("select"));
        }
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi")
    public void learningLargeFontActionsStaySeparateAndReachableAboveTheDock() throws Exception {
        Configuration originalConfig = new Configuration(app.getResources().getConfiguration());
        Configuration large = new Configuration(originalConfig);
        large.fontScale = 1.6f;
        app.getResources().updateConfiguration(large, app.getResources().getDisplayMetrics());
        try (var life = mainActivity()) {
            MainActivity activity = life.get();
            expandLearning(activity);
            View root = activity.getWindow().getDecorView();
            View refresh = textAction(root, "刷新环境");
            View learn = textAction(root, "补充现场学习");
            assertSame(refresh.getParent(), learn.getParent());
            LinearLayout pair = (LinearLayout) refresh.getParent();
            assertEquals(LinearLayout.VERTICAL, pair.getOrientation());
            reveal(activity, refresh);
            tap(root, refresh, Ui.dp(activity, 3), refresh.getHeight() - Ui.dp(activity, 3));
            assertTrue(controller.tasks.active("smartRefresh"));
            reveal(activity, learn);
            tap(root, learn, learn.getWidth() - Ui.dp(activity, 3), learn.getHeight() - Ui.dp(activity, 3));
            AlertDialog choose = (AlertDialog) field(activity, "activeDialog");
            assertNotNull(choose);
            assertTrue(choose.isShowing());
            assertEquals("Opening learning choices cannot repeat environment work", 1, environment.jobs.size());
            assertTrue("Opening choices submits no card operation", wallet.jobs.isEmpty());
            assertFalse(controller.busy);
            choose.dismiss();
        } finally {
            app.getResources().updateConfiguration(originalConfig, app.getResources().getDisplayMetrics());
        }
    }

    @Test public void settingsLabelAndIconOperateTheVisibleSwitchThroughTheActivityWindow() throws Exception {
        try (var life = mainActivity()) {
            MainActivity activity = life.get();
            activity.navigate("settings", false);
            frames(4);
            View root = activity.getWindow().getDecorView();
            CompoundButton toggle = (CompoundButton) UiRedesignTest.findDescription(root, "高级材质");
            LinearLayout row = (LinearLayout) toggle.getParent();
            boolean before = toggle.isChecked();
            tapCenter(root, UiRedesignTest.findText(row, "高级材质"));
            assertEquals(!before, Ui.material(activity));
            assertSame(toggle, UiRedesignTest.findDescription(root, "高级材质"));
            tapCenter(root, row.getChildAt(0));
            assertEquals(before, Ui.material(activity));
            assertEquals(before, toggle.isChecked());
        }
    }

    @Test public void dockTabEdgesAndNestedBackFollowTheirVisibleNonOverlappingBounds() throws Exception {
        try (var life = mainActivity()) {
            MainActivity activity = life.get();
            View root = activity.getWindow().getDecorView();
            View dock = (View) field(activity, "dock");
            View settings = UiRedesignTest.findDescription(dock, "设置");
            tap(root, settings, settings.getWidth() - Ui.dp(activity, 3), settings.getHeight() / 2f);
            frames(20);
            assertEquals("settings", field(activity, "page"));
            activity.navigate("diagnostics", true);
            for (int i = 0; i < 18; i++) {
                frames(1);
                View back = (View) field(activity, "dockBack");
                View tabs = (View) field(activity, "tabs");
                if (back.getWidth() > 0) {
                    float backRight = pointIn(root, back, back.getWidth(), back.getHeight() / 2f)[0];
                    float tabsLeft = pointIn(root, tabs, 0, tabs.getHeight() / 2f)[0];
                    assertTrue("Back must not cover the visible first tab at frame " + i, backRight <= tabsLeft);
                }
            }
            View back = (View) field(activity, "dockBack");
            assertTrue(back.isClickable());
            tap(root, back, back.getWidth() - Ui.dp(activity, 3), back.getHeight() / 2f);
            frames(20);
            assertEquals("settings", field(activity, "page"));
        }
    }

    @Test public void invisibleBackAtAnimationStartCannotInterceptTheFirstTabsVisibleEdge() throws Exception {
        try (var life = mainActivity()) {
            MainActivity activity = life.get();
            activity.navigate("settings", false);
            frames(4);
            View root = activity.getWindow().getDecorView();
            View dock = (View) field(activity, "dock");
            View cards = UiRedesignTest.findDescription(dock, "卡片");
            activity.navigate("diagnostics", true);
            View back = (View) field(activity, "dockBack");
            assertEquals(0f, back.getAlpha(), .001f);
            assertFalse("A fully transparent back target cannot consume input", back.isClickable());
            tap(root, cards, Ui.dp(activity, 3), cards.getHeight() / 2f);
            assertEquals("cards", field(activity, "page"));
            frames(20);
            assertEquals(1, ((ViewGroup) field(activity, "host")).getChildCount());
        }
    }

    @Test public void cardActivityRefreshRowAcceptsItsVisibleEdgeAfterScrolling() throws Exception {
        try (var life = Robolectric.buildActivity(CardActivity.class).create().start().resume().visible()) {
            frames(20);
            CardActivity activity = life.get();
            View root = activity.getWindow().getDecorView();
            View refresh = root.findViewWithTag("action:refresh");
            assertNotNull(refresh);
            refresh.requestRectangleOnScreen(new Rect(0, 0, refresh.getWidth(), refresh.getHeight()), true);
            frames(4);
            tap(root, refresh, refresh.getWidth() - Ui.dp(activity, 3), refresh.getHeight() / 2f);
            assertTrue("The visible row edge dispatches the real refresh action", controller.tasks.active("refresh"));
        }
    }

    @Test public void overlayHeaderMinimizeAndCloseAcceptTheirVisibleOuterEdges() throws Exception {
        ShadowSettings.setCanDrawOverlays(true);
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            frames(20);
            OverlayService service = life.get();
            View root = (View) field(service, "root");
            View minimize = UiRedesignTest.findDescription(root, "收起悬浮窗");
            tap(root, minimize, Ui.dp(service, 2), minimize.getHeight() / 2f);
            frames(24);
            assertEquals(true, field(service, "collapsed"));
            View bubble = UiRedesignTest.findDescription(root, "展开 NFC 卡片悬浮窗，长按关闭");
            tapCenter(root, bubble);
            frames(28);
            assertEquals(false, field(service, "collapsed"));
            View close = UiRedesignTest.findDescription(root, "关闭悬浮窗");
            tap(root, close, close.getWidth() - Ui.dp(service, 2), close.getHeight() / 2f);
            assertEquals(true, field(service, "closing"));
            frames(14);
            assertTrue(Shadows.shadowOf(service).isStoppedBySelf());
        } finally {
            life.destroy();
        }
    }
}
