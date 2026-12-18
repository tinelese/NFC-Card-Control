package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.os.Bundle;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bundled component notices and original license text, expanded within the same page. */
final class LicensesUi {
    private record Component(String id, String title) {}

    private static final List<Component> COMPONENTS = List.of(
            new Component("project", "NFC 卡片控制"),
            new Component("service", "libxposed Service"),
            new Component("interface", "libxposed Interface"));
    private static final String VERSION = "102.0.0";
    private final Context context;
    private final Runnable changed;
    private final Set<String> expanded = new HashSet<>();
    private final Map<String, String> texts = new HashMap<>();
    private final Map<String, Integer> offsets = new HashMap<>();
    private long revision;

    LicensesUi(Context context, Runnable changed) {
        this.context = context;
        this.changed = changed;
    }

    long revision() {
        return revision;
    }

    void restore(Bundle saved) {
        if (saved == null) return;
        expanded.clear();
        offsets.clear();
        ArrayList<String> ids = saved.getStringArrayList("licenseExpanded");
        if (ids != null)
            for (Component component : COMPONENTS)
                if (ids.contains(component.id())) expanded.add(component.id());
        Bundle positions = saved.getBundle("licenseScrollOffsets");
        if (positions != null)
            for (Component component : COMPONENTS)
                offsets.put(component.id(), Math.max(0, positions.getInt(component.id())));
    }

    void save(Bundle saved) {
        saved.putStringArrayList("licenseExpanded", new ArrayList<>(expanded));
        Bundle positions = new Bundle();
        for (Map.Entry<String, Integer> entry : offsets.entrySet())
            positions.putInt(entry.getKey(), entry.getValue());
        saved.putBundle("licenseScrollOffsets", positions);
    }

    void render(LinearLayout root) {
        for (int i = 0; i < COMPONENTS.size(); i++) {
            if (i > 0) Ui.gap(root, 12);
            component(root, COMPONENTS.get(i));
        }
    }

    private void component(LinearLayout root, Component component) {
        boolean open = expanded.contains(component.id());
        boolean project = component.id().equals("project");
        String noticeName = project ? "project-COMMONS-CLAUSE.txt" : "libxposed-" + component.id() + "-NOTICE.txt";
        LinearLayout panel = Ui.group(context);
        panel.setTag("license:" + component.id());
        LinearLayout heading = Ui.action(
                context, "learning", component.title(), project
                    ? BuildConfig.VERSION_NAME + " · Apache License 2.0 with Commons Clause"
                    : VERSION + " · Apache License 2.0",
                () -> {
                    if (!expanded.remove(component.id())) expanded.add(component.id());
                    revision++;
                    changed.run();
                });
        heading.setContentDescription(component.title() + (open ? "，收起许可原文" : "，展开许可原文"));
        ((ImageView) heading.getChildAt(heading.getChildCount() - 1)).setImageDrawable(
                new Ui.Glyph(open ? "up" : "down", Ui.palette(context).muted()));
        panel.addView(heading);
        ExpansionLayout content = new ExpansionLayout(context, open);
        content.setTag("license-body:" + component.id());
        if (open || texts.containsKey(noticeName)) {
            Ui.separator(content);
            Ui.gap(content, 12);
            content.addView(Ui.title(context, project ? "项目许可（附销售限制）" : "许可原文", 18));
            Ui.gap(content, 10);
            ScrollView legal = new ReadingScroll(context, component.id());
            legal.setTag("license-scroll:" + component.id());
            legal.setVerticalScrollBarEnabled(true);
            legal.setNestedScrollingEnabled(true);
            LinearLayout words = Ui.column(context);
            String licenseName = "libxposed-" + VERSION + "-LICENSE.txt";
            TextView license = Ui.text(context, text(licenseName), 13);
            license.setTextIsSelectable(true);
            license.setTag("license-original:" + component.id());
            if (!project) words.addView(license);
            TextView notice = Ui.text(context, text(noticeName), 13);
            notice.setTextIsSelectable(true);
            notice.setTag("license-notice:" + component.id());
            if (project) words.addView(notice);
            Ui.gap(words, 18);
            words.addView(Ui.title(context, project ? "Apache License 2.0" : "组件信息", 16));
            Ui.gap(words, 10);
            words.addView(project ? license : notice);
            legal.addView(words);
            int height = Math.max(180, Math.min(320,
                    Math.round(context.getResources().getConfiguration().screenHeightDp * .38f)));
            content.addView(legal, new LinearLayout.LayoutParams(-1, Ui.dp(context, height)));
            Ui.gap(content, 16);
        }
        panel.addView(content);
        root.addView(panel);
    }

    /** Keep each component's reading position across navigation and activity recreation. */
    private final class ReadingScroll extends ScrollView {
        private final String id;
        private final int restoredY;
        private boolean restoring = true;

        ReadingScroll(Context context, String id) {
            super(context);
            this.id = id;
            restoredY = offsets.getOrDefault(id, 0);
            setVerticalFadingEdgeEnabled(true);
            setFadingEdgeLength(Ui.dp(context, 24));
            setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            if (restoring) {
                int viewport = Math.max(0, getHeight() - getPaddingTop() - getPaddingBottom());
                int maximum = getChildCount() == 0 ? 0 : Math.max(0, getChildAt(0).getHeight() - viewport);
                scrollTo(0, Math.min(restoredY, maximum));
                restoring = false;
                offsets.put(id, getScrollY());
            }
        }

        @Override protected void onScrollChanged(int l, int t, int oldl, int oldt) {
            super.onScrollChanged(l, t, oldl, oldt);
            if (!restoring && id != null) offsets.put(id, t);
        }
    }

    private String text(String name) {
        String cached = texts.get(name);
        if (cached != null) return cached;
        try (InputStream input = context.getAssets().open("licenses/" + name)) {
            String value = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            texts.put(name, value);
            return value;
        } catch (IOException unavailable) {
            return "无法读取本地许可声明，请重新打开此页。";
        }
    }
}
