package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.animation.ValueAnimator;
import android.view.*;

import java.time.Duration;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowSettings;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class OverlayMotion072Test {
    @Before
    public void controlAnimationFrames() {
        // A paused main looper alone does not pause Robolectric's vsync clock. By default,
        // posting another frame advances time and an idle() can finish the entire animation.
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
    }

    private static void frames(int count) {
        for (int i = 0; i < count; i++) UiInteractions072Test.idle(16);
    }

    private static ValueAnimator motion(OverlayService service) throws Exception {
        return (ValueAnimator) UiInteractions072Test.field(service, "windowMotion");
    }

    private static void assertIntermediate(View root) {
        assertTrue("A visible intermediate alpha is required: " + root.getAlpha(),
                root.getAlpha() > 0 && root.getAlpha() < 1);
        assertTrue("A visible intermediate scale is required: " + root.getScaleX(),
                root.getScaleX() > 0 && root.getScaleX() < 1);
        assertEquals(root.getScaleX(), root.getScaleY(), .001f);
    }

    private static void touch(View view, long start, int action, int[] ids, float... xs) {
        var properties = new MotionEvent.PointerProperties[ids.length];
        var coordinates = new MotionEvent.PointerCoords[ids.length];
        for (int i = 0; i < ids.length; i++) {
            properties[i] = new MotionEvent.PointerProperties();
            properties[i].id = ids[i];
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coordinates[i] = new MotionEvent.PointerCoords();
            coordinates[i].x = xs[i]; coordinates[i].y = 40;
        }
        MotionEvent event = MotionEvent.obtain(start, android.os.SystemClock.uptimeMillis(), action,
                ids.length, properties, coordinates, 0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try { view.dispatchTouchEvent(event); } finally { event.recycle(); }
    }

    @Test public void tapJitterDoesNotMoveTheOverlayWindow() throws Exception {
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            OverlayService service = life.get(); frames(20);
            View title = UiRedesignTest.findDescription((View)UiInteractions072Test.field(service, "root"), "拖动悬浮窗");
            var params = (WindowManager.LayoutParams)UiInteractions072Test.field(service, "params");
            int initial = params.x;
            long start = android.os.SystemClock.uptimeMillis();
            int[] finger = {3};
            touch(title, start, MotionEvent.ACTION_DOWN, finger, 40);
            touch(title, start, MotionEvent.ACTION_MOVE, finger, 42);
            touch(title, start, MotionEvent.ACTION_UP, finger, 42);
            assertEquals(initial, params.x);
        } finally { life.destroy(); }
    }

    @Test public void replacingTheDraggingFingerContinuesFromCurrentWindowPosition() throws Exception {
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            OverlayService service = life.get(); frames(20);
            View title = UiRedesignTest.findDescription((View)UiInteractions072Test.field(service, "root"), "拖动悬浮窗");
            var params = (WindowManager.LayoutParams)UiInteractions072Test.field(service, "params");
            long start = android.os.SystemClock.uptimeMillis();
            touch(title, start, MotionEvent.ACTION_DOWN, new int[]{2}, 40);
            touch(title, start, MotionEvent.ACTION_MOVE, new int[]{2}, 76);
            int moved = params.x;
            touch(title, start, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), new int[]{2, 7}, 76, 117);
            touch(title, start, MotionEvent.ACTION_POINTER_UP, new int[]{2, 7}, 76, 117);
            touch(title, start, MotionEvent.ACTION_MOVE, new int[]{7}, 121);
            assertEquals(moved + 4, params.x);
            touch(title, start, MotionEvent.ACTION_CANCEL, new int[]{7}, 121);
        } finally { life.destroy(); }
    }

    @Test public void secondFingerCancelsBubbleTapAndLongPress() throws Exception {
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            OverlayService service = life.get(); frames(20);
            View root = (View)UiInteractions072Test.field(service, "root");
            UiRedesignTest.findDescription(root, "收起悬浮窗").performClick(); frames(25);
            View bubble = UiRedesignTest.findDescription(root, "展开 NFC 卡片悬浮窗，长按关闭");
            long start = android.os.SystemClock.uptimeMillis();
            touch(bubble, start, MotionEvent.ACTION_DOWN, new int[]{2}, 40);
            touch(bubble, start, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), new int[]{2, 7}, 40, 55);
            UiInteractions072Test.idle(ViewConfiguration.getLongPressTimeout() + 1);
            assertEquals(false, UiInteractions072Test.field(service, "closing"));
            touch(bubble, start, MotionEvent.ACTION_POINTER_UP, new int[]{2, 7}, 40, 55);
            touch(bubble, start, MotionEvent.ACTION_UP, new int[]{7}, 55);
            frames(25);
            assertEquals(true, UiInteractions072Test.field(service, "collapsed"));
        } finally { life.destroy(); }
    }

    @Test
    public void openCollapseExpandAndCloseAreAnimatedAndRedundantFooterIsGone() throws Exception {
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            OverlayService s = life.get();
            View root = (View) UiInteractions072Test.field(s, "root");
            ValueAnimator opening = motion(s);
            assertNotNull("Opening motion is started from onCreate", opening);
            assertEquals(210, opening.getDuration());
            assertTrue(opening.isStarted());
            frames(3);
            assertIntermediate(root);
            float firstAlpha = root.getAlpha();
            frames(2);
            assertTrue("Opening advances across successive frames", root.getAlpha() > firstAlpha);
            assertTrue(root.getAlpha() < 1);
            frames(15);
            assertEquals(1f, root.getAlpha(), .001f);
            assertEquals(1f, root.getScaleX(), .001f);
            assertEquals(false, UiInteractions072Test.field(s, "windowTransition"));
            assertNull(UiRedesignTest.findDescription(root, "打开设置与诊断"));
            assertNull(UiRedesignTest.findText(root, "智能选卡已开启"));
            View minimize = UiRedesignTest.findDescription(root, "收起悬浮窗");
            minimize.performClick();
            ValueAnimator collapsing = motion(s);
            assertEquals(105, collapsing.getDuration());
            frames(3);
            assertIntermediate(root);
            assertEquals(false, UiInteractions072Test.field(s, "collapsed"));
            minimize.performClick();
            assertSame("Repeated collapse does not restart or queue a transition", collapsing, motion(s));
            frames(20);
            assertEquals(true, UiInteractions072Test.field(s, "collapsed"));
            assertEquals(1f, root.getAlpha(), .001f);
            assertEquals(false, UiInteractions072Test.field(s, "windowTransition"));
            UiRedesignTest.findDescription(root, "展开 NFC 卡片悬浮窗，长按关闭").performClick();
            frames(3);
            assertIntermediate(root);
            assertEquals(true, UiInteractions072Test.field(s, "collapsed"));
            frames(6);
            assertEquals(false, UiInteractions072Test.field(s, "collapsed"));
            ValueAnimator expanding = motion(s);
            assertTrue("The replacement window starts its own opening animation", expanding.isStarted());
            assertEquals(210, expanding.getDuration());
            assertEquals(0, expanding.getStartDelay());
            // The replacement starts at alpha 0; ValueAnimator establishes its time origin on
            // its first frame. Require visible progress within the next two vsyncs, not at the swap.
            frames(2);
            assertIntermediate(root);
            float expansionAlpha = root.getAlpha();
            frames(2);
            assertTrue("Expansion keeps progressing after its first visible frame", root.getAlpha() > expansionAlpha);
            assertTrue(root.getAlpha() < 1);
            frames(13);
            assertEquals(1f, root.getAlpha(), .001f);
            assertEquals(false, UiInteractions072Test.field(s, "windowTransition"));
            UiRedesignTest.findDescription(root, "关闭悬浮窗").performClick();
            assertEquals(150, motion(s).getDuration());
            frames(3);
            assertIntermediate(root);
            assertEquals(true, UiInteractions072Test.field(s, "closing"));
            assertFalse("The service remains alive until the close animation ends", Shadows.shadowOf(s).isStoppedBySelf());
            frames(12);
            assertTrue(Shadows.shadowOf(s).isStoppedBySelf());
        } finally {
            life.destroy();
        }
    }

    @Test
    public void closeInterruptsCollapseWithoutRunningItsCancelledReplacement() throws Exception {
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            OverlayService s = life.get();
            View root = (View) UiInteractions072Test.field(s, "root");
            frames(20);
            UiRedesignTest.findDescription(root, "收起悬浮窗").performClick();
            frames(3);
            ValueAnimator collapsing = motion(s);
            float alphaBeforeClose = root.getAlpha();
            UiRedesignTest.findDescription(root, "关闭悬浮窗").performClick();
            ValueAnimator closing = motion(s);
            assertNotSame(collapsing, closing);
            assertFalse(collapsing.isStarted());
            assertEquals("Close starts from the current visual state", alphaBeforeClose, root.getAlpha(), .001f);
            UiRedesignTest.findDescription(root, "关闭悬浮窗").performClick();
            assertSame("Repeated close does not restart its animation", closing, motion(s));
            frames(3);
            assertTrue(root.getAlpha() > 0 && root.getAlpha() < alphaBeforeClose);
            assertFalse(Shadows.shadowOf(s).isStoppedBySelf());
            frames(20);
            assertTrue(Shadows.shadowOf(s).isStoppedBySelf());
            assertEquals("Cancelled collapse must not replace or reopen the window", false,
                    UiInteractions072Test.field(s, "collapsed"));
            assertSame(closing, motion(s));
        } finally {
            life.destroy();
        }
    }
    @Test public void sleepingCancelsBubbleHoldAndDiscardsOrphanUp() throws Exception {
        var life = Robolectric.buildService(OverlayService.class).create();
        var service = life.get();
        var display = service.getSystemService(WindowManager.class).getDefaultDisplay();
        int previous = display.getState();
        try {
            frames(20);
            View root = (View) UiInteractions072Test.field(service, "root");
            UiRedesignTest.findDescription(root, "收起悬浮窗").performClick(); frames(25);
            View bubble = UiRedesignTest.findDescription(root, "展开 NFC 卡片悬浮窗，长按关闭");
            long start = android.os.SystemClock.uptimeMillis();
            touch(bubble, start, MotionEvent.ACTION_DOWN, new int[]{2}, 40);
            Shadows.shadowOf(display).setState(Display.STATE_OFF);
            UiInteractions072Test.idle(ViewConfiguration.getLongPressTimeout() + 32);
            assertEquals(false, UiInteractions072Test.field(service, "closing"));
            assertEquals(false, UiInteractions072Test.field(service, "dragging"));
            Shadows.shadowOf(display).setState(Display.STATE_ON); frames(3);
            touch(bubble, start, MotionEvent.ACTION_UP, new int[]{2}, 40); frames(25);
            assertEquals(true, UiInteractions072Test.field(service, "collapsed"));
            touch(bubble, start, MotionEvent.ACTION_DOWN, new int[]{2}, 40);
            touch(bubble, start, MotionEvent.ACTION_UP, new int[]{2}, 40); frames(25);
            assertEquals(false, UiInteractions072Test.field(service, "collapsed"));
        } finally { life.destroy(); Shadows.shadowOf(display).setState(previous); }
    }
}
