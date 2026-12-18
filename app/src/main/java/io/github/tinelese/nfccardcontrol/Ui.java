package io.github.tinelese.nfccardcontrol;

import android.app.*;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;

import java.util.function.Consumer;

/** Shared jade materials and native controls; the system owns the gesture handle. */
final class Ui {
    static final String PREFS = "appearance_ui";
    static final int TEAL = 0xff1c7e70;
    private static Bitmap cardTexture;
    static final PathInterpolator EASE = new PathInterpolator(.2f, 0f, 0f, 1f);

    static int dp(Context c, float n) {
        return Math.round(n * c.getResources().getDisplayMetrics().density);
    }

    static boolean material(Context c) {
        return material(c.getSharedPreferences(PREFS, 0));
    }

    static boolean material(SharedPreferences prefs) {
        return ControllerPreferences.flag(prefs, "material", true);
    }

    static boolean stack(Context c) {
        Configuration config = c.getResources().getConfiguration();
        return Math.min(600, config.screenWidthDp - 32) / Math.max(1, config.fontScale) < 330;
    }

    static boolean wideAndShort(Context c) {
        Configuration cfg = c.getResources().getConfiguration();
        return cfg.screenWidthDp >= 640 && cfg.screenHeightDp < 540;
    }

    static int topSpace(Context c) {
        int height = c.getResources().getConfiguration().screenHeightDp;
        return height < 500 ? 12 : height < 860 ? 24 : 36;
    }

    static LinearLayout actionPair(Context c, View first, View second) {
        boolean vertical = stack(c);
        LinearLayout group = vertical ? column(c) : row(c);
        group.addView(
                first, new LinearLayout.LayoutParams(vertical ? -1 : 0, -2, vertical ? 0 : 1));
        group.addView(
                new View(c),
                new LinearLayout.LayoutParams(vertical ? 1 : dp(c, 10), vertical ? dp(c, 10) : 1));
        group.addView(
                second, new LinearLayout.LayoutParams(vertical ? -1 : 0, -2, vertical ? 0 : 1));
        return group;
    }

    static String theme(Context c) {
        return theme(c.getSharedPreferences(PREFS, 0));
    }

    static String theme(SharedPreferences prefs) {
        try {
            return switch (prefs.getString("theme", "system")) {
                case "dark" -> "dark";
                case "light" -> "light";
                default -> "system";
            };
        } catch (ClassCastException invalidType) { return "system"; }
    }

    static boolean dark(Context c) {
        return dark(c, theme(c));
    }

