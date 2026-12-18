package io.github.tinelese.nfccardcontrol;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.*;
import android.hardware.display.DisplayManager;
import android.os.IBinder;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

import java.util.function.Consumer;

public final class OverlayService extends Service {
    private ProbeController controller;
    private WindowManager wm;
    private WindowManager.LayoutParams params;
    private LinearLayout root;
    private FeedbackBar feedback;
    private boolean attached, collapsed, dragging, renderPending, subscribed;
    private Runnable cancelGesture;
    private boolean displayAwake = true;
    private int expandedWidth;
    private boolean windowTransition, closing;
    private boolean crossWindowBlurEnabled;
    private int blurRadius;
    private DisplayManager displays;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) { onDisplayChanged(id); }
        @Override public void onDisplayChanged(int id) {
            if (!attached || closing || wm.getDefaultDisplay().getDisplayId() != id) return;
            boolean wasAwake = displayAwake;
            updateObservation();
            if (!wasAwake && displayAwake) {
                if (appearancePending) appearanceUpdate.run();
                else render();
            }
        }
    };
    private android.animation.ValueAnimator windowMotion;
    private String renderedSignature = "";
    private final Runnable observer = this::render;
    private boolean appearancePending;
    private final Runnable appearanceUpdate = () -> {
        if (attached && !closing && displayAwake) {
            appearancePending = false;
            render();
            if (applyBlur(crossWindowBlurEnabled)) place(params.x, params.y, true);
        }
    };
    private void scheduleAppearance() {
        if (!attached || root == null || closing || appearancePending) return;
        appearancePending = true;
        if (displayAwake) root.postOnAnimation(appearanceUpdate);
    }
    private final Consumer<Boolean> blurListener = enabled -> {
        if (crossWindowBlurEnabled == enabled) return;
        crossWindowBlurEnabled = enabled;
        scheduleAppearance();
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener preferenceListener =
            (p, key) -> {
                if (key == null || key.equals("material") || key.equals("theme")) scheduleAppearance();
            };

    @Override
    public void onCreate() {
        super.onCreate();
        controller = ((ProbeApp) getApplication()).controller();
        getSystemService(NotificationManager.class)
                .createNotificationChannel(
                        new NotificationChannel(
                                "controls", "NFC 悬浮窗", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open =
                PendingIntent.getActivity(
                        this,
                        1,
                        new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop =
                PendingIntent.getService(
                        this,
                        2,
                        new Intent(this, OverlayService.class).setAction("STOP"),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        startForeground(
                1,
                new Notification.Builder(this, "controls")
                        .setSmallIcon(R.drawable.ic_nfc)
                        .setContentTitle("NFC 卡片悬浮窗")
                        .setContentText("点按打开控制页，或关闭悬浮窗")
                        .setContentIntent(open)
                        .setOngoing(true)
                        .addAction(new Notification.Action.Builder(null, "关闭", stop).build())
                        .build());
        if (!Settings.canDrawOverlays(this)) {
            controller.notice("悬浮窗权限未授予，请在控制页开启。");
            stopSelf();
            return;
        }
        wm = getSystemService(WindowManager.class);
        root = Ui.column(this);
        root.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (r - l != or - ol || b - t != ob - ot) clamp();
                });
        root.setClipToOutline(true);
        root.setElevation(Ui.dp(this, 8));
        expandedWidth =
                Math.min(
                        Ui.dp(this, 330),
                        wm.getCurrentWindowMetrics().getBounds().width() - Ui.dp(this, 24));
        params =
                new WindowManager.LayoutParams(
                        expandedWidth,
                        -2,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                        PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = Ui.dp(this, 12);
        params.y = Ui.dp(this, 100);
        try {
            wm.addView(root, params);
            attached = true;
            displays = getSystemService(DisplayManager.class);
            if (displays != null) displays.registerDisplayListener(displayListener, null);
            crossWindowBlurEnabled = wm.isCrossWindowBlurEnabled();
            wm.addCrossWindowBlurEnabledListener(getMainExecutor(), blurListener);
            getSharedPreferences(Ui.PREFS, 0)
                    .registerOnSharedPreferenceChangeListener(preferenceListener);
            updateObservation();
            render();
            if (applyBlur(crossWindowBlurEnabled)) place(params.x, params.y, true);
            animateOpen();
        } catch (RuntimeException e) {
            controller.notice("系统拒绝显示悬浮窗，请检查权限。");
            stopSelf();
        }
    }

    private boolean applyBlur(boolean enabled) {
        if (!attached || params == null) return false;
        boolean blur = Ui.material(this) && enabled && !collapsed;
        int left = root.getPaddingLeft(),
                top = root.getPaddingTop(),
                right = root.getPaddingRight(),
                bottom = root.getPaddingBottom();
        root.setBackground(
                collapsed
                        ? Ui.background(0xff075750, this)
                        : blur
                                ? Ui.surface(this, 26)
                                : Ui.background(Ui.palette(this).panel(), this));
        root.setPadding(left, top, right, bottom);
        int radius = blur ? Ui.dp(this, 8) : 0;
        if (radius == blurRadius && blur == ((params.flags & WindowManager.LayoutParams.FLAG_BLUR_BEHIND) != 0))
            return false;
        blurRadius = radius;
        params.setBlurBehindRadius(radius);
        if (blur) params.flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
        else params.flags &= ~WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
        return true;
    }

    private void updateObservation() {
        displayAwake = attached && !closing && switch (wm.getDefaultDisplay().getState()) {
            case Display.STATE_OFF, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND, Display.STATE_ON_SUSPEND -> false;
            default -> true;
        };
        if (!displayAwake && cancelGesture != null) cancelGesture.run();
        if (!displayAwake && root != null) {
            if (appearancePending) root.removeCallbacks(appearanceUpdate);
            root.removeCallbacks(observer);
        }
        if (feedback != null) feedback.setPaused(!displayAwake || collapsed);
        boolean needed = displayAwake && !collapsed;
        if (controller == null || subscribed == needed) return;
        subscribed = needed;
        if (needed) controller.subscribe(observer);
        else controller.unsubscribe(observer);
    }

    private void render() {
        if (!attached || root == null) return;
        if (dragging || windowTransition || closing) {
            renderPending = true;
            return;
        }
        renderPending = false;
        UiState.Current current = collapsed ? null : UiState.current(controller.snapshot);
        StringBuilder state = new StringBuilder().append(collapsed).append(':').append(Ui.dark(this))
                .append(':').append(Ui.material(this));
        if (!collapsed) {
            state.append(':').append(controller.connected).append(':').append(controller.busy).append(':');
            current.appendKey(state);
            state.append(':').append(CardAppearanceStore.revision(this));
            UiState.appendCardListKey(state, controller.cards());
        }
        String signature = state.toString();
        if (signature.equals(renderedSignature)) {
            if (feedback != null) feedback.bind(controller.tasks);
            return;
        }
        renderedSignature = signature;
        LinearLayout previous = root;
        root = Ui.column(this);
        root.setClipToOutline(true);
        root.setElevation(previous.getElevation());
        root.setBackground(
                collapsed ? Ui.background(0xff075750, this) : Ui.material(this) && crossWindowBlurEnabled
                        ? Ui.surface(this, 26)
                        : Ui.background(Ui.palette(this).panel(), this));
        int p = Ui.dp(this, 14);
        root.setPadding(p, Ui.dp(this, 8), p, Ui.dp(this, 14));
        if (collapsed) {
            feedback = null;
            root.setPadding(0, 0, 0, 0);
            ImageView bubble = new ImageView(this);
            bubble.setImageResource(R.mipmap.ic_launcher);
            bubble.setContentDescription("展开 NFC 卡片悬浮窗，长按关闭");
            bubble.setPadding(0, 0, 0, 0);
            bubble.setOnClickListener(v -> toggle());
            bubble.setOnLongClickListener(
                    v -> {
                        closeOverlay();
                        return true;
                    });
            drag(bubble);
            root.addView(bubble, new LinearLayout.LayoutParams(Ui.dp(this, 60), Ui.dp(this, 60)));
            Ui.update(previous, root);
            root = previous;
            return;
        }
        View handle = new View(this);
        handle.setBackground(Ui.background(Ui.palette(this).line(), this));
        LinearLayout.LayoutParams hp =
                new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 4));
        hp.gravity = Gravity.CENTER;
        hp.bottomMargin = Ui.dp(this, 6);
        root.addView(handle, hp);
        LinearLayout header = Ui.row(this);
        ImageView mark = Ui.appIcon(this, 28);
        header.addView(mark, new LinearLayout.LayoutParams(Ui.dp(this, 28), Ui.dp(this, 28)));
        TextView title = Ui.title(this, "NFC 卡片", 19);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(Ui.dp(this, 10), 0, 0, 0);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setContentDescription("拖动悬浮窗");
        drag(title);
        header.addView(title, new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1));
        header.addView(
                Ui.quietIconButton(this, "minus", "收起悬浮窗", this::toggle),
                new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)));
        header.addView(new View(this), new LinearLayout.LayoutParams(Ui.dp(this, 6), 1));
        header.addView(
                Ui.quietIconButton(this, "close", "关闭悬浮窗", this::closeOverlay),
                new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)));
        root.addView(header);
        Ui.gap(root, 8);
        ScrollView body = Ui.scroll(this);
        body.setVerticalScrollBarEnabled(false);
        LinearLayout content = Ui.column(this);
        body.addView(content);
        content.addView(
                Ui.hero(
                        this,
                        current,
                        controller.busy ? "正在处理，请稍候" : "",
                        true));
        Ui.gap(content, 12);
        LinearLayout cards = Ui.listPanel(this);
        Ui.cards(this, cards, controller, current.aid(), false);
        content.addView(cards);
        int available = wm.getCurrentWindowMetrics().getBounds().height() - Ui.dp(this, 260);
        int max =
                Ui.dp(
                        this,
                        Math.min(
                                355,
                                Math.max(
                                        170,
                                        available / getResources().getDisplayMetrics().density)));
        root.addView(body, new LinearLayout.LayoutParams(-1, max));
        FeedbackBar nextFeedback = new FeedbackBar(this);
        nextFeedback.setPaused(!displayAwake);
        nextFeedback.setTag("overlay-feedback"); nextFeedback.bind(controller.tasks);
        LinearLayout.LayoutParams fp=new LinearLayout.LayoutParams(-1,-2);fp.topMargin=Ui.dp(this,8);root.addView(nextFeedback,fp);
        Ui.update(previous, root);
        root = previous;
        feedback = root.findViewWithTag("overlay-feedback");
    }

    private void toggle() {
        if (windowTransition || closing || !attached) return;
        boolean nextCollapsed = !collapsed;
        Runnable replace =
                () -> {
                    windowTransition = false;
                    collapsed = nextCollapsed;
                    updateObservation();
                    params.width = collapsed ? Ui.dp(this, 60) : expandedWidth;
                    render();
                    applyBlur(crossWindowBlurEnabled);
                    place(params.x, params.y, true);
                    animateOpen();
                };
        if (!Ui.animations()) {
            replace.run();
            return;
        }
        windowTransition = true;
        windowMotion(0, .88f, 0, 105, replace);
    }

    private void animateOpen() {
        if (!attached || root == null || closing || !Ui.animations()) return;
        windowTransition = true;
        root.setAlpha(0);
        root.setScaleX(collapsed ? .82f : .96f);
        root.setScaleY(root.getScaleX());
        root.setTranslationY(Ui.dp(this, collapsed ? 0 : 6));
        windowMotion(
                1,
                1,
                0,
                collapsed ? 150 : 210,
                () -> {
                    windowTransition = false;
                    if (renderPending) {
                        renderPending = false;
                        render();
                    }
                });
    }

    private void closeOverlay() {
        if (closing) return;
        closing = true;
        updateObservation();
        if (!attached || root == null || !Ui.animations()) {
            stopSelf();
            return;
        }
        windowMotion(0, .92f, -Ui.dp(this, 4), 150, this::stopSelf);
    }

    private void windowMotion(float alpha, float scale, float y, long duration, Runnable finished) {
        if (windowMotion != null) windowMotion.cancel();
        root.animate().cancel();
        root.setPivotX(Ui.dp(this, 30));
        root.setPivotY(Ui.dp(this, 30));
        float fromAlpha = root.getAlpha(),
                fromScale = root.getScaleX(),
                fromY = root.getTranslationY();
        windowMotion = android.animation.ValueAnimator.ofFloat(0, 1);
        windowMotion.setDuration(duration);
        windowMotion.setInterpolator(Ui.EASE);
        windowMotion.addUpdateListener(
                a -> {
                    float f = (float) a.getAnimatedValue();
                    root.setAlpha(fromAlpha + (alpha - fromAlpha) * f);
                    root.setScaleX(fromScale + (scale - fromScale) * f);
                    root.setScaleY(root.getScaleX());
                    root.setTranslationY(fromY + (y - fromY) * f);
                });
        windowMotion.addListener(
                new android.animation.AnimatorListenerAdapter() {
                    boolean cancelled;

                    @Override
                    public void onAnimationCancel(android.animation.Animator a) {
                        cancelled = true;
                    }

                    @Override
                    public void onAnimationEnd(android.animation.Animator a) {
                        if (!cancelled) finished.run();
                    }
                });
        windowMotion.start();
    }

    private void clamp() {
        if (!attached) return;
        place(params.x, params.y, false);
    }

    private void place(int x, int y, boolean resized) {
        if (!attached) return;
        WindowMetrics metrics = wm.getCurrentWindowMetrics();
        Rect area = metrics.getBounds();
        android.graphics.Insets insets =
                metrics
                        .getWindowInsets()
                        .getInsetsIgnoringVisibility(
                                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        x = Math.max(insets.left, Math.min(area.width() - params.width - insets.right, x));
        y = Math.max(insets.top, Math.min(area.height() - root.getHeight() - insets.bottom, y));
        if (!resized && x == params.x && y == params.y) return;
        params.x = x;
        params.y = y;
        try {
            wm.updateViewLayout(root, params);
        } catch (RuntimeException e) {
            stopSelf();
        }
    }

    private void drag(View view) {
        view.setOnTouchListener(
                new View.OnTouchListener() {
                    float x, y;
                    int sx, sy, pointer = -1;
                    boolean moved, longPressed, multiple;
                    final int slop =
                            ViewConfiguration.get(OverlayService.this).getScaledTouchSlop();
                    final Runnable hold =
                            () -> {
                                longPressed = true;
                                view.performLongClick();
                            };

                    private void cancelTouch() {
                        view.removeCallbacks(hold);
                        pointer = -1;
                        dragging = false;
                        cancelGesture = null;
                    }

                    private void finishGesture() {
                        cancelTouch();
                        if (renderPending && root != null && displayAwake && !closing) {
                            renderPending = false;
                            root.post(observer);
                        }
                    }

                    private void anchor(MotionEvent event, int index) {
                        pointer = event.getPointerId(index);
                        x = event.getRawX(index);
                        y = event.getRawY(index);
                        sx = params.x;
                        sy = params.y;
                    }

                    private void move(MotionEvent event) {
                        int index = event.findPointerIndex(pointer);
                        if (index < 0) return;
                        int dx = Math.round(event.getRawX(index) - x);
                        int dy = Math.round(event.getRawY(index) - y);
                        if (!moved && Math.abs(dx) + Math.abs(dy) > slop) {
                            moved = true;
                            view.removeCallbacks(hold);
                        }
                        if (moved && (sx + dx != params.x || sy + dy != params.y)) {
                            place(sx + dx, sy + dy, false);
                        }
                    }

                    @Override
                    public boolean onTouch(View v, MotionEvent e) {
                        if (!displayAwake || closing || !attached) return true;
                        if (pointer < 0 && e.getActionMasked() != MotionEvent.ACTION_DOWN) return true;
                        switch (e.getActionMasked()) {
                            case MotionEvent.ACTION_DOWN:
                                if (cancelGesture != null) cancelGesture.run();
                                cancelGesture = this::cancelTouch;
                                anchor(e, 0);
                                moved = false;
                                longPressed = false;
                                multiple = false;
                                dragging = true;
                                if (v.isLongClickable())
                                    v.postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                                return true;
                            case MotionEvent.ACTION_MOVE:
                                move(e);
                                return true;
                            case MotionEvent.ACTION_POINTER_DOWN:
                                multiple = true;
                                v.removeCallbacks(hold);
                                return true;
                            case MotionEvent.ACTION_POINTER_UP:
                                if (e.getPointerId(e.getActionIndex()) == pointer) {
                                    move(e);
                                    anchor(e, e.getActionIndex() == 0 ? 1 : 0);
                                }
                                return true;
                            case MotionEvent.ACTION_UP:
                                move(e);
                                finishGesture();
                                if (!moved && !longPressed && !multiple) v.performClick();
                                return true;
                            case MotionEvent.ACTION_CANCEL:
                                finishGesture();
                                return true;
                            default:
                                return false;
                        }
                    }
                });
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (attached) {
            expandedWidth =
                    Math.min(
                            Ui.dp(this, 330),
                            wm.getCurrentWindowMetrics().getBounds().width() - Ui.dp(this, 24));
            int width = collapsed ? Ui.dp(this, 60) : expandedWidth;
            boolean resized = params.width != width;
            params.width = width;
            renderedSignature = "";
            render();
            boolean blurChanged = applyBlur(crossWindowBlurEnabled);
            place(params.x, params.y, resized || blurChanged);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && "STOP".equals(intent.getAction())) closeOverlay();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        closing = true;
        updateObservation();
        if (displays != null) displays.unregisterDisplayListener(displayListener);
        if (windowMotion != null) windowMotion.cancel();
        if (root != null) {
            root.removeCallbacks(appearanceUpdate);
            root.removeCallbacks(observer);
            root.animate().cancel();
        }
        getSharedPreferences(Ui.PREFS, 0)
                .unregisterOnSharedPreferenceChangeListener(preferenceListener);
        if (wm != null) wm.removeCrossWindowBlurEnabledListener(blurListener);
        if (attached) {
            try {
                wm.removeView(root);
            } catch (IllegalArgumentException ignored) {
                /* Already removed by the system. */
            }
            attached = false;
        }
        root = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
