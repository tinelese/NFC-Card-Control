package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.View;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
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
import org.robolectric.shadows.ShadowAlertDialog;

/** Focused presentation/lifecycle checks; executed only by the cloud build. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class CardAppearance0924Test {
    @org.robolectric.annotation.Implements(android.content.ContentResolver.class)
    public static class PermissionResolver extends org.robolectric.shadows.ShadowContentResolver {
        static final java.util.Set<Uri> granted = new java.util.HashSet<>();
        static int releases;
        @org.robolectric.annotation.Implementation
        public void takePersistableUriPermission(Uri uri, int flags) { granted.add(uri); }
        @org.robolectric.annotation.Implementation
        public void releasePersistableUriPermission(Uri uri, int flags) { granted.remove(uri); releases++; }
    }
    private static final String A = "A000000001", B = "A000000002";
    private ProbeApp app;
    private ProbeController original;
    private Field controllerField;
    private int commands;

    @Before public void setup() throws Exception {
        app = (ProbeApp) RuntimeEnvironment.getApplication();
        app.getSharedPreferences("card_appearance", 0).edit().clear().commit();
        app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", "light")
                .putBoolean("material", false).commit();
        original = app.controller(); controllerField = ProbeApp.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        Executor never = task -> {};
        controllerField.set(app, new ProbeController(app, task -> commands++, never, never, never, never,
                never, never, never, never, never, never));
        HyperMaterial.testBackend(null);
        HyperMaterial.testSystemReader(task -> {}, context -> new HyperMaterial.SystemState(false, 0));
    }

    @After public void cleanup() throws Exception {
        controllerField.set(app, original); HyperMaterial.testBackend(null);
    }

    private static Bundle card(String aid, String name) {
        Bundle row = new Bundle(); row.putString("aid", aid); row.putString("name", name); return row;
    }

    private Intent intent() {
        return new Intent(app, MainActivity.class).putExtra("aid", A).putExtra("name", "公司")
                .putParcelableArrayListExtra("cards", new ArrayList<>(List.of(card(A, "公司"), card(B, "小区"))));
    }

    private static View tagged(Activity activity, String tag) {
        View view = activity.getWindow().getDecorView().findViewWithTag(tag);
        assertNotNull(tag, view); return view;
    }

    private static <T> T worker(Callable<T> action) throws Exception {
        var worker = Executors.newSingleThreadExecutor();
        try { return worker.submit(action).get(5, TimeUnit.SECONDS); }
        finally { worker.shutdownNow(); assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Test public void outstandingPhotoPickerDisablesCardTargetAcrossRestoreUntilReturn() {
        try (var life = AppearanceTestHost.create(intent().getExtras()).start().resume().visible()) {
            MainActivity screen = life.get();
            tagged(screen, "appearance-pick").performClick();
            int request = Shadows.shadowOf(screen).getNextStartedActivityForResult().requestCode;
            assertFalse(tagged(screen, "appearance-target").isEnabled());
            Bundle saved = new Bundle(); life.saveInstanceState(saved);
            try (var restored = AppearanceTestHost.create(saved).start().resume().visible()) {
                assertFalse(tagged(restored.get(), "appearance-target").isEnabled());
                restored.get().onActivityResult(request, Activity.RESULT_CANCELED, null);
                assertTrue(tagged(restored.get(), "appearance-target").isEnabled());
            }
        }
    }

    @Test public void cancellingSystemPickerKeepsExistingPhotoAndScene() throws Exception {
        worker(() -> {
            Bitmap image = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888); image.eraseColor(Color.GREEN);
            CardAppearanceStore.saveCover(app, A, image, "fill"); return null;
        });
        CardAppearanceStore.setScene(app, A, "office");
        String before = CardAppearanceStore.coverIdentity(app, A);
        try (var life = AppearanceTestHost.create(intent().getExtras()).start().resume().visible()) {
            MainActivity activity = life.get();
            View tile = tagged(activity, "appearance-scene:office");
            tagged(activity, "appearance-pick").performClick();
            assertSame(tile, tagged(activity, "appearance-scene:office"));
            assertTrue(tile.isSelected());
            var launched = Shadows.shadowOf(activity).getNextStartedActivityForResult();
            assertNotNull(launched);
            assertTrue(List.of(MediaStore.ACTION_PICK_IMAGES, Intent.ACTION_OPEN_DOCUMENT).contains(launched.intent.getAction()));
            assertEquals("image/*", launched.intent.getType());
            assertNull(launched.intent.getPackage());
            activity.onActivityResult(launched.requestCode, Activity.RESULT_CANCELED, null);
            assertSame(tile, tagged(activity, "appearance-scene:office"));
            assertTrue(tile.isSelected());
            assertEquals(before, CardAppearanceStore.coverIdentity(app, A));
            assertEquals("office", CardAppearanceStore.scene(app, A));
            assertTrue(tagged(activity, "appearance-pick").isEnabled());
        }
        assertEquals("Appearance must not enqueue NFC operations", 0, commands);
    }

    @Test public void sceneChoiceSurvivesRecreationWithoutChangingTheCard() {
        try (var life = AppearanceTestHost.create(intent().getExtras()).start().resume().visible()) {
            tagged(life.get(), "appearance-scene:home").performClick();
            assertEquals("home", CardAppearanceStore.scene(app, A));
            assertFalse(CardAppearanceStore.hasCover(app, A));
            Bundle saved = new Bundle(); life.saveInstanceState(saved);
            try (var restored = AppearanceTestHost.create(saved).start().resume().visible()) {
                assertTrue(tagged(restored.get(), "appearance-scene:home").isSelected());
                assertEquals(A, saved.getBundle("appearance").getString("aid"));
            }
        }
        assertEquals(0, commands);
    }

    @Config(shadows = PermissionResolver.class)
    @Test public void stalePhotoCleanupCannotReleaseAnotherImportsPermission() throws Exception {
        PermissionResolver.granted.clear(); PermissionResolver.releases = 0;
        var field = CardAppearanceUi.class.getDeclaredField("IMAGES"); field.setAccessible(true);
        var images = (java.util.concurrent.ExecutorService) field.get(null);
        Uri uri = Uri.parse("content://appearance-test/shared-photo");
        var first = new CardAppearanceUi.PhotoPermission(app, uri.toString());
        var second = new CardAppearanceUi.PhotoPermission(app, uri.toString());
        var third = new CardAppearanceUi.PhotoPermission(app, uri.toString());
        try {
            images.submit(first::acquire).get(5, TimeUnit.SECONDS);
            images.submit(second::acquire).get(5, TimeUnit.SECONDS);
            first.release(); first.release(); images.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertTrue(PermissionResolver.granted.contains(uri)); assertEquals(0, PermissionResolver.releases);
            second.release(); images.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertFalse(PermissionResolver.granted.contains(uri)); assertEquals(1, PermissionResolver.releases);
            images.submit(third::acquire).get(5, TimeUnit.SECONDS);
            first.release(); images.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertTrue(PermissionResolver.granted.contains(uri)); assertEquals(1, PermissionResolver.releases);
        } finally {
            first.release(); second.release(); third.release(); images.submit(() -> {}).get(5, TimeUnit.SECONDS);
        }
        assertFalse(PermissionResolver.granted.contains(uri)); assertEquals(2, PermissionResolver.releases);
    }

    @Test public void replayCannotConsumeTheRestoredOrNextPhotoRequest() {
        try (var life = AppearanceTestHost.create(intent().getExtras()).start().resume().visible()) {
            MainActivity original = life.get();
            tagged(original, "appearance-pick").performClick();
            int first = Shadows.shadowOf(original).getNextStartedActivityForResult().requestCode;
            original.onActivityResult(first, Activity.RESULT_CANCELED, null);
            tagged(original, "appearance-pick").performClick();
            int second = Shadows.shadowOf(original).getNextStartedActivityForResult().requestCode;
            assertNotEquals(first, second);
            Bundle state = new Bundle(); life.saveInstanceState(state);
            try (var restored = AppearanceTestHost.create(state).start().resume().visible()) {
                MainActivity activity = restored.get();
                View pick = tagged(activity, "appearance-pick");
                activity.onActivityResult(first, Activity.RESULT_OK, new Intent().setData(Uri.parse("content://photos/old")));
                activity.onActivityResult(first, Activity.RESULT_CANCELED, null);
                assertFalse(pick.isEnabled());
                activity.onActivityResult(second, Activity.RESULT_CANCELED, null);
                assertTrue(pick.isEnabled()); pick.performClick();
                int third = Shadows.shadowOf(activity).getNextStartedActivityForResult().requestCode;
                assertNotEquals(first, third); assertNotEquals(second, third);
                activity.onActivityResult(third, Activity.RESULT_CANCELED, null);
            }
        }
    }

    @Test public void selectingAnotherEditingTargetNeverActivatesIt() {
        try (var life = AppearanceTestHost.create(intent().getExtras()).start().resume().visible()) {
            View oldTile = tagged(life.get(), "appearance-scene:office");
            tagged(life.get(), "appearance-target").performClick();
            AlertDialog chooser = ShadowAlertDialog.getLatestAlertDialog(); assertNotNull(chooser);
            assertEquals(Ui.animations() ? R.style.ChoiceDialogMotion : 0, chooser.getWindow().getAttributes().windowAnimations);
            chooser.getListView().performItemClick(null, 1, 1);
            oldTile.performClick();
            assertEquals("card", CardAppearanceStore.scene(app, B));
            tagged(life.get(), "appearance-scene:scooter").performClick();
            assertEquals("scooter", CardAppearanceStore.scene(app, B));
            assertEquals("card", CardAppearanceStore.scene(app, A));
            Bundle saved = new Bundle(); life.saveInstanceState(saved);
            assertEquals(B, saved.getBundle("appearance").getString("aid"));
            assertEquals("小区", saved.getBundle("appearance").getString("name"));
        }
        assertEquals(0, commands);
    }

    @Config(qualifiers = "w320dp-h440dp-xhdpi")
    @Test public void privateImportRestoresCropWithoutPuttingBitmapInSavedState() throws Exception {
        Bitmap image = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888); image.eraseColor(Color.BLUE);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, bytes));
        Uri uri = Uri.parse("content://appearance-test/import");
        Shadows.shadowOf(app.getContentResolver()).registerInputStream(uri, new ByteArrayInputStream(bytes.toByteArray()));
        String token = worker(() -> CardImageProcessor.persistImport(app, uri));
        Bundle saved = new Bundle(intent().getExtras());
        saved.putString("import", token); saved.putFloat("zoom", 1.5f);
        saved.putFloat("cropX", .1f); saved.putBoolean("fit", false); saved.putInt("scrollY", 48);
        try (var restored = AppearanceTestHost.create(saved).start().resume().visible()) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (restored.get().getWindow().getDecorView().findViewWithTag("appearance-crop") == null
                    && System.nanoTime() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); Thread.sleep(5);
            }
            CardCropView crop = (CardCropView) tagged(restored.get(), "appearance-crop");
            assertEquals(1.5f, crop.state().zoom(), .001f);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32));
            assertEquals(48, AppearanceTestHost.scroll(restored.get()).getScrollY());
            restored.get().onActivityResult(CardAppearanceUi.FIRST_PHOTO_REQUEST, Activity.RESULT_OK,
                    new Intent().setData(Uri.parse("content://appearance-test/replayed")));
            Bundle again = new Bundle(); restored.saveInstanceState(again); again = again.getBundle("appearance");
            assertEquals(token, again.getString("import"));
            assertEquals("", again.getString("uri")); assertEquals(1.5f, again.getFloat("zoom"), .001f);
            assertEquals(48, again.getInt("scrollY"));
            for (String key : again.keySet()) assertFalse("No bitmap in state: " + key, again.get(key) instanceof Bitmap);
            tagged(restored.get(), "main-dock-back").performClick();
            assertNotNull(tagged(restored.get(), "appearance-preview"));
            assertFalse(CardAppearanceStore.hasCover(app, A));
        } finally { worker(() -> { CardImageProcessor.discardImport(app, token); return null; }); }
        assertEquals(0, commands);
    }
    @Test public void missingPrivateImportRecoversOriginalSelectionAndCrop() throws Exception {
        checkPrivateImportRecovery(false);
    }
    @Test public void damagedPrivateImportRecoversOriginalSelectionAndCrop() throws Exception {
        checkPrivateImportRecovery(true);
    }
    private void checkPrivateImportRecovery(boolean damaged) throws Exception {
        Bitmap image = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, bytes));
        Uri uri = Uri.parse("content://appearance-test/recover");
        Shadows.shadowOf(app.getContentResolver()).registerInputStream(uri, new ByteArrayInputStream(bytes.toByteArray()));
        String evicted = java.util.UUID.randomUUID() + ".bin";
        java.io.File cached = new java.io.File(new java.io.File(app.getCacheDir(), "card-photo-imports"), evicted);
        if (damaged) {
            java.nio.file.Files.createDirectories(cached.getParentFile().toPath());
            java.nio.file.Files.write(cached.toPath(), new byte[]{1, 2, 3});
        }
        Bundle state = new Bundle(intent().getExtras());
        state.putString("uri", uri.toString()); state.putString("import", evicted); state.putFloat("zoom", 2f);
        try (var editor = AppearanceTestHost.create(state).start().resume().visible()) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (editor.get().getWindow().getDecorView().findViewWithTag("appearance-crop") == null
                    && System.nanoTime() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); Thread.sleep(5);
            }
            assertEquals(2f, ((CardCropView)tagged(editor.get(), "appearance-crop")).state().zoom(), .001f);
            Bundle restored = new Bundle(); editor.saveInstanceState(restored); restored = restored.getBundle("appearance");
            assertNotEquals(evicted, restored.getString("import"));
            assertFalse(restored.getString("import").isEmpty());
            assertFalse(cached.exists());
            tagged(editor.get(), "main-dock-back").performClick();
        }
    }

    @Test public void cropKeepsSmallImagePixelsBoundedAndFitKeepsTheWholeSource() throws Exception {
        Bitmap image = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888);
        CardCropView view = new CardCropView(app, image, CardCropView.State.initial(), ignored -> {});
        view.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 640, 360);
        CardCropView.Crop crop = view.crop();
        Bitmap result = worker(() -> crop.render(image));
        assertEquals(160, result.getWidth()); assertEquals(90, result.getHeight());
        view.fit(true);
        CardCropView.Crop fitted = view.crop();
        assertSame(image, worker(() -> fitted.render(image)));
    }
    @Test public void portraitFitShowsCardAspectAndRestoresTheSelectedCrop() {
        Bitmap image=Bitmap.createBitmap(160,320,Bitmap.Config.ARGB_8888);
        CardCropView crop=new CardCropView(app,image,new CardCropView.State(2,0,.1f,false),ignored -> {});
        int width=View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY);
        int height=View.MeasureSpec.makeMeasureSpec(600,View.MeasureSpec.AT_MOST);
        crop.measure(width,height); crop.layout(0,0,320,crop.getMeasuredHeight());
        CardCropView.Crop original=crop.crop();
        crop.fit(true); crop.measure(width,height); assertEquals(180,crop.getMeasuredHeight());
        crop.layout(0,0,320,180); crop.fit(false); crop.measure(width,height);
        crop.layout(0,0,320,crop.getMeasuredHeight()); assertEquals(original,crop.crop());
    }

    @Config(shadows = PermissionResolver.class)
    @Test public void restoredEditorReleasesTheOriginalPhotoGrantWhenClosed() throws Exception {
        PermissionResolver.granted.clear(); PermissionResolver.releases = 0;
        var field = CardAppearanceUi.class.getDeclaredField("IMAGES"); field.setAccessible(true);
        var images = (java.util.concurrent.ExecutorService) field.get(null);
        Uri uri = Uri.parse("content://appearance-test/recreated-editor");
        Bitmap image = Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888);
        var bytes = new ByteArrayOutputStream();
        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, bytes)); image.recycle();
        Shadows.shadowOf(app.getContentResolver()).registerInputStream(uri, new ByteArrayInputStream(bytes.toByteArray()));
        Bundle incoming = new Bundle(intent().getExtras()); incoming.putString("uri", uri.toString());
        var original = new CardAppearanceUi.Session(app, incoming);
        CardAppearanceUi.Session restored = null;
        try {
            original.load(); images.submit(() -> {}).get(5, TimeUnit.SECONDS); UiLifecycle091Test.idle(0);
            assertNotNull(original.image);
            Bundle saved = new Bundle(); original.save(saved);
            restored = new CardAppearanceUi.Session(app, saved);
            restored.load(); images.submit(() -> {}).get(5, TimeUnit.SECONDS); UiLifecycle091Test.idle(0);
            assertNotNull(restored.image); assertTrue(PermissionResolver.granted.contains(uri));
            restored.close(); images.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertFalse("The destroyed instance cannot keep the OS grant alive", PermissionResolver.granted.contains(uri));
            assertEquals(1, PermissionResolver.releases);
        } finally {
            original.close();
            if (restored != null) restored.close();
            images.submit(() -> {}).get(5, TimeUnit.SECONDS);
        }
    }
}
