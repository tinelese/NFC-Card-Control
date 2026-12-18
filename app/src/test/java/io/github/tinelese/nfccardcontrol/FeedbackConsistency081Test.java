package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.ClipboardManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowToast;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class FeedbackConsistency081Test {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();

        @Override
        public void execute(Runnable job) {
            jobs.add(job);
        }
    }

    private static void idle(long millis) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }

    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static void invoke(Object owner, String name) throws Exception {
        Method method = owner.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(owner);
    }

    @Test
    public void copyUsesSharedFeedbackAndDoesNotStopAnUnrelatedTask() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        Queue wallet = new Queue(), copy = new Queue();
        ProbeController controller = new ProbeController(app, wallet, new Queue(), new Queue(),
                new Queue(), new Queue(), new Queue(), new Queue(), copy);
        Field controllerField = ProbeApp.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        ProbeController original = app.controller();
        controllerField.set(app, controller);
        try {
            try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
                MainActivity activity = life.get();
                UiRedesignTest.setDemo(activity);
                activity.navigate("diagnostics", false);
                long root = controller.tasks.begin("root", "正在检查 Root 权限");
                controller.select("A000000002");
                assertTrue(controller.busy);
                long select = controller.tasks.running.get("select").id();
                assertEquals(1, wallet.jobs.size());
                invoke(activity, "copyReport");
                assertTrue(controller.tasks.active("copy"));
                assertEquals(1, copy.jobs.size());
                assertTrue(controller.busy);
                assertTrue(controller.tasks.current("select", select));

                var worker = Executors.newSingleThreadExecutor();
                try {
                    worker.submit(copy.jobs.remove()).get(5, TimeUnit.SECONDS);
                } finally {
                    worker.shutdownNow();
                }
                idle(0);
                invoke(activity, "render");
                assertEquals("诊断结果已复制", controller.tasks.text);
                assertFalse(controller.tasks.pending);
                assertFalse(controller.tasks.active("copy"));
                assertTrue(controller.tasks.current("root", root));
                assertTrue(controller.tasks.current("select", select));
                assertTrue(controller.busy);
                assertEquals(1, wallet.jobs.size());
                assertNull(ShadowToast.getTextOfLatestToast());
                var clip = activity.getSystemService(ClipboardManager.class).getPrimaryClip();
                assertNotNull(clip);
                assertEquals("NFC 诊断", clip.getDescription().getLabel().toString());
                assertFalse(clip.getItemAt(0).getText().toString().isBlank());

                controller.tasks.progress("root", "仍在等待 Root 应答");
                controller.say("正在等待切卡结果");
                invoke(activity, "render");
                FeedbackBar bar = (FeedbackBar) field(activity, "feedback");
                assertEquals(View.VISIBLE, bar.getVisibility());
                assertEquals(View.GONE, bar.getChildAt(0).getVisibility());
                assertEquals("诊断结果已复制", ((TextView) bar.getChildAt(1)).getText().toString());
                assertTrue(controller.tasks.current("select", select));
                UiRedesignTest.capture(activity, "081-diagnostics-copy");
            }
        } finally {
            controllerField.set(app, original);
        }
    }

    @Test
    public void fastOperationShowsItsResultWithoutFlashingProgress() {
        try (var life = Robolectric.buildActivity(Activity.class).create().visible()) {
            FeedbackBar bar = new FeedbackBar(life.get());
            life.get().setContentView(bar);
            UiTasks tasks = new UiTasks(new Handler(Looper.getMainLooper()), () -> {});
            long id = tasks.begin("refresh", "正在刷新卡片与连接");
            bar.bind(tasks);
            assertEquals(View.GONE, bar.getVisibility());
            idle(80);
            tasks.finish("refresh", id, "卡片与连接已刷新");
            bar.bind(tasks);
            assertEquals(View.VISIBLE, bar.getVisibility());
            assertEquals(View.GONE, bar.getChildAt(0).getVisibility());
            idle(200);
            assertEquals(View.GONE, bar.getChildAt(0).getVisibility());
            assertEquals("卡片与连接已刷新", ((TextView) bar.getChildAt(1)).getText().toString());
        }
    }

    @Test
    public void repeatedBindingsCannotPostponeTheDelayedSpinner() {
        try (var life = Robolectric.buildActivity(Activity.class).create().visible()) {
            FeedbackBar bar = new FeedbackBar(life.get());
            life.get().setContentView(bar);
            UiTasks tasks = new UiTasks(new Handler(Looper.getMainLooper()), () -> {});
            tasks.begin("reload", "正在更新进程");
            bar.bind(tasks);
            for (int i = 0; i < 15; i++) {
                idle(10);
                bar.bind(tasks);
                assertEquals(View.GONE, bar.getVisibility());
            }
            idle(20);
            assertEquals(View.VISIBLE, bar.getVisibility());
            assertEquals(View.VISIBLE, bar.getChildAt(0).getVisibility());
        }
    }

    @Test
    public void resultsRetainTheirReadingTimeWhileProgressAndDuplicateClicksContinue() {
        int[] changes = {0};
        UiTasks tasks = new UiTasks(new Handler(Looper.getMainLooper()), () -> changes[0]++);
        long root = tasks.begin("root", "正在检查 Root 权限");
        long refresh = tasks.begin("refresh", "正在刷新卡片与连接");
        tasks.notice("已复制诊断结果");
        int before = changes[0];
        for (int i = 0; i < 40; i++) {
            tasks.progress("root", "正在等待 Root 应答 " + i);
            tasks.progress("refresh", "正在等待卡片应答 " + i);
            assertEquals(-1, tasks.begin("root", "正在检查 Root 权限"));
            assertEquals(-1, tasks.begin("refresh", "正在刷新卡片与连接"));
        }
        assertEquals(before, changes[0]);
        assertTrue(tasks.current("root", root));
        assertTrue(tasks.current("refresh", refresh));
        idle(4199);
        assertEquals("已复制诊断结果", tasks.text);
        assertTrue(tasks.visible());
        assertFalse(tasks.pending);
        idle(2);
        assertEquals("正在等待卡片应答 39", tasks.text);
        assertTrue(tasks.pending);
        assertTrue(tasks.presentable());

        tasks.finish("root", root, "Root 权限可用");
        assertEquals("Root 权限可用", tasks.text);
        assertFalse(tasks.pending);
        assertTrue(tasks.current("refresh", refresh));
        tasks.finish("refresh", refresh, "卡片与连接已刷新");
        idle(3500);
        assertTrue(tasks.visible());
        idle(1000);
        assertFalse(tasks.visible());
    }

    @Test
    public void duplicateProgressDoesNotCauseExtraPageRenders() {
        int[] changes = {0};
        UiTasks tasks = new UiTasks(new Handler(Looper.getMainLooper()), () -> changes[0]++);
        long id = tasks.begin("refresh", "正在刷新卡片与连接");
        for (int i = 0; i < 100; i++) {
            assertEquals(-1, tasks.begin("refresh", "正在刷新卡片与连接"));
            tasks.progress("refresh", "正在刷新卡片与连接");
        }
        idle(250);
        assertEquals(1, changes[0]);
        assertTrue(tasks.current("refresh", id));
        assertEquals("正在刷新卡片与连接", tasks.text);
    }

    @Test
    public void identicalNoticesExtendReadingTimeWithoutRepeatedRendering() {
        int[] changes = {0};
        UiTasks tasks = new UiTasks(new Handler(Looper.getMainLooper()), () -> changes[0]++);
        tasks.notice("已复制诊断结果");
        idle(4000);
        tasks.notice("已复制诊断结果");
        assertEquals(1, changes[0]);
        idle(4000);
        assertTrue(tasks.visible());
        assertEquals(1, changes[0]);
        idle(201);
        assertFalse(tasks.visible());
        assertEquals(2, changes[0]);
    }

    @Test
    public void stableFeedbackDoesNotRebindTheLiveRegion() {
        try (var life = Robolectric.buildActivity(Activity.class).create().visible()) {
            FeedbackBar bar = new FeedbackBar(life.get());
            life.get().setContentView(bar);
            UiTasks tasks = new UiTasks(new Handler(Looper.getMainLooper()), () -> {});
            tasks.notice("已复制诊断结果");
            bar.bind(tasks);
            TextView label = (TextView) bar.getChildAt(1);
            int[] changes = {0};
            label.addTextChangedListener(
                    new TextWatcher() {
                        @Override
                        public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                        @Override
                        public void onTextChanged(CharSequence s, int start, int before, int count) {
                            changes[0]++;
                        }

                        @Override
                        public void afterTextChanged(Editable s) {}
                    });
            for (int i = 0; i < 50; i++) bar.bind(tasks);
            assertEquals(0, changes[0]);
            assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, label.getAccessibilityLiveRegion());
            tasks.notice("卡片与连接已刷新");
            bar.bind(tasks);
            assertEquals(1, changes[0]);
        }
    }

    @Test
    public void feedbackAllowsTapsToReachTheControlBeneathIt() {
        try (var life = Robolectric.buildActivity(Activity.class).create().visible()) {
            Activity activity = life.get();
            FrameLayout root = new FrameLayout(activity);
            Button action = new Button(activity);
            int[] taps = {0};
            action.setOnClickListener(v -> taps[0]++);
            root.addView(action, new FrameLayout.LayoutParams(-1, -1));
            FeedbackBar bar = new FeedbackBar(activity);
            root.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
            activity.setContentView(root);
            UiTasks tasks = new UiTasks(new Handler(Looper.getMainLooper()), () -> {});
            tasks.notice("已复制诊断结果");
            bar.bind(tasks);
            root.measure(
                    View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, 600, 600);
            float x = bar.getLeft() + bar.getWidth() / 2f;
            float y = bar.getTop() + bar.getHeight() / 2f;
            long now = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
            MotionEvent up = MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_UP, x, y, 0);
            try {
                assertTrue(root.dispatchTouchEvent(down));
                assertTrue(root.dispatchTouchEvent(up));
                idle(20);
                assertEquals(1, taps[0]);
                assertTrue(tasks.visible());
            } finally {
                down.recycle();
                up.recycle();
            }
        }
    }
}
