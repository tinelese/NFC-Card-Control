package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class FeedbackLayout0925Test {
    private static final String ACTIVATING = "已连接真实服务，正在激活目标卡";
    private static final String LONG = "已连接真实服务，正在激活目标卡，请保持手机靠近读卡器。"
            + "当前仍在等待卡片服务返回结果；卡片激活与读卡器确认分别记录，请勿重复提交。";

    private static UiTasks tasks(String text) {
        UiTasks state = new UiTasks(new Handler(Looper.getMainLooper()), () -> {});
        state.begin("select", text);
        idle(180);
        return state;
    }

    private static FeedbackBar bar(Context context, UiTasks state) {
        FeedbackBar bar = new FeedbackBar(context);
        bar.bind(state);
        idle(180);
        return bar;
    }

    private static void measure(View view, int width) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
    }

    private static TextView label(FeedbackBar bar) { return (TextView) bar.getChildAt(1); }

    private static void assertCompactAndCentered(FeedbackBar bar) {
        TextView label = label(bar);
        View progress = bar.getChildAt(0);
        int content = Math.max(progress.getVisibility() == View.GONE ? 0 : progress.getHeight(), label.getHeight());
        assertEquals("Height follows measured contents, never a fixed multi-line box",
                content + bar.getPaddingTop() + bar.getPaddingBottom(), bar.getHeight());
        assertEquals("Text has no empty minimum-height rows", label.getLayout().getHeight(), label.getHeight());
        assertEquals(bar.getHeight() / 2f, (label.getTop() + label.getBottom()) / 2f, 1f);
        if (progress.getVisibility() == View.VISIBLE)
            assertEquals((progress.getTop() + progress.getBottom()) / 2f,
                    (label.getTop() + label.getBottom()) / 2f, 1f);
        assertTrue(label.getRight() <= bar.getWidth() - bar.getPaddingRight());
        assertEquals(label.getText().length(), label.getLayout().getLineEnd(label.getLineCount() - 1));
        for (int line = 0; line < label.getLineCount(); line++)
            assertEquals("No critical status text is ellipsized", 0, label.getLayout().getEllipsisCount(line));
    }

    @Test public void actualActivationSentenceAndShortStatusUseContentHeight() {
        try (var life = Robolectric.buildActivity(Activity.class).create().visible()) {
            Activity activity = life.get();
            for (String text : new String[]{"正在切卡", ACTIVATING}) {
                FeedbackBar bar = bar(activity, tasks(text));
                FrameLayout root = new FrameLayout(activity);
                root.addView(bar, new FrameLayout.LayoutParams(-1, -2));
                activity.setContentView(root);
                measure(bar, Ui.dp(activity, 364));
                assertEquals(1, label(bar).getLineCount());
                assertCompactAndCentered(bar);
                assertTrue(bar.getHeight() <= Ui.dp(activity, 48));
                assertEquals(Ui.dp(activity, 16), bar.getPaddingLeft());
                assertEquals(Ui.dp(activity, 12), bar.getPaddingTop());
            }
        }
    }

    @Test public void narrowLargeFontWrapsTheFullStatusWithoutSpareRowsOrClipping() {
        try (var life = Robolectric.buildActivity(Activity.class).create().visible()) {
            Configuration config = new Configuration(life.get().getResources().getConfiguration());
            config.fontScale = 1.8f;
            Context large = life.get().createConfigurationContext(config);
            FeedbackBar bar = bar(large, tasks(LONG));
            measure(bar, Ui.dp(large, 272));
            assertTrue(label(bar).getLineCount() > 3);
            assertCompactAndCentered(bar);
            assertEquals(LONG, label(bar).getText().toString());
            assertEquals(View.VISIBLE, bar.getChildAt(0).getVisibility());
        }
    }

    @Test public void repeatedReconciliationAndCompletionKeepLiveChildrenAndStableGeometry() {
        try (var life = Robolectric.buildActivity(Activity.class).create().visible()) {
            Activity activity = life.get();
            UiTasks state = tasks(ACTIVATING);
            FeedbackBar bar = bar(activity, state);
            measure(bar, Ui.dp(activity, 364));
            View progress = bar.getChildAt(0); TextView text = label(bar);
            int height = bar.getHeight(), top = text.getTop();
            for (int round = 0; round < 15; round++) {
                FeedbackBar next = new FeedbackBar(activity); next.bind(state);
                Ui.update(bar, next);
                measure(bar, Ui.dp(activity, 364));
                assertSame(progress, bar.getChildAt(0)); assertSame(text, label(bar));
                assertEquals(height, bar.getHeight()); assertEquals(top, text.getTop());
                assertCompactAndCentered(bar);
            }
            state.finish("select", state.running.get("select").id(), "已收到卡片激活结果");
            bar.bind(state); measure(bar, Ui.dp(activity, 364));
            assertEquals(View.GONE, progress.getVisibility());
            assertCompactAndCentered(bar);
            assertEquals("已收到卡片激活结果", text.getText().toString());
        }
    }

    @Test public void narrowStatusDoesNotPushNeighborActionOutsideTheRow() {
        try (var life = Robolectric.buildActivity(Activity.class).create().visible()) {
            Activity activity = life.get();
            LinearLayout row = new LinearLayout(activity);
            row.setGravity(Gravity.CENTER_VERTICAL); row.setBaselineAligned(false);
            FeedbackBar bar = bar(activity, tasks(LONG));
            row.addView(bar, new LinearLayout.LayoutParams(0, -2, 1));
            Button action = Ui.button(activity, "查看", () -> {});
            row.addView(action, new LinearLayout.LayoutParams(Ui.dp(activity, 64), -2));
            activity.setContentView(row);
            measure(row, Ui.dp(activity, 320));
            assertTrue(action.getLeft() >= bar.getRight());
            assertEquals(row.getWidth(), action.getRight());
            assertTrue(label(bar).getWidth() > 0);
            assertCompactAndCentered(bar);
            // Production feedback remains passive; it does not acquire an action or consume taps.
            MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 5, 5, 0);
            try { assertFalse(bar.dispatchTouchEvent(down)); }
            finally { down.recycle(); }
        }
    }

    @Test public void captureFourRealProgressLayouts() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        String oldTheme = Ui.theme(app); boolean oldMaterial = Ui.material(app);
        try {
            for (String theme : new String[]{"light", "dark"}) for (boolean material : new boolean[]{true, false}) {
                app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme)
                        .putBoolean("material", material).commit();
                try (var life = Robolectric.buildActivity(Activity.class).create().visible()) {
                    Activity activity = life.get(); Ui.prepare(activity);
                    LinearLayout root = Ui.column(activity);
                    root.setBackground(new Ui.Satin(activity, false));
                    root.setPadding(Ui.dp(activity, 24), Ui.dp(activity, 28), Ui.dp(activity, 24), Ui.dp(activity, 32));
                    root.addView(Ui.title(activity, "切卡状态提示", 24)); Ui.gap(root, 22);
                    root.addView(Ui.muted(activity, "实际激活阶段", 13)); Ui.gap(root, 8);
                    FeedbackBar normal = bar(activity, tasks(ACTIVATING)); root.addView(normal);
                    Ui.gap(root, 24); root.addView(Ui.muted(activity, "短状态", 13)); Ui.gap(root, 8);
                    FeedbackBar shortBar = bar(activity, tasks("正在切卡")); root.addView(shortBar);
                    Ui.gap(root, 24); root.addView(Ui.muted(activity, "长状态完整换行", 13)); Ui.gap(root, 8);
                    FeedbackBar longBar = bar(activity, tasks(LONG)); root.addView(longBar);
                    Ui.gap(root, 24); root.addView(Ui.muted(activity, "大字体 · 1.8 倍", 13)); Ui.gap(root, 8);
                    Configuration config = new Configuration(activity.getResources().getConfiguration()); config.fontScale = 1.8f;
                    FeedbackBar large = bar(activity.createConfigurationContext(config), tasks(ACTIVATING)); root.addView(large);
                    activity.setContentView(root); idle(250);
                    measure(root, Ui.dp(activity, 412));
                    for (FeedbackBar item : new FeedbackBar[]{normal, shortBar, longBar, large}) assertCompactAndCentered(item);
                    Bitmap image = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
                    try {
                        root.draw(new Canvas(image));
                        assertTrue(Color.alpha(image.getPixel(image.getWidth() / 2, 5)) > 240);
                        String configured = System.getenv("NFC_UI_ARTIFACTS");
                        File directory = configured == null || configured.isBlank() ? new File("build/ui0925") : new File(configured);
                        assertTrue(directory.isDirectory() || directory.mkdirs());
                        File file = new File(directory, "feedback-" + theme + "-" + (material ? "material" : "plain") + ".png");
                        try (FileOutputStream output = new FileOutputStream(file)) {
                            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output));
                        }
                        assertTrue(file.length() > 5000);
                    } finally { image.recycle(); }
                }
            }
        } finally {
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", oldTheme)
                    .putBoolean("material", oldMaterial).commit();
        }
    }

    private static void idle(long millis) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }
}
