package io.github.tinelese.nfccardcontrol;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Insets;
import android.os.Bundle;
import android.view.*;
import android.widget.*;

/**
 * Power shortcut: ordinary cards remain usable while locked; no command is accepted from Intent
 * extras.
 */
public final class CardActivity extends Activity {
    private ProbeController controller;
    private LinearLayout root;
    private ScrollView scroll;
    private FeedbackBar feedback;
    private FrameLayout refreshIndicator;
    private boolean refreshActive;
    private String renderedSignature = "";
    private Boolean renderedMaterial;
    private final Runnable observer = this::render;

    @Override
    public void onCreate(Bundle saved) {
        Ui.prepare(this);
        super.onCreate(saved);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        controller = ((ProbeApp) getApplication()).controller();
        scroll = Ui.scroll(this);
        scroll.setBackground(new Ui.Satin(this, false));
        scroll.setVerticalScrollBarEnabled(false);
        root = Ui.column(this);
        scroll.addView(root);
        scroll.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    Insets i =
                            insets.getInsets(
                                    WindowInsets.Type.systemBars()
                                            | WindowInsets.Type.displayCutout());
                    int side = Math.max(Ui.dp(this, 24), (v.getWidth() - Ui.dp(this, 600)) / 2);
                    root.setPadding(
                            side + i.left,
                            i.top + Ui.dp(this, 24),
                            side + i.right,
                            i.bottom + Ui.dp(this, 24));
                    return insets;
                });
        FrameLayout shell = new FrameLayout(this);
        shell.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        feedback = new FeedbackBar(this);
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        fp.setMargins(Ui.dp(this, 24), 0, Ui.dp(this, 24), Ui.dp(this, 28));
        shell.addView(feedback, fp);
        shell.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    FrameLayout.LayoutParams lp =
                            (FrameLayout.LayoutParams) feedback.getLayoutParams();
                    lp.bottomMargin =
                            insets.getInsets(WindowInsets.Type.systemBars()).bottom
                                    + Ui.dp(this, 16);
                    feedback.setLayoutParams(lp);
                    return insets;
                });
        setContentView(shell);
        scroll.requestApplyInsets();
        render();
        Ui.enter(root, 1);
    }

    @Override
    protected void onStart() {
        super.onStart();
        controller.subscribe(observer);
        render();
    }

    @Override
    protected void onStop() {
        controller.unsubscribe(observer);
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        controller.refresh();
    }

    private void render() {
        boolean material = Ui.material(this);
        if (renderedMaterial == null || renderedMaterial != material) {
            renderedMaterial = material;
            if (feedback != null) HyperMaterial.surface(feedback, Ui.surface(this, 20));
        }
        if (feedback != null) feedback.bind(controller.tasks);
        if (root == null) return;
        UiState.Current current = UiState.current(controller.snapshot);
        boolean active = controller.tasks.active("refresh");
        if (refreshIndicator != null && active != refreshActive) Ui.bindTaskIndicator(refreshIndicator, active);
        refreshActive = active;
        StringBuilder key = new StringBuilder().append(Ui.dark(this)).append(':').append(material)
                .append(':').append(controller.busy)
                .append(":appearance:").append(CardAppearanceStore.revision(this)).append(':');
        current.appendKey(key);
        UiState.appendCardListKey(key, controller.cards(), true);
        String signature = key.toString();
        if (signature.equals(renderedSignature)) return;
        renderedSignature = signature;
        LinearLayout previous = root;
        root = Ui.column(this);
        root.setPadding(
                previous.getPaddingLeft(),
                previous.getPaddingTop(),
                previous.getPaddingRight(),
                previous.getPaddingBottom());
        root.addView(Ui.title(this, "选择刷卡", Ui.wideAndShort(this) ? 26 : 34));
        Ui.gap(root, Ui.wideAndShort(this) ? 12 : 24);
        LinearLayout hero =
                Ui.hero(this, current, controller.busy ? "正在处理，请稍候" : "", Ui.wideAndShort(this));
        LinearLayout wideRow = Ui.wideAndShort(this) ? Ui.row(this) : null;
        if (wideRow == null) root.addView(hero);
        if (wideRow == null) Ui.section(root, "本机普通卡");
        LinearLayout list = Ui.listPanel(this);
        Ui.cards(this, list, controller, current.aid(), true);
        if (wideRow == null) root.addView(list);
        else {
            wideRow.setGravity(Gravity.TOP);
            wideRow.addView(hero, new LinearLayout.LayoutParams(0, -2, 1));
            wideRow.addView(new View(this), new LinearLayout.LayoutParams(Ui.dp(this, 14), 1));
            wideRow.addView(list, new LinearLayout.LayoutParams(0, -2, 1));
            root.addView(wideRow);
        }
        Ui.gap(root, 14);
        root.addView(Ui.muted(this, "可在锁屏时使用普通卡，需要验证的卡片请前往小米卡包。", 13));
        Ui.gap(root, 18);
        LinearLayout actions = Ui.group(this);
        actions.addView(
                Ui.taskAction(
                        this, "refresh", "刷新卡片", "", controller, "refresh", controller::refresh));
        Ui.separator(actions);
        actions.addView(Ui.action(this, "wallet", "小米卡包", "", controller::openWalletHome));
        root.addView(actions);
        Ui.gap(root, 16);
        root.addView(
                Ui.actionPair(
                        this,
                        Ui.actionButton(
                                this,
                                "wrench",
                                "设置与诊断",
                                () ->
                                        startActivity(
                                                new Intent(this, MainActivity.class)
                                                        .putExtra("page", "diagnostics"))),
                        Ui.actionButton(this, "minus", "收起", this::finish)));
        Ui.reconcile(scroll, root);
        root = (LinearLayout) scroll.getChildAt(0);
        refreshIndicator = root.findViewWithTag("indicator:refresh");
    }
}
