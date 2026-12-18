package io.github.tinelese.nfccardcontrol;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.widget.FrameLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class DailyRenderingTest {
    private static Object field(Object owner, String name) throws Exception {
        var f = owner.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(owner);
    }
    @Test @SuppressWarnings("unchecked")
    public void photoRedrawReusesGeometryUntilPhotoOrBoundsChange() throws Exception {
        var context = RuntimeEnvironment.getApplication();
        Bitmap first = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888);
        first.eraseColor(android.graphics.Color.RED);
        var drawable = new CardCoverDrawable(context, first, "fit", false);
        Bitmap screen = Bitmap.createBitmap(180, 100, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(screen);
        drawable.setBounds(0, 0, 160, 90); drawable.draw(canvas);
        int red = screen.getPixel(80, 45);
        Object area = field(drawable, "photoArea"), backdrop = field(drawable, "backdropArea"), shade = field(drawable, "shade");
        assertNotNull(area); assertNotNull(backdrop); assertNotNull(shade);
        for (int i = 0; i < 10; i++) drawable.draw(canvas);
        assertSame(area, field(drawable, "photoArea")); assertSame(backdrop, field(drawable, "backdropArea"));
        assertSame(shade, field(drawable, "shade")); assertEquals(red, screen.getPixel(80, 45));
        Bitmap replacement = Bitmap.createBitmap(90, 160, Bitmap.Config.ARGB_8888);
        replacement.eraseColor(android.graphics.Color.GREEN);
        var loaded = (java.util.function.Consumer<CardAppearanceStore.Cover>) field(drawable, "loaded");
        loaded.accept(new CardAppearanceStore.Cover(replacement, null, "fill", "new"));
        drawable.draw(canvas);
        assertNotSame(area, field(drawable, "photoArea")); assertNotEquals(red, screen.getPixel(80, 45));
        drawable.setBounds(10, 5, 170, 95); drawable.draw(canvas);
        assertNotSame(shade, field(drawable, "shade"));
    }
    @Test public void repeatedSwitchBindingKeepsMotionAndDetachSettlesTheThumb() throws Exception {
        try (var life = Robolectric.buildActivity(Activity.class).setup()) {
            var root = new FrameLayout(life.get()); life.get().setContentView(root);
            var toggle = new Ui.ToggleSwitch(life.get()); root.addView(toggle);
            toggle.setChecked(true);
            var motion = (ValueAnimator)field(toggle, "motion"); assertNotNull(motion);
            motion.setCurrentFraction(.35f);
            float inProgress = (float)field(toggle, "position");
            assertTrue(inProgress > 0 && inProgress < 1);
            toggle.setChecked(true);
            assertEquals(inProgress, (float)field(toggle, "position"), 0f);
            root.removeView(toggle); root.addView(toggle);
            assertEquals(1f, (float)field(toggle, "position"), 0f);
            toggle.setChecked(false);
            assertNotSame(motion, field(toggle, "motion"));
        }
    }
    @Test public void resourcesFollowThemeAndBoundsButAreReusedOnUnchangedDraws() throws Exception {
        var context = RuntimeEnvironment.getApplication();
        var prefs = context.getSharedPreferences(Ui.PREFS, 0);
        prefs.edit().putString("theme", "light").putBoolean("material", true).commit();
        Bitmap image = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image);
        Ui.Satin page = new Ui.Satin(context, false); page.setBounds(0, 0, 80, 60);
        page.draw(canvas); int light = image.getPixel(20, 20);
        Object gradient = field(page, "base"); assertNotNull(gradient);
        for (int i = 0; i < 10; i++) page.draw(canvas);
        assertSame(gradient, field(page, "base")); assertEquals(light, image.getPixel(20, 20));
        prefs.edit().putString("theme", "dark").commit(); page.draw(canvas);
        assertNotSame(gradient, field(page, "base")); assertNotEquals(light, image.getPixel(20, 20));
        Ui.Satin card = new Ui.Satin(context, true); card.setBounds(0, 0, 80, 60);
        card.draw(canvas); Object texture = field(card, "texture"); assertNotNull(texture);
        card.draw(canvas); assertSame(texture, field(card, "texture"));
        card.setBounds(20, 5, 100, 65); card.draw(canvas); assertNotSame(texture, field(card, "texture"));
    }
}
