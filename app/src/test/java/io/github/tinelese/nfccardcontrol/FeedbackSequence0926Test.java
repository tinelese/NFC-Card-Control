package io.github.tinelese.nfccardcontrol;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Preserve the same live MainActivity feedback children across two real task lifecycles. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class FeedbackSequence0926Test {
    private static final String SHORT = "正在切卡";
    private static final String ACTIVATING = "已连接真实服务，正在激活目标卡";
    private static final String LONG = "已连接真实服务，正在激活目标卡，请保持手机靠近读卡器。"
            + "当前仍在等待卡片服务返回结果；卡片激活与读卡器确认分别记录，请勿重复提交。";
    private ProbeApp app;
    private ProbeController original, controller;
    private final List<String> evidence = new ArrayList<>();
    private static final class Queue implements Executor {
        private final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable task) { jobs.add(task); }
    }

    @Before public void setup() throws Exception {
        app = (ProbeApp) RuntimeEnvironment.getApplication(); original = app.controller();
        app.getSharedPreferences(Ui.PREFS, 0).edit().clear().putString("theme", "light").putBoolean("material", true).commit();
        controller = new ProbeController(app, new Queue(), new Queue(), new Queue(), new Queue(), new Queue(),
                new Queue(), new Queue(), new Queue(), new Queue(), new Queue(), new Queue());
        setController(controller); controller.snapshot = UiRedesignTest.demo(); controller.connected = true; controller.message = "";
    }
    @After public void restore() throws Exception { setController(original); }
    private void setController(ProbeController controller) throws Exception {
        Field field = ProbeApp.class.getDeclaredField("controller"); field.setAccessible(true); field.set(app, controller);
    }

    @Test public void secondSwitchAfterTheSameOutcomeChangesFromProgressToResultKeepsOneLineHeight() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
            MainActivity activity = life.get(); initialize(activity);
            FeedbackBar bar = feedback(activity); View ring = bar.getChildAt(0); TextView text = label(bar);
            long second = firstResultThenSecond(activity, false, "immediate");
            export(activity, "feedback-sequence-immediate-before-assert");
            assertSame(bar, feedback(activity)); assertSame(ring, bar.getChildAt(0)); assertSame(text, label(bar));
            assertTrue(controller.tasks.current("select", second)); assertEquals(ACTIVATING, text.getText().toString());
            assertCompact(bar, true, 1);
        }
    }

    @Test public void secondSwitchAfterExpiredGoneResultUsesTheNewTextHeight() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
            MainActivity activity = life.get(); initialize(activity);
            firstResultThenSecond(activity, true, "expired"); export(activity, "feedback-sequence-expired-before-assert");
            assertCompact(feedback(activity), true, 1);
            long id = controller.tasks.running.get("select").id();
            controller.tasks.finish("select", id, "已切换"); traverse(activity, 48); record(activity, "expired-short-result");
            exportEvidence("feedback-sequence-expired-short-result"); assertCompact(feedback(activity), false, 1);
        }
    }

    @Test public void secondSwitchProgressChangesRemainCompactInFourRealMainActivityRenders() throws Exception {
        List<String> failures = new ArrayList<>();
        for (String theme : List.of("light", "dark")) for (boolean material : new boolean[]{true, false}) {
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).putBoolean("material", material).commit();
            String name = "feedback-second-switch-" + theme + "-" + (material ? "material" : "plain");
            try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
                MainActivity activity = life.get(); initialize(activity);
                long second = firstResultThenSecond(activity, false, name);
                export(activity, name);
                try { assertCompact(feedback(activity), true, 1); } catch (AssertionError failure) { failures.add(name + ": " + failure.getMessage()); }
                for (String update : List.of(LONG, SHORT, ACTIVATING, SHORT, LONG, ACTIVATING)) {
                    controller.tasks.progress("select", update); traverse(activity, 48); record(activity, name + ":progress:" + update);
                    try { assertCompact(feedback(activity), true, update.equals(LONG) ? -1 : 1); }
                    catch (AssertionError failure) { failures.add(name + ":progress:" + update + ": " + failure.getMessage()); }
                }
                controller.tasks.finish("select", second, SHORT); traverse(activity, 48); record(activity, name + ":finish-short");
                try { assertCompact(feedback(activity), false, 1); } catch (AssertionError failure) { failures.add(name + ":finish:" + failure.getMessage()); }
                exportEvidence(name);
                // Expire through the real UiTasks callback, preserving its implementation.
                traverse(activity, Math.max(0, controller.tasks.visibleUntil - SystemClock.elapsedRealtime()) + 32);
            }
        }
        assertTrue("Second-switch layout failures: " + failures, failures.isEmpty());
    }

    private long firstResultThenSecond(MainActivity activity, boolean expire, String prefix) throws Exception {
        long first = controller.tasks.begin("select", SHORT); assertTrue(first > 0);
        traverse(activity, 360); record(activity, prefix + ":first-pending-short"); assertCompact(feedback(activity), true, 1);
        String outcome = boundaryOutcome(feedback(activity));
        // pollControl displays its outcome while busy, then finishes the same outcome
        // after its terminal snapshot. The only width change is the real spinner edge.
        controller.tasks.progress("select", outcome); traverse(activity, 48); record(activity, prefix + ":outcome-still-pending");
        assertEquals("The terminal outcome wraps while the spinner is present", 2, label(feedback(activity)).getLineCount());
        controller.tasks.finish("select", first, outcome); traverse(activity, 48); record(activity, prefix + ":same-outcome-finished");
        assertEquals(View.GONE, feedback(activity).getChildAt(0).getVisibility());
        assertEquals("The identical outcome fits when the spinner releases its width", 1, label(feedback(activity)).getLineCount());
        if (expire) {
            traverse(activity, Math.max(0, controller.tasks.visibleUntil - SystemClock.elapsedRealtime()) + 32);
            record(activity, prefix + ":result-expired"); assertEquals(View.GONE, feedback(activity).getVisibility());
        }
        long second = controller.tasks.begin("select", ACTIVATING); assertTrue(second > first);
        traverse(activity, 360); record(activity, prefix + ":second-pending"); exportEvidence("feedback-sequence-" + prefix);
        return second;
    }

    private static String boundaryOutcome(FeedbackBar bar) {
        TextView label = label(bar); int narrow = label.getWidth();
        View ring = bar.getChildAt(0); ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) ring.getLayoutParams();
        int wide = narrow + ring.getWidth() + params.getMarginStart() + params.getMarginEnd();
        for (String candidate : List.of(
                "目标卡片已激活，卡片服务已返回本次切卡结果",
                "卡片服务已接受操作，正在核对目标卡片激活结果",
                "已收到目标卡片激活结果，请保持手机靠近读卡器",
                "已收到卡片激活结果，实际刷卡仍需读卡器验证",
                "目标卡片激活已完成，正在等待本次读卡器反馈",
                "目标卡片激活结果已返回，请继续靠近读卡器",
                "卡片已激活，当前卡片状态已完成更新")) {
            float width = label.getPaint().measureText(candidate);
            if (width > narrow + 2 && width < wide - 2) return candidate;
        }
        throw new AssertionError("No natural status sentence straddles the measured spinner width: narrow=" + narrow + " wide=" + wide);
    }

    private static void assertCompact(FeedbackBar bar, boolean pending, int expectedLines) {
        TextView label = label(bar); View ring = bar.getChildAt(0);
        String geometry = geometry(bar);
        assertEquals(geometry, View.VISIBLE, bar.getVisibility()); assertEquals(geometry, pending ? View.VISIBLE : View.GONE, ring.getVisibility());
        assertNotNull(geometry, label.getLayout());
        if (expectedLines > 0) assertEquals(geometry, expectedLines, label.getLineCount());
        assertEquals("No stale label measurement: " + geometry, label.getLayout().getHeight(), label.getMeasuredHeight());
        assertEquals("No stale text frame: " + geometry, label.getMeasuredHeight(), label.getHeight());
        int needed = Math.max(label.getLayout().getHeight(), pending ? ring.getHeight() : 0) + bar.getPaddingTop() + bar.getPaddingBottom();
        assertEquals("No stale multi-line feedback panel: " + geometry, needed, bar.getMeasuredHeight());
        assertEquals(geometry, bar.getMeasuredHeight(), bar.getHeight());
        assertEquals("Text block is centered: " + geometry, bar.getHeight() / 2f, (label.getTop() + label.getBottom()) / 2f, 1f);
        assertEquals(geometry, label.getText().length(), label.getLayout().getLineEnd(label.getLineCount() - 1));
    }
    private static String geometry(FeedbackBar bar) {
        TextView text = label(bar); return "text=" + text.getText() + " visibility=" + bar.getVisibility()
                + " spinner=" + bar.getChildAt(0).getVisibility() + " bar=" + bar.getWidth() + "x" + bar.getHeight()
                + "/measuredH=" + bar.getMeasuredHeight() + " label=" + text.getWidth() + "x" + text.getHeight()
                + "/measuredH=" + text.getMeasuredHeight() + "/layoutH=" + (text.getLayout() == null ? -1 : text.getLayout().getHeight())
                + "/lines=" + text.getLineCount() + "/top=" + text.getTop() + "/layoutRequested=" + bar.isLayoutRequested();
    }
    private void record(MainActivity activity, String step) throws Exception { evidence.add(step + " | " + geometry(feedback(activity))); }

    private static void initialize(MainActivity activity) {
        activity.navigate("cards", false); View root = content(activity);
        traverse(activity, 48);
        root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 48, 0, 48)).build());
        traverse(activity, 48);
    }
    private static void traverse(MainActivity activity, long milliseconds) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds));
        View root = content(activity); float density = activity.getResources().getDisplayMetrics().density;
        int width = Math.round(activity.getResources().getConfiguration().screenWidthDp * density);
        int height = Math.round(activity.getResources().getConfiguration().screenHeightDp * density);
        // Only the normal root pass is requested. Keep identical specs and framework
        // measurement caches; never forceLayout or directly measure feedback children.
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
    }
    private void export(MainActivity activity, String name) throws Exception {
        View root = content(activity); Bitmap image = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            root.draw(new Canvas(image)); File file = new File(directory(), name + ".png");
            try (FileOutputStream output = new FileOutputStream(file)) { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output)); }
            assertTrue(file.length() > 10000);
        } finally { image.recycle(); }
        exportEvidence(name);
    }
    private void exportEvidence(String name) throws Exception {
        Files.writeString(new File(directory(), name + ".txt").toPath(), String.join("\n", evidence) + "\n", StandardCharsets.UTF_8);
    }
    private static File directory() {
        String configured = System.getenv("NFC_UI_ARTIFACTS"); File directory = configured == null || configured.isBlank() ? new File("build/ui0926") : new File(configured);
        assertTrue(directory.isDirectory() || directory.mkdirs()); return directory;
    }
    private static View content(MainActivity activity) { return ((ViewGroup) activity.findViewById(android.R.id.content)).getChildAt(0); }
    private static FeedbackBar feedback(MainActivity activity) throws Exception {
        Field field = MainActivity.class.getDeclaredField("feedback"); field.setAccessible(true); return (FeedbackBar) field.get(activity);
    }
    private static TextView label(FeedbackBar bar) { return (TextView) bar.getChildAt(1); }
}
