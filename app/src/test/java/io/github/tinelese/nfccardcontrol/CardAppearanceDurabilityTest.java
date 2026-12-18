package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CardAppearanceDurabilityTest {
    private void failedMutation(boolean clearing, boolean throwing, boolean existing) throws Exception {
        var worker = Executors.newSingleThreadExecutor();
        try {
            worker.submit(() -> {
                Context app = RuntimeEnvironment.getApplication();
                String aid = "A000000071";
                Bitmap image = Bitmap.createBitmap(80, 45, Bitmap.Config.ARGB_8888);
                if (existing) CardAppearanceStore.saveCover(app, aid, image, "fit");
                CardAppearanceStore.setScene(app, "A000000072", "home");
                SharedPreferences backing = app.getSharedPreferences("card_appearance", 0);
                Map<String, ?> before = backing.getAll();
                String original = CardAppearanceStore.coverIdentity(app, aid);
                var fault = new EnvironmentProviderTest.CommitFault(backing, throwing);
                Context broken = new ContextWrapper(app) {
                    @Override public Context getApplicationContext() { return this; }
                    @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                        return name.equals("card_appearance") ? fault.preferences : super.getSharedPreferences(name, mode);
                    }
                };
                if (clearing) assertThrows(IllegalStateException.class, () -> CardAppearanceStore.clearCover(broken, aid));
                else assertThrows(IOException.class, () -> CardAppearanceStore.saveCover(broken, aid, image, "fill"));
                assertEquals(before, backing.getAll());
                assertEquals(original, CardAppearanceStore.coverIdentity(app, aid));
                if (existing) assertTrue(new File(new File(app.getFilesDir(), "card-covers"), original).isFile());
                // A subsequent unrelated edit must not publish the failed transaction.
                CardAppearanceStore.setScene(app, aid, "office");
                assertEquals(original, CardAppearanceStore.coverIdentity(app, aid));
                CardAppearanceStore.clearCover(app, aid);
                image.recycle();
                return null;
            }).get(15, TimeUnit.SECONDS);
        } finally { worker.shutdownNow(); assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS)); }
    }
    @Test public void throwingCoverSaveRestoresSettingsAndKeepsPreviousFile() throws Exception { failedMutation(false, true, true); }
    @Test public void throwingCoverClearRestoresSettingsAndKeepsPreviousFile() throws Exception { failedMutation(true, true, true); }
    @Test public void falseCoverSaveRestoresSettingsAndKeepsPreviousFile() throws Exception { failedMutation(false, false, true); }
    @Test public void falseCoverClearRestoresSettingsAndKeepsPreviousFile() throws Exception { failedMutation(true, false, true); }
    @Test public void failedFirstCoverDoesNotPublishMissingPreferences() throws Exception {
        failedMutation(false, true, false);
        failedMutation(false, false, false);
    }

    @Test public void malformedPreferencesAreIsolatedAndTheSameCardCanBeEditedAgain() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        String aid = "A000000081", key = CardAppearanceStore.key(aid);
        var prefs = app.getSharedPreferences("card_appearance", 0);
        CardAppearanceStore.setScene(app, "A000000082", "home");
        prefs.edit().putInt("scene_" + key, 17).putBoolean("cover_" + key, true)
                .putStringSet("mode_" + key, java.util.Set.of("bad")).putInt("revision", 41).commit();
        assertEquals("card", CardAppearanceStore.scene(app, aid));
        assertFalse(CardAppearanceStore.hasCover(app, aid));
        assertEquals("fill", CardAppearanceStore.coverMode(app, aid));
        assertEquals(41, CardAppearanceStore.revision(app));
        assertEquals("home", CardAppearanceStore.scene(app, "A000000082"));
        CardAppearanceStore.setScene(app, aid, "gym");
        var worker = Executors.newSingleThreadExecutor();
        try {
            worker.submit(() -> {
                Bitmap image = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888);
                try { CardAppearanceStore.saveCover(app, aid, image, "fit"); }
                finally { image.recycle(); }
                return null;
            }).get(15, TimeUnit.SECONDS);
            assertTrue(CardAppearanceStore.hasCover(app, aid));
            assertEquals("fit", CardAppearanceStore.coverMode(app, aid));
            assertEquals("gym", CardAppearanceStore.scene(app, aid));
            assertEquals(43, CardAppearanceStore.revision(app));
            worker.submit(() -> CardAppearanceStore.clearCover(app, aid)).get(15, TimeUnit.SECONDS);
            assertEquals("home", CardAppearanceStore.scene(app, "A000000082"));
        } finally { worker.shutdownNow(); }
    }

    @Test public void failedReplacementRestoresTheOriginalPreferenceTypes() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        String aid = "A000000083", key = CardAppearanceStore.key(aid);
        var prefs = app.getSharedPreferences("card_appearance", 0);
        prefs.edit().putFloat("cover_" + key, .5f).putStringSet("mode_" + key, java.util.Set.of("old"))
            .putInt("revision", 41).commit();
        var before = prefs.getAll();
        var fault = new EnvironmentProviderTest.CommitFault(prefs, true);
        Context broken = new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return fault.preferences; }
        };
        var worker = Executors.newSingleThreadExecutor();
        try {
            worker.submit(() -> {
                Bitmap image = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888);
                try { assertThrows(IOException.class, () -> CardAppearanceStore.saveCover(broken, aid, image, "fit")); }
                finally { image.recycle(); }
            }).get(15, TimeUnit.SECONDS);
            assertEquals(before, prefs.getAll());
            assertEquals(41, CardAppearanceStore.revision(app));
        } finally { worker.shutdownNow(); }
    }
}
