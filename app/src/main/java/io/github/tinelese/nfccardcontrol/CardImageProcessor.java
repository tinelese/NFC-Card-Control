package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Size;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

/** Bounded, private photo ingestion. ImageDecoder applies EXIF rotation and reflection. */
final class CardImageProcessor {
    static final int MAX_EDGE = 1600;
    static final int MAX_PIXELS = 1600 * 900;
    private static final long MAX_BYTES = 48L * 1024 * 1024;
    private static final long IMPORT_AGE = 24L * 60 * 60 * 1000;
    private static final String TOKEN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.bin";

    private CardImageProcessor() {}

    static Bitmap prepare(Context context, Uri uri) throws IOException {
        String token = persistImport(context, uri);
        try { return prepareImport(context, token); }
        finally { discardImport(context, token); }
    }

    /** The opaque token, never a path or bitmap, may be placed in saved instance state. */
    static String persistImport(Context context, Uri uri) throws IOException {
        requireWorker();
        if (uri == null || !"content".equals(uri.getScheme()))
            throw new IOException("请从系统相册重新选择图片");
        File directory = imports(context);
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IOException("无法创建照片临时文件");
        File[] abandoned = directory.listFiles();
        if (abandoned != null) for (File file : abandoned)
            if (file.getName().matches(TOKEN) && System.currentTimeMillis() - file.lastModified() > IMPORT_AGE)
                file.delete();
        String token = UUID.randomUUID() + ".bin";
        File target = new File(directory, token);
        boolean complete = false;
        try {
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                    FileOutputStream output = new FileOutputStream(target)) {
                if (input == null) throw new IOException("无法读取所选照片");
                byte[] buffer = new byte[32768];
                long bytes = 0, started = SystemClock.elapsedRealtime();
                int count;
                while ((count = input.read(buffer)) != -1) {
                    bytes += count;
                    if (bytes > MAX_BYTES) throw new IOException("图片文件过大，请选择 48 MB 以内的照片");
                    if (SystemClock.elapsedRealtime() - started > 30000)
                        throw new IOException("读取照片超时，请重新选择");
                    if (count > 0) output.write(buffer, 0, count);
                }
                if (bytes == 0) throw new IOException("照片文件为空");
            }
            complete = true;
            return token;
        } catch (SecurityException denied) {
            throw new IOException("照片读取权限已失效，请重新选择", denied);
        } finally {
            if (!complete) target.delete();
        }
    }

    static Bitmap prepareImport(Context context, String token) throws IOException {
        requireWorker();
        File input = importFile(context, token);
        if (!input.isFile() || input.length() == 0 || input.length() > MAX_BYTES)
            throw new IOException("临时照片已失效，请重新选择");
        return decode(input, MAX_EDGE, MAX_PIXELS);
    }

    static void discardImport(Context context, String token) {
        requireWorker();
        if (token != null && token.matches(TOKEN)) new File(imports(context), token).delete();
    }

    static Bitmap decode(File file, int maxEdge, int maxPixels) throws IOException {
        requireWorker();
        try {
            Bitmap image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file), (decoder, info, source) -> {
                int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                // Reject pathological headers before allocating decoded pixels. Ordinary large
                // camera photos and panoramas still decode directly to the bounded target.
                if (width <= 0 || height <= 0 || width > 65535 || height > 65535
                        || (long) width * height > 200_000_000L
                        || (long) Math.max(width, height) > 128L * Math.min(width, height))
                    throw new IllegalArgumentException("image dimensions unsupported");
                Size size = boundedSize(width, height, maxEdge, maxPixels);
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
                decoder.setTargetSize(size.getWidth(), size.getHeight());
                decoder.setOnPartialImageListener(error -> false);
            });
            if (image == null) throw new IOException("无法解码所选图片");
            image.setDensity(Bitmap.DENSITY_NONE);
            return image;
        } catch (IOException | RuntimeException | OutOfMemoryError failed) {
            throw new IOException("图片损坏或格式不受支持，请选择其他照片", failed);
        }
    }

    static Size boundedSize(int width, int height, int maxEdge, int maxPixels) {
        if (width <= 0 || height <= 0 || maxEdge <= 0 || maxPixels <= 0)
            throw new IllegalArgumentException("invalid image bounds");
        double scale = Math.min(1d, Math.min((double) maxEdge / Math.max(width, height),
                Math.sqrt((double) maxPixels / ((long) width * height))));
        return new Size(Math.max(1, (int) Math.floor(width * scale)),
                Math.max(1, (int) Math.floor(height * scale)));
    }

    /** Destination geometry preserves aspect ratio for both centered crop and complete fit. */
    static RectF placement(int width, int height, RectF bounds, boolean fit) {
        float scale = fit ? Math.min(bounds.width() / width, bounds.height() / height)
                : Math.max(bounds.width() / width, bounds.height() / height);
        float w = width * scale, h = height * scale;
        return new RectF(bounds.centerX() - w / 2, bounds.centerY() - h / 2,
                bounds.centerX() + w / 2, bounds.centerY() + h / 2);
    }

    private static File imports(Context context) {
        return new File(context.getApplicationContext().getCacheDir(), "card-photo-imports");
    }

    private static File importFile(Context context, String token) throws IOException {
        if (token == null || !token.matches(TOKEN)) throw new IOException("临时照片标识无效");
        return new File(imports(context), token);
    }

    static void requireWorker() {
        if (Looper.myLooper() == Looper.getMainLooper())
            throw new IllegalStateException("Photo I/O must run on a worker");
    }
}
