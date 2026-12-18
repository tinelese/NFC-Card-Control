package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.*;
import java.io.*;
import java.util.ArrayList;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class LearningPresentation083Test {
    private Bitmap draw(Drawable drawable) {
        drawable.setBounds(0, 0, 824, 200);
        Bitmap bitmap = Bitmap.createBitmap(824, 200, Bitmap.Config.ARGB_8888);
        drawable.draw(new Canvas(bitmap));
        return bitmap;
    }
    @After public void reset() { HyperMaterial.testBackend(null); }

    @Test public void bannerPixelsStayStableAcrossRepeatedFramesInEveryThemeAndMaterialMode() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        for (String theme : new String[]{"dark", "light"}) for (boolean nativeLayer : new boolean[]{false, true}) {
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).commit();
            var surface = new Ui.BannerSurface(app, nativeLayer);
            Bitmap first = draw(surface);
            for (int frame = 0; frame < 12; frame++) {
                Bitmap next = draw(surface);
                assertTrue(theme + "/" + nativeLayer + " changed after redraw " + frame, first.sameAs(next));
                next.recycle();
            }
            String path = System.getenv("NFC_UI_SHOTS");
            if (path != null) try (var out = new FileOutputStream(new File(path, "083-banner-" + theme + "-" + nativeLayer + ".png"))) {
                first.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
            first.recycle();
        }
    }
    @Test public void bannerDrawableAlphaAppliesToAllPassesAndCanBeRestored() {
        var app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", "dark").commit();
        var surface = new Ui.BannerSurface(app, true);
        Bitmap opaque = draw(surface);
        surface.setAlpha(0); Bitmap invisible = draw(surface);
        assertEquals(0, invisible.getPixel(150, 80)); assertEquals(0, invisible.getPixel(750, 150));
        surface.setAlpha(128); Bitmap half = draw(surface), repeat = draw(surface);
        assertTrue(half.sameAs(repeat)); assertTrue(Color.alpha(half.getPixel(150, 80)) < Color.alpha(opaque.getPixel(150, 80)));
        surface.setAlpha(255); Bitmap restored = draw(surface); assertTrue(opaque.sameAs(restored));
        opaque.recycle(); invisible.recycle(); half.recycle(); repeat.recycle(); restored.recycle();
    }
    @Test public void revealFramesKeepChildrenLaidOutAndRemeasureChangedContent() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        try (var life = Robolectric.buildActivity(android.app.Activity.class).setup()) {
            var panel = new ExpansionLayout(life.get(), false);
            int[] reads = {0}, height = {45};
            View child = new View(app) {
                @Override public ViewGroup.LayoutParams getLayoutParams() {
                    reads[0]++;
                    return super.getLayoutParams();
                }
                @Override protected void onMeasure(int w, int h) {
                    setMeasuredDimension(MeasureSpec.getSize(w), height[0]);
                }
            };
            panel.addView(child, new android.widget.LinearLayout.LayoutParams(-1, -2));
            life.get().setContentView(panel);
            int w = View.MeasureSpec.makeMeasureSpec(245, View.MeasureSpec.EXACTLY);
            int h = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            panel.measure(w,h); panel.layout(0,0,245,0);
            assertEquals(245, child.getWidth()); assertEquals(45, child.getHeight());
            panel.expand(true);
            var motionField = ExpansionLayout.class.getDeclaredField("motion");
            motionField.setAccessible(true);
            var motion = (android.animation.ValueAnimator) motionField.get(panel);
            assertNotNull(motion);
            int lookups = 0;
            for (int i = 1; i <= 20; i++) {
                motion.setCurrentFraction(i / 20f);
                reads[0] = 0;
                panel.measure(w,h);
                lookups += reads[0];
                panel.layout(0,0,245,panel.getMeasuredHeight());
            }
            assertEquals(45,panel.getHeight());
            motion.setCurrentFraction(.9f);
            height[0] = 91; child.requestLayout();
            panel.measure(w,h); panel.layout(0,0,245,panel.getMeasuredHeight());
            assertEquals(91,child.getHeight());
            motion.setCurrentFraction(1f);
            int narrow = View.MeasureSpec.makeMeasureSpec(173, View.MeasureSpec.EXACTLY);
            panel.measure(narrow,h); panel.layout(0,0,173,panel.getMeasuredHeight());
            assertEquals(173,child.getWidth()); assertEquals(91,panel.getHeight());
            System.out.printf("DAILY reveal measure_layout_param_reads=%d frames=20%n", lookups);
            assertEquals(0, lookups);
        }
    }

    @Test public void bannerReusesItsBaseGradientAndTracksMovingBoundsAndTheme() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var shades = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Shader, Boolean>());
        Canvas observer = new Canvas() {
            @Override public void drawRoundRect(RectF r, float rx, float ry, Paint paint) {
                if (paint.getShader() != null) shades.add(paint.getShader());
            }
        };
        var surface = new Ui.BannerSurface(app, true);
        surface.setBounds(0, 0, 230, 83);
        for (int i = 0; i < 100; i++) surface.draw(observer);
        int gradients = shades.size();
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        for (boolean layer : new boolean[]{false, true}) {
            surface = new Ui.BannerSurface(app, layer);
            for (String theme : new String[]{"dark","light","dark"}) {
                app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).commit();
                for (int offset : new int[]{0,14,5}) for (int alpha : new int[]{255,80,0,211}) {
                    surface.setBounds(offset, 2, 134+offset, 63+offset);
                    surface.setAlpha(alpha);
                    Bitmap bitmap = Bitmap.createBitmap(166, 94, Bitmap.Config.ARGB_8888);
                    surface.draw(new Canvas(bitmap));
                    java.nio.ByteBuffer bytes = java.nio.ByteBuffer.allocate(bitmap.getByteCount());
                    bitmap.copyPixelsToBuffer(bytes); digest.update(bytes.array()); bitmap.recycle();
                }
            }
        }
        StringBuilder fingerprint = new StringBuilder();
        for (byte n : digest.digest()) fingerprint.append(String.format(java.util.Locale.ROOT, "%02x", n & 255));
        System.out.printf("DAILY banner gradients=%d of=100 images=72 sha256=%s%n", gradients, fingerprint);
        assertEquals(1, gradients);
    }

    private View banner(View view) {
        if (view.getBackground() instanceof Ui.BannerSurface) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View found = banner(group.getChildAt(i)); if (found != null) return found;
        }
        return null;
    }
    @Test public void darkNativeBannerSurvivesActualInlineExpansionAndCollapseWithoutChangingPages() throws Exception {
        HyperMaterial.testBackend(new HyperMaterial.Backend() {
            public void enable(View view, int radius, boolean dark) {}
            public void clear(View view) {}
        });
        HyperMaterial.testSystemReader(Runnable::run, c -> new HyperMaterial.SystemState(true, 0));
        RuntimeEnvironment.getApplication().getSharedPreferences(Ui.PREFS, 0).edit()
            .putString("theme", "dark").putBoolean("material", true).commit();
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity activity = life.get(); UiRedesignTest.setDemo(activity);
            activity.navigate("learning", false); UiInteractions072Test.idle(300);
            View original = banner(activity.getWindow().getDecorView()); assertNotNull(original);
            assertTrue(((Ui.BannerSurface)original.getBackground()).nativeLayer);
            Bitmap before = draw(original.getBackground());
            for (String label : new String[]{"查看学习详情", "收起学习详情", "查看学习详情"}) {
                View link = UiRedesignTest.findText(activity.getWindow().getDecorView(), label); assertNotNull(link);
                ((View)link.getParent()).performClick(); UiInteractions072Test.idle(400);
                View current = banner(activity.getWindow().getDecorView()); assertSame(original, current);
                Bitmap after = draw(current.getBackground()); assertTrue(label, before.sameAs(after)); after.recycle();
            }
            UiRedesignTest.capture(activity, "083-dark-learning-expanded"); before.recycle();
        }
    }
    @Test public void emptyAuthoritativeRowsNeverResurrectOldTraceAfterCorrectionOrClear() {
        Bundle smart = new Bundle(); smart.putParcelableArrayList("learningRows", new ArrayList<Bundle>());
        smart.putString("learningTrace", "25s #1 Old card · REPORTED · 旧观察");
        assertTrue(UiState.learningRows(smart, 3).isEmpty());
        smart.remove("learningRows"); assertTrue(UiState.learningRows(smart, 3).isEmpty());
    }
}
