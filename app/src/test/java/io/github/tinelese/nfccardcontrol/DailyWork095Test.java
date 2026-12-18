package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class DailyWork095Test {
    private static ExpansionLayout section(Activity activity, boolean open) {
        var section = new ExpansionLayout(activity, open);
        if (open) {
            TextView label = new TextView(activity);
            label.setText("原始资料");
            section.addView(label, -1, 200);
        }
        return section;
    }

    private static ValueAnimator motion(ExpansionLayout section) throws Exception {
        return (ValueAnimator) UiLifecycle091Test.field(section, "motion");
    }

    @Test public void collapseRetainsFramesAndRapidReopenKeepsTheAttachedControl() throws Exception {
        try (var life = Robolectric.buildActivity(Activity.class).setup().visible()) {
            Activity activity = life.get();
            var host = new FrameLayout(activity);
            activity.setContentView(host);
            var section = section(activity, true);
            host.addView(section);
            View label = section.getChildAt(0);
            Ui.update(section, section(activity, false));
            Ui.update(section, section(activity, false));
            assertSame(label, section.getChildAt(0));
            motion(section).setCurrentFraction(.5f);
            section.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            assertTrue(section.getMeasuredHeight() > 0 && section.getMeasuredHeight() < 200);
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                    section.getImportantForAccessibility());
            Ui.update(section, section(activity, true));
            motion(section).end();
            assertSame(label, section.getChildAt(0));
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, section.getImportantForAccessibility());
            Ui.update(section, section(activity, false));
            motion(section).end();
            assertEquals(0, section.getChildCount());
            Ui.update(section, section(activity, true));
            assertEquals("原始资料", ((TextView) section.getChildAt(0)).getText().toString());
            Ui.update(section, section(activity, false));
            host.removeView(section);
            assertEquals(0, section.getChildCount());
        }
    }

    @Test public void replacingTheArchiveDuringCollapseImmediatelyRetiresItsHistory() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            var activity = life.get();
            UiRedesignTest.setDemo(activity);
            var controller = ((ProbeApp) activity.getApplication()).controller();
            var smart = controller.snapshot.getBundle("smart");
            var rows = new ArrayList<android.os.Bundle>();
            for (int i = 0; i < 8; i++) rows.add(UiLifecycle091Test.row("observation:prior-" + i, 1, "active"));
            smart.putParcelableArrayList("learningRows", rows);
            activity.navigate("learning_detail", false);
            var host = activity.getWindow().getDecorView();
            var details = (ExpansionLayout) host.findViewWithTag("learning-inline");
            assertNotNull(details.findViewWithTag("learning-row:observation:prior-0"));
            var toggle = MainActivity.class.getDeclaredMethod("toggleLearningDetails");
            toggle.setAccessible(true);
            toggle.invoke(activity);
            assertNotNull(details.findViewWithTag("learning-row:observation:prior-0"));
            var replacement = new android.os.Bundle(controller.snapshot);
            replacement.putString("generation", "replacement-wallet");
            replacement.putBundle("smart", UiLifecycle091Test.smart());
            var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", android.os.Bundle.class);
            accept.setAccessible(true);
            accept.invoke(controller, replacement);
            var render = MainActivity.class.getDeclaredMethod("render");
            render.setAccessible(true);
            render.invoke(activity);
            assertNull(host.findViewWithTag("learning-row:observation:prior-0"));
        }
    }

    private static class Posts extends Handler {
        int now, later;
        Posts() { super(Looper.getMainLooper()); }
        @Override public boolean sendMessageAtTime(Message message, long time) {
            if (time > SystemClock.uptimeMillis()) later++;
            else now++;
            return super.sendMessageAtTime(message, time);
        }
    }

    @Test public void idleArchiveLanesDoNotPostAnAdmissionDeadlineOrAnEmptyDrain() throws Exception {
        var f = new UiLifecycle091Test.Fixture();
        var posts = new Posts();
        var field = ProbeController.class.getDeclaredField("main");
        field.setAccessible(true);
        // The physical lanes keep their own original handler and real response deadlines.
        field.set(f.controller, posts);
        var results = new ArrayList<String>();
        f.controller.learningRead("record", UiLifecycle091Test.A, r -> results.add(r.getString("code")));
        f.reads.runOne();
        f.controller.learningAction(UiLifecycle091Test.A, "revoke", 1, r -> results.add(r.getString("code")));
        f.actions.runOne();
        assertEquals(List.of("OK", "OK"), results);
        assertEquals(0, posts.later);
        assertEquals(0, posts.now);

        f.controller.learningRead("record", UiLifecycle091Test.A, r -> results.add(r.getString("code")));
        f.controller.learningRead("record", UiLifecycle091Test.B, r -> results.add(r.getString("code")));
        f.controller.learningAction(UiLifecycle091Test.A, "restore", 2, r -> results.add(r.getString("code")));
        f.controller.learningAction(UiLifecycle091Test.B, "revoke", 1, r -> results.add(r.getString("code")));
        assertEquals(2, posts.later);
        UiLifecycle091Test.idle(21000);
        assertEquals(1, f.reads.jobs.size());
        assertEquals(1, f.actions.jobs.size());
        assertEquals(3, java.util.Collections.frequency(results, "TIMEOUT"));
        assertEquals(1, java.util.Collections.frequency(results, "NOT_SENT"));
        f.reads.runOne();
        f.actions.runOne();
        assertEquals(6, results.size());
        assertEquals(0, posts.now);
    }
}
