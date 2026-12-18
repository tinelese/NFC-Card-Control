package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import java.util.function.Consumer;

/** A shared photo face with bounded asynchronous decoding and readable foreground contrast. */
final class CardCoverDrawable extends Drawable {
    private final Ui.Satin placeholder;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path clip = new Path();
    private final RectF area = new RectF();
    private RectF photoArea, backdropArea;
    private LinearGradient shade;
    private final boolean thumbnail, dark, material;
    private final float radius;
    private final Consumer<CardAppearanceStore.Cover> loaded;
    private CardAppearanceStore.Cover cover;
    private int alpha = 255;
    private ColorFilter filter;

    CardCoverDrawable(Context context, String aid, boolean thumbnail) {
        this(context, thumbnail);
        cover = CardAppearanceStore.load(context, aid, thumbnail, loaded);
    }

    CardCoverDrawable(Context context, Bitmap image, String mode, boolean thumbnail) {
        this(context, thumbnail);
        if (image != null && !image.isRecycled()) {
            String safeMode = "fit".equals(mode) ? "fit" : "fill";
            cover = new CardAppearanceStore.Cover(image,
                    "fit".equals(safeMode) ? CardAppearanceStore.soften(image) : null, safeMode, "preview");
        }
    }

    private CardCoverDrawable(Context context, boolean thumbnail) {
        this.thumbnail = thumbnail;
        dark = Ui.dark(context);
        material = Ui.material(context);
        radius = Ui.dp(context, thumbnail ? 8 : 32);
        placeholder = new Ui.Satin(context, true);
        loaded = next -> { cover = next; photoArea = backdropArea = null; invalidateSelf(); };
    }

    @Override public void draw(Canvas canvas) {
        RectF bounds = area;
        if (bounds.isEmpty() || alpha == 0) return;
        int save = alpha == 255 ? canvas.save() : canvas.saveLayerAlpha(bounds, alpha);
        canvas.clipPath(clip);
        placeholder.draw(canvas);
        CardAppearanceStore.Cover current = cover;
        if (current != null && !current.image().isRecycled()) {
            paint.setShader(null);
            paint.setColorFilter(filter);
            paint.setAlpha(255);
            if ("fit".equals(current.mode()) && current.soft() != null) {
                if (backdropArea == null) backdropArea = CardImageProcessor.placement(
                        current.soft().getWidth(), current.soft().getHeight(), bounds, false);
                canvas.drawBitmap(current.soft(), null, backdropArea, paint);
                paint.setColorFilter(null);
                paint.setColor(dark ? 0x63233135 : 0x47657570);
                canvas.drawRect(bounds, paint);
                paint.setColorFilter(filter);
                paint.setAlpha(255);
            }
            if (photoArea == null) photoArea = CardImageProcessor.placement(
                    current.image().getWidth(), current.image().getHeight(), bounds, "fit".equals(current.mode()));
            canvas.drawBitmap(current.image(), null, photoArea, paint);
            paint.setColorFilter(null);
            if (!thumbnail) {
                if (shade == null) shade = new LinearGradient(bounds.left, bounds.top, bounds.left, bounds.bottom,
                        new int[]{dark ? 0x85202c30 : 0x75202c30, 0x33121e22, 0xb509171c},
                        new float[]{0, .42f, 1}, Shader.TileMode.CLAMP);
                paint.setShader(shade);
                canvas.drawRect(bounds, paint);
                paint.setShader(null);
            } else {
                paint.setColor(0x1408181b);
                canvas.drawRect(bounds, paint);
            }
            if (material) {
                paint.setColor(dark ? 0x24ffffff : 0x46ffffff);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1);
                canvas.drawRoundRect(bounds, radius, radius, paint);
                paint.setStyle(Paint.Style.FILL);
            }
        }
        canvas.restoreToCount(save);
    }

    @Override protected void onBoundsChange(Rect bounds) {
        area.set(bounds); clip.reset();
        if (!area.isEmpty()) clip.addRoundRect(area, radius, radius, Path.Direction.CW);
        photoArea = backdropArea = null; shade = null;
        placeholder.setBounds(bounds);
    }
    @Override public void getOutline(Outline outline) { outline.setRoundRect(getBounds(), radius); }
    @Override public void setAlpha(int alpha) {
        if (this.alpha == alpha) return;
        this.alpha = alpha;
        invalidateSelf();
    }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter filter) {
        if (this.filter == filter) return;
        this.filter = filter;
        placeholder.setColorFilter(filter);
        invalidateSelf();
    }
    @Override public ColorFilter getColorFilter() { return filter; }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
