package io.github.tinelese.nfccardcontrol;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.view.Gravity;
import android.widget.LinearLayout;
/** Fade selection independently of control dimensions and click motion. */
final class CardRow extends LinearLayout {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);private float selection;private ValueAnimator motion;
    CardRow(Context c){super(c);setGravity(Gravity.CENTER_VERTICAL);setWillNotDraw(false);}
    @Override public void setSelected(boolean selected){
        boolean changed=selected!=isSelected();super.setSelected(selected);if(!changed)return;
        if(motion!=null)motion.cancel();
        if(!isAttachedToWindow()||!Ui.animations()){selection=selected?1:0;invalidate();return;}
        motion=ValueAnimator.ofFloat(selection,selected?1:0);motion.setDuration(180);motion.setInterpolator(Ui.EASE);motion.addUpdateListener(a->{selection=(float)a.getAnimatedValue();invalidate();});motion.start();
    }
    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (selection == 0) return;
        paint.setColor(Ui.dark(getContext()) ? 0x60347570 : 0x80c5e7e4);
        paint.setAlpha(Math.round(Color.alpha(paint.getColor()) * selection));
        int radius = Ui.dp(getContext(), 22);
        c.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, paint);
    }
    @Override protected void onDetachedFromWindow(){if(motion!=null)motion.cancel();selection=isSelected()?1:0;super.onDetachedFromWindow();}
}
