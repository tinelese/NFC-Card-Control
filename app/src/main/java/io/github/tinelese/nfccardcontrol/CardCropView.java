package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.util.function.Consumer;

/** Shows the entire source image beneath a movable, resizable 16:9 crop frame. */
final class CardCropView extends View {
    private static final float RATIO = 16f / 9f;
    // Keep the saved-state shape stable: zoom is maximum frame width / current width;
    // x/y are the frame center's offsets as fractions of the complete displayed image.
    record State(float zoom, float x, float y, boolean fit) {
        static State initial() { return new State(1, 0, 0, false); }
    }

    /** Immutable source coordinates, captured on the UI thread and rendered on the image worker. */
    record Crop(float left, float top, float width, float height, boolean fit) {
        Bitmap render(Bitmap source) {
            if (fit) return source;
            // Never enlarge a small image: output pixels cannot exceed the selected source area.
            int widthPixels = Math.max(1, (int) Math.floor(Math.min(1600, width)));
            int heightPixels = Math.max(1, (int) Math.floor(Math.min(900, widthPixels * 9f / 16f)));
            Bitmap result = Bitmap.createBitmap(widthPixels, heightPixels, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(result);
            Matrix transform = new Matrix();
            float scale = Math.max(widthPixels / width, heightPixels / height);
            transform.setScale(scale, scale);
            transform.postTranslate(-left * scale + (widthPixels - width * scale) / 2,
                    -top * scale + (heightPixels - height * scale) / 2);
            canvas.drawBitmap(source, transform, new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
            return result;
        }
    }

    private final Bitmap source;
    private final Bitmap soft;
    private final RectF viewport = new RectF();
    private RectF softBounds;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final ScaleGestureDetector pinch;
    private final Consumer<State> changed;
    private State state;
    private float lastX, lastY, grabX, grabY;
    private int pointer = -1;
    private int corner;
    private RectF resizeStart;

    CardCropView(Context context, Bitmap source, State state, Consumer<State> changed) {
        this(context, source, null, state, changed);
    }

    CardCropView(Context context, Bitmap source, Bitmap soft, State state, Consumer<State> changed) {
        super(context);
        this.source = source;
        this.soft = soft;
        this.state = safe(state);
        this.changed = changed;
        setTag("appearance-crop");
        setContentDescription("完整照片，拖动裁剪框调整位置，拖动四角或双指调整裁剪框大小");
        setFocusable(true);
        setBackground(Ui.background(Ui.palette(context).panel(), context));
        setClipToOutline(true);
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                if (CardCropView.this.state.fit() || getWidth() == 0 || getHeight() == 0) return false;
                State before = CardCropView.this.state;
                float after = Math.max(1, Math.min(6,
                        CardCropView.this.state.zoom() / detector.getScaleFactor()));
                if (!Float.isFinite(after) || before.zoom() == after) return true;
                CardCropView.this.state = new State(after, CardCropView.this.state.x(),
                        CardCropView.this.state.y(), false);
                corner = 0;
                constrain(); notifyChanged(); return true;
            }
        });
    }

    private static State safe(State value) {
        if (value == null) return State.initial();
        float zoom = Float.isFinite(value.zoom()) ? Math.max(1, Math.min(6, value.zoom())) : 1;
        return new State(zoom, Float.isFinite(value.x()) ? value.x() : 0,
                Float.isFinite(value.y()) ? value.y() : 0, value.fit());
    }

    void fit(boolean fit) {
        if (state.fit() == fit) return;
        state = new State(state.zoom(), state.x(), state.y(), fit);
        constrain();
        requestLayout();
        notifyChanged();
    }

    State state() { return state; }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        float imageHeight = width * (source.getHeight() / (float) source.getWidth());
        float upper = Math.min(Ui.dp(getContext(), 420), width * 1.2f);
        float height = state.fit() ? width / RATIO : Math.max(width / RATIO, Math.min(imageHeight, upper));
        int desired = Math.max(1, Math.round(height));
        setMeasuredDimension(width, resolveSize(desired, heightSpec));
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        constrain();
    }

    private float scale() {
        float horizontal = getWidth() / (float) source.getWidth();
        float vertical = getHeight() / (float) source.getHeight();
        return Math.min(horizontal, vertical);
    }

    private void constrain() {
        if (getWidth() == 0 || getHeight() == 0 || state.fit()) return;
        RectF image = imageBounds();
        float width = Math.min(image.width(), image.height() * RATIO) / state.zoom();
        float maxX = Math.max(0, (image.width() - width) / (2 * image.width()));
        float maxY = Math.max(0, (image.height() - width / RATIO) / (2 * image.height()));
        state = new State(state.zoom(), Math.max(-maxX, Math.min(maxX, state.x())),
                Math.max(-maxY, Math.min(maxY, state.y())), false);
    }

    RectF imageBounds() {
        float width = source.getWidth() * scale(), height = source.getHeight() * scale();
        float x = getWidth() / 2f, y = getHeight() / 2f;
        return new RectF(x - width / 2, y - height / 2, x + width / 2, y + height / 2);
    }

    RectF cropFrame() { return cropFrame(imageBounds()); }

    private RectF cropFrame(RectF image) {
        float width = Math.min(image.width(), image.height() * RATIO) / state.zoom();
        float height = width / RATIO;
        float x = image.centerX() + state.x() * image.width();
        float y = image.centerY() + state.y() * image.height();
        return new RectF(x - width / 2, y - height / 2, x + width / 2, y + height / 2);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getWidth() == 0 || getHeight() == 0) return;
        paint.setColorFilter(null);
        paint.setAlpha(255);
        if (state.fit() && soft != null) {
            if (softBounds == null || viewport.right != getWidth() || viewport.bottom != getHeight()) {
                viewport.set(0, 0, getWidth(), getHeight());
                softBounds = CardImageProcessor.placement(soft.getWidth(), soft.getHeight(), viewport, false);
            }
            canvas.drawBitmap(soft, null, softBounds, paint);
            paint.setColor(Ui.dark(getContext()) ? 0x63233135 : 0x47657570);
            canvas.drawRect(viewport, paint);
            paint.setAlpha(255);
        }
        RectF image = imageBounds();
        canvas.drawBitmap(source, null, image, paint);
        if (!state.fit()) {
            RectF frame = cropFrame(image);
            paint.setStyle(Paint.Style.FILL); paint.setColor(0x880b171a);
            canvas.drawRect(image.left, image.top, image.right, frame.top, paint);
            canvas.drawRect(image.left, frame.bottom, image.right, image.bottom, paint);
            canvas.drawRect(image.left, frame.top, frame.left, frame.bottom, paint);
            canvas.drawRect(frame.right, frame.top, image.right, frame.bottom, paint);
            paint.setColor(0x66ffffff); paint.setStrokeWidth(Ui.dp(getContext(), .6f));
            for (int division = 1; division < 3; division++) {
                float x = frame.left + frame.width() * division / 3f;
                float y = frame.top + frame.height() * division / 3f;
                canvas.drawLine(x, frame.top, x, frame.bottom, paint);
                canvas.drawLine(frame.left, y, frame.right, y, paint);
            }
            paint.setColor(0xfff4fffb); paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), 1.5f)); canvas.drawRect(frame, paint);
            paint.setStrokeWidth(Ui.dp(getContext(), 4)); paint.setStrokeCap(Paint.Cap.ROUND);
            float length = Math.min(Ui.dp(getContext(), 18), frame.height() / 3);
            drawCorner(canvas, frame.left, frame.top, length, length);
            drawCorner(canvas, frame.right, frame.top, -length, length);
            drawCorner(canvas, frame.left, frame.bottom, length, -length);
            drawCorner(canvas, frame.right, frame.bottom, -length, -length);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    private void drawCorner(Canvas canvas, float x, float y, float dx, float dy) {
        canvas.drawLine(x, y, x + dx, y, paint); canvas.drawLine(x, y, x, y + dy, paint);
    }

    Crop crop() {
        if (state.fit()) return new Crop(0, 0, source.getWidth(), source.getHeight(), true);
        if (getWidth() == 0 || getHeight() == 0) throw new IllegalStateException("图片尚未显示，请稍后保存");
        RectF image = imageBounds(), frame = cropFrame(image);
        float scale = scale();
        return new Crop(Math.max(0, (frame.left - image.left) / scale), Math.max(0, (frame.top - image.top) / scale),
                frame.width() / scale, frame.height() / scale, false);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || state.fit()) return super.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            RectF frame = cropFrame(); corner = cornerAt(frame, event.getX(), event.getY());
            if (corner == 0 && !frame.contains(event.getX(), event.getY())) return false;
            resizeStart = frame;
            if (corner != 0) {
                grabX = (corner == 2 || corner == 4 ? frame.right : frame.left) - event.getX();
                grabY = (corner >= 3 ? frame.bottom : frame.top) - event.getY();
            }
        }
        pinch.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                pointer = event.getPointerId(0); lastX = event.getX(); lastY = event.getY();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            }
            case MotionEvent.ACTION_MOVE -> movePointer(event);
            case MotionEvent.ACTION_POINTER_DOWN -> {
                corner = 0;
                resizeStart = null;
            }
            case MotionEvent.ACTION_POINTER_UP -> {
                int lifted = event.getActionIndex();
                int next = event.findPointerIndex(pointer);
                if (next < 0 || next == lifted) next = lifted == 0 ? 1 : 0;
                pointer = event.getPointerId(next);
                lastX = event.getX(next);
                lastY = event.getY(next);
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.getActionMasked() == MotionEvent.ACTION_UP) movePointer(event);
                pointer = -1; corner = 0; resizeStart = null;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
            }
            default -> { }
        }
        return true;
    }

    private void movePointer(MotionEvent event) {
        int index = event.findPointerIndex(pointer);
        if (index < 0) return;
        float x = event.getX(index), y = event.getY(index);
        if (x == lastX && y == lastY) return;
        if (!pinch.isInProgress() && event.getPointerCount() == 1 && getWidth() > 0 && getHeight() > 0) {
            State before = state;
            if (corner != 0) resize(x + grabX, y + grabY);
            else {
                RectF image = imageBounds();
                state = new State(state.zoom(), state.x() + (x - lastX) / image.width(),
                        state.y() + (y - lastY) / image.height(), false);
            }
            constrain();
            if (!state.equals(before)) notifyChanged();
        }
        lastX = x;
        lastY = y;
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    private int cornerAt(RectF frame, float x, float y) {
        // Leave a movable center even when the user has made a small frame.
        float hit = Math.min(Ui.dp(getContext(), 24), Math.min(frame.width(), frame.height()) * .35f);
        if (Math.abs(x - frame.left) <= hit && Math.abs(y - frame.top) <= hit) return 1;
        if (Math.abs(x - frame.right) <= hit && Math.abs(y - frame.top) <= hit) return 2;
        if (Math.abs(x - frame.left) <= hit && Math.abs(y - frame.bottom) <= hit) return 3;
        if (Math.abs(x - frame.right) <= hit && Math.abs(y - frame.bottom) <= hit) return 4;
        return 0;
    }

    private void resize(float x, float y) {
        if (resizeStart == null) return;
        RectF image = imageBounds();
        boolean right = corner == 2 || corner == 4, bottom = corner == 3 || corner == 4;
        float anchorX = right ? resizeStart.left : resizeStart.right;
        float anchorY = bottom ? resizeStart.top : resizeStart.bottom;
        float dx = (right ? 1 : -1) * (x - anchorX), dy = (bottom ? 1 : -1) * (y - anchorY);
        float maximum = Math.min(right ? image.right - anchorX : anchorX - image.left,
                (bottom ? image.bottom - anchorY : anchorY - image.top) * RATIO);
        float largest = Math.min(image.width(), image.height() * RATIO);
        float width = Math.max(largest / 6, Math.min(maximum, (dx + dy / RATIO) / (1 + 1 / (RATIO * RATIO))));
        float centerX = anchorX + (right ? width / 2 : -width / 2);
        float centerY = anchorY + (bottom ? width / (2 * RATIO) : -width / (2 * RATIO));
        state = new State(largest / width, (centerX - image.centerX()) / image.width(),
                (centerY - image.centerY()) / image.height(), false);
    }

    private void notifyChanged() {
        invalidate();
        if (changed != null) changed.accept(state);
    }
}
