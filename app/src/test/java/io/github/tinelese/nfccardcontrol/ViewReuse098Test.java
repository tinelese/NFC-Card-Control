package io.github.tinelese.nfccardcontrol;

import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class ViewReuse098Test {
    private static class Label extends TextView {
        int layouts;
        Label() { super(RuntimeEnvironment.getApplication()); setText("NFC"); }
        @Override public void requestLayout() { layouts++; super.requestLayout(); }
    }
    @Test public void equivalentLabelsDoNotRequestAnotherLayout() {
        Label old = new Label(), fresh = new Label();
        old.layouts = 0; Ui.update(old, fresh); assertEquals(0, old.layouts);
        fresh.setText("已切换卡片"); fresh.setMaxLines(2); Ui.update(old, fresh);
        assertTrue(old.layouts > 0); assertEquals(2, old.getMaxLines());
        assertEquals(fresh.getText(), old.getText());
    }
    @Test public void rebindSwitchesBetweenLinesEmsAndPixels() {
        Label old = new Label(), fresh = new Label();
        fresh.setMaxHeight(180); fresh.setMinLines(2); fresh.setMinEms(3); fresh.setMaxEms(5);
        Ui.update(old, fresh);
        assertEquals(180, old.getMaxHeight()); assertEquals(2, old.getMinLines());
        assertEquals(3, old.getMinEms()); assertEquals(5, old.getMaxEms());
        fresh.setMaxLines(3); fresh.setMinHeight(42); fresh.setMinWidth(33); fresh.setMaxWidth(54);
        Ui.update(old, fresh);
        assertEquals(3, old.getMaxLines()); assertEquals(42, old.getMinHeight());
        assertEquals(33, old.getMinWidth()); assertEquals(54, old.getMaxWidth());
    }
    @Test public void sameSizeDoesNotMaskGravityOrRelativeMarginChanges() {
        Label old = new Label(), fresh = new Label();
        old.setLayoutParams(new FrameLayout.LayoutParams(12,34,Gravity.LEFT));
        fresh.setLayoutParams(new FrameLayout.LayoutParams(12,34,Gravity.RIGHT));
        Ui.update(old, fresh);
        assertEquals(Gravity.RIGHT, ((FrameLayout.LayoutParams)old.getLayoutParams()).gravity);
        var changed = new FrameLayout.LayoutParams(12,34,Gravity.RIGHT); changed.setMarginStart(9);
        fresh.setLayoutParams(changed); Ui.update(old, fresh);
        assertEquals(9, ((FrameLayout.LayoutParams)old.getLayoutParams()).getMarginStart());
    }
    @Test public void plainAndMaterialRowsOfTheSameTypeCannotInheritEachOthersBinding() {
        var app = RuntimeEnvironment.getApplication();
        FrameLayout parent = new FrameLayout(app);
        Ui.reconcile(parent, Ui.column(app));
        Ui.reconcile(parent, Ui.panel(app));
        assertNotNull(parent.getChildAt(0).getTag(R.id.native_material_binding));
        Ui.reconcile(parent, Ui.column(app));
        assertNull(parent.getChildAt(0).getTag(R.id.native_material_binding));
    }
    @Test public void feedbackKeepsAttachedLabelAndAdoptsNewTheme() {
        var app = RuntimeEnvironment.getApplication();
        var prefs = app.getSharedPreferences(Ui.PREFS,0);
        prefs.edit().putString("theme","light").commit();
        FeedbackBar old = new FeedbackBar(app); TextView label = (TextView)old.getChildAt(1);
        int light = label.getCurrentTextColor();
        prefs.edit().putString("theme","dark").commit();
        FeedbackBar fresh = new FeedbackBar(app);
        int dark = ((TextView)fresh.getChildAt(1)).getCurrentTextColor();
        assertNotEquals(light,dark); Ui.update(old,fresh);
        assertSame(label,old.getChildAt(1)); assertEquals(dark,label.getCurrentTextColor());
    }
    @Test public void drawableChangesInvalidateExactlyOnceAndReportCurrentState() {
        var app = RuntimeEnvironment.getApplication();
        var filter = new android.graphics.PorterDuffColorFilter(0xff123456,android.graphics.PorterDuff.Mode.SRC_ATOP);
        for (android.graphics.drawable.Drawable icon : new android.graphics.drawable.Drawable[]{
                new Ui.Satin(app,true), new Ui.Glyph("card",0xff112233,false), new Ui.BannerSurface(app),
                new CardCoverDrawable(app,null,"fill",false)}) {
            int[] changed = {0};
            android.graphics.drawable.Drawable.Callback callback = new android.graphics.drawable.Drawable.Callback() {
                @Override public void invalidateDrawable(android.graphics.drawable.Drawable d) { changed[0]++; }
                @Override public void scheduleDrawable(android.graphics.drawable.Drawable d, Runnable action,long at) {}
                @Override public void unscheduleDrawable(android.graphics.drawable.Drawable d,Runnable action) {}
            };
            icon.setCallback(callback);
            icon.setAlpha(137); icon.setAlpha(137); assertEquals(137,icon.getAlpha());
            icon.setColorFilter(filter); icon.setColorFilter(filter); assertSame(filter,icon.getColorFilter());
            assertEquals(2,changed[0]); icon.setColorFilter(null); assertEquals(3,changed[0]);
            java.lang.ref.Reference.reachabilityFence(callback);
        }
    }
}