    static boolean dark(Context c, String theme) {
        return switch (theme) {
            case "dark" -> true;
            case "light" -> false;
            default ->
                    (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                            == Configuration.UI_MODE_NIGHT_YES;
        };
    }

    record Palette(int background, int panel, int ink, int muted, int accent, int tint, int line) {}

    private static final Palette DARK_PALETTE = new Palette(
                        0xff102428,
                        0xff1c383a,
                        0xffedf7f5,
                        0xffb3c8c7,
                        0xff91dfcd,
                        0xff294e4d,
                        0xff355154);
    private static final Palette LIGHT_PALETTE = new Palette(
                        0xffe9eff2,
                        0xfff7fafb,
                        0xff162426,
                        0xff586b6e,
                        TEAL,
                        0xffdcefee,
                        0xffdbe5e8);

    static Palette palette(Context c) {
        return dark(c) ? DARK_PALETTE : LIGHT_PALETTE;
    }

    static void prepare(Activity a) {
        a.setTheme(dark(a) ? R.style.AppThemeDark : R.style.AppThemeLight);
        Window w = a.getWindow();
        w.setDecorFitsSystemWindows(false);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        w.setNavigationBarContrastEnforced(false);
        w.setStatusBarContrastEnforced(false);
        w.setBackgroundDrawable(new ColorDrawable(palette(a).background));
        w.getDecorView();
        WindowInsetsController i = w.getInsetsController();
        if (i != null) {
            int flags =
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            i.setSystemBarsAppearance(dark(a) ? 0 : flags, flags);
        }
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    /** Fade only scrolling content; Android varies edge strength with remaining scroll distance. */
    static ScrollView scroll(Context c) {
        ScrollView view = new ScrollView(c);
        view.setVerticalScrollBarEnabled(false);
        view.setVerticalFadingEdgeEnabled(true);
        view.setFadingEdgeLength(dp(c, 24));
        view.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        return view;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    /** Keep attached controls, focus and the scrolling viewport across data-only updates. */
    static void reconcile(ViewGroup parent, View next) {
        if (parent.getChildCount() == 0) {
            parent.addView(next);
            return;
        }
        sync(parent, 0, next);
    }

    private static void sync(ViewGroup parent, int index, View next) {
        View current = parent.getChildAt(index);
        if (current == null) {
            parent.addView(next);
            return;
        }
        if (current.getClass() != next.getClass()
                || (current.getTag(R.id.native_material_binding) == null) != (next.getTag(R.id.native_material_binding) == null)
                || !java.util.Objects.equals(current.getTag(), next.getTag())) {
            parent.removeViewAt(index);
            parent.addView(next, index);
            return;
        }
        update(current, next);
    }

    static void update(View current, View next) {
        if(current instanceof FeedbackBar old&&next instanceof FeedbackBar fresh){old.adopt(fresh);return;}
        boolean nativeSelection = current instanceof TextView && next instanceof TextView text
                && (text.isTextSelectable() || text instanceof EditText);
        if (current instanceof TextView old && next instanceof TextView fresh
                && old.isTextSelectable() != fresh.isTextSelectable())
            old.setTextIsSelectable(fresh.isTextSelectable());
        if (current instanceof ExpansionLayout old && next instanceof ExpansionLayout fresh) {
            // A closing animation may keep the previous contents only within the same archive.
            if (old.storeEpoch != fresh.storeEpoch && !fresh.expanded) old.removeAllViews();
            old.storeEpoch = fresh.storeEpoch;
            old.expand(fresh.expanded);
        }
        if (current instanceof LeadingButton old && next instanceof LeadingButton fresh) {
            old.leading = fresh.leading;
            old.invalidate();
        }
        if (current instanceof CardHero old && next instanceof CardHero fresh)
            old.prepareChange(fresh.aid, fresh.artwork);
        if (current instanceof LinearLayout old && next instanceof LinearLayout fresh) {
            // Same-class containers can change roles, e.g. the empty learning column
            // becomes the first horizontal record. Child weights require its new axis.
            old.setOrientation(fresh.getOrientation());
            old.setGravity(fresh.getGravity());
        }
        current.setEnabled(next.isEnabled());
        current.setVisibility(next.getVisibility());
        current.setAlpha(next.getAlpha());
        current.setSelected(next.isSelected());
        if (!java.util.Objects.equals(current.getContentDescription(), next.getContentDescription()))
            current.setContentDescription(next.getContentDescription());
        if (current.getMinimumHeight() != next.getMinimumHeight()) current.setMinimumHeight(next.getMinimumHeight());
        if (current.getMinimumWidth() != next.getMinimumWidth()) current.setMinimumWidth(next.getMinimumWidth());
        if (!HyperMaterial.adopt(current, next)) current.setBackground(next.getBackground());
        // Drawable replacement can reset padding; apply the desired content inset afterwards.
        current.setPadding(
                next.getPaddingLeft(),
                next.getPaddingTop(),
                next.getPaddingRight(),
                next.getPaddingBottom());
        current.setElevation(next.getElevation());
        current.setClipToOutline(next.getClipToOutline());
        current.setAccessibilityHeading(next.isAccessibilityHeading());
        current.setAccessibilityLiveRegion(next.getAccessibilityLiveRegion());
        Object action = next.getTag(R.id.ui_click_action);
        if (current instanceof CardRow row && next instanceof CardRow) bindCardRow(row);
        else if (Boolean.TRUE.equals(next.getTag(R.id.ui_toggle_action)) && current instanceof ViewGroup row)
            bindToggleRow(row);
        else if (action instanceof Runnable run) click(current, run);
        else if (nativeSelection) current.setOnClickListener(null);
        else current.setOnClickListener(next.isClickable() ? v -> next.performClick() : null);
        current.setClickable(next.isClickable());
        current.setFocusable(next.isFocusable());
        if (nativeSelection) current.setFocusableInTouchMode(next.isFocusableInTouchMode());
        // Text selection belongs to the attached TextView's Editor. The temporary
        // render tree is detached below and cannot own a context menu/ActionMode.
        current.setOnLongClickListener(
                !nativeSelection && next.isLongClickable() ? v -> next.performLongClick() : null);
        // Android marks the view long-clickable even when this listener is null. Restore the
        // intended flag, otherwise re-bound labels/icons consume taps meant for their action row.
        current.setLongClickable(next.isLongClickable());
        ViewGroup.LayoutParams lp = next.getLayoutParams();
        if (lp != null && !sameLayout(current.getLayoutParams(), lp)) current.setLayoutParams(lp);
        if (current instanceof CompoundButton old && next instanceof CompoundButton fresh) {
            old.setOnCheckedChangeListener(null);
            old.setChecked(fresh.isChecked());
            Object toggleAction = fresh.getTag(R.id.ui_toggle_action);
            old.setTag(R.id.ui_toggle_action, toggleAction);
            if (toggleAction instanceof CompoundButton.OnCheckedChangeListener listener)
                old.setOnCheckedChangeListener(listener);
            else old.setOnCheckedChangeListener((button, checked) -> fresh.setChecked(checked));
            // CompoundButton's own click behavior toggles exactly once.
            old.setOnClickListener(null);
        }
        if (current instanceof TextView old && next instanceof TextView fresh) {
            if (!android.text.TextUtils.equals(old.getText(), fresh.getText()))
                old.setText(fresh.getText());
            old.setTextColor(fresh.getTextColors());
            old.setGravity(fresh.getGravity());
            old.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, fresh.getTextSize());
            old.setTypeface(fresh.getTypeface());
            copyTextBounds(old, fresh);
            old.setEllipsize(fresh.getEllipsize());
            if (old.getLineSpacingExtra() != fresh.getLineSpacingExtra()
                    || old.getLineSpacingMultiplier() != fresh.getLineSpacingMultiplier())
                old.setLineSpacing(fresh.getLineSpacingExtra(), fresh.getLineSpacingMultiplier());
        }
        if (current instanceof ImageView old && next instanceof ImageView fresh)
            old.setImageDrawable(fresh.getDrawable());
        if (current instanceof ViewGroup old && next instanceof ViewGroup fresh) {
            int count = fresh.getChildCount();
            if (count == 0) {
                if (old.getChildCount() > 0 && !(old instanceof ExpansionLayout section
                        && section.deferEmptyContent())) old.removeAllViews();
                return;
            }
            java.util.ArrayList<View> children = new java.util.ArrayList<>(count);
            for (int i = 0; i < count; i++) children.add(fresh.getChildAt(i));
            fresh.removeAllViews();
            while (old.getChildCount() > count) old.removeViewAt(old.getChildCount() - 1);
            for (int i = 0; i < count; i++) sync(old, i, children.get(i));
        }
    }

    // TextView uses -1 for the inactive unit. Reapplying even the same bounds
    // requests layout, and passing the sentinel changes the active unit.
    private static void copyTextBounds(TextView old, TextView fresh) {
        if (fresh.getMaxLines() >= 0) {
            if (old.getMaxLines() != fresh.getMaxLines()) old.setMaxLines(fresh.getMaxLines());
        } else if (old.getMaxHeight() != fresh.getMaxHeight()) old.setMaxHeight(fresh.getMaxHeight());
        if (fresh.getMinLines() >= 0) {
            if (old.getMinLines() != fresh.getMinLines()) old.setMinLines(fresh.getMinLines());
        } else if (old.getMinHeight() != fresh.getMinHeight()) old.setMinHeight(fresh.getMinHeight());
        if (fresh.getMinEms() >= 0) {
            if (old.getMinEms() != fresh.getMinEms()) old.setMinEms(fresh.getMinEms());
        } else if (old.getMinWidth() != fresh.getMinWidth()) old.setMinWidth(fresh.getMinWidth());
        if (fresh.getMaxEms() >= 0) {
            if (old.getMaxEms() != fresh.getMaxEms()) old.setMaxEms(fresh.getMaxEms());
        } else if (old.getMaxWidth() != fresh.getMaxWidth()) old.setMaxWidth(fresh.getMaxWidth());
    }

    private static boolean sameLayout(ViewGroup.LayoutParams a, ViewGroup.LayoutParams b) {
        if (a == null || a.getClass() != b.getClass() || a.width != b.width || a.height != b.height)
            return false;
        if (a instanceof ViewGroup.MarginLayoutParams x
                && b instanceof ViewGroup.MarginLayoutParams y
                && (x.leftMargin != y.leftMargin
                        || x.topMargin != y.topMargin
                        || x.rightMargin != y.rightMargin
                        || x.bottomMargin != y.bottomMargin
                        || x.isMarginRelative() != y.isMarginRelative()
                        || x.getMarginStart() != y.getMarginStart()
                        || x.getMarginEnd() != y.getMarginEnd())) return false;
        if (a instanceof FrameLayout.LayoutParams x && b instanceof FrameLayout.LayoutParams y)
            return x.gravity == y.gravity;
        if (a instanceof LinearLayout.LayoutParams x && b instanceof LinearLayout.LayoutParams y)
            return x.weight == y.weight && x.gravity == y.gravity;
        return true;
    }

    static TextView text(Context c, String value, int size) {
        TextView t = new TextView(c);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(palette(c).ink);
        t.setIncludeFontPadding(false);
        t.setLineSpacing(dp(c, 3), 1);
        return t;
    }

    static TextView title(Context c, String value, int size) {
        TextView t = text(c, value, size);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, 700, false));
        t.setAccessibilityHeading(true);
        return t;
    }

    static TextView muted(Context c, String value, int size) {
        TextView t = text(c, value, size);
        t.setTextColor(palette(c).muted);
        return t;
    }

    static void gap(LinearLayout l, int h) {
        l.addView(
                new View(l.getContext()), new LinearLayout.LayoutParams(1, dp(l.getContext(), h)));
    }

    static void section(LinearLayout l, String value) {
        if (l.getChildCount() > 0 && l.getChildAt(l.getChildCount() - 1).getClass() == View.class)
            l.removeViewAt(l.getChildCount() - 1);
        gap(l, 24);
        TextView heading = title(l.getContext(), value, 19);
        heading.setPadding(dp(l.getContext(), 10), 0, 0, 0);
        l.addView(heading);
        gap(l, 12);
    }

