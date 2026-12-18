package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.graphics.Rect;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

/** Replay data-only empty -> first daily record updates in the attached Activity. */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningRows0816Test {
    private static final String NAME = "北门";
    private static final String SUMMARY = "首次现场关联，可用于下次匹配";

    private static void records(MainActivity activity, int count) throws Exception {
        ProbeController controller = ((ProbeApp) activity.getApplication()).controller();
        Bundle smart = UiState.child(controller.snapshot, "smart");
        ArrayList<Bundle> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Bundle row = new Bundle();
            row.putString("id", "observation:row-" + i);
            row.putString("kind", "radio");
            row.putString("status", "active");
            row.putLong("revision", 1);
            row.putString("aid", "A00000000" + (i + 1));
            row.putString("name", i == 0 ? NAME : "车位 " + i);
            row.putString("summary", SUMMARY);
            row.putString("detail", "现场关联已保存；刷卡结果未知");
            row.putString("source", "ASSOCIATION");
            row.putLong("wall", System.currentTimeMillis() - i * 60000);
            rows.add(row);
        }
        rows.sort(java.util.Comparator.comparingLong(row -> row.getLong("wall")));
        smart.putParcelableArrayList("learningRows", rows);
        smart.putInt("browserRadioCount", count);
        smart.putInt("browserProtocolCount", 0);
        smart.putInt("browserPendingCount", 0);
        Method render = MainActivity.class.getDeclaredMethod("render");
        render.setAccessible(true);
        render.invoke(activity);
    }

    private static ScrollView viewport(MainActivity activity) throws Exception {
        Field field = MainActivity.class.getDeclaredField("scroll");
        field.setAccessible(true);
        return (ScrollView) field.get(activity);
    }

    private static LinearLayout assertReadable(MainActivity activity, String shot) throws Exception {
        UiRedesignTest.capture(activity, "0816-" + shot);
        View root = activity.getWindow().getDecorView();
        TextView name = (TextView) UiRedesignTest.findText(root, NAME);
        assertNotNull("Automatic record is published", name);
        LinearLayout words = (LinearLayout) name.getParent();
        LinearLayout row = (LinearLayout) words.getParent();
        assertTrue("Card name must have measured width", name.getWidth() > 0);
        assertTrue("Card name must be visible inside the row", visibleInside(row, name));
        View summary = UiRedesignTest.findText(words, SUMMARY);
        assertNotNull(summary);
        assertTrue("Record description must be visible inside the row", visibleInside(row, summary));
        assertEquals("Record stays horizontal", LinearLayout.HORIZONTAL, row.getOrientation());
        assertTrue("No oversized blank row", row.getHeight() < Ui.dp(activity, 125));
        return row;
    }

    private static boolean visibleInside(ViewGroup parent, View child) {
        Rect bounds = new Rect();
        if (!child.getGlobalVisibleRect(bounds) || bounds.width() <= 0 || bounds.height() <= 0) return false;
        child.getDrawingRect(bounds);
        parent.offsetDescendantRectToMyCoords(child, bounds);
        return bounds.width() > 0 && bounds.left >= 0 && bounds.right <= parent.getWidth()
                && bounds.top >= 0 && bounds.bottom <= parent.getHeight();
    }

    private void firstAfterEmpty(String theme, boolean material, float font) throws Exception {
        RuntimeEnvironment.setFontScale(font);
        RuntimeEnvironment.getApplication().getSharedPreferences(Ui.PREFS, 0).edit()
                .putString("theme", theme).putBoolean("material", material).commit();
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            UiRedesignTest.setDemo(activity);
            records(activity, 0);
            activity.navigate("learning", false);
            UiRedesignTest.capture(activity, "0816-" + theme + "-empty-" + font);
            ScrollView scroll = viewport(activity);
            View body = scroll.getChildAt(0);
            records(activity, 1);
            assertReadable(activity, theme + "-first-" + material + "-" + font);
            assertSame("Keep the viewport, without a page refresh animation", scroll, viewport(activity));
            assertSame(body, scroll.getChildAt(0));
        }
    }

    @Test public void firstAutomaticRecordFromEmptyIsReadableInLightMaterial() throws Exception {
        firstAfterEmpty("light", true, 1f);
    }
    @Test public void firstAutomaticRecordFromEmptyIsReadableInDarkMaterial() throws Exception {
        firstAfterEmpty("dark", true, 1f);
    }
    @Test public void firstAutomaticRecordFromEmptyIsReadableWithoutMaterial() throws Exception {
        firstAfterEmpty("light", false, 1f);
    }
    @Test @Config(qualifiers = "w320dp-h740dp-xhdpi")
    public void firstAutomaticRecordFitsCompactScreen() throws Exception {
        firstAfterEmpty("light", false, 1f);
    }
    @Test public void firstAutomaticRecordIncludesTimeBelowTextWithLargeFont() throws Exception {
        firstAfterEmpty("dark", false, 1.4f);
    }
    @Test public void initiallyPopulatedPageIsReadableControl() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            UiRedesignTest.setDemo(activity);
            records(activity, 1);
            activity.navigate("learning", false);
            assertReadable(activity, "initially-populated-control");
        }
    }
    @Test public void clearRelearnAndDetailsKeepReadableRowsAndCurrentAction() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get();
            UiRedesignTest.setDemo(activity);
            records(activity, 1);
            activity.navigate("learning", false);
            assertReadable(activity, "cycle-initial");
            records(activity, 0);
            UiRedesignTest.capture(activity, "0816-cycle-cleared");
            assertNotNull(UiRedesignTest.findText(activity.getWindow().getDecorView(), "等待新的学习记录"));
            assertNull(UiRedesignTest.findText(activity.getWindow().getDecorView(), NAME));
            records(activity, 1);
            LinearLayout row = assertReadable(activity, "cycle-relearned");
            row.performClick();
            UiInteractions072Test.idle(300);
            Field route = MainActivity.class.getDeclaredField("page"); route.setAccessible(true);
            assertTrue(((String) route.get(activity)).startsWith("learning_record:"));
            UiRedesignTest.findDescription(activity.getWindow().getDecorView(), "返回上一级").performClick();
            UiInteractions072Test.idle(300);
            records(activity, 3);
            assertReadable(activity, "cycle-multiple");
            View link = UiRedesignTest.findText(activity.getWindow().getDecorView(), "查看学习详情");
            ((View) link.getParent()).performClick();
            assertReadable(activity, "cycle-expanded");
            records(activity, 0);
            records(activity, 1);
            assertReadable(activity, "cycle-expanded-relearned");
        }
    }
}
