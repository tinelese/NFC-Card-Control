package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Crop geometry and direct touch gestures, independent of bitmap decoding or NFC. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
public class CardCrop0925Test {
    private static CardCropView view(Bitmap image, CardCropView.State state, int width) {
        CardCropView view = new CardCropView(RuntimeEnvironment.getApplication(), image, state, ignored -> {});
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        view.layout(0, 0, width, view.getMeasuredHeight());
        return view;
    }

    private static void contained(RectF outer, RectF inner) {
        assertTrue(inner.left >= outer.left - .001f); assertTrue(inner.top >= outer.top - .001f);
        assertTrue(inner.right <= outer.right + .001f); assertTrue(inner.bottom <= outer.bottom + .001f);
    }

    private static void gesture(CardCropView view, float x, float y, float nextX, float nextY) {
        long time = android.os.SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent move = MotionEvent.obtain(time, time + 20, MotionEvent.ACTION_MOVE, nextX, nextY, 0);
        MotionEvent up = MotionEvent.obtain(time, time + 40, MotionEvent.ACTION_UP, nextX, nextY, 0);
        try { assertTrue(view.onTouchEvent(down)); assertTrue(view.onTouchEvent(move)); assertTrue(view.onTouchEvent(up)); }
        finally { down.recycle(); move.recycle(); up.recycle(); }
    }

    private static void touch(CardCropView view, long down, long at, int action, int[] ids, float[] xs, float y) {
        var properties = new MotionEvent.PointerProperties[ids.length];
        var coords = new MotionEvent.PointerCoords[ids.length];
        for (int i = 0; i < ids.length; i++) {
            properties[i] = new MotionEvent.PointerProperties(); properties[i].id = ids[i];
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords(); coords[i].x = xs[i]; coords[i].y = y;
            coords[i].pressure = coords[i].size = 1;
        }
        MotionEvent event = MotionEvent.obtain(down, at, action, ids.length, properties, coords, 0, 0,
                1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        try { assertTrue(view.onTouchEvent(event)); } finally { event.recycle(); }
    }

    @Test public void finalLiftCoordinatesApplyToMovementAndCornerResize() {
        Bitmap source = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888);
        try {
            for (boolean corner : new boolean[]{false, true}) {
                var state = new CardCropView.State(2, 0, 0, false);
                var normal = view(source, state, 760);
                var batched = view(source, state, 760);
                RectF frame = normal.cropFrame();
                float x = corner ? frame.right : frame.centerX();
                float y = corner ? frame.bottom : frame.centerY();
                float end = x + 18;
                gesture(normal, x, y, end, y);
                long down = android.os.SystemClock.uptimeMillis();
                touch(batched, down, down, MotionEvent.ACTION_DOWN, new int[]{0}, new float[]{x}, y);
                touch(batched, down, down + 24, MotionEvent.ACTION_UP, new int[]{0}, new float[]{end}, y);
                assertNotEquals(state, normal.state());
                assertEquals(normal.state(), batched.state());
            }
        } finally { source.recycle(); }
    }

