package io.github.tinelese.nfccardcontrol;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

import java.util.*;

public final class MainActivity extends Activity {
    private ProbeController controller;
    private SharedPreferences appearancePreferences;
    private java.util.function.LongSupplier cardAppearanceRevision;
    private LearningBrowserUi learningBrowser;
    private AboutUi about;
    private LicensesUi licenses;
    private CardAppearanceUi appearance;
    private boolean started;
    private FrameLayout host, dock;
    private LaunchMotion launchMotion;
    private FeedbackBar feedback;
    private android.animation.ValueAnimator dockMotion;
    private boolean reversing;
    private boolean learningExpanded;
    private int renderedRecentLearningCount;
    private String renderedLearningBodyKey;
    private View selector;
    private LinearLayout tabs;
    private LinearLayout dockBack;
    private View dockDivider;
    private ScrollView scroll;
    private String page = "cards", shownAid = "";
    private final ArrayDeque<String> back = new ArrayDeque<>();
    private final Map<String, Integer> offsets = new HashMap<>();
    private boolean startAfterPermission, overlayPermissionLaunched, rendering;
    private boolean resumed, overlayCheckPending, overlayRecheckNeeded, overlayCheckFromSettings;
    private long overlayCheckEpoch;
    private Boolean renderedMaterial;
    private AlertDialog activeDialog;
    private boolean transitioning, renderAfterTransition;
    private long transitionEpoch;
    private String renderedPageKey = "";
    private record FrozenReport(String text, long clearRevision) {}
    private String rawReport;
    private View rawRefreshButton, rawClearButton;
    private long rawClearRevision;
    private long rawReportRevision;
    private final Runnable appearanceFeedback = () -> feedback.bind(controller.tasks);
    private final Runnable observer =
            () -> {
                if (hasWindowFocus()) controller.requestScope(false);
                learningBrowser.observeSnapshot(UiState.child(controller.snapshot, "smart"), page);
                render();
            };
    private int selectedTab;
    private int dockHeight;
    private int lastPhotoRequest = CardAppearanceUi.FIRST_PHOTO_REQUEST - 1;

    int nextPhotoRequest() {
        if (lastPhotoRequest >= CardAppearanceUi.LAST_PHOTO_REQUEST)
            lastPhotoRequest = CardAppearanceUi.FIRST_PHOTO_REQUEST - 1;
        return ++lastPhotoRequest;
    }

