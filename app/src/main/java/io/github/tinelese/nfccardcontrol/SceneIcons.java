package io.github.tinelese.nfccardcontrol;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import java.util.List;

/** User-selected presentation symbols. IDs never imply a card's purpose or learning label. */
public final class SceneIcons {
    public record Entry(String id, String label) {}

    private static final List<Entry> ENTRIES = List.of(
        new Entry("card", "通用卡"), new Entry("home", "家"), new Entry("office", "公司"),
        new Entry("elevator", "电梯"), new Entry("gate", "小区门"), new Entry("scooter", "电动车"),
        new Entry("car", "汽车"), new Entry("parking", "停车场"), new Entry("metro", "地铁"),
        new Entry("bus", "公交"), new Entry("campus", "校园"), new Entry("gym", "健身"));

    private SceneIcons() {}

    public static List<Entry> entries() { return ENTRIES; }
    public static boolean valid(String id) { return ENTRIES.stream().anyMatch(entry -> entry.id().equals(id)); }
    public static String label(String id) {
        return ENTRIES.stream().filter(entry -> entry.id().equals(id)).findFirst().orElse(ENTRIES.get(0)).label();
    }
    public static Drawable drawable(String id, int color) { return new Symbol(valid(id) ? id : "card", color); }

    /** A 24-unit viewport with two-unit round strokes and one-unit outer breathing room. */
    private static final class Symbol extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int color;
        private int alpha = 255;
        private ColorFilter filter;
        private ColorStateList tint;
        private PorterDuff.Mode tintMode = PorterDuff.Mode.SRC_IN;

        Symbol(String id, int color) {
            this.color = color;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            switch (id) {
                case "home" -> {
                    line(3, 10, 12, 3, 21, 10);
                    line(5, 9, 5, 21, 10, 21, 10, 15, 14, 15, 14, 21, 19, 21, 19, 9);
                }
                case "office" -> {
                    line(3, 21, 21, 21); line(5, 21, 5, 6, 14, 6, 14, 21);
                    line(9, 6, 9, 3, 16, 3, 16, 11, 20, 11, 20, 21);
                    line(8, 10, 8, 11); line(11, 10, 11, 11);
                    line(8, 15, 8, 16); line(11, 15, 11, 16);
                }
                case "elevator" -> {
                    round(3, 3, 21, 21, 2);
                    line(7, 16, 7, 8); line(5, 10, 7, 8, 9, 10);
                    line(17, 8, 17, 16); line(15, 14, 17, 16, 19, 14);
                }
                case "gate" -> {
                    line(2, 21, 22, 21); line(3, 21, 3, 9, 7, 9);
                    line(17, 9, 21, 9, 21, 21);
                    path.moveTo(7, 21); path.lineTo(7, 7); path.quadTo(12, 2, 17, 7); path.lineTo(17, 21);
                    line(12, 8, 12, 18);
                }
                case "scooter" -> {
                    circle(5, 18, 2.5f); circle(19, 18, 2.5f);
                    line(7.5f, 18, 14, 18, 17.5f, 13.5f);
                    line(19, 15.5f, 16.5f, 4, 13.5f, 4);
                    line(5, 18, 5, 13, 9, 13); line(3, 10, 8, 10);
                }
                case "car" -> {
                    line(4, 10, 6.5f, 4, 17.5f, 4, 20, 10);
                    round(3, 10, 21, 18, 2);
                    line(5, 18, 5, 20); line(19, 18, 19, 20);
                    line(6, 14, 7, 14); line(17, 14, 18, 14);
                }
                case "parking" -> {
                    round(3, 3, 21, 21, 2);
                    line(9, 17, 9, 7, 13, 7);
                    path.cubicTo(17, 7, 17, 13, 13, 13); path.lineTo(9, 13);
                }
                case "metro" -> {
                    round(5, 2.5f, 19, 19, 3);
                    line(5, 12, 19, 12); line(10, 6, 14, 6);
                    line(8, 16, 8.5f, 16); line(15.5f, 16, 16, 16);
                    line(8, 19, 6, 22); line(16, 19, 18, 22); line(8, 21, 16, 21);
                }
                case "bus" -> {
                    round(5, 3, 19, 19, 2);
                    line(8, 7, 16, 7); line(5, 12, 19, 12);
                    line(5, 7, 2, 7, 2, 11); line(19, 7, 22, 7, 22, 11);
                    line(8, 16, 8.5f, 16); line(15.5f, 16, 16, 16);
                    line(7, 19, 7, 21); line(17, 19, 17, 21);
                }
                case "campus" -> {
                    line(2, 9, 12, 4, 22, 9, 12, 14, 2, 9);
                    path.moveTo(6, 11); path.lineTo(6, 17); path.quadTo(12, 22, 18, 17); path.lineTo(18, 11);
                    line(22, 9, 22, 15);
                }
                case "gym" -> {
                    round(5, 5, 9, 19, 1); round(15, 5, 19, 19, 1);
                    line(9, 12, 15, 12); line(2, 9, 2, 15, 5, 15); line(2, 9, 5, 9);
                    line(19, 9, 22, 9, 22, 15, 19, 15);
                }
                default -> { round(3, 5, 21, 19, 2); line(3, 9, 21, 9); }
            }
            updatePaint();
        }
        private void line(float... coordinates) {
            path.moveTo(coordinates[0], coordinates[1]);
            for (int i = 2; i < coordinates.length; i += 2) path.lineTo(coordinates[i], coordinates[i + 1]);
        }
        private void round(float left, float top, float right, float bottom, float radius) {
            path.addRoundRect(left, top, right, bottom, radius, radius, Path.Direction.CW);
        }
        private void circle(float x, float y, float radius) { path.addCircle(x, y, radius, Path.Direction.CW); }
        private void updatePaint() {
            paint.setColor(color);
            paint.setAlpha((Color.alpha(color) * alpha + 127) / 255);
            paint.setColorFilter(filter != null ? filter : tint == null ? null
                : new PorterDuffColorFilter(tint.getColorForState(getState(), tint.getDefaultColor()), tintMode));
        }
        @Override public void draw(Canvas canvas) {
            Rect bounds = getBounds(); float side = Math.min(bounds.width(), bounds.height());
            if (side <= 0) return;
            int saved = canvas.save();
            canvas.translate(bounds.left + (bounds.width() - side) / 2f, bounds.top + (bounds.height() - side) / 2f);
            canvas.scale(side / 24f, side / 24f);
            canvas.drawPath(path, paint); canvas.restoreToCount(saved);
        }
        @Override public int getIntrinsicWidth() { return 24; }
        @Override public int getIntrinsicHeight() { return 24; }
        @Override public void setAlpha(int alpha) { this.alpha = Math.max(0, Math.min(255, alpha)); updatePaint(); invalidateSelf(); }
        @Override public int getAlpha() { return alpha; }
        @Override public void setColorFilter(ColorFilter filter) { this.filter = filter; updatePaint(); invalidateSelf(); }
        @Override public ColorFilter getColorFilter() { return filter; }
        @Override public void setTintList(ColorStateList tint) { this.tint = tint; updatePaint(); invalidateSelf(); }
        @Override public void setTintMode(PorterDuff.Mode mode) {
            tintMode = mode == null ? PorterDuff.Mode.SRC_IN : mode; updatePaint(); invalidateSelf();
        }
        @Override public boolean isStateful() { return tint != null && tint.isStateful(); }
        @Override protected boolean onStateChange(int[] state) {
            if (!isStateful()) return false;
            updatePaint(); invalidateSelf(); return true;
        }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