    @Test public void grabbingInsideAnyCornerResizesByTheDistanceActuallyDragged() {
        Bitmap source = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888);
        try {
            for (boolean right : new boolean[]{false, true}) for (boolean bottom : new boolean[]{false, true}) {
                var state = new CardCropView.State(2, 0, 0, false);
                var exact = view(source, state, 760);
                var inside = view(source, state, 760);
                RectF frame = exact.cropFrame();
                float x = right ? frame.right : frame.left, y = bottom ? frame.bottom : frame.top;
                float insetX = right ? -9 : 9, insetY = bottom ? -7 : 7;
                gesture(exact, x, y, x + insetX, y + insetY);
                gesture(inside, x + insetX, y + insetY, x + 2*insetX, y + 2*insetY);
                assertEquals(exact.crop().left(), inside.crop().left(), .01f);
                assertEquals(exact.crop().top(), inside.crop().top(), .01f);
                assertEquals(exact.crop().width(), inside.crop().width(), .01f);
            }
        } finally { source.recycle(); }
    }

    @Test public void cancellationDoesNotApplyTheLiftPosition() {
        Bitmap source = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888);
        try {
            var state = new CardCropView.State(2, 0, 0, false);
            var crop = view(source, state, 760);
            RectF frame = crop.cropFrame();
            long down = android.os.SystemClock.uptimeMillis();
            touch(crop, down, down, MotionEvent.ACTION_DOWN, new int[]{0}, new float[]{frame.centerX()}, frame.centerY());
            touch(crop, down, down + 24, MotionEvent.ACTION_CANCEL, new int[]{0}, new float[]{frame.centerX()+18}, frame.centerY());
            assertEquals(state, crop.state());
        } finally { source.recycle(); }
    }

    @Test public void remainingFingerContinuesFromItsLiftEventPositionWithoutResizingOrJumping() {
        Bitmap source = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888);
        for (int lifted : new int[]{0, 1}) {
            CardCropView view = view(source, new CardCropView.State(2, 0, 0, false), 760);
            RectF frame = view.cropFrame();
            float x = frame.left, y = frame.top;
            long down = android.os.SystemClock.uptimeMillis();
            touch(view, down, down, MotionEvent.ACTION_DOWN, new int[]{0}, new float[]{x}, y);
            touch(view, down, down+5, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    new int[]{0,1}, new float[]{x, x+50}, y);
            touch(view, down, down+10, MotionEvent.ACTION_POINTER_UP | (lifted << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    new int[]{0,1}, new float[]{x+7,x+50}, y);
            int keep = 1-lifted;
            float next = (keep == 0 ? x+7 : x+50) + 5;
            touch(view, down, down+15, MotionEvent.ACTION_MOVE, new int[]{keep}, new float[]{next}, y);
            assertEquals(frame.width(), view.cropFrame().width(), .01f);
            assertEquals(frame.left + 5, view.cropFrame().left, .01f);
            touch(view, down, down+20, MotionEvent.ACTION_UP, new int[]{keep}, new float[]{next}, y);
        }
    }

    @Test public void portraitLandscapeAndPanoramaRemainEntirelyVisibleBeneathBoundedFrame() {
        for (int[] size : new int[][]{{900, 1200}, {1200, 900}, {1600, 160}}) {
            Bitmap source = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888);
            CardCropView view = view(source, CardCropView.State.initial(), 760);
            RectF image = view.imageBounds(), frame = view.cropFrame();
            contained(new RectF(0, 0, view.getWidth(), view.getHeight()), image);
            assertEquals(size[0] / (float) size[1], image.width() / image.height(), .001f);
            contained(image, frame); assertEquals(16f / 9, frame.width() / frame.height(), .001f);
            assertTrue(view.getHeight() <= Ui.dp(view.getContext(), 420));
            CardCropView.Crop crop = view.crop();
            assertTrue(crop.left() >= 0); assertTrue(crop.top() >= 0);
            assertTrue(crop.left() + crop.width() <= size[0] + .001f);
            assertTrue(crop.top() + crop.height() <= size[1] + .001f);
        }
    }

    @Test public void restoredFitCanSwitchAndSaveWithinBoundsBeforeAnotherLayout() {
        Bitmap image = Bitmap.createBitmap(800, 450, Bitmap.Config.ARGB_8888);
        CardCropView view = view(image, new CardCropView.State(2, 4, -3, true), 640);
        assertTrue(view.crop().fit());
        view.fit(false);
        contained(view.imageBounds(), view.cropFrame());
        CardCropView.Crop stored = view.crop();
        assertTrue(stored.left() + stored.width() <= 800.001f);
        assertTrue(stored.top() + stored.height() <= 450.001f);
        assertEquals(400, stored.width(), .001f);
    }

    @Test public void restoringAnInvalidComponentKeepsTheFullImageChoiceAndOtherCoordinates() {
        Bitmap image = Bitmap.createBitmap(800, 450, Bitmap.Config.ARGB_8888);
        CardCropView view = view(image, new CardCropView.State(2, Float.NaN, -.15f, true), 640);
        assertTrue(view.crop().fit());
        view.fit(false);
        assertEquals(2, view.state().zoom(), 0);
        assertEquals(0, view.state().x(), 0);
        assertEquals(-.15f, view.state().y(), .001f);
    }

    @Test public void draggingFrameToEitherExtremeClampsItWithoutMovingOrStretchingSource() {
        Bitmap source = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888);
        CardCropView view = view(source, new CardCropView.State(2, 0, 0, false), 760);
        RectF originalImage = view.imageBounds();
        float frameWidth = view.cropFrame().width();
        for (float destination : new float[]{-5000, 5000}) {
            RectF frame = view.cropFrame();
            gesture(view, frame.centerX(), frame.centerY(), destination, destination);
            assertEquals(originalImage, view.imageBounds());
            contained(view.imageBounds(), view.cropFrame());
            assertEquals(frameWidth, view.cropFrame().width(), .001f);
            assertEquals(16f / 9, view.cropFrame().width() / view.cropFrame().height(), .001f);
        }
    }

    @Test public void cornerResizeKeepsOppositeCornerAndRestoresSameSourceCropAtAnotherSize() {
        Bitmap source = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888);
        CardCropView view = view(source, CardCropView.State.initial(), 760);
        RectF before = view.cropFrame();
        gesture(view, before.right, before.bottom, before.left + before.width() * .65f,
                before.top + before.height() * .65f);
        RectF after = view.cropFrame();
        assertEquals(before.left, after.left, .001f); assertEquals(before.top, after.top, .001f);
        assertTrue(after.width() < before.width()); contained(view.imageBounds(), after);
        CardCropView.Crop expected = view.crop();
        CardCropView restored = view(source, view.state(), 600);
        CardCropView.Crop actual = restored.crop();
        assertEquals(expected.left(), actual.left(), .002f); assertEquals(expected.top(), actual.top(), .002f);
        assertEquals(expected.width(), actual.width(), .002f); assertEquals(expected.height(), actual.height(), .002f);
        restored.fit(true);
        CardCropView.Crop full = restored.crop();
        assertTrue(full.fit()); assertEquals(900, full.width(), 0); assertEquals(1200, full.height(), 0);
    }
    @Test public void cropDoesNotRepublishIdenticalPositionsAtBoundary() {
        Bitmap image = Bitmap.createBitmap(800,450,Bitmap.Config.ARGB_8888);
        try {
            var updates = new java.util.ArrayList<CardCropView.State>();
            var crop = new CardCropView(RuntimeEnvironment.getApplication(),image,
                    new CardCropView.State(2,0,0,false),updates::add);
            crop.layout(0,0,800,450);
            gesture(crop,400,225,720,225);
            assertEquals(1,updates.size());
            RectF frame = crop.cropFrame();
            gesture(crop,frame.centerX(),225,frame.centerX()+25,225);
            assertEquals(1,updates.size());
            gesture(crop,frame.centerX(),225,frame.centerX()-25,225);
            assertEquals(2,updates.size()); assertTrue(crop.cropFrame().centerX() < frame.centerX());
        } finally { image.recycle(); }
    }
}