    @Override
    public void onCreate(Bundle saved) {
        Ui.prepare(this);
        super.onCreate(saved);
        LaunchMotion.prepareWindow(this);
        appearancePreferences = getSharedPreferences(Ui.PREFS, MODE_PRIVATE);
        controller = ((ProbeApp) getApplication()).controller();
        controller.restoreDiagnosticExport(this, saved);
        learningBrowser = new LearningBrowserUi(this, controller, this::detail, this::render, this::goBack);
        learningBrowser.restore(saved);
        about = new AboutUi(this, this::render);
        about.restore(saved);
        licenses = new LicensesUi(this, this::render);
        licenses.restore(saved);
        if (saved != null) {
            int last = saved.getInt("lastPhotoRequest", -1);
            if (CardAppearanceUi.isPhotoRequest(last)) lastPhotoRequest = last;
            page = saved.getString("page", "cards");
            learningExpanded =
                    saved.getBoolean("learningExpanded") || page.equals("learning_detail");
            if (page.equals("learning_detail")) page = "learning";
            if (!supportedRoute(page)) page = "settings";
            startAfterPermission = saved.getBoolean("startAfterPermission");
            overlayPermissionLaunched = saved.getBoolean("overlayPermissionLaunched");
            overlayRecheckNeeded = saved.getBoolean("overlayCheckRequested");
            overlayCheckFromSettings = saved.getBoolean("overlayCheckFromSettings");
            ArrayList<String> previous = saved.getStringArrayList("back");
            if (previous != null)
                for (String route : previous) {
                    if ("learning_detail".equals(route)) route = "learning";
                    if (supportedRoute(route)) back.addLast(route);
                }
            if (primary(page)) back.clear();
            Bundle savedOffsets = UiState.child(saved, "scrollOffsets");
            for (String route : savedOffsets.keySet())
                if (supportedRoute(route)) offsets.put(route, savedOffsets.getInt(route));
        } else if ("diagnostics".equals(getIntent().getStringExtra("page"))) page = "diagnostics";
        if (!overlayRecheckNeeded && !overlayPermissionLaunched) controller.refreshOverlayPermission();
        if (page.equals("raw") && getLastNonConfigurationInstance() instanceof FrozenReport frozen
                && frozen.clearRevision() == controller.diagnosticClearRevision) {
            rawReport = frozen.text();
            rawClearRevision = frozen.clearRevision();
        }
        if (CardAppearanceUi.handles(page)) {
            Object retained = getLastNonConfigurationInstance();
            try {
                var session = retained instanceof CardAppearanceUi.Session current ? current
                        : new CardAppearanceUi.Session(getApplicationContext(), saved.getBundle("appearance"));
                appearance = new CardAppearanceUi(this, session);
                if (session.picking()) lastPhotoRequest = session.pickerRequest;
                page = session.image == null ? CardAppearanceUi.PAGE : CardAppearanceUi.CROP;
                back.clear(); back.addLast("cards");
                if (session.image != null) back.addLast(CardAppearanceUi.PAGE);
            } catch (IllegalArgumentException invalid) { page = "cards"; back.clear(); }
        }
        buildShell(saved == null);
        render();
        if (appearance != null && appearance.session.image == null
                && (!appearance.session.token.isEmpty() || !appearance.session.uri.isEmpty())) appearance.session.load();
        getOnBackInvokedDispatcher()
                .registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack);
    }

    private void buildShell(boolean firstLaunch) {
        FrameLayout backdrop = new FrameLayout(this);
        backdrop.setBackground(new Ui.Satin(this, false));
        FrameLayout root = new FrameLayout(this);
        backdrop.addView(root, new FrameLayout.LayoutParams(-1, -1));
        host = new FrameLayout(this);
        host.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if ((r - l != or - ol || b - t != ob - ot) && page.equals("learning"))
                        v.post(this::render);
                });
        root.addView(host, new FrameLayout.LayoutParams(-1, -1));
        dock = new FrameLayout(this);
        dock.setTag("main-dock");
        dock.setBackground(Ui.surface(this, 36));
        HyperMaterial.bind(dock, 36);
        dock.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        if (Ui.material(appearancePreferences)) dock.setElevation(Ui.dp(this, 3));
        selector = new View(this);
        selector.setBackground(Ui.background(Ui.palette(this).tint(), this));
        dock.addView(selector, new FrameLayout.LayoutParams(1, -1));
        tabs = Ui.row(this);
        dock.addView(tabs, new FrameLayout.LayoutParams(-1, -1));
        dockBack = Ui.column(this);
        dockBack.setTag("main-dock-back");
        dockBack.setGravity(Gravity.CENTER);
        dockBack.setVisibility(View.GONE);
        dockBack.addView(Ui.icon(this, "back", 22, Ui.palette(this).accent()));
        Ui.gap(dockBack, 4);
        TextView backLabel = Ui.text(this, "返回", 11);
        backLabel.setGravity(Gravity.CENTER);
        dockBack.addView(backLabel);
        dockBack.setContentDescription("返回上一级");
        dockBack.setFocusable(true);
        Ui.click(dockBack, this::goBack);
        Ui.press(dockBack);
        dock.addView(dockBack, new FrameLayout.LayoutParams(Ui.dp(this, 52), -1, Gravity.LEFT));
        dockDivider = new View(this);
        dockDivider.setBackgroundColor(Ui.palette(this).line());
        dockDivider.setVisibility(View.GONE);
        FrameLayout.LayoutParams divider =
                new FrameLayout.LayoutParams(
                        Ui.dp(this, 1), Ui.dp(this, 28), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        divider.leftMargin = Ui.dp(this, 55);
        dock.addView(dockDivider, divider);
        String[] labels = {"卡片", "学习", "设置"},
                glyphs = {"card", "learning", "settings"},
                routes = {"cards", "learning", "settings"};
        for (int i = 0; i < 3; i++) {
            final String route = routes[i];
            LinearLayout tab = Ui.column(this);
            tab.setTag("main-tab:" + route);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
            tab.setContentDescription(labels[i]);
            tab.setFocusable(true);
            Ui.click(
                    tab,
                    () -> {
                        if (!page.equals(route)) navigate(route, true);
                    });
            Ui.press(tab);
            tab.addView(Ui.icon(this, glyphs[i], 22, Ui.palette(this).muted()));
            Ui.gap(tab, 4);
            TextView navLabel = Ui.text(this, labels[i], 12);
            navLabel.setGravity(Gravity.CENTER);
            tab.addView(navLabel, new LinearLayout.LayoutParams(-1, -2));
            tabs.addView(tab, new LinearLayout.LayoutParams(0, -1, 1));
        }
        dockHeight =
                Ui.dp(this, 48 + 20 * Math.max(1, getResources().getConfiguration().fontScale));
        FrameLayout.LayoutParams d =
                new FrameLayout.LayoutParams(
                        -1, dockHeight, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        root.addView(dock, d);
        feedback = new FeedbackBar(this);
        root.addView(
                feedback,
                new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        root.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    Insets bars =
                            insets.getInsets(
                                    WindowInsets.Type.systemBars()
                                            | WindowInsets.Type.displayCutout());
                    int side = Math.max(Ui.dp(this, 16), (v.getWidth() - Ui.dp(this, 600)) / 2);
                    FrameLayout.LayoutParams h = (FrameLayout.LayoutParams) host.getLayoutParams();
                    h.setMargins(
                            side + bars.left,
                            bars.top + Ui.dp(this, Ui.topSpace(this)),
                            side + bars.right,
                            bars.bottom + dockHeight + Ui.dp(this, 26));
                    host.setLayoutParams(h);
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) dock.getLayoutParams();
                    lp.setMargins(
                            side + bars.left, 0, side + bars.right, bars.bottom + Ui.dp(this, 12));
                    dock.setLayoutParams(lp);
                    FrameLayout.LayoutParams fp =
                            (FrameLayout.LayoutParams) feedback.getLayoutParams();
                    fp.setMargins(
                            side + bars.left + Ui.dp(this, 8),
                            0,
                            side + bars.right + Ui.dp(this, 8),
                            bars.bottom + dockHeight + Ui.dp(this, 22));
                    feedback.setLayoutParams(fp);
                    return insets;
                });
        root.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (r - l != or - ol) v.requestApplyInsets();
                });
        dock.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if ((r - l != or - ol || b - t != ob - ot)
                            && (dockMotion == null || !dockMotion.isRunning())) moveSelector(false);
                });
        launchMotion = new LaunchMotion(root, firstLaunch);
        setContentView(backdrop);
        root.requestApplyInsets();
    }

    private int tabForPage() {
        return page.startsWith("learning") ? 1 : page.equals("cards") || CardAppearanceUi.handles(page) ? 0 : 2;
    }

    private boolean primary(String route) {
        return route.equals("cards") || route.equals("learning") || route.equals("settings");
    }

    private boolean supportedRoute(String route) {
        return route != null
                && (primary(route)
                        || CardAppearanceUi.handles(route)
                        || route.equals("diagnostics")
                        || route.equals("timeline")
                        || route.equals("raw")
                        || route.equals("about")
                        || route.equals("licenses")
                        || LearningBrowserUi.handles(route));
    }

    private void moveSelector(boolean animate) {
        int index = tabForPage();
        selectedTab = index;
        boolean nested = !primary(page);
        int usable = dock.getWidth() - dock.getPaddingLeft() - dock.getPaddingRight();
        if (usable <= 0) return;
        if (dockMotion != null) dockMotion.cancel();
        int targetLeading = nested ? Ui.dp(this, 60) : 0;
        int oldLeading = ((FrameLayout.LayoutParams) tabs.getLayoutParams()).leftMargin;
        float oldLeft = selector.getTranslationX();
        int oldWidth = selector.getLayoutParams().width;
        float oldBack = dockBack.getVisibility() == View.VISIBLE ? dockBack.getAlpha() : 0;
        int width = (usable - targetLeading) / 3;
        dockBack.setEnabled(nested && (appearance == null || !appearance.session.saving()));
        dockBack.setClickable(nested);
        if (nested || oldLeading > 0) {
            dockBack.setVisibility(View.VISIBLE);
            dockDivider.setVisibility(View.VISIBLE);
        }
        java.util.function.Consumer<Float> frame =
                f -> {
                    int leading = Math.round(oldLeading + (targetLeading - oldLeading) * f);
                    FrameLayout.LayoutParams tabsLp =
                            (FrameLayout.LayoutParams) tabs.getLayoutParams();
                    tabsLp.leftMargin = leading;
                    tabs.setLayoutParams(tabsLp);
                    FrameLayout.LayoutParams selectorLp =
                            (FrameLayout.LayoutParams) selector.getLayoutParams();
                    selectorLp.width = Math.round(oldWidth + (width - oldWidth) * f);
                    selectorLp.height = -1;
                    selector.setLayoutParams(selectorLp);
                    selector.setTranslationX(
                            oldLeft + (targetLeading + width * index - oldLeft) * f);
                    float alpha = oldBack + ((nested ? 1 : 0) - oldBack) * f;
                    dockBack.setAlpha(alpha);
                    dockDivider.setAlpha(alpha);
                    dockBack.setTranslationX(-Ui.dp(this, 8) * (1 - alpha));
                    // The back control only occupies space already released by the moving tabs.
                    // A transparent, full-width back view otherwise steals the first tab's taps.
                    int backWidth = Math.max(0, Math.min(Ui.dp(this, 52), leading - Ui.dp(this, 8)));
                    FrameLayout.LayoutParams backLp = (FrameLayout.LayoutParams) dockBack.getLayoutParams();
                    backLp.width = backWidth;
                    dockBack.setLayoutParams(backLp);
                    dockBack.setClickable(nested && alpha > 0 && backWidth >= Ui.dp(this, 48));
                    dockDivider.setTranslationX(leading - Ui.dp(this, 60));
                };
        if (animate && Ui.animations() && oldWidth > 1) {
            frame.accept(0f);
            dockMotion = android.animation.ValueAnimator.ofFloat(0, 1);
            dockMotion.setDuration(240);
            dockMotion.setInterpolator(Ui.EASE);
            dockMotion.addUpdateListener(v -> frame.accept((float) v.getAnimatedValue()));
            dockMotion.addListener(
                    new android.animation.AnimatorListenerAdapter() {
                        boolean cancelled;

                        @Override
                        public void onAnimationCancel(android.animation.Animator a) {
                            cancelled = true;
                        }

                        @Override
                        public void onAnimationEnd(android.animation.Animator a) {
                            if (!cancelled && !nested) {
                                dockBack.setVisibility(View.GONE);
                                dockDivider.setVisibility(View.GONE);
                            }
                        }
                    });
            dockMotion.start();
        } else {
            frame.accept(1f);
            dockBack.setVisibility(nested ? View.VISIBLE : View.GONE);
            dockDivider.setVisibility(nested ? View.VISIBLE : View.GONE);
        }
        String[] glyph = {"card", "learning", "settings"};
        for (int i = 0; i < 3; i++) {
            LinearLayout tab = (LinearLayout) tabs.getChildAt(i);
            tab.setSelected(i == index);
            int color = i == index ? Ui.palette(this).accent() : Ui.palette(this).muted();
            ((ImageView) tab.getChildAt(0)).setImageDrawable(new Ui.Glyph(glyph[i], color));
            ((TextView) tab.getChildAt(2)).setTextColor(color);
        }
    }

    void navigate(String route, boolean animate) {
        if (appearance != null && appearance.session.saving() && !route.equals(page)) return;
        if (CardAppearanceUi.handles(route) && appearance == null) return;
        if (launchMotion != null) launchMotion.finish();
        if ("learning_detail".equals(route)) {
            route = "learning";
            learningExpanded = true;
        }
        if (!supportedRoute(route)) route = "settings";
        boolean same = route.equals(page);
        if (!same && (route.equals("raw") || page.equals("raw"))) {
            rawRefreshButton = null;
            rawClearButton = null;
            rawReport = null;
            rawReportRevision++;
        }
        if (same) animate = false;
        long epoch = ++transitionEpoch;
        transitioning = false;
        renderAfterTransition = false;
        if (scroll != null) {
            offsets.put(page, scroll.getScrollY());
            scroll.animate().cancel();
            scroll.setAlpha(1);
            scroll.setTranslationX(0);
            scroll.setScaleX(1);
            scroll.setScaleY(1);
        }
        // Cancel and remove any outgoing layer from a rapidly interrupted navigation.
        for (int i = host.getChildCount() - 1; i >= 0; i--)
            if (host.getChildAt(i) != scroll) {
                host.getChildAt(i).animate().cancel();
                host.removeViewAt(i);
            }
        int old = selectedTab;
        boolean wasPrimary = primary(page);
        ScrollView previous = scroll;
        page = route;
        if (started && page.equals("diagnostics")) HyperMaterial.prepareDiagnostic();
        if (CardAppearanceUi.handles(route)) {
            if (started) controller.observeFeedback(appearanceFeedback, true);
            controller.unsubscribe(observer);
        } else if (appearance != null) {
            appearance.detach(true);
            appearance = null;
            updateAppearanceControls();
            if (started) controller.subscribe(observer);
            controller.observeFeedback(appearanceFeedback, false);
        }
        if (primary(route)) back.clear();
        render();
        learningBrowser.activate(route);
        moveSelector(animate);
        if (!animate || !Ui.animations() || previous == null || previous == scroll) return;
        int direction =
                reversing ? -1 : wasPrimary && primary(route) ? (selectedTab < old ? -1 : 1) : 1;
        ScrollView incoming = scroll;
        transitioning = true;
        host.addView(previous, 0, new FrameLayout.LayoutParams(-1, -1));
        previous.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        incoming.setAlpha(0);
        incoming.setTranslationX(Ui.dp(this, primary(route) && wasPrimary ? 18 : 24) * direction);
        incoming.setScaleX(.992f);
        incoming.setScaleY(.992f);
        previous.animate()
                .alpha(0)
                .translationX(-Ui.dp(this, 12) * direction)
                .setDuration(190)
                .setInterpolator(Ui.EASE)
                .start();
        incoming.animate()
                .alpha(1)
                .translationX(0)
                .scaleX(1)
                .scaleY(1)
                .setDuration(240)
                .setInterpolator(Ui.EASE)
                .withEndAction(
                        () -> {
                            if (epoch != transitionEpoch) return;
                            host.removeView(previous);
                            transitioning = false;
                            if (renderAfterTransition) {
                                renderAfterTransition = false;
                                render();
                            }
                        })
                .start();
    }

    private void detail(String route) {
        if (primary(route)) {
            navigate(route, true);
            return;
        }
        if (!route.equals(page)) {
            back.addLast(page);
            navigate(route, true);
        }
    }

    private void goBack() {
        if (appearance != null) {
            if (appearance.session.saving()) return;
            if (CardAppearanceUi.CROP.equals(page) && appearance.session.image != null) {
                appearance.session.cancel();
                appearance.session.message = "";
            } else if (appearance.session.working()) {
                appearance.session.cancel();
                appearance.refresh();
                return;
            }
        }
        reversing = true;
        if (!back.isEmpty()) navigate(back.removeLast(), true);
        else if (!primary(page))
            navigate(
                    page.equals("raw") || page.equals("timeline")
                            ? "diagnostics"
                            : page.equals("licenses") ? "about" : tabForPage() == 1 ? "learning" : "settings",
                    true);
        else if (!page.equals("cards")) navigate("cards", true);
        else finish();
        reversing = false;
    }

    private final Runnable prepareDiagnostic = () -> {
        if (started && page.equals("diagnostics")) HyperMaterial.prepareDiagnostic();
    };

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        feedback.setPaused(false);
        if (page.equals("diagnostics")) host.post(prepareDiagnostic);
        if (appearance == null) controller.subscribe(observer);
        else controller.observeFeedback(appearanceFeedback, true);
        learningBrowser.observeSnapshot(UiState.child(controller.snapshot, "smart"), page);
        learningBrowser.resume(page);
        render();
    }

    @Override
    protected void onStop() {
        started = false;
        feedback.setPaused(true);
        host.removeCallbacks(prepareDiagnostic);
        if (launchMotion != null) launchMotion.finish();
        controller.unsubscribe(observer);
        controller.observeFeedback(appearanceFeedback, false);
        learningBrowser.suspend();
        ++transitionEpoch;
        transitioning = false;
        renderAfterTransition = false;
        if (scroll != null) {
            scroll.animate().cancel();
            scroll.setAlpha(1);
            scroll.setTranslationX(0);
            scroll.setScaleX(1);
            scroll.setScaleY(1);
        }
        if (host != null)
            for (int i = host.getChildCount() - 1; i >= 0; i--)
                if (host.getChildAt(i) != scroll) {
                    host.getChildAt(i).animate().cancel();
                    host.removeViewAt(i);
                }
        if (selector != null) moveSelector(false);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        controller.setDiagnosticExportForeground(this, true);
        if (startAfterPermission && overlayPermissionLaunched) {
            startAfterPermission = false;
            overlayPermissionLaunched = false;
            overlayCheckFromSettings = true;
            overlayRecheckNeeded = true;
        }
        if (overlayRecheckNeeded) {
            if (!overlayCheckPending) checkOverlay(overlayCheckFromSettings);
        } else if (appearance == null) controller.refreshOverlayPermission();
        if (appearance == null) controller.requestScope(false);
        render();
    }

    @Override
    protected void onPause() {
        resumed = false;
        controller.setDiagnosticExportForeground(this, false);
        if (overlayCheckPending) overlayRecheckNeeded = true;
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle b) {
        b.putInt("lastPhotoRequest", lastPhotoRequest);
        if (appearance != null) {
            Bundle state = new Bundle();
            appearance.save(state); b.putBundle("appearance", state);
        }
        if (scroll != null) offsets.put(page, scroll.getScrollY());
        b.putString("page", page);
        b.putBoolean("learningExpanded", learningExpanded);
        b.putStringArrayList("back", new ArrayList<>(back));
        b.putBoolean("startAfterPermission", startAfterPermission);
        b.putBoolean("overlayPermissionLaunched", overlayPermissionLaunched);
        b.putBoolean("overlayCheckRequested", overlayCheckPending || overlayRecheckNeeded);
        b.putBoolean("overlayCheckFromSettings", overlayCheckFromSettings);
        Bundle savedOffsets = new Bundle();
        for (Map.Entry<String, Integer> entry : offsets.entrySet())
            savedOffsets.putInt(entry.getKey(), entry.getValue());
        b.putBundle("scrollOffsets", savedOffsets);
        learningBrowser.save(b);
        about.save(b);
        licenses.save(b);
        controller.saveDiagnosticExport(this, b);
        super.onSaveInstanceState(b);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (CardAppearanceUi.isPhotoRequest(requestCode)) {
            if (appearance != null) appearance.pickerResult(requestCode, resultCode, data);
            return;
        }
        if (!controller.completeDiagnosticExport(this, requestCode, resultCode, data))
            super.onActivityResult(requestCode, resultCode, data);
    }

    private void header(LinearLayout root, String title, String subtitle, boolean nested) {
        LinearLayout row = Ui.row(this);
        TextView name = Ui.title(this, title, Ui.wideAndShort(this) ? 26 : 36);
        name.setPadding(Ui.dp(this, 10), 0, 0, 0);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        if (page.equals("cards")) {
            TextView connection = Ui.text(this, controller.connected ? "● 已连接" : "○ 未连接", 13);
            connection.setTextColor(Ui.palette(this).accent());
            connection.setPadding(0, 0, Ui.dp(this, 10), 0);
            if (!Ui.stack(this)) row.addView(connection);
            else {
                root.addView(row);
                connection.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), 0, 0);
                root.addView(connection);
                row = null;
            }
        }
        if (row != null) root.addView(row);
        if (!subtitle.isEmpty()) {
            Ui.gap(root, 8);
            TextView caption = Ui.muted(this, subtitle, 16);
            caption.setPadding(Ui.dp(this, 10), 0, 0, 0);
            root.addView(caption);
        }
        Ui.gap(root, 12);
    }

    private static final String[] DIAGNOSTIC_TARGETS =
            {"system", "com.android.nfc", "com.miui.tsmclient", "com.miui.tsmclient:daemon"};
    private static final String[] TIMELINE_CLOCKS = {"startedElapsed", "executeAt", "nativeActivationAt",
            "serviceReturnedAt", "hciAt", "nativeDeactivationAt", "chipReadAt"};

    private String connectionAge() {
        return UiState.age(controller.snapshotAt < 0 ? -1 : SystemClock.elapsedRealtime() - controller.snapshotAt);
    }

    private String renderKey(boolean material) {
        return renderKey(material, true);
    }

    private String renderKey(boolean material, boolean includeSignalCounts) {
        String theme = Ui.theme(appearancePreferences);
        StringBuilder key = new StringBuilder(page).append(':').append(host.getWidth()).append(':')
                .append(host.getHeight()).append(':').append(theme).append(':').append(material).append(':');
        if (!page.equals("cards"))
            key.append(Ui.dark(this, theme)).append(':');
        switch (page) {
            case "about" -> { return key.append(about.revision()).toString(); }
            case "licenses" -> { return key.append(licenses.revision()).toString(); }
            case "raw" -> { return key.append(rawReportRevision).append(':').append(controller.diagnosticClearRevision).toString(); }
            case "settings" -> {
                boolean known = controller.snapshot.getBoolean("simpleSwipeKnown");
                return key.append(powerEntryEnabled()).append(':').append(simpleSwipeEnabled())
                        .append(':').append(known).append(':').append(known && !controller.busy)
                        .append(':').append(Boolean.TRUE.equals(controller.overlayAllowed)).toString();
            }
            case "diagnostics", "timeline" -> { return maintenanceKey(key); }
        }
        if (cardAppearanceRevision == null) cardAppearanceRevision = CardAppearanceStore.revisionReader(this);
        key.append(":appearance:").append(cardAppearanceRevision.getAsLong()).append(':');
        if (LearningBrowserUi.handles(page)) {
            appendLearningDate(key);
            return key.append(':').append(learningBrowser.revision()).toString();
        }
        Bundle smart = UiState.child(controller.snapshot, "smart");
        if (page.equals("learning")) return learningKey(key, smart, includeSignalCounts);
        key.append(controller.connected).append(':').append(controller.busy).append(':');
        List<Bundle> cards = controller.cards();
        UiState.current(controller.snapshot, smart, cards).appendKey(key);
        key.append(UiState.smartLabel(smart));
        UiState.appendCardListKey(key, cards);
        return key.toString();
    }

    private int recentLearningLimit() {
        int height = getResources().getConfiguration().screenHeightDp;
        return height < 820 ? 1 : height < 900 ? 2 : 3;
    }

    private static void appendLearningDate(StringBuilder key) {
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        key.append(':').append(java.time.LocalDate.now(zone).toEpochDay()).append(':');
        UiState.appendText(zone.getId(), key);
    }

    private static final String[] LEARNING_COUNTS = {"browserRadioCount", "browserProtocolCount", "browserPendingCount"};
    private static final String[] SIGNAL_COUNTS = {"wifiSignals", "bluetoothSignals", "cellCount"};

    private String learningKey(StringBuilder key, Bundle smart, boolean includeSignalCounts) {
        UiState.appendText(controller.snapshot.getString("generation", ""), key);
        key.append(controller.learningStoreEpoch()).append(':').append(smart.getLong("learningGeneration", Long.MIN_VALUE)).append(':')
                .append(learningExpanded).append(':').append(smart.isEmpty());
        for (String field : LEARNING_COUNTS) key.append(':').append(UiState.count(smart, field));
        if (includeSignalCounts)
            for (String field : SIGNAL_COUNTS) key.append(':').append(UiState.count(smart, field));
        key.append(':').append(smart.getBoolean("locationEnabled")).append(smart.getBoolean("wifiEnabled", true))
                .append(smart.getBoolean("bluetoothEnabled", true)).append(readerConnected(smart));
        if (learningExpanded) {
            UiState.appendText(UiState.age(smart.getLong("age", -1)), key);
            UiState.appendText(UiState.age(smart.getLong("cellAge", -1)), key);
            if (smart.getBoolean("locationEnabled")) key.append(':').append(UiState.count(smart, "fences"));
            key.append(':').append(UiState.count(smart, "readerProfiles")).append(':')
                    .append(smart.containsKey("collectorConnected") && !smart.getBoolean("collectorConnected"));
            UiState.appendText(smart.getString("learning", "等待日常观察"), key);
        }
        List<Bundle> rows = UiState.rows(smart, "learningRows");
        int count = Math.min(rows.size(), learningExpanded ? 32 : recentLearningLimit());
        key.append(':').append(count).append(':');
        boolean dated = false;
        for (int i = 0; i < count; i++) {
            Bundle row = rows.get(rows.size() - 1 - i);
            String aid = row.getString("aid", "");
            UiState.appendText(aid, key);
            UiState.appendText(row.getString("id", aid), key);
            UiState.appendText(row.getString("name", "卡片"), key);
            UiState.appendText(row.getString("status", "pending"), key);
            UiState.appendText(row.getString("summary", "等待独立观察"), key);
            key.append(row.containsKey("summary"));
            if (learningExpanded) UiState.appendText(row.getString("detail", "等待独立观察"), key);
            long wall = row.getLong("wall");
            key.append(':').append(wall).append(':');
            dated |= wall > 0;
        }
        if (dated) appendLearningDate(key);
        return key.toString();
    }

    private static boolean readerConnected(Bundle smart) {
        String version = smart.getString("readerVersion", "");
        return !version.isBlank() && !version.equals("未连接") && !version.equals("未知");
    }

    private String maintenanceKey(StringBuilder key) {
        Bundle control = controller.diagnosticControl(), last = UiState.child(control, "last");
        boolean overview = page.equals("diagnostics");
        if (overview) {
            key.append(controller.connected);
            UiState.appendText(connectionAge(), key);
            Bundle targets = UiState.child(controller.snapshot, "injectionUi");
            for (String target : DIAGNOSTIC_TARGETS) UiState.appendText(targets.getString(target, "状态未知"), key);
        }
        key.append(last.isEmpty());
        if (last.isEmpty()) return key.toString();
        UiState.appendText(controller.name(last.getString("aid", "")), key);
        UiState.appendText(UiState.stage(last.getString("stage", "")), key);
        if (overview) return key.toString();
        for (String clock : TIMELINE_CLOCKS) {
            key.append(':');
            if (last.containsKey(clock)) key.append(last.getLong(clock));
        }
        key.append(':').append(last.getBoolean("chipReadSkipped"));
        UiState.appendText(last.getString("decisionSource", "未提供选择依据"), key);
        List<Bundle> history = UiState.rows(control, "history");
        for (int i = history.size() - 1; i >= Math.max(0, history.size() - 8); i--) {
            Bundle row = history.get(i);
            UiState.appendText(controller.name(row.getString("aid", "")), key);
            UiState.appendText(UiState.stage(row.getString("stage", "")), key);
            UiState.appendText(row.getString("source", ""), key);
        }
        return key.toString();
    }

    private void render() {
        boolean material = Ui.material(appearancePreferences);
        if (renderedMaterial == null || renderedMaterial != material) {
            renderedMaterial = material;
            if (dock != null) {
                HyperMaterial.surface(dock, Ui.surface(this, 36));
                dock.setElevation(material ? Ui.dp(this, 3) : 0);
            }
            if (feedback != null) HyperMaterial.surface(feedback, Ui.surface(this, 20));
        }
        if (feedback != null) feedback.bind(controller.tasks);
        if (host == null || rendering) return;
        if (CardAppearanceUi.handles(page) && appearance != null) {
            if (scroll == null || !page.equals(scroll.getTag())) {
                ScrollView next = Ui.scroll(this);
                next.setTag(page);
                next.setClipToPadding(false);
                host.removeAllViews();
                host.addView(next, new FrameLayout.LayoutParams(-1, -1));
                scroll = next; renderedPageKey = "";
                appearance.attach(next);
            }
            return;
        }
        if (rawRefreshButton != null && rawRefreshButton.isEnabled() == controller.busy) {
            rawRefreshButton.setEnabled(!controller.busy);
            rawClearButton.setEnabled(!controller.busy);
        }
        if (transitioning) {
            renderAfterTransition = true;
            return;
        }
        String key = renderKey(material);
        if (key.equals(renderedPageKey)) return;
        String bodyKey = page.equals("learning") ? renderKey(material, false) : null;
        if (bodyKey != null && bodyKey.equals(renderedLearningBodyKey) && refreshLearningSignals()) {
            renderedPageKey = key;
            return;
        }
        renderedLearningBodyKey = bodyKey;
        renderedPageKey = key;
        rendering = true;
        int old = scroll == null ? offsets.getOrDefault(page, 0) : scroll.getScrollY();
        if (scroll != null && page.equals(scroll.getTag())) offsets.put(page, old);
        LinearLayout root = Ui.column(this);
        root.setPadding(0, 0, 0, Ui.dp(this, 12));
        switch (page) {
            case "learning" -> learning(root, learningExpanded);
            case "settings" -> settings(root);
            case "diagnostics" -> diagnostics(root);
            case "timeline" -> timeline(root);
            case "raw" -> raw(root);
            case "about" -> {
                header(root, "关于", "", true);
                about.render(root, () -> detail("licenses"), controller::notice);
            }
            case "licenses" -> {
                header(root, "开源许可声明", "组件与许可证", true);
                licenses.render(root);
            }
            default -> {
                if (LearningBrowserUi.handles(page)) {
                    header(root, learningBrowser.title(page), "", true);
                    learningBrowser.render(root, page);
                } else cards(root);
            }
        }
        if (scroll != null && page.equals(scroll.getTag())) {
            Ui.reconcile(scroll, root);
        } else {
            ScrollView next = Ui.scroll(this);
            next.setTag(page);
            next.setClipToPadding(false);
            next.addView(root);
            host.removeAllViews();
            host.addView(next, new FrameLayout.LayoutParams(-1, -1));
            scroll = next;
            int y = offsets.getOrDefault(page, 0);
            next.post(() -> next.scrollTo(0, y));
        }
        if (page.equals("raw")) {
            rawRefreshButton = scroll.findViewWithTag("diagnostic-refresh");
            rawClearButton = scroll.findViewWithTag("diagnostic-clear");
        }
        rendering = false;
    }

    private void cards(LinearLayout root) {
        Bundle s = UiState.child(controller.snapshot, "smart");
        header(root, "NFC 卡片控制", "", false);
        if (Ui.wideAndShort(this)) {
            UiState.Current current = UiState.current(controller.snapshot);
            LinearLayout columns = Ui.row(this);
            columns.setGravity(Gravity.TOP);
            LinearLayout left = Ui.column(this), right = Ui.column(this);
            left.addView(Ui.hero(this, current, controller.busy ? "正在处理，请稍候" : "", true,
                    () -> editAppearance(current)));
            Ui.gap(left, 10);
            left.addView(Ui.muted(this, UiState.smartLabel(s), 14));
            LinearLayout list = Ui.listPanel(this);
            Ui.cards(this, list, controller, current.aid(), false);
            right.addView(list);
            Ui.gap(right, 10);
            right.addView(Ui.action(this, "nfc", "打开刷卡页", "", controller::openController));
            right.addView(Ui.action(this, "overlay", "开启悬浮窗", "", this::requestOverlay));
            columns.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
            columns.addView(new View(this), new LinearLayout.LayoutParams(Ui.dp(this, 14), 1));
            columns.addView(right, new LinearLayout.LayoutParams(0, -2, 1));
            root.addView(columns);
            return;
        }
        root.addView(
                Ui.banner(
                        this,
                        "wave",
                        UiState.smartLabel(s),
                        s.getBoolean("enabled") ? "日常刷卡，自动学习" : "总开关沿用小米智能卡设置",
                        controller::openWalletHome));
        Ui.gap(root, 16);
        UiState.Current current = UiState.current(controller.snapshot);
        LinearLayout hero = Ui.hero(this, current, controller.busy ? "正在处理，请稍候" : "", false,
                () -> editAppearance(current));
        LinearLayout.LayoutParams heroLayout = new LinearLayout.LayoutParams(-1, -2);
        heroLayout.setMargins(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        root.addView(hero, heroLayout);
        shownAid = current.aid();
        Ui.section(root, "我的卡片");
        LinearLayout list = Ui.listPanel(this);
        Ui.cards(this, list, controller, current.aid(), false);
        root.addView(list);
        Ui.gap(root, 16);
        root.addView(
                Ui.actionPair(
                        this,
                        Ui.actionButton(this, "nfc", "打开刷卡页", controller::openController),
                        Ui.actionButton(this, "overlay", "开启悬浮窗", this::requestOverlay)));
    }

    private void editAppearance(UiState.Current current) {
        if (!page.equals("cards") || current.aid().isBlank() || appearance != null) return;
        appearance = new CardAppearanceUi(this, CardAppearanceUi.begin(this, current.aid(), current.name(), controller.cards()));
        detail(CardAppearanceUi.PAGE);
    }

    boolean updateAppearanceRoute() {
        if (appearance.session.image != null && CardAppearanceUi.PAGE.equals(page)) {
            detail(CardAppearanceUi.CROP);
            return true;
        }
        if (appearance.session.image == null && CardAppearanceUi.CROP.equals(page)) {
            goBack();
            return true;
        }
        return false;
    }

    void updateAppearanceControls() {
        boolean enabled = appearance == null || !appearance.session.saving();
        dockBack.setEnabled(enabled && !primary(page));
        for (int i = 0; i < tabs.getChildCount(); i++) tabs.getChildAt(i).setEnabled(enabled);
    }

    @Override public Object onRetainNonConfigurationInstance() {
        if (appearance != null) return appearance.session;
        return page.equals("raw") && rawReport != null ? new FrozenReport(rawReport, rawClearRevision) : null;
    }

    private void stats(LinearLayout root, Bundle smart) {
        LinearLayout panel = Ui.panel(this), row = Ui.row(this);
        panel.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        String[] keys = {"browserRadioCount", "browserProtocolCount", "browserPendingCount"},
                labels = {"现场关联", "协议关联", "待复核"},
                groups = {"radio", "protocol", "pending"};
        for (int i = 0; i < 3; i++) {
            if (i > 0) {
                View divider = new View(this);
                divider.setBackgroundColor(Ui.palette(this).line());
                row.addView(
                        divider, new LinearLayout.LayoutParams(Ui.dp(this, .7f), Ui.dp(this, 48)));
            }
            LinearLayout col = Ui.column(this);
            col.setGravity(Gravity.CENTER);
            col.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
            col.setMinimumHeight(Ui.dp(this, 48));
            TextView label = Ui.muted(this, labels[i], 14);
            label.setGravity(Gravity.CENTER);
            col.addView(label);
            Ui.gap(col, 8);
            TextView count = Ui.title(this, UiState.count(smart, keys[i]), 32);
            count.setGravity(Gravity.CENTER);
            col.addView(count);
            String group = groups[i];
            col.setTag("learning-stat:" + group);
            col.setContentDescription(labels[i] + "，" + UiState.count(smart, keys[i]) + "，浏览记录");
            LearningBrowserUi.clickTarget(col, () -> learningBrowser.openGroup(group));
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        }
        panel.addView(row);
        root.addView(panel);
    }

    private void learning(LinearLayout root, boolean expanded) {
        Bundle smart = UiState.child(controller.snapshot, "smart");
        header(root, "自动学习", "", false);
        boolean earlyDetails =
                getResources().getConfiguration().fontScale >= 1.3f
                        || getResources().getConfiguration().screenHeightDp < 760;
        if (earlyDetails) {
            root.addView(learningToggle(true, expanded));
            Ui.gap(root, 12);
        }
        root.addView(
                Ui.banner(
                        this,
                        "fingerprint",
                        smart.isEmpty() ? "等待连接" : "正在积累经验",
                        "数据仅保存在本机",
                        null));
        Ui.gap(root, 10);
        stats(root, smart);
        Ui.section(root, "最近学习");
        LinearLayout log = Ui.listPanel(this);
        log.setTag("learning-recent");
        List<Bundle> records = UiState.learningRows(smart, recentLearningLimit());
        int visibleRecent = records.size();
        if (records.isEmpty()) {
            LinearLayout empty = Ui.column(this);
            empty.setPadding(Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12));
            empty.addView(Ui.text(this, "等待新的学习记录", 17));
            log.addView(empty);
        } else
            for (int i = 0; i < records.size(); i++) {
                if (i > 0) Ui.separator(log);
                Bundle record = records.get(i);
                log.addView(learningRow(record, false, i));
            }
        root.addView(log);
        Ui.gap(root, 18);
        LinearLayout scene = Ui.panel(this);
        scene.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        scene.addView(Ui.title(this, "现场线索", 19));
        Ui.gap(scene, 12);
        scene.addView(learningSignals(smart));
        Ui.gap(scene, 10);
        Ui.gap(scene, 8);
        Ui.separator(scene);
        if (!earlyDetails) scene.addView(learningToggle(false, expanded));
        root.addView(scene);
        if (!earlyDetails && host.getWidth() > 0 && host.getHeight() > 0) {
            int width = View.MeasureSpec.makeMeasureSpec(host.getWidth(), View.MeasureSpec.EXACTLY);
            int unbounded = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            root.measure(width, unbounded);
            while (log.getChildCount() > 1
                    && root.getMeasuredHeight() - root.getPaddingBottom() > host.getHeight()) {
                log.removeViewAt(log.getChildCount() - 1);
                log.removeViewAt(log.getChildCount() - 1);
                --visibleRecent;
                root.measure(width, unbounded);
            }
        }
        renderedRecentLearningCount = visibleRecent;
        root.addView(learningDetails(smart, expanded, visibleRecent));
    }

    private View learningToggle(boolean early, boolean expanded) {
        if (early) {
            Button button = Ui.actionButton(this, "learning", expanded ? "收起学习详情" : "查看学习详情",
                    this::toggleLearningDetails);
            button.setId(R.id.learning_details_toggle);
            return button;
        }
        LinearLayout link = Ui.row(this);
        link.setMinimumHeight(Ui.dp(this, 48));
        TextView label = Ui.title(this, expanded ? "收起学习详情" : "查看学习详情", 15);
        label.setTextColor(Ui.palette(this).accent());
        label.setAccessibilityHeading(false);
        link.addView(label);
        LinearLayout.LayoutParams arrow =
                new LinearLayout.LayoutParams(Ui.dp(this, 18), Ui.dp(this, 18));
        arrow.leftMargin = Ui.dp(this, 8);
        link.addView(
                Ui.icon(this, expanded ? "up" : "down", 18, Ui.palette(this).accent()), arrow);
        Ui.click(link, this::toggleLearningDetails);
        link.setFocusable(true);
        Ui.press(link);
        link.setId(R.id.learning_details_toggle);
        return link;
    }

    private ExpansionLayout learningDetails(Bundle smart, boolean expanded, int visibleRecent) {
        ExpansionLayout details = new ExpansionLayout(this, expanded);
        details.storeEpoch = controller.learningStoreEpoch();
        details.setTag("learning-inline");
        if (!expanded) return details;
        Ui.gap(details, 14);
        LinearLayout detailBody = Ui.panel(this);

        Ui.gap(detailBody, 8);
        detailBody.addView(Ui.muted(this, "无线数据 · " + UiState.age(smart.getLong("age", -1)), 13));
        if (smart.getBoolean("locationEnabled") && smart.containsKey("fences")) {
            Ui.gap(detailBody, 6);
            detailBody.addView(Ui.muted(this, "小米位置 · " + smart.getInt("fences") + " 处", 13));
        }
        Ui.gap(detailBody, 6);
        detailBody.addView(
                Ui.muted(
                        this,
                        "基站数据 · " + UiState.age(smart.getLong("cellAge", -1)) + " · 辅助识别区域",
                        13));
        Ui.gap(detailBody, 6);
        String profiles =
                smart.containsKey("readerProfiles") ? smart.getInt("readerProfiles") + " 份" : "待同步";
        detailBody.addView(Ui.muted(this, "读卡器协议模板 · " + profiles, 13));
        if (smart.containsKey("collectorConnected") && !smart.getBoolean("collectorConnected")) {
            Ui.gap(detailBody, 6);
            detailBody.addView(Ui.muted(this, "系统采集器未连接", 13));
        }

        Ui.gap(detailBody, 8);
        detailBody.addView(Ui.muted(this, smart.getString("learning", "等待日常观察"), 14));
        details.addView(detailBody);
        Ui.gap(details, 12);
        details.addView(
                Ui.actionPair(
                        this,
                        Ui.actionButton(
                                this,
                                "refresh",
                                "刷新环境",
                                () -> controller.smartAction("smartRefresh")),
                        Ui.actionButton(this, "learning", "补充现场学习", this::chooseLearningCard)));
        List<Bundle> history = UiState.learningRows(smart, 32);
        if (history.size() > visibleRecent) {
            Ui.section(details, "更多记录");
            LinearLayout more = Ui.listPanel(this);
            more.setTag("learning-more");
            for (int i = visibleRecent; i < history.size(); i++) {
                if (i > visibleRecent) Ui.separator(more);
                more.addView(learningRow(history.get(i), true, i));
            }
            details.addView(more);
        }
        return details;
    }

    private void toggleLearningDetails() {
        boolean material = Ui.material(appearancePreferences);
        View toggle = scroll == null ? null : scroll.findViewById(R.id.learning_details_toggle);
        ExpansionLayout details = scroll == null ? null : scroll.findViewWithTag("learning-inline");
        boolean current = !rendering && !transitioning && page.equals("learning")
                && toggle != null && details != null && renderedPageKey.equals(renderKey(material));
        learningExpanded = !learningExpanded;
        if (!current) {
            render();
            return;
        }
        rendering = true;
        try {
            if (feedback != null) feedback.bind(controller.tasks);
            Ui.update(toggle, learningToggle(toggle instanceof Button, learningExpanded));
            Ui.update(details, learningDetails(UiState.child(controller.snapshot, "smart"),
                    learningExpanded, renderedRecentLearningCount));
            renderedPageKey = renderKey(material);
            renderedLearningBodyKey = renderKey(material, false);
        } finally {
            rendering = false;
        }
    }

    private View learningRow(Bundle record, boolean expanded, int fromNewest) {
        boolean revoked = "revoked".equals(record.getString("status"));
        LinearLayout row = Ui.row(this);
        row.setTag("learning-row:" + record.getString("id", record.getString("aid", "")));
        row.setMinimumHeight(Ui.dp(this, 58));
        row.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        FrameLayout tile = new FrameLayout(this);
        android.graphics.drawable.GradientDrawable tileBg =
                Ui.background(revoked ? Ui.palette(this).line() : Ui.palette(this).tint(), this);
        tileBg.setCornerRadius(Ui.dp(this, 9));
        tile.setBackground(tileBg);
        ImageView sceneIcon = new ImageView(this);
        sceneIcon.setImageDrawable(SceneIcons.drawable(CardAppearanceStore.scene(this, record.getString("aid", "")),
                revoked ? Ui.palette(this).muted() : Ui.palette(this).accent()));
        sceneIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tile.addView(
                sceneIcon,
                new FrameLayout.LayoutParams(Ui.dp(this, 23), Ui.dp(this, 23), Gravity.CENTER));
        row.addView(tile, new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)));
        LinearLayout words = Ui.column(this);
        words.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 6), 0);
        TextView name = Ui.title(this, record.getString("name", "卡片"), 17);
        name.setAccessibilityHeading(false);
        if (revoked) name.setTextColor(Ui.palette(this).muted());
        words.addView(name);
        if (revoked || "conflict".equals(record.getString("status"))) {
            Ui.gap(words, 4);
            TextView state = Ui.chip(this, revoked ? "已撤销" : "待复核");
            state.setTextColor(Ui.palette(this).muted());
            words.addView(state, new LinearLayout.LayoutParams(-2, -2));
        }
        Ui.gap(words, 5);
        TextView summary =
                Ui.muted(this, record.getString(expanded ? "detail" : "summary", "等待独立观察"), 14);
        if (!expanded) {
            summary.setMaxLines(1);
            summary.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        words.addView(summary);
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        String time = UiState.recordTime(record);
        TextView when = Ui.muted(this, time, 13);
        if (getResources().getConfiguration().fontScale > 1.3f
                || getResources().getConfiguration().screenWidthDp < 340) {
            Ui.gap(words, 5);
            words.addView(when);
        } else {
            when.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            when.setMaxLines(2);
            row.addView(when, new LinearLayout.LayoutParams(Ui.dp(this, 82), -2));
        }
        row.setContentDescription(record.getString("name", "卡片") + "，"
                + LearningBrowserUi.statusLabel(record.getString("status", "pending")) + "，"
                + record.getString("summary", "") + "，" + time + "，查看学习记录");
        long storeEpoch = controller.learningStoreEpoch();
        String wallet = controller.snapshot.getString("generation", "");
        long generation = UiState.child(controller.snapshot, "smart").getLong("learningGeneration", Long.MIN_VALUE);
        String id = record.getString("id", "");
        LearningBrowserUi.clickTarget(row, () -> {
            Bundle smart = UiState.child(controller.snapshot, "smart");
            if (storeEpoch != controller.learningStoreEpoch() || !wallet.equals(controller.snapshot.getString("generation", ""))
                    || generation != smart.getLong("learningGeneration", Long.MIN_VALUE)) {
                controller.notice("学习数据已更新，请重新选择记录");
                return;
            }
            if (!id.isBlank()) {
                List<Bundle> latest = UiState.rows(smart, "learningRows");
                int index = latest.size() - 1 - fromNewest;
                if (index >= 0 && id.equals(latest.get(index).getString("id"))) {
                    learningBrowser.openRecord(latest.get(index));
                    return;
                }
                for (int i = latest.size() - 1; i >= 0; i--) {
                    Bundle candidate = latest.get(i);
                    if (id.equals(candidate.getString("id"))) {
                        learningBrowser.openRecord(candidate);
                        return;
                    }
                }
            }
            // A row may have scrolled out of the recent snapshot but still exist in the archive.
            learningBrowser.openRecordById(id);
        });
        return row;
    }

    private SignalGrid learningSignals(Bundle smart) {
        SignalGrid channels = new SignalGrid(this);
        channels.setId(R.id.learning_signals);
        channels.addView(signalChip("wifi", "Wi-Fi", smart, "wifiSignals"));
        channels.addView(signalChip("bluetooth", "蓝牙", smart, "bluetoothSignals"));
        channels.addView(signalChip("cell", "基站", smart, "cellCount"));
        boolean protocol = readerConnected(smart);
        channels.addView(
                signalBadge(
                        "nfc",
                        "读卡器 · " + (protocol ? "已接入" : "待接入"),
                        "NFC 协议采集" + (protocol ? "已接入" : "尚未接入")));
        if (smart.getBoolean("locationEnabled"))
            channels.addView(signalBadge("location", "定位 · 已开启", "定位已开启"));
        return channels;
    }

    private boolean refreshLearningSignals() {
        if (scroll == null || !page.equals(scroll.getTag())) return false;
        SignalGrid attached = scroll.findViewById(R.id.learning_signals);
        if (attached == null || attached.getMeasuredWidth() == 0) return false;
        SignalGrid updated = learningSignals(UiState.child(controller.snapshot, "smart"));
        updated.measure(View.MeasureSpec.makeMeasureSpec(attached.getMeasuredWidth(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        // A wrapped label can move records between the recent and expanded lists.
        if (updated.getMeasuredHeight() != attached.getMeasuredHeight()) return false;
        Ui.update(attached, updated);
        return true;
    }

    private View signalChip(String glyph, String name, Bundle smart, String key) {
        String radioKey =
                glyph.equals("wifi")
                        ? "wifiEnabled"
                        : glyph.equals("bluetooth") ? "bluetoothEnabled" : "";
        String value =
                !radioKey.isEmpty() && smart.containsKey(radioKey) && !smart.getBoolean(radioKey)
                        ? "已关闭"
                        : smart.containsKey(key) ? String.valueOf(smart.getInt(key)) : "待采集";
        return signalBadge(
                glyph,
                name + " · " + value,
                name + "，" + (value.matches("[0-9]+") ? value + " 条线索" : value));
    }

    private View signalBadge(String glyph, String text, String description) {
        LinearLayout chip = Ui.row(this);
        android.graphics.drawable.GradientDrawable bg =
                Ui.background(Ui.dark(this) ? 0xff2b4148 : 0xffe2e9ee, this);
        bg.setCornerRadius(Ui.dp(this, 12));
        chip.setBackground(bg);
        chip.setPadding(Ui.dp(this, 11), Ui.dp(this, 8), Ui.dp(this, 11), Ui.dp(this, 8));
        chip.addView(Ui.icon(this, glyph, 19, Ui.palette(this).accent()));
        TextView label = Ui.text(this, text, 14);
        label.setPadding(Ui.dp(this, 7), 0, 0, 0);
        chip.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        chip.setContentDescription(description);
        return chip;
    }

    private boolean powerEntryEnabled() {
        return controller.pendingPowerEntry != null ? controller.pendingPowerEntry
                : ControllerPreferences.flag(getSharedPreferences("controller_ui", 0), "powerEntry", true);
    }

    private boolean simpleSwipeEnabled() {
        return controller.pendingSimpleSwipe != null ? controller.pendingSimpleSwipe
                : controller.snapshot.getBoolean("simpleSwipeEnabled");
    }

    private void settings(LinearLayout root) {
        header(root, "设置", "", false);
        Ui.section(root, "外观");
        LinearLayout appearance = Ui.group(this);
        appearance.addView(
                Ui.toggle(
                        this,
                        "layers",
                        "高级材质",
                        "",
                        Ui.material(appearancePreferences),
                        true,
                        value -> {
                            appearancePreferences.edit()
                                    .putBoolean("material", value)
                                    .apply();
                            // The existing window, controls and navigation remain interactive.
                            // Material bindings and observers update on the next UI turn.
                            controller.changed();
                        }));
        Ui.separator(appearance);
        appearance.addView(
                Ui.valueRow(
                        this,
                        "brush",
                        "主题",
                        switch (Ui.theme(appearancePreferences)) {
                            case "light" -> "浅色";
                            case "dark" -> "深色";
                            default -> "跟随系统";
                        },
                        this::chooseTheme));
        root.addView(appearance);
        Ui.section(root, "快捷使用");
        LinearLayout quick = Ui.group(this);
        quick.addView(
                Ui.toggle(
                        this,
                        "power",
                        "双击电源打开刷卡页",
                        "",
                        this::powerEntryEnabled,
                        true,
                        controller::setPowerEntry));
        Ui.separator(quick);
        quick.addView(
                Ui.toggle(
                        this,
                        "nfc",
                        "简洁刷卡",
                        controller.snapshot.getBoolean("simpleSwipeKnown") ? "" : "连接后读取小米开关",
                        this::simpleSwipeEnabled,
                        controller.snapshot.getBoolean("simpleSwipeKnown") && !controller.busy,
                        controller::setSimpleSwipe));
        Ui.separator(quick);
        quick.addView(
                Ui.valueRow(
                        this,
                        "overlay",
                        "悬浮窗",
                        Boolean.TRUE.equals(controller.overlayAllowed) ? "按需开启" : "前往授权",
                        this::requestOverlay));
        root.addView(quick);
        Ui.section(root, "管理");
        LinearLayout manage = Ui.group(this);
        manage.addView(Ui.action(this, "wallet", "小米卡包", "", controller::openWalletHome));
        Ui.separator(manage);
        manage.addView(Ui.action(this, "wrench", "诊断与维护", "", () -> detail("diagnostics")));
        Ui.separator(manage);
        manage.addView(Ui.action(this, "info", "关于", "", () -> detail("about")));
        root.addView(manage);
    }

    private void diagnostics(LinearLayout root) {
        header(root, "诊断与维护", "查看连接与刷卡过程", true);
        LinearLayout state = Ui.panel(this);
        state.addView(
                Ui.action(
                        this,
                        "shield",
                        controller.connected ? "卡片服务已连接" : "等待卡片服务连接",
                        connectionAge(),
                        () -> detail("raw")));
        Bundle targets = UiState.child(controller.snapshot, "injectionUi");
        String[] labels = {"系统框架", "NFC 服务", "小米智能卡", "智能卡后台"};
        int columns = Ui.stack(this) ? 1 : 2;
        for (int row = 0; row < 4 / columns; row++) {
            Ui.separator(state);
            LinearLayout pair = Ui.row(this);
            for (int col = 0; col < columns; col++) {
                int i = row * columns + col;
                pair.addView(
                        Ui.action(
                                this,
                                i == 0 ? "layers" : i == 1 ? "nfc" : i == 3 ? "settings" : "card",
                                labels[i],
                                targets.getString(DIAGNOSTIC_TARGETS[i], "状态未知"),
                                null),
                        new LinearLayout.LayoutParams(0, -2, 1));
            }
            state.addView(pair);
        }
        Ui.gap(state, 8);
        state.addView(Ui.muted(this, "模块 " + BuildConfig.VERSION_NAME + " · API 102", 12));
        root.addView(state);
        Ui.section(root, "最近一次切卡");
        Bundle last = UiState.child(controller.diagnosticControl(), "last");
        LinearLayout record = Ui.panel(this);
        record.addView(
                Ui.action(
                        this,
                        "copy",
                        last.isEmpty() ? "尚无切卡请求" : controller.name(last.getString("aid", "")),
                        last.isEmpty()
                                ? "日常刷卡后可查看执行过程"
                                : UiState.stage(last.getString("stage", "")) + " · 读卡器结果未知",
                        () -> detail("timeline")));
        root.addView(record);
        Ui.section(root, "诊断操作");
        LinearLayout tools = Ui.panel(this);
        tools.setPadding(0, 0, 0, 0);
        tools.addView(
                maintenanceAction("info", "查看完整诊断", true, () -> detail("raw")));
        Ui.separator(tools);
        tools.addView(
                maintenanceAction(
                        "trash",
                        "清空学习数据",
                        false,
                        () ->
                                confirm(
                                        "清空本模块学习数据？",
                                        "无线指纹与使用顺序将被删除，无法恢复。小米原有卡片和位置保持不变。",
                                        "清空学习",
                                        () -> controller.smartAction("clearLearning"))));
        root.addView(tools);
    }

    private LinearLayout maintenanceAction(
            String glyph, String title, boolean opensPage, Runnable action) {
        LinearLayout row = Ui.action(this, glyph, title, "", action);
        row.setMinimumHeight(Ui.dp(this, 58));
        row.setPadding(Ui.dp(this, 18), Ui.dp(this, 12), Ui.dp(this, 18), Ui.dp(this, 12));
        row.setContentDescription(title);
        if (!opensPage) {
            row.removeViewAt(row.getChildCount() - 1);
            ((ImageView) row.getChildAt(0)).setImageDrawable(
                    new Ui.Glyph(glyph, Ui.dark(this) ? 0xffe7c47d : 0xffac751c));
        }
        return row;
    }

    private void timeline(LinearLayout root) {
        header(root, "切卡时间线", "", true);
        Bundle control = controller.diagnosticControl(),
                last = UiState.child(control, "last");
        if (last.isEmpty()) {
            root.addView(Ui.muted(this, "尚无切卡请求。正常使用后可在这里查看执行阶段。", 15));
            return;
        }
        LinearLayout summary = Ui.panel(this);
        summary.addView(Ui.title(this, controller.name(last.getString("aid", "")), 26));
        Ui.gap(summary, 10);
        summary.addView(Ui.chip(this, UiState.stage(last.getString("stage", ""))));
        Ui.gap(summary, 10);
        summary.addView(Ui.muted(this, "读卡器结果未知；激活与门控结果分别记录", 13));
        root.addView(summary);
        Ui.section(root, "本次执行");
        String[] labels = {"请求已接收", "开始执行", "原生激活事件", "服务返回", "观察到协议交换", "原生停用事件", "芯片回读"};
        LinearLayout steps = Ui.panel(this);
        List<Bundle> phases = new ArrayList<>();
        for (int i = 0; i < TIMELINE_CLOCKS.length; i++) {
            boolean observed = last.containsKey(TIMELINE_CLOCKS[i]) && last.getLong(TIMELINE_CLOCKS[i]) >= 0;
            Bundle phase = new Bundle();
            phase.putString("label", labels[i]);
            phase.putBoolean("observed", observed);
            phase.putLong("sort", observed ? last.getLong(TIMELINE_CLOCKS[i]) : Long.MAX_VALUE);
            long delta = last.getLong(TIMELINE_CLOCKS[i]) - last.getLong("startedElapsed");
            phase.putString(
                    "value",
                    observed
                            ? (last.containsKey("startedElapsed")
                                    ? (delta >= 0 ? delta + " ms" : "早于本次请求")
                                    : "已记录，起点未知")
                            : "未观察到");
            if (TIMELINE_CLOCKS[i].equals("chipReadAt") && last.getBoolean("chipReadSkipped"))
                phase.putString("value", "本次未读取");
            phases.add(phase);
        }
        phases.sort(java.util.Comparator.comparingLong(b -> b.getLong("sort")));
        for (int i = 0; i < phases.size(); i++) {
            Bundle phase = phases.get(i);
            steps.addView(
                    Ui.timelineStep(
                            this,
                            phase.getString("label"),
                            phase.getString("value"),
                            i == 0,
                            i == phases.size() - 1,
                            phase.getBoolean("observed")));
        }
        root.addView(steps);
        Ui.section(root, "选择依据");
        LinearLayout why = Ui.panel(this);
        why.addView(Ui.text(this, last.getString("decisionSource", "未提供选择依据"), 15));
        root.addView(why);
        Ui.section(root, "最近控制记录");
        List<Bundle> history = UiState.rows(control, "history");
        for (int i = history.size() - 1; i >= Math.max(0, history.size() - 8); i--) {
            Bundle entry = history.get(i);
            root.addView(
                    Ui.action(
                            this,
                            "history",
                            controller.name(entry.getString("aid", "")),
                            UiState.stage(entry.getString("stage", ""))
                                    + " · "
                                    + entry.getString("source", ""),
                            null));
        }
    }

    private void raw(LinearLayout root) {
        String displayed = currentReport();
        header(root, "完整诊断", "阅读时保持当前内容，点击刷新获取最新诊断", true);
        root.addView(Ui.actionPair(this,
                Ui.button(this, "复制诊断结果", this::copyReport),
                Ui.button(this, "导出诊断文本", () -> controller.exportDiagnostics(this, currentReport()))));
        Ui.gap(root, 8);
        View refresh = Ui.button(this, "刷新诊断文本", this::refreshReport);
        View clear = Ui.button(this, "清空诊断文本", controller::clearDiagnostics);
        refresh.setTag("diagnostic-refresh"); clear.setTag("diagnostic-clear");
        refresh.setEnabled(!controller.busy); clear.setEnabled(!controller.busy);
        root.addView(Ui.actionPair(this, refresh, clear));
        Ui.gap(root, 8);
        root.addView(Ui.text(this, "清空诊断历史，后续只显示新记录；学习数据和卡片设置会保留", 13));
        Ui.gap(root, 16);
        TextView report = Ui.text(this, displayed, 13);
        report.setTag("diagnostic-report");
        report.setTextIsSelectable(true);
        root.addView(report);
    }

    private void copyReport() {
        if (page.equals("raw")) controller.copyDiagnostics(currentReport());
        else controller.copyDiagnostics();
    }

    private String currentReport() {
        if (rawReport == null || rawClearRevision != controller.diagnosticClearRevision) {
            rawReport = controller.report();
            rawClearRevision = controller.diagnosticClearRevision;
        }
        return rawReport;
    }

    private void refreshReport() {
        rawReport = null;
        rawReportRevision++;
        render();
        controller.notice("诊断文本已刷新");
    }

    private void chooseTheme() {
        String[] labels = {"跟随系统", "浅色", "深色"}, values = {"system", "light", "dark"};
        int checked = Arrays.asList(values).indexOf(Ui.theme(appearancePreferences));
        AlertDialog d =
                new AlertDialog.Builder(this)
                        .setTitle("主题")
                        .setSingleChoiceItems(
                                labels,
                                checked,
                                (v, i) -> {
                                    getSharedPreferences(Ui.PREFS, 0)
                                            .edit()
                                            .putString("theme", values[i])
                                            .apply();
                                    v.dismiss();
                                    recreate();
                                })
                        .setNegativeButton("取消", null)
                        .create();
        activeDialog = d;
        Ui.showDialog(this, d);
    }

    private boolean currentLearningDialog(long epoch) {
        if (isFinishing() || isDestroyed()) return false;
        if (controller.learningStoreEpoch() == epoch) return true;
        controller.notice("学习档案已变化，请重新确认操作");
        return false;
    }

    private void confirm(String title, String message, String positive, Runnable action) {
        long epoch = controller.learningStoreEpoch();
        AlertDialog d =
                new AlertDialog.Builder(this)
                        .setTitle(title)
                        .setMessage(message)
                        .setNegativeButton("取消", null)
                        .setPositiveButton(positive, (v, i) -> {
                            if (v == activeDialog && currentLearningDialog(epoch)) action.run();
                        })
                        .create();
        activeDialog = d;
        Ui.showDialog(this, d);
    }

    private static boolean canLearn(Bundle card) {
        return card.getBoolean("canSwipe") && !card.getBoolean("secure") && !card.getBoolean("keepActivated");
    }

    private void confirmLearningCard(String aid, String name) {
        confirm("学习：" + name, "确认你正位于此卡可用的现场。此操作采集环境，不切卡。", "学习当前现场", () -> {
            for (Bundle card : controller.cards()) {
                if (canLearn(card) && aid.equalsIgnoreCase(card.getString("aid", ""))) {
                    controller.learnCard(aid);
                    return;
                }
            }
            controller.notice("卡片已变化，请重新选择学习目标");
        });
    }

    private void chooseLearningCard() {
        long epoch = controller.learningStoreEpoch();
        List<Bundle> candidates = controller.cards().stream().filter(MainActivity::canLearn)
                .collect(java.util.stream.Collectors.toList());
        if (candidates.isEmpty()) {
            controller.notice("请先连接并刷新卡片，再选择学习目标。");
            return;
        }
        String[] names =
                candidates.stream().map(b -> b.getString("name", "未命名卡")).toArray(String[]::new);
        String[] aids = candidates.stream().map(card -> card.getString("aid", "")).toArray(String[]::new);
        AlertDialog d =
                new AlertDialog.Builder(this)
                        .setTitle("选择当前现场可用的卡")
                        .setItems(names, (v, i) -> {
                            if (v == activeDialog && currentLearningDialog(epoch))
                                confirmLearningCard(aids[i], names[i]);
                        })
                        .setNegativeButton("取消", null)
                        .create();
        activeDialog = d;
        Ui.showDialog(this, d);
    }

    private void requestOverlay() {
        checkOverlay(false);
    }

    private void checkOverlay(boolean returnedFromPermission) {
        if (overlayCheckPending) return;
        overlayCheckFromSettings = returnedFromPermission;
        if (!resumed) { overlayRecheckNeeded = true; return; }
        boolean freshOnResume = overlayRecheckNeeded;
        overlayRecheckNeeded = false;
        overlayCheckPending = true;
        long epoch = ++overlayCheckEpoch;
        java.util.function.Consumer<Boolean> completion = allowed -> {
            if (epoch != overlayCheckEpoch || isFinishing() || isDestroyed()) return;
            overlayCheckPending = false;
            if (overlayRecheckNeeded) {
                if (resumed) checkOverlay(overlayCheckFromSettings);
                return;
            }
            overlayCheckFromSettings = false;
            if (allowed == null) {
                controller.notice("暂时无法读取悬浮窗权限，请重试");
            } else if (allowed) launchOverlay();
            else if (returnedFromPermission) controller.notice("尚未获得悬浮窗权限，可随时重新开启。");
            else showOverlayPermission();
        };
        if (freshOnResume) controller.checkOverlayAfterResume(completion);
        else controller.checkOverlayPermission(completion);
    }

    private void showOverlayPermission() {
        if (activeDialog != null && activeDialog.isShowing()) return;
        activeDialog =
                Ui.dialog(
                        this,
                        "开启悬浮窗",
                        "允许在其他应用上层显示卡片，方便随时切换。\n\n授权后可随时关闭。",
                        "前往授权",
                        () -> {
                            startAfterPermission = true;
                            try {
                                startActivity(
                                        new Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:" + getPackageName())));
                                overlayPermissionLaunched = true;
                            } catch (RuntimeException e) {
                                startAfterPermission = false;
                                controller.notice("无法打开权限页，请到系统应用权限中允许悬浮窗。");
                            }
                        });
    }

    @Override
    protected void onDestroy() {
        if (appearance != null) appearance.detach(isFinishing());
        ++overlayCheckEpoch;
        if (controller != null) controller.detachDiagnosticExport(this);
        if (learningBrowser != null) learningBrowser.dispose();
        if (activeDialog != null) activeDialog.dismiss();
        super.onDestroy();
    }

    private void launchOverlay() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 20);
        try {
            startForegroundService(new Intent(this, OverlayService.class));

        } catch (RuntimeException e) {
            controller.notice("悬浮窗启动失败：" + e.getClass().getSimpleName());
        }
    }
}
