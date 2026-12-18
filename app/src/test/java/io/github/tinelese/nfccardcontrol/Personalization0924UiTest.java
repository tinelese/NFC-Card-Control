package io.github.tinelese.nfccardcontrol;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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

/** Presentation integration, with real native raster output and no card-service execution. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class Personalization0924UiTest {
    private static final String A = "A000000001", B = "A000000002";
    private ProbeApp app;
    private ProbeController original, controller;
    private final Queue wallet = new Queue();

    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable command) { jobs.add(command); }
    }

    @Before public void setup() throws Exception {
        app = (ProbeApp) RuntimeEnvironment.getApplication();
        app.getSharedPreferences(Ui.PREFS, 0).edit().clear().putString("theme", "light").putBoolean("material", true).commit();
        app.getSharedPreferences("card_appearance", 0).edit().clear().commit();
        original = app.controller();
        controller = new ProbeController(app, wallet, new Queue(), new Queue(), new Queue(), new Queue(),
                new Queue(), new Queue(), new Queue(), new Queue(), new Queue(), new Queue());
        set(app, "controller", controller);
        controller.snapshot = demo(); controller.connected = true; controller.message = "";
        controller.snapshotAt = SystemClock.elapsedRealtime();
    }

    @After public void restoreController() throws Exception { set(app, "controller", original); }

    private static Bundle demo() {
        Bundle snapshot = UiRedesignTest.demo();
        ArrayList<Bundle> rows = snapshot.getBundle("smart").getParcelableArrayList("learningRows", Bundle.class);
        // The shared visual fixture predates per-AID scene icons. Keep names deliberately
        // misleading here: personalized icons must follow identity, not a name heuristic.
        for (int index = 0; index < rows.size(); index++) {
            rows.get(index).putString("aid", index == 1 ? B : A);
            rows.get(index).putString("name", index == 1 ? "公司" : "小区");
        }
        return snapshot;
    }

    @Test public void onlyTheCurrentHeroOpensTheProjectedEditorWithoutSelectingAnyCard() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
            MainActivity activity = life.get(); activity.navigate("cards", false); layout(activity);
            View root = content(activity), hero = tag(root, "current-card"), edit = tag(root, "card-appearance-edit");
            assertNotNull(hero); assertNotNull(edit); assertEquals(1, countTag(root, "card-appearance-edit"));
            assertTrue(isDescendant(hero, edit));
            assertTrue("The edit target keeps its 48dp hit area", edit.getHeight() >= Ui.dp(activity, 48));
            Rect editBounds = new Rect(); edit.getDrawingRect(editBounds);
            ((ViewGroup) hero).offsetDescendantRectToMyCoords(edit, editBounds);
            assertTrue("The sole edit action is in the hero's lower right", editBounds.centerX() > hero.getWidth() / 2
                    && editBounds.centerY() > hero.getHeight() / 2);
            for (String aid : List.of(A, B)) assertNoEditor(tag(root, "card:" + aid));
            int commands = wallet.jobs.size(); long operation = (long) field(controller, "operation");
            assertTrue(edit.performClick());
            assertNull(shadowOf(activity).getNextStartedActivity());
            Bundle state = new Bundle(); life.saveInstanceState(state);
            Bundle editor = state.getBundle("appearance"); assertNotNull(editor);
            assertEquals(A, editor.getString("aid")); assertEquals("公司", editor.getString("name"));
            ArrayList<Bundle> cards = editor.getParcelableArrayList("cards", Bundle.class);
            assertNotNull(cards); assertEquals(List.of(A, B), cards.stream().map(row -> row.getString("aid")).toList());
            for (Bundle card : cards) assertEquals(Set.of("aid", "name"), card.keySet());
            assertNoSelection(commands, operation); assertEquals(A, UiState.current(controller.snapshot).aid());
        }
    }

    @Test public void myCardsKeepsItsWholeRowSelectionAndContainsNoAppearanceEntry() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
            MainActivity activity = life.get(); activity.navigate("cards", false); layout(activity);
            View row = tag(content(activity), "card:" + B); assertNotNull(row); assertNoEditor(row);
            int commands = wallet.jobs.size(); long operation = (long) field(controller, "operation");
            assertTrue(row.isClickable()); assertTrue(row.performClick());
            assertEquals(commands + 1, wallet.jobs.size()); assertEquals(operation + 1, field(controller, "operation"));
            assertEquals(B, field(controller, "target")); assertTrue(controller.tasks.active("select"));
            assertNull("A card row must retain selection rather than opening an editor", shadowOf(activity).getNextStartedActivity());
        }
    }

    @Test public void recentAndBrowserRowsUseAidSceneIconsAndStillOpenLearningRecords() throws Exception {
        CardAppearanceStore.setScene(app, A, "elevator"); CardAppearanceStore.setScene(app, B, "scooter");
        try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
            MainActivity activity = life.get(); activity.navigate("learning", false); layout(activity);
            View recent = tag(content(activity), "learning-recent"); assertNotNull(recent); assertNoEditor(recent);
            View first = tag(recent, "learning-row:observation:demo-0"), second = tag(recent, "learning-row:observation:demo-1");
            assertScene(first, "elevator", Ui.palette(activity).accent());
            assertScene(second, "scooter", Ui.palette(activity).accent());
            int commands = wallet.jobs.size(); long operation = (long) field(controller, "operation");
            assertTrue(second.performClick()); idle(300);
            assertEquals(LearningBrowserUi.recordRoute("observation:demo-1"), field(activity, "page"));
            assertNull(shadowOf(activity).getNextStartedActivity()); assertNoSelection(commands, operation);

            LearningBrowserUi browser = (LearningBrowserUi) field(activity, "learningBrowser");
            Method state = LearningBrowserUi.class.getDeclaredMethod("state", String.class, String.class); state.setAccessible(true);
            Object group = state.invoke(browser, "group", "radio");
            set(group, "loaded", true); set(group, "rows", new ArrayList<>(UiState.rows(controller.snapshot.getBundle("smart"), "learningRows")));
            set(group, "total", 3);
            activity.navigate(LearningBrowserUi.groupRoute("radio"), false); layout(activity);
            View browserRow = tag(content(activity), "browser-record:observation:demo-0");
            assertNotNull(browserRow); assertNoEditor(browserRow); assertScene(browserRow, "elevator", Ui.palette(activity).accent());
            assertTrue(browserRow.performClick()); idle(300);
            assertEquals(LearningBrowserUi.recordRoute("observation:demo-0"), field(activity, "page"));
            assertNull(shadowOf(activity).getNextStartedActivity()); assertNoSelection(commands, operation);
        }
    }

    @Test public void returningAppearanceRevisionRefreshesArtWhileOrdinaryTicksPreserveTheViewState() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
            MainActivity activity = life.get(); activity.navigate("cards", false); layout(activity);
            // The first measured viewport is itself a legitimate render-key change.
            ((Runnable) field(activity, "observer")).run(); layout(activity);
            CardHero hero = (CardHero) tag(content(activity), "current-card");
            Drawable previous = hero.getBackground(); Object scroll = field(activity, "scroll");
            View row = tag(content(activity), "card:" + B);
            for (int index = 0; index < 4; index++) {
                controller.snapshotAt = SystemClock.elapsedRealtime();
                ((Runnable) field(activity, "observer")).run(); idle(16);
            }
            assertSame(hero, tag(content(activity), "current-card")); assertSame(previous, hero.getBackground());
            assertSame(scroll, field(activity, "scroll")); assertSame(row, tag(content(activity), "card:" + B));
            assertFalse(hero.transitioning());
            life.pause(); long before = CardAppearanceStore.revision(app); seedCovers();
            CardAppearanceStore.setScene(app, A, "elevator"); assertTrue(CardAppearanceStore.revision(app) > before);
            life.resume();
            assertTrue("A changed cover starts the existing card-surface transition", hero.transitioning());
            layout(activity); awaitCovers(content(activity), 3); idle(300);
            assertSame("Art refresh reconciles the attached card", hero, tag(content(activity), "current-card"));
            assertNotSame(previous, hero.getBackground()); assertEquals(CardAppearanceStore.coverIdentity(app, A), hero.artwork);
            assertFalse(hero.transitioning()); assertSame(scroll, field(activity, "scroll"));
            Drawable fresh = hero.getBackground(); ((Runnable) field(activity, "observer")).run(); idle(32);
            assertSame(fresh, hero.getBackground()); assertFalse(hero.transitioning());
            activity.navigate("learning", false); layout(activity);
            assertScene(tag(content(activity), "learning-row:observation:demo-0"), "elevator", Ui.palette(activity).accent());
        }
    }

    @Test public void allFourThemeMaterialCombinationsExportActualHomeEditorAndLearningRenders() throws Exception {
        seedCovers(); CardAppearanceStore.setScene(app, A, "office"); CardAppearanceStore.setScene(app, B, "scooter");
        int exported = 0;
        for (String theme : List.of("light", "dark")) for (boolean material : new boolean[]{true, false}) {
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).putBoolean("material", material).commit();
            String mode = theme + "-" + (material ? "material" : "plain");
            try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
                MainActivity activity = life.get(); assertEquals(theme.equals("dark"), Ui.dark(activity)); assertEquals(material, Ui.material(activity));
                activity.navigate("cards", false); layout(activity); awaitCovers(content(activity), 3);
                assertEquals(1, countTag(content(activity), "card-appearance-edit"));
                capture(activity, mode + "-home", 3); exported++;
                activity.navigate("learning", false); layout(activity);
                assertNoEditor(tag(content(activity), "learning-recent"));
                assertScene(tag(content(activity), "learning-row:observation:demo-0"), "office", Ui.palette(activity).accent());
                assertScene(tag(content(activity), "learning-row:observation:demo-1"), "scooter", Ui.palette(activity).accent());
                capture(activity, mode + "-learning", 0); exported++;
            }
            try (var life = AppearanceTestHost.create(editorIntent(A, "公司").getExtras()).start().resume().visible()) {
                MainActivity activity = life.get(); layout(activity); awaitCovers(content(activity), 1);
                assertNotNull(tag(content(activity), "appearance-preview"));
                assertTrue(tag(content(activity), "appearance-scene:office").isSelected());
                capture(activity, mode + "-editor", 1); exported++;
            }
        }
        assertEquals(12, exported);
    }

    private Intent editorIntent(String aid, String name) {
        return new Intent(app, MainActivity.class).putExtra("aid", aid).putExtra("name", name)
                .putParcelableArrayListExtra("cards", new ArrayList<>(controller.cards()));
    }

    private void assertNoSelection(int commands, long operation) throws Exception {
        assertEquals(commands, wallet.jobs.size()); assertEquals(operation, field(controller, "operation"));
        assertFalse(controller.busy); assertFalse(controller.tasks.active("select"));
    }

    private static void assertNoEditor(View root) {
        assertNotNull(root); assertEquals(0, countTag(root, "card-appearance-edit"));
        assertNull(UiRedesignTest.findText(root, "外观")); assertNull(UiRedesignTest.findText(root, "修改外观"));
        assertNull(UiRedesignTest.findText(root, "场景图标"));
        if (root.getContentDescription() != null) assertFalse(root.getContentDescription().toString().contains("外观"));
    }

    private static void assertScene(View row, String expected, int color) {
        assertNotNull(row); ImageView image = firstImage(row); assertNotNull(image); assertNotNull(image.getDrawable());
        Bitmap actual = draw(image.getDrawable()), reference = draw(SceneIcons.drawable(expected, color));
        Bitmap generic = draw(SceneIcons.drawable("card", color));
        try {
            assertTrue("The row icon is the saved AID scene: " + expected, actual.sameAs(reference));
            assertFalse("A configured scene must not silently display the generic card", actual.sameAs(generic));
        } finally { actual.recycle(); reference.recycle(); generic.recycle(); }
    }

    private static Bitmap draw(Drawable drawable) {
        Rect bounds = new Rect(drawable.getBounds()); Bitmap result = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        drawable.setBounds(0, 0, 96, 96); drawable.draw(new Canvas(result)); drawable.setBounds(bounds); return result;
    }

    private void seedCovers() throws Exception {
        // A deterministic landscape is photo input only. All captured controls, typography,
        // layout and card treatment are drawn by production Android Views below.
        FutureTask<Void> work = new FutureTask<>(() -> {
            Bitmap landscape = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(landscape); Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                paint.setShader(new LinearGradient(0, 0, 0, 900, 0xff87b9b8, 0xffecd2ac, Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, 1600, 900, paint); paint.setShader(null);
                paint.setColor(0xfff5dfb0); canvas.drawCircle(1210, 225, 106, paint);
                Path ridge = new Path(); ridge.moveTo(0, 480); ridge.lineTo(350, 195); ridge.lineTo(690, 505);
                ridge.lineTo(1090, 315); ridge.lineTo(1600, 520); ridge.lineTo(1600, 900); ridge.lineTo(0, 900); ridge.close();
                paint.setColor(0xff657f80); canvas.drawPath(ridge, paint);
                ridge.reset(); ridge.moveTo(0, 650); ridge.cubicTo(470, 450, 930, 790, 1600, 490);
                ridge.lineTo(1600, 900); ridge.lineTo(0, 900); ridge.close(); paint.setColor(0xff2d6261); canvas.drawPath(ridge, paint);
                paint.setColor(0xffd3b899); paint.setStrokeWidth(4);
                for (int y = 700; y < 900; y += 20) canvas.drawLine(600 - (y - 700), y, 1130 + (y - 700), y, paint);
                CardAppearanceStore.saveCover(app, A, landscape, "fill"); CardAppearanceStore.saveCover(app, B, landscape, "fit");
            } finally { landscape.recycle(); }
            return null;
        });
        Thread worker = new Thread(work, "Personalization0924Fixture"); worker.setDaemon(true); worker.start();
        work.get(20, TimeUnit.SECONDS);
    }

    private static void awaitCovers(View root, int expected) throws Exception {
        Field reader = CardAppearanceStore.class.getDeclaredField("READER"); reader.setAccessible(true);
        // Barrier waits for actual decode completion, then delivers the real main-thread
        // callbacks. Neither fake bitmaps nor an arbitrary sleep can satisfy readiness.
        ((ExecutorService) reader.get(null)).submit(() -> {}).get(20, TimeUnit.SECONDS);
        idle(32);
        List<CardCoverDrawable> covers = new ArrayList<>(); collectCovers(root, covers);
        assertEquals("Every intended card face is present in the actual view tree", expected, covers.size());
        for (CardCoverDrawable drawable : covers) {
            CardAppearanceStore.Cover cover = (CardAppearanceStore.Cover) field(drawable, "cover");
            assertNotNull("A configured cover must finish async decoding before capture", cover);
            assertFalse(cover.image().isRecycled()); assertTrue(cover.image().getWidth() > 0 && cover.image().getHeight() > 0);
            Bitmap image = draw(drawable); Bitmap fallback = draw(new CardCoverDrawable(root.getContext(), (Bitmap) null, "fill", (boolean) field(drawable, "thumbnail")));
            try { assertFalse("The decoded photo must be painted, not the default surface", image.sameAs(fallback)); }
            finally { image.recycle(); fallback.recycle(); }
        }
    }

    private static void collectCovers(View view, List<CardCoverDrawable> result) {
        if (view.getBackground() instanceof CardCoverDrawable cover) result.add(cover);
        if (view instanceof ViewGroup group) for (int index = 0; index < group.getChildCount(); index++) collectCovers(group.getChildAt(index), result);
    }

    private static void capture(Activity activity, String name, int coverCount) throws Exception {
        layout(activity); awaitCovers(content(activity), coverCount); idle(300); layout(activity); awaitCovers(content(activity), coverCount);
        View root = content(activity); assertTrue(root.isAttachedToWindow());
        Bitmap raster = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            root.draw(new Canvas(raster)); Set<Integer> colors = new HashSet<>(); int opaque = 0, samples = 0;
            for (int y = 0; y < raster.getHeight(); y += 9) for (int x = 0; x < raster.getWidth(); x += 9) {
                int pixel = raster.getPixel(x, y); colors.add(pixel); samples++; if (Color.alpha(pixel) > 240) opaque++;
            }
            assertTrue("Native render must paint the complete viewport", opaque > samples * .90);
            assertTrue("Native render must contain actual text/art/material variation", colors.size() > 100);
            String configured = System.getenv("NFC_UI_ARTIFACTS");
            File directory = configured == null || configured.isBlank() ? new File("build/ui0924") : new File(configured);
            assertTrue(directory.isDirectory() || directory.mkdirs());
            File file = new File(directory, "personalization-" + name + ".png");
            try (FileOutputStream output = new FileOutputStream(file)) { assertTrue(raster.compress(Bitmap.CompressFormat.PNG, 100, output)); }
            assertTrue("A real PNG must be exported for human visual inspection", file.length() > 10000);
        } finally { raster.recycle(); }
    }

    private static void layout(Activity activity) {
        idle(250); View root = content(activity);
        int width = Math.round(activity.getResources().getConfiguration().screenWidthDp * activity.getResources().getDisplayMetrics().density);
        int height = Math.round(activity.getResources().getConfiguration().screenHeightDp * activity.getResources().getDisplayMetrics().density);
        measure(root, width, height);
        root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 48, 0, 48)).build());
        measure(root, width, height); idle(32); measure(root, width, height); idle(32);
        assertTrue(root.getWidth() > 0 && root.getHeight() > 0);
    }

    private static void measure(View root, int width, int height) {
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
    }
    private static View content(Activity activity) { return ((ViewGroup) activity.findViewById(android.R.id.content)).getChildAt(0); }
    private static void idle(long milliseconds) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds)); }
    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    private static View tag(View root, String tag) { return root == null ? null : root.findViewWithTag(tag); }
    private static int countTag(View root, String tag) {
        int count = tag.equals(root.getTag()) ? 1 : 0;
        if (root instanceof ViewGroup group) for (int index = 0; index < group.getChildCount(); index++) count += countTag(group.getChildAt(index), tag);
        return count;
    }
    private static boolean isDescendant(View root, View child) {
        if (root == child) return true;
        if (root instanceof ViewGroup group) for (int index = 0; index < group.getChildCount(); index++) if (isDescendant(group.getChildAt(index), child)) return true;
        return false;
    }
    private static ImageView firstImage(View root) {
        if (root instanceof ImageView image) return image;
        if (root instanceof ViewGroup group) for (int index = 0; index < group.getChildCount(); index++) {
            ImageView found = firstImage(group.getChildAt(index)); if (found != null) return found;
        }
        return null;
    }
}