    static GradientDrawable background(int color, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, 22));
        return d;
    }

    static Drawable surface(Context c, int radius) {
        Palette p = palette(c);
        GradientDrawable d =
                new GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        material(c)
                                ? new int[] {
                                    dark(c) ? 0xe0274144 : 0xc9ffffff,
                                    dark(c) ? 0xc9243e42 : 0xaaf8fcff
                                }
                                : new int[] {p.panel, p.panel});
        d.setCornerRadius(dp(c, radius));
        d.setStroke(dp(c, .7f), dark(c) ? 0x4067a39d : 0xaaffffff);
        return d;
    }

    static LinearLayout panel(Context c) {
        LinearLayout l = column(c);
        l.setBackground(surface(c, 18));
        l.setClipToOutline(true);
        l.setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 16));
        if (material(c)) l.setElevation(dp(c, 1));
        HyperMaterial.bind(l, 18);
        return l;
    }

    static LinearLayout group(Context c) {
        LinearLayout l = panel(c);
        l.setPadding(dp(c, 18), 0, dp(c, 18), 0);
        return l;
    }

    static LinearLayout listPanel(Context c) {
        LinearLayout l = panel(c);
        l.setPadding(dp(c, 12), dp(c, 8), dp(c, 12), dp(c, 8));
        return l;
    }

    static LinearLayout valueRow(
            Context c, String glyph, String label, String value, Runnable action) {
        if (stack(c)) return action(c, glyph, label, value, action);
        LinearLayout r = action(c, glyph, label, "", action);
        TextView trailing = muted(c, value, 15);
        trailing.setPadding(0, 0, dp(c, 7), 0);
        r.addView(trailing, r.getChildCount() - 1);
        return r;
    }

    static LinearLayout banner(
            Context c, String glyph, String heading, String subtitle, Runnable action) {
        LinearLayout box = panel(c);
        box.setBackground(new BannerSurface(c));
        HyperMaterial.bind(box, 22);
        box.setElevation(0);
        box.setPadding(dp(c, 22), dp(c, 14), dp(c, 22), dp(c, 14));
        LinearLayout r = row(c);
        r.setMinimumHeight(dp(c, 56));
        ImageView mark = new ImageView(c);
        mark.setImageDrawable(new Glyph(glyph, palette(c).accent, true));
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        r.addView(mark, new LinearLayout.LayoutParams(dp(c, 50), dp(c, 50)));
        LinearLayout words = column(c);
        words.setPadding(dp(c, 18), 0, 0, 0);
        words.addView(title(c, heading, 21));
        gap(words, 6);
        words.addView(muted(c, subtitle, 16));
        r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        box.addView(r);
        if (action != null) {
            click(box, action);
            box.setFocusable(true);
            press(box);
        }
        return box;
    }

    static Button actionButton(Context c, String glyph, String label, Runnable action) {
        Button b = button(c, label, action);
        ((LeadingButton) b).setLeading(glyph);
        b.setTextColor(palette(c).ink);
        b.setMinHeight(dp(c, 54));
        HyperMaterial.bind(b, 16);
        return b;
    }

    static void separator(LinearLayout l) {
        View v = new View(l.getContext());
        v.setBackgroundColor(palette(l.getContext()).line);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(l.getContext(), .6f));
        p.setMargins(0, 0, 0, 0);
        l.addView(v, p);
    }

    static boolean animations() {
        return android.animation.ValueAnimator.areAnimatorsEnabled();
    }

    static void enter(View v, int direction) {
        enter(v, direction, null);
    }

    static void enter(View v, int direction, Runnable complete) {
        v.animate().cancel();
        if (!animations()) {
            v.setAlpha(1);
            v.setTranslationX(0);
            v.setTranslationY(0);
            if (complete != null) complete.run();
            return;
        }
        v.setAlpha(0);
        v.setTranslationX(dp(v.getContext(), 12) * direction);
        v.animate()
                .alpha(1)
                .translationX(0)
                .setDuration(180)
                .setInterpolator(EASE)
                .withEndAction(complete)
                .start();
    }

    static void press(View v) {
        v.setOnTouchListener(
                (view, e) -> {
                    if (animations()) {
                        float s = e.getActionMasked() == MotionEvent.ACTION_DOWN ? .97f : 1f;
                        if (e.getActionMasked() == MotionEvent.ACTION_DOWN
                                || e.getActionMasked() == MotionEvent.ACTION_UP
                                || e.getActionMasked() == MotionEvent.ACTION_CANCEL)
                            scale(view, s, s < 1 ? 70 : 110);
                    }
                    return false;
                });
    }

    private static void scale(View view, float value, long duration) {
        Object previous = view.getTag(R.id.ui_motion);
        if (previous instanceof android.animation.Animator animator) animator.cancel();
        android.animation.ObjectAnimator animator =
                android.animation.ObjectAnimator.ofPropertyValuesHolder(
                        view,
                        android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, value),
                        android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, value));
        animator.setDuration(duration);
        animator.setInterpolator(EASE);
        view.setTag(R.id.ui_motion, animator);
        animator.start();
    }

    static void click(View view, Runnable action) {
        view.setTag(R.id.ui_click_action, action);
        view.setOnClickListener(
                v -> {
                    if (animations()) {
                        Object old = v.getTag(R.id.ui_motion);
                        if (old instanceof android.animation.Animator a) a.cancel();
                        v.setScaleX(.97f);
                        v.setScaleY(.97f);
                        scale(v, 1f, 140);
                    }
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    action.run();
                });
    }

    static Button button(Context c, String label, Runnable action) {
        return button(c, label, false, action);
    }

    static Button button(Context c, String label, boolean primary, Runnable action) {
        Palette p = palette(c);
        Button b = new LeadingButton(c);
        b.setText(label);
        b.setTextSize(16);
        b.setAllCaps(false);
        b.setTypeface(Typeface.create(Typeface.SANS_SERIF, 600, false));
        b.setTextColor(primary ? (dark(c) ? 0xff123934 : Color.WHITE) : p.accent);
        b.setBackground(
                new RippleDrawable(
                        ColorStateList.valueOf(0x2285c9ba),
                        primary ? background(p.accent, c) : surface(c, 16),
                        null));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(c, 48));
        b.setMinimumHeight(dp(c, 48));
        b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        b.setElevation(0);
        b.setStateListAnimator(null);
        click(b, action);
        press(b);
        return b;
    }

    static ImageView icon(Context c, String name, int size, int color) {
        ImageView v = new ImageView(c);
        v.setImageDrawable(new Glyph(name, color));
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, size), dp(c, size)));
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }

    static ImageButton iconButton(Context c, String glyph, String label, Runnable action) {
        ImageButton b = new ImageButton(c);
        b.setImageDrawable(new Glyph(glyph, palette(c).accent));
        b.setContentDescription(label);
        b.setBackground(
                new RippleDrawable(
                        ColorStateList.valueOf(0x2285c9ba), background(palette(c).tint, c), null));
        b.setPadding(dp(c,12),dp(c,12),dp(c,12),dp(c,12));
        HyperMaterial.bind(b, 22);
        click(b, action);
        press(b);
        return b;
    }

    static View quietIconButton(Context c, String glyph, String label, Runnable action) {
        FrameLayout target = new FrameLayout(c);
        target.setContentDescription(label);
        target.setFocusable(true);
        ImageView face = icon(c, glyph, 20, palette(c).accent);
        GradientDrawable shape = background(palette(c).tint, c);
        shape.setCornerRadius(dp(c, 12));
        face.setBackground(shape);
        face.setPadding(dp(c,7),dp(c,7),dp(c,7),dp(c,7));
        face.setClipToOutline(true);
        HyperMaterial.bind(face, 12);
        target.addView(face, new FrameLayout.LayoutParams(dp(c, 34), dp(c, 34), Gravity.CENTER));
        click(target, action);
        press(target);
        return target;
    }

    static ImageView appIcon(Context c, int size) {
        ImageView image = new ImageView(c);
        image.setImageResource(R.mipmap.ic_launcher);
        GradientDrawable shape = background(0xff075750, c);
        shape.setCornerRadius(dp(c, size * .25f));
        image.setBackground(shape);
        image.setClipToOutline(true);
        return image;
    }

    static TextView chip(Context c, String label) {
        TextView t = text(c, label, 12);
        t.setTextColor(palette(c).accent);
        t.setBackground(background(palette(c).tint, c));
        t.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        return t;
    }

    static LinearLayout action(
            Context c, String glyph, String label, String summary, Runnable action) {
        LinearLayout r = row(c);
        r.setMinimumHeight(dp(c, 58));
        r.setPadding(dp(c, 2), dp(c, 7), dp(c, 2), dp(c, 7));
        r.addView(icon(c, glyph, 24, palette(c).accent));
        LinearLayout words = column(c);
        words.setPadding(dp(c, 14), 0, dp(c, 8), 0);
        TextView labelView = text(c, label, 17);
        labelView.setTypeface(Typeface.create(Typeface.SANS_SERIF, 500, false));
        words.addView(labelView);
        if (summary != null && !summary.isEmpty()) {
            gap(words, 4);
            words.addView(muted(c, summary, 13));
        }
        r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (action != null) {
            r.addView(icon(c, "chevron", 18, palette(c).muted));
            click(r, action);
            r.setFocusable(true);
            press(r);
        }
        return r;
    }

    static LinearLayout taskAction(
            Context c,
            String glyph,
            String label,
            String summary,
            ProbeController controller,
            String key,
            Runnable callback) {
        LinearLayout row = action(c, glyph, label, summary, callback);
        row.setTag("action:" + key);
        View chevron = row.getChildAt(row.getChildCount() - 1);
        row.removeView(chevron);
        FrameLayout indicator = new FrameLayout(c);
        indicator.setTag("indicator:" + key);
        indicator.addView(
                chevron, new FrameLayout.LayoutParams(dp(c, 18), dp(c, 18), Gravity.CENTER));
        ProgressRing ring = new ProgressRing(c);
        indicator.addView(ring, new FrameLayout.LayoutParams(dp(c, 20), dp(c, 20), Gravity.CENTER));
        bindTaskIndicator(indicator, controller.tasks.active(key));
        row.addView(indicator, new LinearLayout.LayoutParams(dp(c, 24), dp(c, 24)));
        return row;
    }

    static void bindTaskIndicator(FrameLayout indicator, boolean active) {
        indicator.getChildAt(0).setVisibility(active ? View.INVISIBLE : View.VISIBLE);
        indicator.getChildAt(1).setVisibility(active ? View.VISIBLE : View.INVISIBLE);
    }

    static LinearLayout toggle(
            Context c,
            String glyph,
            String label,
            String summary,
            boolean checked,
            boolean enabled,
            Consumer<Boolean> action) {
        return toggle(c, glyph, label, summary, checked, enabled, (button, value) -> action.accept(value));
    }

    static LinearLayout toggle(Context c, String glyph, String label, String summary,
            java.util.function.BooleanSupplier model, boolean enabled, Consumer<Boolean> action) {
        return toggle(c, glyph, label, summary, model.getAsBoolean(), enabled, (button, value) -> {
            action.accept(value);
            // A duplicate or busy command may have left the accepted value unchanged.
            button.setChecked(model.getAsBoolean());
        });
    }

    private static LinearLayout toggle(Context c, String glyph, String label, String summary,
            boolean checked, boolean enabled, CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout r = action(c, glyph, label, summary, null);
        ToggleSwitch s = new ToggleSwitch(c);
        s.setChecked(checked);
        s.setEnabled(enabled);
        s.setContentDescription(label);
        r.addView(s);
        s.setTag(R.id.ui_toggle_action, listener);
        s.setOnCheckedChangeListener(listener);
        r.setEnabled(enabled);
        bindToggleRow(r);
        return r;
    }

    private static void bindToggleRow(ViewGroup row) {
        row.setTag(R.id.ui_toggle_action, true);
        row.setOnClickListener(view -> {
            // Reconciliation moves the fresh children into the attached row. Resolve the actual
            // switch at tap time so label/icon taps animate and toggle that same visible control.
            ViewGroup attached = (ViewGroup) view;
            View child = attached.getChildAt(attached.getChildCount() - 1);
            if (child instanceof CompoundButton toggle && toggle.isEnabled()) toggle.performClick();
        });
        row.setClickable(row.isEnabled());
        row.setFocusable(row.isEnabled());
    }

    static LinearLayout hero(Context c, UiState.Current current, String pending) {
        return hero(c, current, pending, false);
    }

    static LinearLayout hero(Context c, UiState.Current current, String pending, boolean compact) {
        return hero(c, current, pending, compact, null);
    }

    static LinearLayout hero(Context c, UiState.Current current, String pending, boolean compact, Runnable appearance) {
        LinearLayout l = new CardHero(c, current.aid());
        l.setTag("current-card");
        l.setPadding(
                dp(c, compact ? 18 : 28),
                dp(c, compact ? 16 : 22),
                dp(c, compact ? 18 : 28),
                dp(c, compact ? 16 : 20));
        l.setMinimumHeight(dp(c, compact ? 150 : 196));
        l.setBackground(new CardCoverDrawable(c, current.aid(), false));
        l.setClipToOutline(true);
        if (material(c)) l.setElevation(dp(c, 2));
        LinearLayout h = row(c);
        TextView name = title(c, current.name(), compact ? 28 : 36);
        name.setTextColor(0xfff0fffb);
        h.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        h.addView(icon(c, "nfc", compact ? 34 : 46, 0xffd4fff0));
        l.addView(h);
        gap(l, 8);
        TextView type = text(c, current.type(), compact ? 13 : 16);
        type.setTextColor(0xffceebe5);
        l.addView(type);
        View spacer = new View(c);
        l.addView(spacer, new LinearLayout.LayoutParams(1, dp(c, compact ? 12 : 28), 1));
        String label = pending.isEmpty() ? current.status() : pending;
        if (pending.isEmpty() && (label.equals("已激活") || label.equals("已确认激活")))
            label = "✓ " + label;
        TextView state = text(c, label, compact ? 13 : 15);
        state.setTextColor(0xffe4fff6);
        state.setBackground(background(0x404ddbba,c));
        state.setPadding(dp(c,12),dp(c,7),dp(c,12),dp(c,7));
        if (appearance == null || current.aid().isBlank()) {
            l.addView(state, new LinearLayout.LayoutParams(-2, -2));
        } else {
            LinearLayout footer = row(c), status = column(c);
            status.addView(state, new LinearLayout.LayoutParams(-2, -2));
            footer.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
            View space = new View(c);
            footer.addView(space, new LinearLayout.LayoutParams(dp(c, 10), 1));
            ImageButton edit = new ImageButton(c);
            edit.setTag("card-appearance-edit");
            edit.setImageDrawable(new Glyph("palette", 0xfff0fffb));
            edit.setScaleType(ImageView.ScaleType.FIT_CENTER);
            edit.setMinimumWidth(dp(c, 48));
            edit.setMinimumHeight(dp(c, 48));
            edit.setPadding(dp(c, 13), dp(c, 13), dp(c, 13), dp(c, 13));
            GradientDrawable mask = background(Color.WHITE, c);
            mask.setCornerRadius(dp(c, 24));
            edit.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), null, mask));
            edit.setElevation(0);
            edit.setStateListAnimator(null);
            edit.setContentDescription(current.name() + "，修改卡片外观");
            edit.setTooltipText("卡片外观");
            click(edit, appearance);
            press(edit);
            footer.addView(edit, new LinearLayout.LayoutParams(dp(c, 48), dp(c, 48)));
            l.addView(footer, new LinearLayout.LayoutParams(-1, -2));
        }
        return l;
    }

    static void cards(Context c, LinearLayout box, ProbeController controller, String selected, boolean ordinary) {
        box.removeAllViews();
        int count = 0;
        for (android.os.Bundle item : controller.cards()) {
            if (ordinary && !item.getBoolean("independent")) continue;
            String aid = item.getString("aid", ""), name = item.getString("name", "未命名卡片");
            if (count++ > 0) gap(box, 4);
            LinearLayout r = new CardRow(c);
            r.setTag("card:" + aid);
            r.setPadding(dp(c, 6), dp(c, 7), dp(c, 6), dp(c, 7));
            View thumb = new View(c);
            thumb.setBackground(new CardCoverDrawable(c, aid, true));
            r.addView(thumb, new LinearLayout.LayoutParams(dp(c, 64), dp(c, 40)));
            LinearLayout labels = column(c);
            labels.setPadding(dp(c, 13), 0, dp(c, 8), 0);
            labels.addView(title(c, name.isEmpty() ? "未命名卡片" : name, 17));
            if (!item.getBoolean("independent")) {
                gap(labels, 4);
                labels.addView(muted(c, item.getBoolean("secure") ? "需在小米页面验证" : "由小米卡包管理", 12));
            }
            r.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            boolean current = !aid.isEmpty() && aid.equalsIgnoreCase(selected);
            r.setSelected(current);
            thumb.setAlpha(current ? 1 : .62f);
            Button choose =
                    button(
                            c,
                            current ? "当前" : item.getBoolean("independent") ? "切换" : "打开",
                            () -> controller.select(aid));
            choose.setTextSize(13);
            choose.setMinWidth(dp(c, 64));
            choose.setMinimumWidth(dp(c, 64));
            GradientDrawable face = background(current ? palette(c).tint : Color.TRANSPARENT, c);
            face.setCornerRadius(dp(c, 10));
            if (!current) face.setStroke(dp(c, 1), palette(c).accent);
            choose.setBackground(
                    new RippleDrawable(
                            ColorStateList.valueOf(0x227cbfae),
                            new InsetDrawable(face, 0, dp(c, 10), 0, dp(c, 10)),
                            null));
            choose.setPadding(dp(c, 14), 0, dp(c, 14), 0);
            choose.setEnabled(!aid.isEmpty() && item.getBoolean("canSwipe"));
            choose.setContentDescription(name + (current ? "，当前卡片，点按重新激活" : "，选择此卡"));
            r.addView(choose);
            r.setEnabled(choose.isEnabled());
            bindCardRow((CardRow) r);
            box.addView(r);
        }
        if (count == 0) {
            box.addView(muted(c, controller.busy ? "正在读取卡片…" : "连接后显示本机已有卡片", 14));
            gap(box, 12);
            box.addView(button(c, "刷新卡片与连接", controller::refresh));
        }
    }

    private static void bindCardRow(CardRow row) {
        row.setOnClickListener(view -> {
            // Keep one action path for the thumbnail, name, row padding and the visible button.
            // Resolve the attached button after reconciliation; its callback retains native-card
            // validation and the controller's duplicate-operation guards.
            ViewGroup attached = (ViewGroup) view;
            View button = attached.getChildAt(attached.getChildCount() - 1);
            if (button instanceof Button && button.isEnabled()) button.performClick();
        });
        row.setClickable(row.isEnabled());
        row.setFocusable(row.isEnabled());
    }

    static AlertDialog dialog(
            Activity a, String heading, String message, String positive, Runnable action) {
        LinearLayout body = column(a);
        body.setPadding(dp(a, 24), dp(a, 24), dp(a, 24), dp(a, 8));
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView mark = new ImageView(a);
        mark.setImageResource(R.mipmap.ic_launcher);
        body.addView(mark, new LinearLayout.LayoutParams(dp(a, 58), dp(a, 58)));
        gap(body, 18);
        TextView title = title(a, heading, 23);
        title.setGravity(Gravity.CENTER);
        body.addView(title);
        gap(body, 16);
        TextView explanation = text(a, message, 15);
        explanation.setGravity(Gravity.CENTER);
        body.addView(explanation);
        AlertDialog d =
                new AlertDialog.Builder(a)
                        .setView(body)
                        .setNegativeButton("暂不开启", null)
                        .setPositiveButton(positive, (v, w) -> action.run())
                        .create();
        prepareDialog(a, d);
        Button yes = d.getButton(AlertDialog.BUTTON_POSITIVE);
        yes.setBackground(background(palette(a).accent, a));
        yes.setTextColor(dark(a) ? 0xff123934 : Color.WHITE);
        yes.setPadding(dp(a, 18), 0, dp(a, 18), 0);
        d.show();
        return d;
    }

    static void showDialog(Activity a, AlertDialog d) {
        prepareDialog(a, d);
        d.show();
    }

    private static void prepareDialog(Activity a, AlertDialog d) {
        d.create();
        Window w = d.getWindow();
        if (w == null) return;
        w.setWindowAnimations(animations() ? R.style.ChoiceDialogMotion : 0);
        WindowManager wm = a.getSystemService(WindowManager.class);
        Consumer<Boolean> listener = new Consumer<>() {
                Boolean applied;
                @Override public void accept(Boolean enabled) {
                    boolean blur = material(a) && enabled;
                    if (applied != null && applied == blur) return;
                    applied = blur;
                    w.setBackgroundDrawable(
                            blur ? surface(a, 28) : background(palette(a).panel, a));
                    w.setBackgroundBlurRadius(blur ? dp(a, 22) : 0);
                    WindowManager.LayoutParams p = w.getAttributes();
                    p.setBlurBehindRadius(blur ? dp(a, 10) : 0);
                    if (blur) p.flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
                    else p.flags &= ~WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
                    p.dimAmount = blur ? .22f : .36f;
                    w.setAttributes(p);
                }
        };
        listener.accept(wm.isCrossWindowBlurEnabled());
        View decor = w.getDecorView();
        HyperMaterial.bind(decor, 28);
        decor.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {
                wm.addCrossWindowBlurEnabledListener(a.getMainExecutor(), listener);
            }
            public void onViewDetachedFromWindow(View v) { wm.removeCrossWindowBlurEnabledListener(listener); }
        });
        if (d.getButton(-1) != null) d.getButton(-1).setTextColor(palette(a).accent);
        if (d.getButton(-2) != null) d.getButton(-2).setTextColor(palette(a).muted);
    }

    static final class LeadingButton extends Button {
        private Glyph leading;

        LeadingButton(Context c) {
            super(c);
        }

        void setLeading(String name) {
            leading = new Glyph(name, palette(getContext()).accent);
            setPadding(
                    dp(getContext(), 45),
                    dp(getContext(), 10),
                    dp(getContext(), 16),
                    dp(getContext(), 10));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int checkpoint = canvas.save();
            super.onDraw(canvas);
            canvas.restoreToCount(checkpoint);
            if (leading == null) return;
            int size = dp(getContext(), 23), gap = dp(getContext(), 9);
            float text = getPaint().measureText(getText().toString());
            int left =
                    Math.max(
                            dp(getContext(), 16), Math.round((getWidth() - text - size - gap) / 2));
            leading.setBounds(
                    left, (getHeight() - size) / 2, left + size, (getHeight() + size) / 2);
            leading.draw(canvas);
        }
    }

    static View timelineStep(
            Context c, String label, String value, boolean first, boolean last, boolean observed) {
        LinearLayout row = row(c);
        row.setMinimumHeight(dp(c, 54));
        View axis =
                new View(c) {
                    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

                    @Override
                    protected void onDraw(Canvas canvas) {
                        float x = getWidth() / 2f, y = getHeight() / 2f;
                        paint.setColor(dark(c) ? 0xff467574 : 0xffb6d7d2);
                        paint.setStrokeWidth(dp(c, 1));
                        canvas.drawLine(x, first ? y : 0, x, last ? y : getHeight(), paint);
                        paint.setColor(observed ? palette(c).accent : palette(c).muted);
                        paint.setStyle(Paint.Style.STROKE);
                        paint.setStrokeWidth(dp(c, 2));
                        canvas.drawCircle(x, y, dp(c, 4), paint);
                        paint.setStyle(Paint.Style.FILL);
                    }
                };
        row.addView(axis, new LinearLayout.LayoutParams(dp(c, 24), -1));
        TextView title = text(c, label, 16);
        title.setTypeface(Typeface.create(Typeface.SANS_SERIF, 500, false));
        title.setPadding(dp(c, 12), dp(c, 8), dp(c, 6), dp(c, 8));
        TextView detail = muted(c, value, 14);
        if (stack(c)) {
            LinearLayout words = column(c);
            words.addView(title);
            detail.setPadding(dp(c, 12), 0, 0, dp(c, 10));
            words.addView(detail);
            row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        } else {
            row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            detail.setGravity(Gravity.END);
            row.addView(detail, new LinearLayout.LayoutParams(dp(c, 94), -2));
        }
        return row;
    }

    static final class ToggleSwitch extends CompoundButton {
        private static final android.animation.ArgbEvaluator COLORS = new android.animation.ArgbEvaluator();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float position;
        private android.animation.ValueAnimator motion;

        ToggleSwitch(Context c) {
            super(c);
            setButtonDrawable((Drawable) null);
            setBackground(null);
            setClickable(true);
            setFocusable(true);
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return "android.widget.Switch";
        }

        @Override
        protected void onMeasure(int width, int height) {
            setMeasuredDimension(
                    resolveSize(dp(getContext(), 52), width),
                    resolveSize(dp(getContext(), 48), height));
        }

        @Override
        public void setChecked(boolean checked) {
            if (checked == isChecked()) return;
            super.setChecked(checked);
            if (isChecked() != checked) return; // A listener may have restored the prior value.
            if (motion != null) motion.cancel();
            float target = checked ? 1 : 0;
            if (!isAttachedToWindow() || !animations()) {
                position = target;
                invalidate();
                return;
            }
            motion = android.animation.ValueAnimator.ofFloat(position, target);
            motion.setDuration(140);
            motion.setInterpolator(EASE);
            motion.addUpdateListener(
                    a -> {
                        position = (float) a.getAnimatedValue();
                        invalidate();
                    });
            motion.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Context c = getContext();
            float cx = getWidth() / 2f, cy = getHeight() / 2f, half = dp(c, 24), ry = dp(c, 14);
            int off = dark(c) ? 0xff526b6a : 0xffb7c7cc;
            paint.setColor(
                    (Integer) COLORS.evaluate(position, off, TEAL));
            paint.setAlpha(isEnabled() ? 255 : 100);
            canvas.drawRoundRect(cx - half, cy - ry, cx + half, cy + ry, ry, ry, paint);
            paint.setColor(Color.WHITE);
            paint.setAlpha(isEnabled() ? 255 : 165);
            canvas.drawCircle(
                    cx - half + ry + (half * 2 - ry * 2) * position, cy, dp(c, 11), paint);
            if (isFocused()) {
                paint.setColor(palette(c).accent);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(c, 1));
                canvas.drawRoundRect(
                        cx - half - 3, cy - ry - 3, cx + half + 3, cy + ry + 3,
                        ry + 3,
                        ry + 3,
                        paint);
                paint.setStyle(Paint.Style.FILL);
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            if (motion != null) motion.cancel();
            position = isChecked() ? 1 : 0;
            super.onDetachedFromWindow();
        }
    }

    static final class Satin extends Drawable {
        final Context c;
        final boolean card;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF area = new RectF();
        private BitmapShader texture;
        private LinearGradient base;
        private boolean baseDark;

        Satin(Context c, boolean card) {
            this.c = c;
            this.card = card;
        }

        @Override protected void onBoundsChange(Rect bounds) {
            area.set(bounds);
            texture = null;
            base = null;
        }

        @Override
        public void draw(Canvas canvas) {
            RectF r = area;
            if (r.isEmpty()) return;
            float w = r.width(), h = r.height(), radius = card ? dp(c, h < dp(c, 80) ? 8 : 22) : 0;
            boolean rich = card && material(c);
            if (rich) {
                if (cardTexture == null)
                    cardTexture =
                            BitmapFactory.decodeResource(
                                    c.getResources(), R.drawable.card_material);
                if (cardTexture != null) {
                    if (texture == null) {
                        texture = new BitmapShader(cardTexture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                        float scale = Math.max(w / cardTexture.getWidth(), h / cardTexture.getHeight());
                        Matrix m = new Matrix();
                        m.setScale(scale, scale);
                        m.postTranslate(r.centerX() - cardTexture.getWidth() * scale / 2,
                                r.centerY() - cardTexture.getHeight() * scale / 2);
                        texture.setLocalMatrix(m);
                    }
                    p.setShader(texture);
                    canvas.drawRoundRect(r, radius, radius, p);
                    p.setShader(null);
                    return;
                }
            }
            boolean night = !card && dark(c);
            if (base == null || baseDark != night) {
                baseDark = night;
                int top = card ? 0xff287f77 : night ? 0xff10262a : 0xffe9eff4;
                int bottom = card ? 0xff073f43 : night ? 0xff112a2e : 0xffe4ecf2;
                base = new LinearGradient(r.left, r.top, r.right, r.bottom, top, bottom, Shader.TileMode.CLAMP);
            }
            p.setShader(base);
            if (!card) {
                canvas.drawRect(r, p);
                p.setShader(null);
                return;
            }
            canvas.drawRoundRect(r, radius, radius, p);
            if (rich) {
                canvas.save();
                Path clip = new Path();
                clip.addRoundRect(r, radius, radius, Path.Direction.CW);
                canvas.clipPath(clip);
                Path wave = new Path();
                wave.moveTo(r.left, r.bottom);
                wave.cubicTo(
                        r.left + w * .4f,
                        r.top + h * .92f,
                        r.left + w * .65f,
                        r.top + h * .45f,
                        r.right,
                        r.top + h * .55f);
                wave.lineTo(r.right, r.bottom);
                wave.close();
                p.setShader(
                        new LinearGradient(
                                r.left,
                                r.top,
                                r.right,
                                r.bottom,
                                card ? 0x088bf7db : 0x0077bbae,
                                card ? 0x6051cfb8 : 0x1277bbae,
                                Shader.TileMode.CLAMP));
                canvas.drawPath(wave, p);
                p.setShader(
                        new RadialGradient(
                                r.left + w * .12f,
                                r.top + h * .1f,
                                Math.max(w, h),
                                card ? 0x307aeed1 : 0x2088c8bc,
                                Color.TRANSPARENT,
                                Shader.TileMode.CLAMP));
                canvas.drawRect(r, p);
                canvas.restore();
            }
            p.setShader(null);
        }

        @Override
        public void getOutline(Outline o) {
            o.setRoundRect(
                    getBounds(), card ? dp(c, getBounds().height() < dp(c, 80) ? 8 : 22) : 0);
        }

        @Override
        public void setAlpha(int a) {
            if (p.getAlpha() == a) return;
            p.setAlpha(a);
            invalidateSelf();
        }

        @Override public int getAlpha() { return p.getAlpha(); }

        @Override
        public void setColorFilter(ColorFilter f) {
            if (p.getColorFilter() == f) return;
            p.setColorFilter(f);
            invalidateSelf();
        }

        @Override public ColorFilter getColorFilter() { return p.getColorFilter(); }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    static final class BannerSurface extends Drawable {
        final Context context;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int drawableAlpha = 255;

        final boolean nativeLayer;

        BannerSurface(Context context) {
            this(context, false);
        }

        BannerSurface(Context context, boolean nativeLayer) {
            this.context = context;
            this.nativeLayer = nativeLayer;
        }

        // Bounds, density and theme determine the artwork. Alpha and color filters belong to the draw.
        private final RectF area = new RectF(), border = new RectF();
        private Path clip, crest, wave;
        private Shader base, band, light;
        private float density;
        private boolean darkTheme;

        @Override protected void onBoundsChange(Rect bounds) {
            area.set(bounds);
            base = null;
        }

        private void prepare(boolean night, float nextDensity) {
            float w = area.width(), h = area.height(), radius = dp(context, 22);
            density = nextDensity;
            darkTheme = night;
            if (clip == null) {
                clip = new Path();
                crest = new Path();
                wave = new Path();
            }
            clip.rewind();
            clip.addRoundRect(area, radius, radius, Path.Direction.CW);
            crest.rewind();
            crest.moveTo(w * .59f, h);
            crest.cubicTo(w * .76f, h * .93f, w * .81f, h * .29f, w, h * .32f);
            wave.set(crest);
            wave.lineTo(w, h);
            wave.close();
            border.set(area);
            border.inset(dp(context, .4f), dp(context, .4f));
            base = new LinearGradient(area.left, area.top, area.right, area.bottom,
                    night ? (nativeLayer ? 0x99263f43 : 0xff263f43) : (nativeLayer ? 0x99f2f8fa : 0xfff2f8fa),
                    night ? (nativeLayer ? 0x99213e42 : 0xff213e42) : (nativeLayer ? 0x99e7f1f3 : 0xffe7f1f3),
                    Shader.TileMode.CLAMP);
            band = new LinearGradient(w * .64f, h, w, h * .28f, night ? 0x053c9c8c : 0x0064aaa5,
                    night ? 0x355da795 : 0x406aada9, Shader.TileMode.CLAMP);
            light = new RadialGradient(w * .18f, h * .05f, w * .84f,
                    night ? 0x145ba99e : 0x55ffffff, Color.TRANSPARENT, Shader.TileMode.CLAMP);
        }

        @Override
        public void draw(Canvas canvas) {
            if (area.isEmpty()) return;
            boolean night = dark(context);
            float nextDensity = context.getResources().getDisplayMetrics().density;
            if (base == null || darkTheme != night || density != nextDensity) prepare(night, nextDensity);
            float radius = dp(context, 22);
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(drawableAlpha);
            paint.setShader(base);
            canvas.drawRoundRect(area, radius, radius, paint);
            canvas.save();
            canvas.clipPath(clip);
            canvas.translate(area.left, area.top);
            paint.setShader(band);
            canvas.drawPath(wave, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(context, .7f));
            paint.setColor(night ? 0x306daea6 : 0xb3ffffff);
            paint.setAlpha(Color.alpha(paint.getColor()) * drawableAlpha / 255);
            canvas.drawPath(crest, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(drawableAlpha);
            paint.setShader(light);
            canvas.drawRect(0, 0, area.width(), area.height(), paint);
            canvas.restore();
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(night ? 0x4055827d : 0xccffffff);
            paint.setAlpha(Color.alpha(paint.getColor()) * drawableAlpha / 255);
            paint.setStrokeWidth(dp(context, .7f));
            canvas.drawRoundRect(border, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        @Override
        public void getOutline(Outline outline) {
            outline.setRoundRect(getBounds(), dp(context, 22));
        }

        @Override
        public void setAlpha(int alpha) {
            if (drawableAlpha == alpha) return;
            drawableAlpha = alpha;
            invalidateSelf();
        }

        @Override
        public int getAlpha() { return drawableAlpha; }

        @Override
        public void setColorFilter(ColorFilter filter) {
            if (paint.getColorFilter() == filter) return;
            paint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override public ColorFilter getColorFilter() { return paint.getColorFilter(); }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    static final class Glyph extends Drawable {
        final String name;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final boolean illuminated;
        private Path stroke;
        private int gradientColor;

        Glyph(String name, int color) {
            this(name, color, false);
        }

        Glyph(String name, int color, boolean illuminated) {
            this.name = name;
            this.illuminated = illuminated;
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.75f);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        private Path strokePath() {
            if (stroke == null) stroke = new Path();
            else stroke.rewind();
            return stroke;
        }

        private void line(Canvas c, float... xy) {
            Path path = strokePath();
            path.moveTo(xy[0], xy[1]);
            for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
            c.drawPath(path, p);
        }

        @Override
        public void draw(Canvas c) {
            c.save();
            c.translate(getBounds().left, getBounds().top);
            c.scale(getBounds().width() / 24f, getBounds().height() / 24f);
            if (illuminated && (p.getShader() == null || gradientColor != p.getColor())) {
                gradientColor = p.getColor();
                p.setShader(
                        new LinearGradient(
                                0,
                                0,
                                19,
                                24,
                                new int[] {0xffa9d8cc, gradientColor, gradientColor},
                                new float[] {0, .48f, 1},
                                Shader.TileMode.CLAMP));
                p.setShadowLayer(.2f, 0, .3f, 0x55ffffff);
            }
            switch (name) {
                case "wave" -> {
                    for (int i = 0; i < 3; i++) {
                        Path wave = strokePath();
                        wave.moveTo(2, 8 + i * 5);
                        wave.cubicTo(9, -1 + i * 5, 14, 16 + i * 5, 22, 5 + i * 5);
                        c.drawPath(wave, p);
                    }
                }
                case "fingerprint" -> {
                    p.setStrokeWidth(1.6f);
                    Path ridge = strokePath();
                    ridge.moveTo(4, 4);
                    ridge.cubicTo(10, -.4f, 18, 1, 22, 7);
                    c.drawPath(ridge, p);
                    ridge.reset();
                    ridge.moveTo(2, 11);
                    ridge.cubicTo(3, 1, 19, 1, 21, 11);
                    ridge.cubicTo(22, 16, 20, 20, 18, 22);
                    c.drawPath(ridge, p);
                    ridge.reset();
                    ridge.moveTo(3, 18);
                    ridge.cubicTo(6, 13, 3, 8, 10, 7);
                    ridge.cubicTo(19, 5, 19, 16, 14, 23);
                    c.drawPath(ridge, p);
                    ridge.reset();
                    ridge.moveTo(7, 21);
                    ridge.cubicTo(10, 16, 7, 12, 11, 10);
                    ridge.cubicTo(16, 8, 16, 16, 11, 22);
                    c.drawPath(ridge, p);
                    ridge.reset();
                    ridge.moveTo(10, 18);
                    ridge.cubicTo(12, 16, 11, 14, 12, 13);
                    c.drawPath(ridge, p);
                    p.setStrokeWidth(1.75f);
                }
                case "wifi" -> {
                    for (int radius = 5; radius <= 15; radius += 5)
                        c.drawArc(
                                12 - radius, 20 - radius, 12 + radius, 20 + radius,
                                225,
                                90,
                                false,
                                p);
                    c.drawPoint(12, 20, p);
                }
                case "nfc" -> {
                    for (int radius = 3; radius <= 15; radius += 4)
                        c.drawArc(
                                5 - radius, 12 - radius, 5 + radius, 12 + radius,
                                -44,
                                88,
                                false,
                                p);
                }
                case "palette" -> {
                    Path palette = strokePath();
                    palette.moveTo(12, 3);
                    palette.cubicTo(6.8f, 3, 3, 6.8f, 3, 12);
                    palette.cubicTo(3, 17, 6.9f, 21, 11.5f, 21);
                    palette.cubicTo(14.3f, 21, 13.7f, 18.8f, 13, 17.5f);
                    palette.cubicTo(12.1f, 15.8f, 13.3f, 14.6f, 15, 14.6f);
                    palette.lineTo(17.2f, 14.6f);
                    palette.cubicTo(20, 14.6f, 21, 13.1f, 21, 11);
                    palette.cubicTo(21, 6.5f, 17, 3, 12, 3);
                    c.drawPath(palette, p);
                    p.setStrokeWidth(2.6f);
                    c.drawPoint(7.2f, 11.2f, p);
                    c.drawPoint(9.5f, 7.4f, p);
                    c.drawPoint(14, 7, p);
                    c.drawPoint(17.3f, 10.2f, p);
                    p.setStrokeWidth(1.75f);
                }
                case "brush" -> {
                    Path brush = strokePath();
                    brush.moveTo(9, 15);
                    brush.lineTo(6, 13);
                    brush.lineTo(15.8f, 3.5f);
                    brush.cubicTo(19, 0, 23, 4, 19.5f, 7.2f);
                    brush.lineTo(11.5f, 16);
                    brush.close();
                    c.drawPath(brush, p);
                    Path tip = strokePath();
                    tip.moveTo(7, 14);
                    tip.cubicTo(2, 14, 6, 18, 2, 21);
                    tip.cubicTo(8, 23, 12, 19, 10, 16);
                    c.drawPath(tip, p);
                }
                case "wrench" -> {
                    Path wrench = strokePath();
                    wrench.moveTo(15, 3);
                    wrench.lineTo(12, 7);
                    wrench.lineTo(13, 10);
                    wrench.lineTo(16, 11);
                    wrench.lineTo(21, 7);
                    wrench.cubicTo(22, 12, 18, 16, 13, 14);
                    wrench.lineTo(6, 21);
                    wrench.cubicTo(3, 24, 0, 20, 3, 18);
                    wrench.lineTo(10, 11);
                    wrench.cubicTo(8, 6, 10, 2, 15, 3);
                    wrench.close();
                    c.drawPath(wrench, p);
                }
                case "wallet" -> {
                    c.drawRoundRect(3, 6, 21, 21, 2.5f, 2.5f, p);
                    line(c, 6, 6, 6, 2, 16, 2, 16, 6);
                    line(c, 3, 10, 21, 10);
                    line(c, 17, 14, 21, 14);
                }
                case "up" -> line(c, 5, 15, 12, 8, 19, 15);
                case "down" -> line(c, 5, 9, 12, 16, 19, 9);
                case "back" -> line(c, 15, 5, 8, 12, 15, 19);
                case "chevron" -> line(c, 9, 5, 16, 12, 9, 19);
                case "close" -> {
                    line(c, 6, 6, 18, 18);
                    line(c, 6, 18, 18, 6);
                }
                case "minus" -> line(c, 5, 12, 19, 12);
                case "check" -> line(c, 5, 12, 10, 17, 19, 7);
                case "image" -> {
                    c.drawRoundRect(3, 4, 21, 20, 2, 2, p);
                    c.drawCircle(8, 9, 1.5f, p);
                    line(c, 4, 17, 10, 12, 14, 15, 18, 11, 21, 14);
                }
                case "refresh", "history" -> {
                    Path circle = strokePath();
                    circle.moveTo(20, 8);
                    circle.cubicTo(18, 4, 13, 2, 9, 4);
                    circle.cubicTo(5, 5, 3, 9, 4, 14);
                    circle.cubicTo(5, 19, 11, 22, 16, 20);
                    circle.cubicTo(19, 18, 21, 15, 20, 12);
                    c.drawPath(circle, p);
                    line(c, 20, 3, 20, 8, 15, 8);
                }
                case "learning" -> {
                    line(c, 12, 5, 12, 20);
                    line(
                            c, 12, 6, 9, 4, 3, 4, 3, 18, 9, 18, 12, 20, 15, 18, 21, 18, 21, 4, 15,
                            4, 12, 6);
                }
                case "location" -> {
                    Path pin = strokePath();
                    pin.moveTo(12, 22);
                    pin.cubicTo(9, 17, 4, 12, 4, 8);
                    pin.cubicTo(4, -1, 20, -1, 20, 8);
                    pin.cubicTo(20, 12, 15, 17, 12, 22);
                    c.drawPath(pin, p);
                    c.drawCircle(12, 8, 2.5f, p);
                }
                case "cell" -> {
                    line(c, 12, 8, 12, 21);
                    line(c, 8, 21, 12, 12, 16, 21);
                    line(c, 7, 21, 17, 21);
                    c.drawArc(7, 3, 17, 13, 140, 80, false, p);
                    c.drawArc(7, 3, 17, 13, -40, 80, false, p);
                    c.drawArc(3, 0, 21, 18, 140, 80, false, p);
                    c.drawArc(3, 0, 21, 18, -40, 80, false, p);
                }
                case "layers" -> {
                    line(c, 3, 9, 12, 3, 21, 9, 12, 15, 3, 9);
                    line(c, 3, 14, 12, 20, 21, 14);
                }
                case "power" -> {
                    c.drawArc(4, 4, 20, 20, -45, 270, false, p);
                    line(c, 12, 2, 12, 11);
                }
                case "copy", "overlay" -> {
                    c.drawRoundRect(3, 7, 17, 21, 3, 3, p);
                    Path rear = strokePath();
                    rear.moveTo(7, 3);
                    rear.lineTo(18, 3);
                    rear.quadTo(21, 3, 21, 6);
                    rear.lineTo(21, 17);
                    c.drawPath(rear, p);
                }
                case "settings" -> {
                    line(
                            c, 10, 2, 14, 2, 14.7f, 4.4f, 17, 5.8f, 19.5f, 5.4f, 21.5f, 8.8f, 19.8f,
                            10.6f, 19.8f, 13.4f, 21.5f, 15.2f, 19.5f, 18.6f, 17, 18.2f, 14.7f,
                            19.6f, 14, 22, 10, 22, 9.3f, 19.6f, 7, 18.2f, 4.5f, 18.6f, 2.5f, 15.2f,
                            4.2f, 13.4f, 4.2f, 10.6f, 2.5f, 8.8f, 4.5f, 5.4f, 7, 5.8f, 9.3f, 4.4f,
                            10, 2);
                    c.drawCircle(12, 12, 3, p);
                }
                case "bluetooth" -> {
                    line(c, 12, 2, 12, 22, 19, 16, 5, 6);
                    line(c, 5, 18, 19, 8, 12, 2);
                }
                case "shield" -> {
                    line(c, 12, 3, 20, 6, 19, 15, 16, 19, 12, 22, 8, 19, 5, 15, 4, 6, 12, 3);
                    line(c, 8, 12, 11, 15, 16, 9);
                }
                case "info" -> {
                    c.drawCircle(12, 12, 9, p);
                    line(c, 12, 11, 12, 17);
                    c.drawPoint(12, 7, p);
                }
                case "trash" -> {
                    line(c, 4, 6, 20, 6);
                    line(c, 9, 3, 15, 3);
                    line(c, 6, 6, 7, 21, 17, 21, 18, 6);
                    line(c, 10, 10, 10, 17);
                    line(c, 14, 10, 14, 17);
                }
                default -> {
                    c.drawRoundRect(3, 5, 21, 19, 3, 3, p);
                    line(c, 3, 9, 21, 9);
                }
            }
            c.restore();
        }

        @Override
        public void setAlpha(int a) {
            if (p.getAlpha() == a) return;
            p.setAlpha(a);
            invalidateSelf();
        }

        @Override public int getAlpha() { return p.getAlpha(); }

        @Override
        public void setColorFilter(ColorFilter f) {
            if (p.getColorFilter() == f) return;
            p.setColorFilter(f);
            invalidateSelf();
        }

        @Override public ColorFilter getColorFilter() { return p.getColorFilter(); }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
