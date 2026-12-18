package io.github.tinelese.nfccardcontrol;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ScrollView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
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

/** New navigation integration and production View rendering; all execution is cloud-only. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class AppearanceRender0925Test {
    private static final String A = "A000000001", B = "A000000002";
    private ProbeApp app;
    private ProbeController controller, original;
    private final Queue wallet = new Queue();
    private byte[] landscape;
    private int imported;
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable job) { jobs.add(job); }
    }

    @Before public void setup() throws Exception {
        app = (ProbeApp) RuntimeEnvironment.getApplication(); original = app.controller();
        app.getSharedPreferences(Ui.PREFS, 0).edit().clear().putString("theme", "light").putBoolean("material", true).commit();
        app.getSharedPreferences("card_appearance", 0).edit().clear().commit();
        controller = new ProbeController(app, wallet, new Queue(), new Queue(), new Queue(), new Queue(),
                new Queue(), new Queue(), new Queue(), new Queue(), new Queue(), new Queue());
        Field owner = ProbeApp.class.getDeclaredField("controller"); owner.setAccessible(true); owner.set(app, controller);
        controller.snapshot = UiRedesignTest.demo(); controller.connected = true; controller.message = "";
    }
    @After public void restore() throws Exception {
        Field owner = ProbeApp.class.getDeclaredField("controller"); owner.setAccessible(true); owner.set(app, original);
    }

    @Test public void theSoleHeroEntryReturnsPrimaryRoutesWithoutNfcOrOldNavigationStack() throws Exception {
        try (var main = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
            MainActivity activity = main.get(); activity.navigate("cards", false); layout(activity);
            View hero = required(activity, "current-card"), entry = required(activity, "card-appearance-edit");
            assertEquals(1, countTag(content(activity), "card-appearance-edit"));
            Rect bounds = relative(entry, hero);
            assertTrue(bounds.centerX() > hero.getWidth() / 2 && bounds.centerY() > hero.getHeight() / 2);
            assertTouchSize(entry); assertNull("The home entry is icon-only", UiRedesignTest.findText(entry, "外观"));
            assertNotNull(entry.getContentDescription()); assertTrue(entry.getContentDescription().toString().contains("外观"));
            for (String aid : List.of(A, B)) assertEquals(0, countTag(required(activity, "card:" + aid), "card-appearance-edit"));
            int commands = wallet.jobs.size(); long operation = (long) field(controller, "operation");
            View dock = required(activity, "main-dock"), dockBack = required(activity, "main-dock-back");
            for (String route : List.of("learning", "settings", "cards")) {
                activity.navigate("cards", false); layout(activity);
                assertTrue(required(activity, "card-appearance-edit").performClick());
                assertNull(shadowOf(activity).getNextStartedActivityForResult());
                assertEquals(CardAppearanceUi.PAGE, field(activity, "page"));
                assertSame(dock, field(activity, "dock")); assertSame(dockBack, field(activity, "dockBack"));
                idle(300); layout(activity); assertDock(activity);
                required(activity, "main-tab:" + route).performClick();
                idle(300); assertEquals(route, field(activity, "page"));
                assertTrue(((ArrayDeque<?>)field(activity, "back")).isEmpty());
                assertEquals(View.GONE, dockBack.getVisibility()); assertSame(dock, field(activity, "dock"));
            }
            assertEquals(commands, wallet.jobs.size()); assertEquals(operation, field(controller, "operation"));
        }
    }

    @Test public void appearanceUsesTheSameContentAndDockMotionAsOtherDetails() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = life.get();
            View dock = required(activity, "main-dock"), back = required(activity, "main-dock-back");
            int[] leading = new int[2];
            float[] alpha = new float[2];
            for (boolean editor : new boolean[]{false, true}) {
                activity.navigate(editor ? "cards" : "settings", false); layout(activity);
                if (editor) required(activity, "card-appearance-edit").performClick();
                else {
                    var detail = MainActivity.class.getDeclaredMethod("detail", String.class);
                    detail.setAccessible(true); detail.invoke(activity, "diagnostics");
                }
                for (int phase = 0; phase < 2; phase++) {
                    if (phase == 1) back.performClick();
                    var motion = (android.animation.ValueAnimator)field(activity, "dockMotion");
                    assertNotNull(motion); motion.setCurrentFraction(.35f);
                    assertSame(dock, field(activity, "dock")); assertEquals(View.VISIBLE, back.getVisibility());
                    assertTrue(back.getAlpha() > 0 && back.getAlpha() < 1);
                    var tabs = (View)field(activity, "tabs");
                    int margin = ((android.widget.FrameLayout.LayoutParams)tabs.getLayoutParams()).leftMargin;
                    assertTrue(margin > 0 && margin < Ui.dp(activity, 60));
                    assertEquals(2, ((ViewGroup)field(activity, "host")).getChildCount());
                    float x = AppearanceTestHost.scroll(activity).getTranslationX();
                    assertTrue(phase == 0 ? x > 0 : x < 0);
                    if (editor) { assertEquals(leading[phase], margin); assertEquals(alpha[phase], back.getAlpha(), .001f); }
                    else { leading[phase] = margin; alpha[phase] = back.getAlpha(); }
                    idle(320); layout(activity);
                }
                assertEquals(View.GONE, back.getVisibility());
                assertEquals(editor ? "cards" : "settings", field(activity, "page"));
            }
        }
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi")
    public void largeFontCropAndSaveStayInsideTheScrollViewportAboveTheIndependentDock() throws Exception {
        seedLandscape(); Bundle saved = importedState();
        Configuration config = new Configuration(app.getResources().getConfiguration()); config.fontScale = 1.5f;
        app.getResources().updateConfiguration(config, app.getResources().getDisplayMetrics());
        try (var life = AppearanceTestHost.create(saved).start().resume().visible()) {
            MainActivity activity = life.get(); awaitImages(); layout(activity); assertDock(activity);
            CardCropView crop = (CardCropView) required(activity, "appearance-crop");
            assertFullPhotoAndFrame(crop);
            assertNotNull(field(crop, "source"));
            View save = required(activity, "appearance-save-cover"), back = required(activity, "main-dock-back");
            assertNotSame(save, back); assertTouchSize(save); assertTouchSize(back);
            assertTrue(isDescendant(AppearanceTestHost.scroll(activity), save));
            assertFalse(isDescendant(required(activity, "main-dock"), save));
            ScrollView scroll = (ScrollView) AppearanceTestHost.scroll(activity);
            save.requestRectangleOnScreen(new Rect(0, 0, save.getWidth(), save.getHeight()), true); layout(activity);
            Rect visible = new Rect(); assertTrue(save.getGlobalVisibleRect(visible));
            Rect saveBounds = relative(save, content(activity)), scrollBounds = relative(scroll, content(activity));
            assertEquals("The entire save target remains touchable", save.getHeight(), visible.height());
            assertTrue(saveBounds.top >= scrollBounds.top && saveBounds.bottom <= scrollBounds.bottom);
            assertTrue(saveBounds.bottom <= relative(required(activity, "main-dock"), content(activity)).top);
            assertFalse(activity.isFinishing()); assertFalse(controller.tasks.active("select"));
        }
    }

    @Test public void allThemesAndMaterialsRenderTheActualHomeEditorAndPrivateImportCrop() throws Exception {
        seedLandscape(); int images = 0;
        for (String theme : List.of("light", "dark")) for (boolean material : new boolean[]{true, false}) {
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).putBoolean("material", material).commit();
            String mode = theme + "-" + (material ? "material" : "plain");
            try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
                life.get().navigate("cards", false); layout(life.get()); assertTouchSize(required(life.get(), "card-appearance-edit"));
                capture(life.get(), mode + "-home", 3); images++;
            }
            try (var life = AppearanceTestHost.create(editorIntent().getExtras()).start().resume().visible()) {
                layout(life.get()); assertDock(life.get()); assertNull(UiRedesignTest.findText(content(life.get()), "完成"));
                capture(life.get(), mode + "-editor", 1); images++;
            }
            Bundle saved = importedState();
            try (var life = AppearanceTestHost.create(saved).start().resume().visible()) {
                awaitImages(); layout(life.get()); assertDock(life.get());
                CardCropView crop = (CardCropView) required(life.get(), "appearance-crop");
                Bitmap source = (Bitmap) field(crop, "source"); assertNotNull(source); assertFalse(source.isRecycled());
                assertEquals(900, source.getWidth()); assertEquals(1200, source.getHeight());
                assertFullPhotoAndFrame(crop); assertEquals(1.15f, crop.state().zoom(), .001f);
                assertNotNull(required(life.get(), "appearance-save-cover"));
                assertFalse(isDescendant(required(life.get(), "main-dock"), required(life.get(), "appearance-save-cover")));
                capture(life.get(), mode + "-crop", 0); images++;
            }
        }
        assertEquals(12, images);
    }

    private Intent editorIntent() {
        return new Intent(app, MainActivity.class).putExtra("aid", A).putExtra("name", "公司")
                .putParcelableArrayListExtra("cards", new ArrayList<>(controller.cards()));
    }
    private Bundle importedState() throws Exception {
        Uri uri = Uri.parse("content://appearance-render-0925/photo/" + ++imported);
        shadowOf(app.getContentResolver()).registerInputStream(uri, new ByteArrayInputStream(landscape));
        String token = worker(() -> CardImageProcessor.persistImport(app, uri));
        Bundle saved = new Bundle(editorIntent().getExtras()); saved.putString("import", token); saved.putFloat("zoom", 1.15f);
        saved.putFloat("cropX", .03f); return saved;
    }
    private void seedLandscape() throws Exception {
        landscape = worker(() -> {
            Bitmap image = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(image); Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                paint.setShader(new LinearGradient(0, 0, 0, 900, 0xff87b9b8, 0xffecd2ac, Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, 1600, 900, paint); paint.setShader(null);
                paint.setColor(0xfff5dfb0); canvas.drawCircle(1210, 225, 106, paint);
                Path ridge = new Path(); ridge.moveTo(0, 480); ridge.lineTo(350, 195); ridge.lineTo(690, 505); ridge.lineTo(1090, 315);
                ridge.lineTo(1600, 520); ridge.lineTo(1600, 900); ridge.lineTo(0, 900); ridge.close(); paint.setColor(0xff657f80); canvas.drawPath(ridge, paint);
                ridge.reset(); ridge.moveTo(0, 650); ridge.cubicTo(470, 450, 930, 790, 1600, 490); ridge.lineTo(1600, 900); ridge.lineTo(0, 900); ridge.close();
                paint.setColor(0xff2d6261); canvas.drawPath(ridge, paint); paint.setColor(0xffd3b899); paint.setStrokeWidth(4);
                for (int y = 700; y < 900; y += 20) canvas.drawLine(600 - (y - 700), y, 1130 + (y - 700), y, paint);
                CardAppearanceStore.saveCover(app, A, image, "fill"); CardAppearanceStore.saveCover(app, B, image, "fit");
                // A portrait import makes complete-source visibility observable. The cover
                // above remains 16:9; this separate photo must not be pre-cropped by the UI.
                Bitmap portrait = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888);
                try {
                    Canvas photo = new Canvas(portrait); paint.setShader(new LinearGradient(0, 0, 0, 1200,
                            0xffbddfdf, 0xff143f3e, Shader.TileMode.CLAMP)); photo.drawRect(0, 0, 900, 1200, paint);
                    paint.setShader(null); photo.drawBitmap(image, null, new android.graphics.RectF(0, 350, 900, 856.25f), paint);
                    paint.setColor(0xfff5dfb0); photo.drawCircle(110, 100, 42, paint);
                    paint.setColor(0xffecddc2); photo.drawCircle(790, 1100, 42, paint);
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    assertTrue(portrait.compress(Bitmap.CompressFormat.PNG, 100, bytes)); return bytes.toByteArray();
                } finally { portrait.recycle(); }
            } finally { image.recycle(); }
        });
        CardAppearanceStore.setScene(app, A, "office");
    }
    private static <T> T worker(Callable<T> task) throws Exception {
        FutureTask<T> future = new FutureTask<>(task); Thread thread = new Thread(future, "AppearanceRender0925Fixture");
        thread.setDaemon(true); thread.start(); return future.get(20, TimeUnit.SECONDS);
    }
    private static void awaitImages() throws Exception { barrier(CardAppearanceUi.class, "IMAGES"); idle(32); }
    private static void barrier(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name); field.setAccessible(true);
        ((ExecutorService) field.get(null)).submit(() -> {}).get(20, TimeUnit.SECONDS);
    }
    private static void assertDock(Activity activity) {
        View root = content(activity), dock = required(activity, "main-dock"), scroll = AppearanceTestHost.scroll(activity);
        Rect dockBounds = relative(dock, root), scrollBounds = relative(scroll, root);
        assertTrue(dockBounds.top > root.getHeight() * .7f); assertTrue(scrollBounds.bottom <= dockBounds.top);
        assertTrue(dockBounds.bottom <= root.getHeight() - 48); assertFalse(isDescendant(scroll, dock));
        for (String tag : List.of("main-dock-back", "main-tab:cards", "main-tab:learning", "main-tab:settings")) {
            View item = required(activity, tag); assertTouchSize(item); assertTrue(isDescendant(dock, item));
            Rect bounds = relative(item, root); assertTrue(dockBounds.contains(bounds));
        }
        assertNull("Top Done must not compete with the bottom navigation", UiRedesignTest.findText(root, "完成"));
        assertEquals(1, countTag(root, "main-dock-back"));
    }
    private static void assertTouchSize(View view) {
        assertTrue("Touch target width >= 48dp: " + view.getTag(), view.getWidth() >= Ui.dp(view.getContext(), 48));
        assertTrue("Touch target height >= 48dp: " + view.getTag(), view.getHeight() >= Ui.dp(view.getContext(), 48));
    }
    private static void assertFullPhotoAndFrame(CardCropView crop) throws Exception {
        Bitmap source = (Bitmap) field(crop, "source"); assertNotNull(source);
        RectF image = crop.imageBounds(), frame = crop.cropFrame();
        assertTrue("The entire source stays inside the viewport", image.left >= -.1f && image.top >= -.1f
                && image.right <= crop.getWidth() + .1f && image.bottom <= crop.getHeight() + .1f);
        assertEquals("Source aspect is preserved", source.getWidth() / (float) source.getHeight(), image.width() / image.height(), .002f);
        assertTrue("The movable frame stays on the image", image.contains(frame));
        assertEquals("Only the crop frame is fixed to 16:9", 16f / 9f, frame.width() / frame.height(), .015f);
        assertEquals(16f / 9f, crop.crop().width() / crop.crop().height(), .015f);
        assertTrue("Portrait fixture includes source area outside the crop", frame.height() < image.height() * .7f);
    }
    private static void capture(Activity activity, String name, int expectedCovers) throws Exception {
        layout(activity); barrier(CardAppearanceStore.class, "READER"); idle(300); layout(activity);
        barrier(CardAppearanceStore.class, "READER"); idle(32); View root = content(activity);
        List<CardCoverDrawable> covers = new ArrayList<>(); covers(root, covers); assertEquals(expectedCovers, covers.size());
        for (CardCoverDrawable cover : covers) {
            CardAppearanceStore.Cover loaded = (CardAppearanceStore.Cover) field(cover, "cover");
            assertNotNull("Real async cover decoding must finish before export", loaded); assertFalse(loaded.image().isRecycled());
        }
        Bitmap raster = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            assertTrue(root.isAttachedToWindow()); root.draw(new Canvas(raster)); Set<Integer> colors = new HashSet<>(); int samples = 0, opaque = 0;
            for (int y = 0; y < raster.getHeight(); y += 9) for (int x = 0; x < raster.getWidth(); x += 9) {
                int pixel = raster.getPixel(x, y); colors.add(pixel); samples++; if (Color.alpha(pixel) > 240) opaque++;
            }
            assertTrue(opaque > samples * .9); assertTrue(colors.size() > 100);
            String configured = System.getenv("NFC_UI_ARTIFACTS"); File dir = configured == null || configured.isBlank() ? new File("build/ui0925") : new File(configured);
            assertTrue(dir.isDirectory() || dir.mkdirs()); File file = new File(dir, "appearance-" + name + ".png");
            try (FileOutputStream output = new FileOutputStream(file)) { assertTrue(raster.compress(Bitmap.CompressFormat.PNG, 100, output)); }
            assertTrue(file.length() > 10000);
        } finally { raster.recycle(); }
    }
    private static void covers(View root, List<CardCoverDrawable> found) {
        if (root.getBackground() instanceof CardCoverDrawable cover) found.add(cover);
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) covers(group.getChildAt(i), found);
    }
    private static void layout(Activity activity) {
        idle(250); View root = content(activity); float density = activity.getResources().getDisplayMetrics().density;
        int width = Math.round(activity.getResources().getConfiguration().screenWidthDp * density), height = Math.round(activity.getResources().getConfiguration().screenHeightDp * density);
        measure(root, width, height); root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 48, 0, 48)).build());
        measure(root, width, height); idle(32); measure(root, width, height); idle(32);
    }
    private static void measure(View root, int width, int height) {
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)); root.layout(0, 0, width, height);
    }
    private static Rect relative(View view, View root) { Rect result = new Rect(); view.getDrawingRect(result); ((ViewGroup) root).offsetDescendantRectToMyCoords(view, result); return result; }
    private static View content(Activity activity) { return ((ViewGroup) activity.findViewById(android.R.id.content)).getChildAt(0); }
    private static View required(Activity activity, String tag) { View view = content(activity).findViewWithTag(tag); assertNotNull(tag, view); return view; }
    private static Object field(Object owner, String name) throws Exception { Field f = owner.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(owner); }
    private static void idle(long ms) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); }
    private static int countTag(View view, String tag) {
        int count = tag.equals(view.getTag()) ? 1 : 0;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) count += countTag(group.getChildAt(i), tag); return count;
    }
    private static boolean isDescendant(View parent, View view) {
        if (parent == view) return true;
        if (parent instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) if (isDescendant(group.getChildAt(i), view)) return true; return false;
    }
}
