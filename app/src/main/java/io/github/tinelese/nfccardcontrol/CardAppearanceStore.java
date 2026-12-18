package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** App-local presentation only. No bitmap or appearance setting crosses the NFC protocol. */
final class CardAppearanceStore {
    private static final String PREFS = "card_appearance";
    private static final String REVISION = "revision";
    private static final java.util.regex.Pattern COVER_NAME = java.util.regex.Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.webp");
    private static final Object MUTATIONS = new Object();
    private static final LruCache<String, String> KEYS = new LruCache<>(32 * 1024) {
        @Override protected int sizeOf(String key, String value) { return 256 + key.length() * 2; }
        @Override protected String create(String normalized) { return digestKey(normalized); }
    };
    private static final Set<String> SCENES = Set.of("card", "home", "office", "elevator", "gate",
            "scooter", "car", "parking", "metro", "bus", "campus", "gym");
    private static final ExecutorService READER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, List<WeakReference<Consumer<Cover>>>> LOADING = new HashMap<>();
    private static final LruCache<String, Cover> CACHE = new LruCache<>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Cover value) {
            return value.image.getAllocationByteCount()
                    + (value.soft == null ? 0 : value.soft.getAllocationByteCount());
        }
        // Eviction drops ownership only: an attached drawable may still display the bitmap.
    };

    record Cover(Bitmap image, Bitmap soft, String mode, String identity) {}

    private CardAppearanceStore() {}

    static String scene(Context context, String aid) {
        String value = text(prefs(context), "scene_" + key(aid), "card");
        return value != null && SCENES.contains(value) ? value : "card";
    }

    static void setScene(Context context, String aid, String scene) {
        if (scene == null || !SCENES.contains(scene)) scene = "card";
        String key = requireKey(aid);
        synchronized (MUTATIONS) {
            SharedPreferences prefs = prefs(context);
            if (scene.equals(text(prefs, "scene_" + key, "card"))) return;
            prefs.edit().putString("scene_" + key, scene)
                    .putLong(REVISION, revision(prefs) + 1).apply();
        }
    }

    static long revision(Context context) { return revision(prefs(context)); }

    static java.util.function.LongSupplier revisionReader(Context context) {
        SharedPreferences store = prefs(context);
        return () -> revision(store);
    }

    private static long revision(SharedPreferences prefs) {
        try { return prefs.getLong(REVISION, 0); }
        catch (ClassCastException invalidType) {
            Object value = prefs.getAll().get(REVISION);
            return value instanceof Integer number ? number.longValue() : 0;
        }
    }

    private static String text(SharedPreferences prefs, String name, String fallback) {
        try { return prefs.getString(name, fallback); }
        catch (ClassCastException invalidType) { return fallback; }
    }

    static boolean hasCover(Context context, String aid) {
        return !coverIdentity(context, aid).isEmpty();
    }

    static String coverIdentity(Context context, String aid) {
        String key = key(aid);
        if (key.isEmpty()) return "";
        String value = text(prefs(context), "cover_" + key, "");
        return validIdentity(key, value) ? value : "";
    }

    static String coverMode(Context context, String aid) {
        return "fit".equals(text(prefs(context), "mode_" + key(aid), "fill")) ? "fit" : "fill";
    }

    /** Writes a new immutable file, then atomically publishes its name. Failed input keeps old art. */
    static void saveCover(Context context, String aid, Bitmap image, String mode) throws IOException {
        CardImageProcessor.requireWorker();
        String key = requireKey(aid);
        if (image == null || image.isRecycled()) throw new IOException("照片已失效，请重新选择");
        if (image.getWidth() > CardImageProcessor.MAX_EDGE || image.getHeight() > CardImageProcessor.MAX_EDGE
                || (long) image.getWidth() * image.getHeight() > CardImageProcessor.MAX_PIXELS)
            throw new IOException("照片尺寸过大，请重新导入");
        mode = "fit".equals(mode) ? "fit" : "fill";
        File directory = directory(context);
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("无法保存卡片照片");
        String identity = key + "-" + UUID.randomUUID() + ".webp";
        File staging = new File(directory, identity + ".pending"), target = new File(directory, identity);
        boolean published = false;
        try {
            try (FileOutputStream output = new FileOutputStream(staging)) {
                if (!image.compress(Bitmap.CompressFormat.WEBP_LOSSY, 92, output))
                    throw new IOException("照片编码失败");
                output.flush();
                output.getFD().sync();
            }
            if (!staging.renameTo(target)) throw new IOException("无法保存卡片照片");
            String previous;
            synchronized (MUTATIONS) {
                SharedPreferences prefs = prefs(context);
                previous = text(prefs, "cover_" + key, "");
                long revision = revision(prefs);
                if (!commitCover(prefs, key, prefs.edit().putString("cover_" + key, identity).putString("mode_" + key, mode)
                        .putLong(REVISION, revision + 1))) {
                    throw new IOException("卡片照片设置未能保存");
                }
                published = true;
            }
            try {
                if (validIdentity(key, previous)) new File(directory, previous).delete();
                pruneAbandoned(context, directory);
            } catch (RuntimeException ignored) { /* Published art is valid; cleanup is best effort. */ }
        } catch (RuntimeException | OutOfMemoryError failed) {
            throw new IOException("无法保存卡片照片，请重试", failed);
        } finally {
            staging.delete();
            if (!published) target.delete();
        }
    }

    static void clearCover(Context context, String aid) {
        CardImageProcessor.requireWorker();
        String key = requireKey(aid), previous;
        synchronized (MUTATIONS) {
            SharedPreferences prefs = prefs(context);
            previous = text(prefs, "cover_" + key, "");
            if (!prefs.contains("cover_" + key) && !prefs.contains("mode_" + key)) return;
            long revision = revision(prefs);
            if (!commitCover(prefs, key, prefs.edit().remove("cover_" + key).remove("mode_" + key)
                    .putLong(REVISION, revision + 1))) {
                throw new IllegalStateException("卡片照片未能移除，请重试");
            }
        }
        if (validIdentity(key, previous)) new File(directory(context), previous).delete();
    }

    /** Called under MUTATIONS. Failed commits may have already changed the process cache. */
    @SuppressWarnings("unchecked") // SharedPreferences stores only strings in a set.
    private static boolean commitCover(SharedPreferences prefs, String key, SharedPreferences.Editor change) {
        Map<String, ?> before = prefs.getAll();
        try { if (change.commit()) return true; }
        catch (RuntimeException failed) { /* Restore both false-return and exceptional failures. */ }
        try {
            SharedPreferences.Editor restore = prefs.edit();
            for (String field : List.of("cover_" + key, "mode_" + key, REVISION)) {
                Object value = before.get(field);
                if (value instanceof String text) restore.putString(field, text);
                else if (value instanceof Long number) restore.putLong(field, number);
                else if (value instanceof Integer number) restore.putInt(field, number);
                else if (value instanceof Float number) restore.putFloat(field, number);
                else if (value instanceof Boolean flag) restore.putBoolean(field, flag);
                else if (value instanceof Set<?> set) restore.putStringSet(field, (Set<String>)set);
                else restore.remove(field);
            }
            restore.commit();
        } catch (RuntimeException ignored) { /* Never claim durability after a failed rollback. */ }
        return false;
    }

    /** Returns already decoded art immediately; only a real cache miss needs a callback. */
    static Cover load(Context context, String aid, boolean thumbnail, Consumer<Cover> completion) {
        Context app = context.getApplicationContext();
        String identity = coverIdentity(app, aid);
        if (identity.isEmpty()) return null;
        String cacheKey = cacheKey(app, identity, thumbnail);
        Cover cached = CACHE.get(cacheKey);
        if (cached != null) return cached;
        synchronized (LOADING) {
            List<WeakReference<Consumer<Cover>>> waiting = LOADING.get(cacheKey);
            if (waiting != null) { waiting.add(new WeakReference<>(completion)); return null; }
            waiting = new ArrayList<>();
            waiting.add(new WeakReference<>(completion));
            LOADING.put(cacheKey, waiting);
        }
        READER.execute(() -> {
            Cover cover = null;
            try {
                // A queued decode may outlive an edit. Let its listeners finish below,
                // without decoding a file that is already obsolete.
                Map<String, ?> appearance = prefs(app).getAll();
                String cardKey = key(aid);
                if (identity.equals(appearance.get("cover_" + cardKey))) {
                    String mode = "fit".equals(appearance.get("mode_" + cardKey)) ? "fit" : "fill";
                    Bitmap image = CardImageProcessor.decode(new File(directory(app), identity),
                            thumbnail ? 384 : CardImageProcessor.MAX_EDGE,
                            thumbnail ? 384 * 216 : CardImageProcessor.MAX_PIXELS);
                    cover = new Cover(image, "fit".equals(mode) ? soften(image) : null, mode, identity);
                    CACHE.put(cacheKey, cover);
                }
            } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
                // A missing or damaged private cover safely falls back to the normal card face.
            }
            Cover ready = cover;
            MAIN.post(() -> {
                List<WeakReference<Consumer<Cover>>> waiting;
                synchronized (LOADING) { waiting = LOADING.remove(cacheKey); }
                if (waiting == null) return;
                boolean current = identity.equals(coverIdentity(app, aid));
                for (WeakReference<Consumer<Cover>> reference : waiting) {
                    Consumer<Cover> listener = reference.get();
                    if (listener != null) listener.accept(current ? ready : null);
                }
            });
        });
        return null;
    }

    static Bitmap soften(Bitmap image) {
        android.util.Size size = CardImageProcessor.boundedSize(image.getWidth(), image.getHeight(), 24, 576);
        Bitmap tiny = Bitmap.createScaledBitmap(image, size.getWidth(), size.getHeight(), true);
        // A separate tiny bitmap remains safe even if a preview's source is later released.
        Bitmap soft = tiny.copy(Bitmap.Config.ARGB_8888, true);
        int width = soft.getWidth(), height = soft.getHeight();
        int[] pixels = new int[width * height], next = new int[pixels.length];
        soft.getPixels(pixels, 0, width, 0, 0, width, height);
        for (int pass = 0; pass < 3; pass++) {
            for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                int a = 0, r = 0, g = 0, b = 0;
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    int color = pixels[Math.max(0, Math.min(height - 1, y + dy)) * width
                            + Math.max(0, Math.min(width - 1, x + dx))];
                    a += color >>> 24; r += color >> 16 & 255; g += color >> 8 & 255; b += color & 255;
                }
                next[y * width + x] = (a / 9 << 24) | (r / 9 << 16) | (g / 9 << 8) | b / 9;
            }
            int[] swap = pixels; pixels = next; next = swap;
        }
        soft.setPixels(pixels, 0, width, 0, 0, width, height);
        soft.setDensity(Bitmap.DENSITY_NONE);
        return soft;
    }

    static String key(String aid) {
        if (aid == null || aid.isBlank()) return "";
        return KEYS.get(aid.trim().toUpperCase(Locale.ROOT));
    }

    private static String digestKey(String normalized) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8));
            char[] hex = "0123456789abcdef".toCharArray(), encoded = new char[64];
            for (int index = 0; index < digest.length; index++) {
                int value = digest[index] & 255;
                encoded[index * 2] = hex[value >>> 4];
                encoded[index * 2 + 1] = hex[value & 15];
            }
            return new String(encoded);
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static String requireKey(String aid) {
        String key = key(aid);
        if (key.isEmpty()) throw new IllegalArgumentException("A card AID is required");
        return key;
    }

    private static boolean validIdentity(String key, String identity) {
        return identity != null && identity.length() == key.length() + 42 && identity.startsWith(key)
                && identity.charAt(key.length()) == '-'
                && COVER_NAME.matcher(identity).region(key.length() + 1, identity.length()).matches();
    }

    private static String cacheKey(Context context, String identity, boolean thumbnail) {
        return context.getFilesDir().getAbsolutePath() + ":" + identity + (thumbnail ? ":mini" : ":full");
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static File directory(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), "card-covers");
    }

    private static void pruneAbandoned(Context context, File directory) {
        File[] files = directory.listFiles();
        if (files == null) return;
        java.util.Collection<?> active = prefs(context).getAll().values();
        for (File file : files) {
            String name = file.getName();
            if (name.matches("[0-9a-f]{64}-[0-9a-f-]{36}\\.webp(?:\\.pending)?")
                    && !active.contains(name)
                    && System.currentTimeMillis() - file.lastModified() > 24L * 60 * 60 * 1000)
                file.delete();
        }
    }
}
