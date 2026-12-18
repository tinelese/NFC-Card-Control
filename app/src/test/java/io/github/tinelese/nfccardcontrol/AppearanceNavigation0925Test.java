package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

/** Focused dock navigation, cancellation and retained image writes; cloud execution only. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class AppearanceNavigation0925Test {
    private static final String AID = "A000000001";
    private ProbeApp app;
    private ProbeController original;
    private Field controllerField;
    private int commands;

    @Before public void setup() throws Exception {
        app = (ProbeApp) RuntimeEnvironment.getApplication();
        app.getSharedPreferences("card_appearance", 0).edit().clear().commit();
        app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", "light").putBoolean("material", false).commit();
        original = app.controller(); controllerField = ProbeApp.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        Executor never = task -> {};
        controllerField.set(app, new ProbeController(app, task -> commands++, never, never, never, never,
                never, never, never, never, never, never));
        HyperMaterial.testBackend(null);
        HyperMaterial.testSystemReader(task -> {}, context -> new HyperMaterial.SystemState(false, 0));
    }

    @After public void cleanup() throws Exception {
        images().submit(() -> {}).get(5, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        controllerField.set(app, original); HyperMaterial.testBackend(null);
        assertEquals("Appearance navigation must not enqueue NFC work", 0, commands);
    }

    private Intent intent() {
        Bundle card = new Bundle(); card.putString("aid", AID); card.putString("name", "公司");
        return new Intent(app, MainActivity.class).putExtra("aid", AID).putExtra("name", "公司")
                .putParcelableArrayListExtra("cards", new ArrayList<>(List.of(card)));
    }

    private static ExecutorService images() throws Exception {
        Field field = CardAppearanceUi.class.getDeclaredField("IMAGES"); field.setAccessible(true);
        return (ExecutorService) field.get(null);
    }

    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }

    private static void invoke(Object owner, String name) throws Exception {
        Method method = owner.getClass().getDeclaredMethod(name); method.setAccessible(true); method.invoke(owner);
    }

    private static View tagged(Activity activity, String tag) {
        View result = activity.getWindow().getDecorView().findViewWithTag(tag);
        assertNotNull(tag, result); return result;
    }

    private static View text(View root, String wanted) {
        if (root instanceof TextView label && label.getText().toString().equals(wanted)) return label;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View result = text(group.getChildAt(i), wanted); if (result != null) return result;
        }
        return null;
    }

    private Bundle cropState() throws Exception {
        Bitmap image = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888); image.eraseColor(Color.BLUE);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, bytes));
        Uri uri = Uri.parse("content://appearance-navigation/" + System.nanoTime());
        Shadows.shadowOf(app.getContentResolver()).registerInputStream(uri, new ByteArrayInputStream(bytes.toByteArray()));
        String token = images().submit(() -> CardImageProcessor.persistImport(app, uri)).get(5, TimeUnit.SECONDS);
        Bundle state = new Bundle(intent().getExtras()); state.putString("import", token); state.putFloat("zoom", 1.5f);
        return state;
    }

    private static void drainImages() throws Exception {
        images().submit(() -> {}).get(5, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
    }

    private static void layout(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(824, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1864, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 824, 1864);
    }

    @Test public void bothLevelsHaveTitleOnlyAndFixedFourDestinationDock() throws Exception {
        for (boolean editingCrop : new boolean[]{false, true}) {
            Bundle state = editingCrop ? cropState() : new Bundle(intent().getExtras());
            try (var life = AppearanceTestHost.create(state).start().resume().visible()) {
                if (editingCrop) drainImages();
                MainActivity activity = life.get(); layout(activity);
                ScrollView scroll = (ScrollView) AppearanceTestHost.scroll(activity);
                assertEquals(editingCrop ? "调整封面" : "卡片外观", ((TextView) tagged(activity, "appearance-title")).getText().toString());
                assertNull(text(scroll, "返回")); assertNull(text(scroll, "完成")); assertNull(text(scroll, "取消裁切"));
                View dock = tagged(activity, "main-dock");
                assertSame(((View)scroll.getParent()).getParent(), dock.getParent());
                assertTrue(tagged(activity, "main-tab:cards").isSelected());
                for (String tag : List.of("main-dock-back", "main-tab:cards", "main-tab:learning", "main-tab:settings"))
                    assertTrue(tagged(activity, tag).isEnabled());
                float before = dock.getY(); scroll.scrollTo(0, 400); assertEquals(before, dock.getY(), 0);
                if (editingCrop) assertNotNull(text(scroll, "保存封面"));
                activity.finish();
            }
        }
    }

    @Test public void cropDockBackCancelsThenSystemBackLeavesAppearanceWithoutReplacingCover() throws Exception {
        images().submit(() -> {
            Bitmap old = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888); old.eraseColor(Color.GREEN);
            CardAppearanceStore.saveCover(app, AID, old, "fill"); return null;
        }).get(5, TimeUnit.SECONDS);
        String previous = CardAppearanceStore.coverIdentity(app, AID);
        Bundle saved = cropState();
        saved.putInt("appearanceScrollY", 80);
        saved.putInt("scrollY", 12);
        try (var life = AppearanceTestHost.create(saved).start().resume().visible()) {
            drainImages(); MainActivity activity = life.get();
            tagged(activity, "main-dock-back").performClick();
            assertFalse(activity.isFinishing()); assertNotNull(tagged(activity, "appearance-preview"));
            layout(activity); Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            assertEquals(80, ((ScrollView)AppearanceTestHost.scroll(activity)).getScrollY());
            assertEquals(previous, CardAppearanceStore.coverIdentity(app, AID));
            invoke(activity, "goBack");
            assertEquals("cards", field(activity, "page"));
        }
    }

    @Test public void allTabsReturnRoutesFromEitherLevelAndDiscardUnsavedCrop() throws Exception {
        for (boolean editingCrop : new boolean[]{false, true}) for (String route : List.of("cards", "learning", "settings")) {
            Bundle state = editingCrop ? cropState() : new Bundle(intent().getExtras());
            try (var life = AppearanceTestHost.create(state).start().resume().visible()) {
                if (editingCrop) drainImages();
                MainActivity activity = life.get(); tagged(activity, "main-tab:" + route).performClick();
                assertFalse(activity.isFinishing()); assertEquals(route, field(activity, "page"));
                assertFalse(CardAppearanceStore.hasCover(app, AID));
            }
        }
    }

    @Test public void saveAndResetDisableDockAndGuardProgrammaticNavigation() throws Exception {
        try (var life = AppearanceTestHost.create(intent().getExtras()).start().resume().visible()) {
            MainActivity activity = life.get(); Object editor = field(activity, "appearance"); Object session = field(editor, "session");
            Field busy = session.getClass().getDeclaredField("busy"); busy.setAccessible(true);
            Method render = CardAppearanceUi.class.getDeclaredMethod("render", boolean.class); render.setAccessible(true);
            for (String operation : List.of("save", "reset")) {
                busy.set(session, operation); render.invoke(editor, true);
                for (String tag : List.of("main-dock-back", "main-tab:cards", "main-tab:learning", "main-tab:settings")) {
                    View action = tagged(activity, tag); assertFalse(action.isEnabled()); action.performClick();
                }
                invoke(activity, "goBack"); assertFalse(activity.isFinishing());
            }
            busy.set(session, ""); render.invoke(editor, true);
            tagged(activity, "main-dock-back").performClick(); assertEquals("cards", field(activity, "page"));
        }
    }

    @Test public void restoredCropWritesOnceAcrossRotationThenReturnsToAppearance() throws Exception {
        Bundle state = cropState();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        try (var life = AppearanceTestHost.create(state).start().resume().visible()) {
            drainImages(); MainActivity activity = life.get(); layout(activity);
            assertEquals(1.5f, ((CardCropView) tagged(activity, "appearance-crop")).state().zoom(), .001f);
            images().execute(() -> {
                entered.countDown();
                try { if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("save gate timed out"); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            tagged(activity, "appearance-save-cover").performClick();
            assertFalse(tagged(activity, "main-dock-back").isEnabled());
            life.recreate();
            assertFalse(tagged(life.get(), "main-dock-back").isEnabled());
            release.countDown(); drainImages();
            assertFalse(life.get().isFinishing()); assertNotNull(tagged(life.get(), "appearance-preview"));
            assertTrue(CardAppearanceStore.hasCover(app, AID));
            assertEquals(1, CardAppearanceStore.revision(app));
            assertTrue(tagged(life.get(), "main-dock-back").isEnabled());
            life.get().finish();
        } finally { release.countDown(); }
    }

    @Test public void editorReceivesFeedbackAndExpiresItWithoutStartingSnapshotPolling() throws Exception {
        ProbeController controller=app.controller();
        controller.notice("即将过期的提示");
        try (var life=AppearanceTestHost.create(new Bundle(intent().getExtras())).start().resume().visible()) {
            MainActivity a=life.get(); FeedbackBar bar=(FeedbackBar) field(a,"feedback");
            assertEquals(View.VISIBLE,bar.getVisibility());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(4300));
            assertEquals(View.GONE,bar.getVisibility());
            controller.notice("编辑中完成的任务"); Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(View.VISIBLE,bar.getVisibility());
            assertEquals("编辑中完成的任务",bar.getContentDescription().toString());
            life.pause().stop();
            controller.notice("离开后完成的任务");
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(4300));
            life.restart().start().resume(); assertEquals(View.GONE,bar.getVisibility());
            assertTrue(((java.util.List<?>) field(controller,"listeners")).isEmpty());
        }
    }

    @Test public void restoringACatalogWithAnAdditionalCurrentCardRetainsEveryOfferedChoice() {
        Bundle state=new Bundle();
        state.putString("aid", AID); state.putString("name","当前卡");
        ArrayList<Bundle> cards=new ArrayList<>();
        for (int i=0;i<64;i++) {
            Bundle row=new Bundle();
            row.putString("aid",String.format(java.util.Locale.ROOT,"B00000%04X",i));
            cards.add(row);
        }
        state.putParcelableArrayList("cards",cards);
        var editor=new CardAppearanceUi.Session(app,state);
        var expected=editor.cards.stream().map(x->x.getString("aid")).toList();
        assertEquals(65,expected.size());
        for (int round=0;round<3;round++) {
            editor.aid=expected.get(round*17);
            Bundle next=new Bundle(); editor.save(next);
            editor=new CardAppearanceUi.Session(app,next);
            assertEquals(expected,editor.cards.stream().map(x->x.getString("aid")).toList());
        }
    }

}
