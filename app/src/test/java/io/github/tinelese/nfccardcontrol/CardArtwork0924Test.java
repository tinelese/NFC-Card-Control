package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.net.Uri;
import android.util.Size;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class CardArtwork0924Test {
    private final Context app = RuntimeEnvironment.getApplication();

    private static <T> T worker(Callable<T> task) throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try { return worker.submit(task).get(15, TimeUnit.SECONDS); }
        finally {
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void limitsDoNotUpscaleSmallImagesAndBothPlacementsPreserveRatio() {
        assertEquals(new Size(1600, 900), CardImageProcessor.boundedSize(6400, 3600, 1600, 1_440_000));
        assertEquals(new Size(120, 80), CardImageProcessor.boundedSize(120, 80, 1600, 1_440_000));
        Size panorama = CardImageProcessor.boundedSize(60000, 3000, 1600, 1_440_000);
        assertEquals(1600, panorama.getWidth());
        assertEquals(80, panorama.getHeight());
        RectF card = new RectF(0, 0, 1600, 900);
        RectF fill = CardImageProcessor.placement(600, 1200, card, false);
        RectF fit = CardImageProcessor.placement(600, 1200, card, true);
        assertEquals(.5f, fill.width() / fill.height(), .0001f);
        assertEquals(.5f, fit.width() / fit.height(), .0001f);
        assertEquals(1600f, fill.width(), .01f);
        assertEquals(900f, fit.height(), .01f);
        assertTrue(fill.top < 0);
        assertTrue(fit.left > 0);
    }

    @Test public void exifRotationAndReflectionAreAppliedBeforePrivateNormalization() throws Exception {
        worker(() -> {
            for (int orientation : new int[]{ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_FLIP_HORIZONTAL}) {
                File source = File.createTempFile("photo-orientation-", ".jpg", app.getCacheDir());
                try {
                    Bitmap input = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888);
                    Canvas canvas = new Canvas(input);
                    canvas.drawColor(Color.RED);
                    Paint paint = new Paint(); paint.setColor(Color.BLUE);
                    canvas.drawRect(40, 0, 80, 40, paint);
                    try (FileOutputStream output = new FileOutputStream(source)) {
                        assertTrue(input.compress(Bitmap.CompressFormat.JPEG, 100, output));
                    }
                    ExifInterface exif = new ExifInterface(source);
                    exif.setAttribute(ExifInterface.TAG_ORIENTATION, Integer.toString(orientation));
                    exif.saveAttributes();
                    Bitmap normalized = CardImageProcessor.decode(source, 1600, 1_440_000);
                    if (orientation == ExifInterface.ORIENTATION_ROTATE_90) {
                        assertEquals(40, normalized.getWidth());
                        assertEquals(80, normalized.getHeight());
                        assertTrue(Color.red(normalized.getPixel(20, 10)) > 220);
                        assertTrue(Color.blue(normalized.getPixel(20, 70)) > 220);
                    } else {
                        assertEquals(80, normalized.getWidth());
                        assertEquals(40, normalized.getHeight());
                        assertTrue(Color.blue(normalized.getPixel(10, 20)) > 220);
                        assertTrue(Color.red(normalized.getPixel(70, 20)) > 220);
                    }
                } finally { source.delete(); }
            }
            return null;
        });
    }

    @Test public void damagedImportDoesNotReplaceExistingCoverAndTokensCannotEscapeCache() throws Exception {
        worker(() -> {
            Bitmap original = Bitmap.createBitmap(100, 70, Bitmap.Config.ARGB_8888);
            original.eraseColor(Color.GREEN);
            CardAppearanceStore.saveCover(app, "A000000001", original, "fit");
            String identity = CardAppearanceStore.coverIdentity(app, "A000000001");
            Uri uri = Uri.parse("content://card-artwork-test/corrupt");
            Shadows.shadowOf(app.getContentResolver()).registerInputStream(uri,
                    new ByteArrayInputStream(new byte[]{1, 2, 3, 4, 5}));
            String token = CardImageProcessor.persistImport(app, uri);
            try {
                assertThrows(IOException.class, () -> CardImageProcessor.prepareImport(app, token));
                assertEquals(identity, CardAppearanceStore.coverIdentity(app, "A000000001"));
                assertThrows(IOException.class, () -> CardImageProcessor.prepareImport(app, "../../outside"));
            } finally { CardImageProcessor.discardImport(app, token); }
            assertThrows(IOException.class, () -> CardImageProcessor.prepareImport(app, token));
            File stored = new File(new File(app.getFilesDir(), "card-covers"), identity);
            assertTrue(stored.isFile());
            assertEquals(100, CardImageProcessor.decode(stored, 1600, 1_440_000).getWidth());
            return null;
        });
    }

    @Test public void coversAreAidIsolatedAndClearingOneKeepsOtherCoverAndScene() throws Exception {
        worker(() -> {
            Bitmap image = Bitmap.createBitmap(80, 45, Bitmap.Config.ARGB_8888);
            image.eraseColor(Color.CYAN);
            CardAppearanceStore.saveCover(app, " a000000001 ", image, "fill");
            CardAppearanceStore.saveCover(app, "A000000002", image, "fit");
            CardAppearanceStore.setScene(app, "A000000001", "home");
            String first = CardAppearanceStore.coverIdentity(app, "A000000001");
            String second = CardAppearanceStore.coverIdentity(app, "A000000002");
            assertNotEquals(first, second);
            assertFalse(first.contains("A000000001"));
            long before = CardAppearanceStore.revision(app);
            CardAppearanceStore.clearCover(app, "a000000001");
            assertFalse(CardAppearanceStore.hasCover(app, "A000000001"));
            assertEquals("home", CardAppearanceStore.scene(app, "A000000001"));
            assertEquals(second, CardAppearanceStore.coverIdentity(app, "A000000002"));
            assertEquals("fit", CardAppearanceStore.coverMode(app, "A000000002"));
            assertTrue(new File(new File(app.getFilesDir(), "card-covers"), second).isFile());
            assertFalse(new File(new File(app.getFilesDir(), "card-covers"), first).exists());
            assertTrue(CardAppearanceStore.revision(app) > before);
            assertEquals("card", CardAppearanceStore.scene(app, "A000000003"));
            return null;
        });
    }

    @Test public void defaultAndCachedCoversReturnImmediatelyAndColdCoverNotifiesOnce() throws Exception {
        String aid = "A000000057";
        assertNull(CardAppearanceStore.load(app, aid, false, value -> fail("default cover queued a callback")));
        worker(() -> {
            Bitmap image = Bitmap.createBitmap(80, 45, Bitmap.Config.ARGB_8888);
            CardAppearanceStore.saveCover(app, aid, image, "fit"); return null;
        });
        var calls = new java.util.ArrayList<CardAppearanceStore.Cover>();
        java.util.function.Consumer<CardAppearanceStore.Cover> listener = calls::add;
        assertNull(CardAppearanceStore.load(app, aid, false, listener));
        var field = CardAppearanceStore.class.getDeclaredField("READER"); field.setAccessible(true);
        ((ExecutorService) field.get(null)).submit(() -> {}).get(5, TimeUnit.SECONDS);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(1, calls.size()); assertEquals("fit", calls.get(0).mode());
        assertSame(calls.get(0), CardAppearanceStore.load(app, aid, false, listener));
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); assertEquals(1, calls.size());
        java.lang.ref.Reference.reachabilityFence(listener);
    }

    @Test public void repeatedAidNormalizationReusesBoundedKeyCache() throws Exception {
        String first = CardAppearanceStore.key(" a000000001 ");
        assertEquals(64, first.length());
        assertSame(first, CardAppearanceStore.key("A000000001"));
        var field = CardAppearanceStore.class.getDeclaredField("KEYS"); field.setAccessible(true);
        var cache = (android.util.LruCache<?, ?>) field.get(null);
        for (int i = 0; i < 1000; i++) CardAppearanceStore.key("A000000001" + i);
        assertTrue(cache.size() <= 32 * 1024);
        assertEquals(first, CardAppearanceStore.key("a000000001"));
    }

    @Test public void obsoleteQueuedCoverFinishesWithoutDecodingOrCachingOldFile() throws Exception {
        String aid = "A000000058";
        Bitmap source = Bitmap.createBitmap(80, 45, Bitmap.Config.ARGB_8888);
        worker(() -> { CardAppearanceStore.saveCover(app, aid, source, "fill"); return null; });
        String old = CardAppearanceStore.coverIdentity(app, aid);
        File oldFile = new File(new File(app.getFilesDir(), "card-covers"), old);
        byte[] bytes = Files.readAllBytes(oldFile.toPath());
        var readerField = CardAppearanceStore.class.getDeclaredField("READER"); readerField.setAccessible(true);
        ExecutorService reader = (ExecutorService) readerField.get(null);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var blocker = reader.submit(() -> {
            entered.countDown();
            try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new AssertionError(e); }
        });
        var calls = new java.util.ArrayList<CardAppearanceStore.Cover>();
        java.util.function.Consumer<CardAppearanceStore.Cover> listener = calls::add;
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertNull(CardAppearanceStore.load(app, aid, false, listener));
            worker(() -> { CardAppearanceStore.saveCover(app, aid, source, "fit"); return null; });
            // Leave a readable old file, as can happen after best-effort cleanup fails.
            Files.write(oldFile.toPath(), bytes);
        } finally { release.countDown(); }
        blocker.get(5, TimeUnit.SECONDS); reader.submit(() -> {}).get(5, TimeUnit.SECONDS);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(1, calls.size()); assertNull(calls.get(0));
        var cacheField = CardAppearanceStore.class.getDeclaredField("CACHE"); cacheField.setAccessible(true);
        var cache = (android.util.LruCache<?, ?>) cacheField.get(null);
        assertFalse(cache.snapshot().values().stream()
                .anyMatch(value -> value instanceof CardAppearanceStore.Cover cover && old.equals(cover.identity())));
        assertEquals("fit", CardAppearanceStore.coverMode(app, aid));
        java.lang.ref.Reference.reachabilityFence(listener);
    }

    @Test public void importedTokenSurvivesOriginalDeletionAndKeepsTransparencyWithoutUpscaling() throws Exception {
        worker(() -> {
            File source = File.createTempFile("photo-source-", ".png", app.getCacheDir());
            Bitmap input = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888);
            input.eraseColor(Color.TRANSPARENT); input.setPixel(24, 16, Color.MAGENTA);
            try (FileOutputStream output = new FileOutputStream(source)) {
                assertTrue(input.compress(Bitmap.CompressFormat.PNG, 100, output));
            }
            Uri uri = Uri.parse("content://card-artwork-test/photo");
            Shadows.shadowOf(app.getContentResolver()).registerInputStream(uri,
                    new ByteArrayInputStream(Files.readAllBytes(source.toPath())));
            String token = CardImageProcessor.persistImport(app, uri);
            assertTrue(source.delete());
            try {
                Bitmap loaded = CardImageProcessor.prepareImport(app, token);
                assertEquals(48, loaded.getWidth()); assertEquals(32, loaded.getHeight());
                assertEquals(0, Color.alpha(loaded.getPixel(0, 0)));
                assertEquals(Color.MAGENTA, loaded.getPixel(24, 16));
            } finally { CardImageProcessor.discardImport(app, token); }
            return null;
        });
    }
}
