package io.github.tinelese.nfccardcontrol;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.tinelese.nfccardcontrol.core.Contract;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Editor content hosted by the cards navigation stack; all image work belongs to the session. */
final class CardAppearanceUi {
    static final String PAGE = "appearance", CROP = "appearanceCrop";
    static final int FIRST_PHOTO_REQUEST = 924, LAST_PHOTO_REQUEST = 0x3fff;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IMAGES = Executors.newSingleThreadExecutor(r -> {
        Thread worker = new Thread(r, "NfcCardAppearance"); worker.setDaemon(true); return worker;
    });
    private final MainActivity activity;
    final Session session;
    private ScrollView scroll;
    private LinearLayout root;
    private CardCropView crop;
    private AlertDialog chooser;

    CardAppearanceUi(MainActivity activity, Session session) {
        this.activity = activity;
        this.session = session;
        session.owner = new WeakReference<>(this);
    }

    static boolean handles(String route) { return PAGE.equals(route) || CROP.equals(route); }

    static boolean isPhotoRequest(int request) {
        return request >= FIRST_PHOTO_REQUEST && request <= LAST_PHOTO_REQUEST;
    }

    static Session begin(MainActivity activity, String aid, String name, List<Bundle> cards) {
        Bundle state = new Bundle();
        state.putString("aid", aid); state.putString("name", name);
        state.putParcelableArrayList("cards", new ArrayList<>(cards));
        return new Session(activity.getApplicationContext(), state, CATALOG_LIMIT);
    }

    private static final int CATALOG_LIMIT = 64;

    private static ArrayList<Bundle> project(List<Bundle> cards, int limit) {
        ArrayList<Bundle> result = new ArrayList<>();
        if (cards != null) for (Bundle card : cards) {
            if (result.size() == limit) break;
            if (card == null) continue;
            try {
                String aid = Contract.normalizeAid(card.getString("aid"));
                if (result.stream().anyMatch(existing -> aid.equals(existing.getString("aid")))) continue;
                Bundle item = new Bundle(); item.putString("aid", aid);
                item.putString("name", card.getString("name", "未命名卡片")); result.add(item);
            } catch (IllegalArgumentException ignored) { }
        }
        return result;
    }

    void save(Bundle out) {
        if (crop != null) session.transform = crop.state();
        if (scroll != null && !session.busy.equals("import")) {
            if (crop == null) session.appearanceScrollY = scroll.getScrollY();
            else session.scrollY = scroll.getScrollY();
        }
        session.save(out);
    }

    void detach(boolean close) {
        if (chooser != null) chooser.dismiss();
        if (session.owner.get() == this) {
            session.owner.clear();
            if (close) session.close();
        }
        scroll = null; root = null; crop = null;
    }

    void attach(ScrollView target) {
        scroll = target;
        draw(false);
    }

    private void render(boolean preserveScroll) {
        if (scroll == null || session.closed) return;
        if (!activity.updateAppearanceRoute()) draw(preserveScroll);
    }

    void refresh() { render(false); }

    private void draw(boolean preserveScroll) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        int y = preserveScroll ? scroll.getScrollY() : session.image == null ? session.appearanceScrollY : session.scrollY;
        root = Ui.column(activity);
        root.setPadding(0, 0, 0, Ui.dp(activity, 8));
        crop = null;
        if (session.image != null) renderCrop(); else renderAppearance();
        ScrollView target = scroll;
        target.removeAllViews(); target.addView(root);
        if (y != target.getScrollY()) target.post(() -> target.scrollTo(0, y));
        activity.updateAppearanceControls();
    }

    private void heading(String title) {
        TextView label = Ui.title(activity, title, Ui.wideAndShort(activity) ? 26 : 36);
        label.setTag("appearance-title"); label.setPadding(Ui.dp(activity, 10), 0, 0, 0);
        root.addView(label); Ui.gap(root, 12);
    }

    private Runnable whileCurrent(Runnable action) {
        LinearLayout page = root;
        return () -> {
            if (root == page && !session.closed && session.owner.get() == this) action.run();
        };
    }

    private void renderAppearance() {
        heading("卡片外观");
        LinearLayout target = Ui.row(activity);
        target.setPadding(Ui.dp(activity, 8), Ui.dp(activity, 8), Ui.dp(activity, 8), Ui.dp(activity, 8));
        ImageView symbol = new ImageView(activity);
        symbol.setImageDrawable(SceneIcons.drawable(CardAppearanceStore.scene(activity, session.aid), Ui.palette(activity).accent()));
        target.addView(symbol, new LinearLayout.LayoutParams(Ui.dp(activity, 32), Ui.dp(activity, 32)));
        TextView name = Ui.title(activity, session.name, 22);
        name.setPadding(Ui.dp(activity, 12), 0, Ui.dp(activity, 8), 0);
        target.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        if (session.cards.size() > 1) {
            target.addView(Ui.icon(activity, "down", 22, Ui.palette(activity).accent()));
            Ui.click(target, whileCurrent(this::chooseCard)); Ui.press(target);
            target.setFocusable(true); target.setMinimumHeight(Ui.dp(activity, 56));
            target.setContentDescription("选择要编辑外观的卡片，当前为" + session.name);
        }
        target.setTag("appearance-target"); target.setEnabled(!session.working() && !session.picking());
        root.addView(target); Ui.gap(root, 12);
        FrameLayout preview = new FrameLayout(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = View.MeasureSpec.getSize(widthSpec);
                super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(
                        Math.max(1, Math.round(width * 9f / 16f)), View.MeasureSpec.EXACTLY));
            }
        };
        preview.setTag("appearance-preview"); preview.setBackground(new CardCoverDrawable(activity, session.aid, false));
        preview.setClipToOutline(true);
        LinearLayout caption = Ui.column(activity);
        caption.setPadding(Ui.dp(activity, 22), Ui.dp(activity, 16), Ui.dp(activity, 22), Ui.dp(activity, 20));
        TextView cardName = Ui.title(activity, session.name, 28); cardName.setTextColor(Color.WHITE);
        caption.addView(cardName);
        TextView description = Ui.text(activity, "封面预览", 13); description.setTextColor(0xffe3f4ef);
        caption.addView(description);
        preview.addView(caption, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        root.addView(preview); Ui.gap(root, 14);
        View pick = Ui.actionButton(activity, "image", "从相册选择", whileCurrent(this::pickImage));
        pick.setTag("appearance-pick"); pick.setEnabled(!session.working() && !session.picking());
        View reset = Ui.actionButton(activity, "refresh", "恢复默认", whileCurrent(session::reset));
        reset.setTag("appearance-reset"); reset.setEnabled(!session.working() && !session.picking() && CardAppearanceStore.hasCover(activity, session.aid));
        root.addView(Ui.actionPair(activity, pick, reset)); Ui.gap(root, 10);
        root.addView(Ui.muted(activity, "推荐使用 1600 × 900 的图片，也可选择其他尺寸。恢复默认只移除封面。", 13));
        status(); Ui.gap(root, 24);
        root.addView(Ui.title(activity, "场景图标", 21)); Ui.gap(root, 6);
        root.addView(Ui.muted(activity, "用于最近学习记录，点选后立即保存", 14)); Ui.gap(root, 14);
        renderIcons();
    }

    private void renderIcons() {
        int available = Math.min(600, activity.getResources().getConfiguration().screenWidthDp - 32);
        int columns = available / Math.max(1f, activity.getResources().getConfiguration().fontScale) >= 350 ? 4 : 3;
        List<SceneIcons.Entry> entries = SceneIcons.entries();
        String selected = CardAppearanceStore.scene(activity, session.aid);
        for (int start = 0; start < entries.size(); start += columns) {
            LinearLayout row = Ui.row(activity); row.setGravity(Gravity.TOP);
            for (int column = 0; column < columns; column++) {
                if (column > 0) row.addView(new View(activity), new LinearLayout.LayoutParams(Ui.dp(activity, 8), 1));
                int index = start + column;
                if (index >= entries.size()) { row.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1)); continue; }
                SceneIcons.Entry entry = entries.get(index);
                boolean checked = selected.equals(entry.id());
                FrameLayout tile = new FrameLayout(activity);
                tile.setTag("appearance-scene:" + entry.id()); tile.setSelected(checked);
                tile.setMinimumHeight(Ui.dp(activity, 100)); tile.setFocusable(true);
                tile.setBackground(checked ? Ui.background(Ui.palette(activity).tint(), activity) : Ui.surface(activity, 18));
                HyperMaterial.bind(tile, 18);
                LinearLayout body = Ui.column(activity); body.setGravity(Gravity.CENTER);
                body.setPadding(Ui.dp(activity, 4), Ui.dp(activity, 19), Ui.dp(activity, 4), Ui.dp(activity, 12));
                ImageView symbol = new ImageView(activity);
                symbol.setImageDrawable(SceneIcons.drawable(entry.id(), Ui.palette(activity).accent()));
                body.addView(symbol, new LinearLayout.LayoutParams(Ui.dp(activity, 30), Ui.dp(activity, 30)));
                Ui.gap(body, 8);
                TextView label = Ui.text(activity, entry.label(), 14); label.setGravity(Gravity.CENTER);
                body.addView(label, new LinearLayout.LayoutParams(-1, -2));
                tile.addView(body, new FrameLayout.LayoutParams(-1, -2));
                if (checked) {
                    TextView mark = Ui.text(activity, "✓", 16); mark.setTextColor(Ui.palette(activity).accent());
                    mark.setGravity(Gravity.CENTER); mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    tile.addView(mark, new FrameLayout.LayoutParams(Ui.dp(activity, 25), Ui.dp(activity, 25), Gravity.TOP | Gravity.RIGHT));
                }
                tile.setContentDescription(entry.label() + (checked ? "，已选择" : "，设置场景图标"));
                tile.setEnabled(!session.working());
                Ui.click(tile, whileCurrent(() -> {
                    if (session.working()) return;
                    CardAppearanceStore.setScene(activity, session.aid, entry.id());
                    session.message = "已选择" + entry.label(); render(true);
                }));
                Ui.press(tile);
                row.addView(tile, new LinearLayout.LayoutParams(0, -2, 1));
            }
            root.addView(row); Ui.gap(root, 8);
        }
    }

    private void renderCrop() {
        heading("调整封面");
        root.addView(Ui.title(activity, session.name, 22)); Ui.gap(root, 14);
        crop = new CardCropView(activity, session.image, session.soft, session.transform, value -> session.transform = value);
        crop.setEnabled(!session.working()); root.addView(crop); Ui.gap(root, 16);
        View fill = Ui.button(activity, "裁剪", whileCurrent(() -> setCropMode(false)));
        fill.setTag("appearance-fill");
        View fit = Ui.button(activity, "保留全图", whileCurrent(() -> setCropMode(true)));
        fit.setTag("appearance-fit");
        fill.setEnabled(!session.working()); fit.setEnabled(!session.working());
        root.addView(Ui.actionPair(activity, fill, fit)); Ui.gap(root, 12);
        TextView hint = Ui.muted(activity, "", 14); hint.setTag("appearance-crop-hint"); root.addView(hint);
        updateModes();
        if (session.image.getWidth() < 1600 || session.image.getHeight() < 900) {
            Ui.gap(root, 10);
            root.addView(Ui.muted(activity, "图片小于推荐尺寸，仍可保存；显示清晰度取决于原图。", 13));
        }
        status(); Ui.gap(root, 20);
        View save = Ui.button(activity, "保存封面", true, whileCurrent(this::saveCrop));
        save.setTag("appearance-save-cover"); save.setEnabled(!session.working()); root.addView(save);
    }

    private void setCropMode(boolean fit) {
        if (session.working() || crop == null) return;
        crop.fit(fit); updateModes();
    }

    private void updateModes() {
        if (root == null) return;
        for (String mode : List.of("fill", "fit")) {
            View view = root.findViewWithTag("appearance-" + mode);
            if (view != null) {
                boolean checked = session.transform.fit() == mode.equals("fit");
                view.setSelected(checked);
                view.setContentDescription((mode.equals("fit") ? "保留全图" : "裁剪") + (checked ? "，已选择" : ""));
                if (view instanceof TextView text) text.setText((checked ? "✓ " : "") + (mode.equals("fit") ? "保留全图" : "裁剪"));
            }
        }
        TextView hint = root.findViewWithTag("appearance-crop-hint");
        if (hint != null) hint.setText(session.transform.fit()
                ? "保留整张照片，柔化背景补边" : "拖动框内移动，拖动四角调整范围 · 16:9");
    }

    private void status() {
        TextView message = Ui.muted(activity, "", 14);
        message.setTag("appearance-status"); message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        message.setPadding(0, Ui.dp(activity, 12), 0, 0);
        root.addView(message);
        updateStatus(message);
    }

    private void updateStatus(TextView message) {
        String text = session.busy.isEmpty() ? session.message : switch (session.busy) {
            case "import" -> "正在读取照片…";
            case "save" -> "正在保存封面…";
            default -> "正在恢复默认封面…";
        };
        if (!text.contentEquals(message.getText())) message.setText(text);
        message.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void updateImportControls() {
        if (activity.isFinishing() || activity.isDestroyed() || root == null || crop != null) return;
        boolean available = !session.working();
        root.findViewWithTag("appearance-pick").setEnabled(available && !session.picking());
        root.findViewWithTag("appearance-target").setEnabled(available && !session.picking());
        root.findViewWithTag("appearance-reset").setEnabled(available && !session.picking() && CardAppearanceStore.hasCover(activity, session.aid));
        for (SceneIcons.Entry entry : SceneIcons.entries())
            root.findViewWithTag("appearance-scene:" + entry.id()).setEnabled(available);
        updateStatus(root.findViewWithTag("appearance-status"));
    }

    private void chooseCard() {
        if (session.closed || session.working() || session.picking() || session.image != null) return;
        String[] names = session.cards.stream().map(card -> card.getString("name", "未命名卡片")).toArray(String[]::new);
        int selected = 0;
        for (int i = 0; i < session.cards.size(); i++) if (session.aid.equals(session.cards.get(i).getString("aid"))) selected = i;
        chooser = new AlertDialog.Builder(activity).setTitle("选择要编辑的卡片")
                .setSingleChoiceItems(names, selected, (dialog, which) -> {
                    if (session.closed || session.owner.get() != this || dialog != chooser || !chooser.isShowing()) return;
                    Bundle card = session.cards.get(which);
                    session.aid = card.getString("aid"); session.name = card.getString("name", "未命名卡片");
                    session.message = ""; dialog.dismiss(); render(true);
                }).setNegativeButton("取消", null).create();
        Ui.showDialog(activity, chooser);
    }

    private void pickImage() {
        if (session.closed || session.working() || session.picking() || session.image != null) return;
        int request = activity.nextPhotoRequest();
        try {
            activity.startActivityForResult(new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"), request);
            session.pickerRequest = request;
        } catch (ActivityNotFoundException unavailable) {
            try {
                activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                        .addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), request);
                session.pickerRequest = request;
            } catch (ActivityNotFoundException | SecurityException missing) {
                session.message = "未找到可选择照片的应用";
            }
        } catch (SecurityException unavailable) { session.message = "暂时无法打开相册，请稍后重试"; }
        updateImportControls();
    }

    void pickerResult(int requestCode, int resultCode, Intent data) {
        if (session.pickerRequest != requestCode || session.closed || session.owner.get() != this) return;
        session.pickerRequest = -1;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) { updateImportControls(); return; }
        Uri uri = data.getData();
        if (!"content".equals(uri.getScheme())) { session.message = "请从系统相册选择图片"; updateImportControls(); return; }
        if (scroll != null) session.appearanceScrollY = scroll.getScrollY();
        session.uri = uri.toString(); session.transform = CardCropView.State.initial(); session.scrollY = 0;
        session.load();
    }

    private void saveCrop() {
        if (session.working() || crop == null) return;
        try { session.store(crop.crop()); }
        catch (IllegalStateException pending) { session.message = pending.getMessage(); render(true); }
    }

    /** All grant ownership changes run on IMAGES, including stale completion cleanup. */
    static final class PhotoPermission {
        private static final java.util.Map<String, java.util.Map<String, PhotoPermission>> owners = new java.util.HashMap<>();
        private final Context app;
        private final String address;

        private final String editorId;

        PhotoPermission(Context app, String address) { this(app, address, java.util.UUID.randomUUID().toString()); }

        PhotoPermission(Context app, String address, String editorId) {
            this.app = app; this.address = address; this.editorId = editorId;
        }

        void acquire() {
            if (address.isEmpty()) return;
            var active = owners.computeIfAbsent(address, ignored -> new java.util.HashMap<>());
            // A restored editor takes over its existing claim. Other editors keep theirs.
            if (active.put(editorId, this) == this) return;
            try { app.getContentResolver().takePersistableUriPermission(Uri.parse(address), Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (RuntimeException ignored) { }
        }

        void release() {
            IMAGES.execute(() -> {
                var active = owners.get(address);
                if (active == null || !active.remove(editorId, this) || !active.isEmpty()) return;
                owners.remove(address);
                try { app.getContentResolver().releasePersistableUriPermission(Uri.parse(address), Intent.FLAG_GRANT_READ_URI_PERMISSION); }
                catch (RuntimeException ignored) { }
            });
        }
    }

    /** Retained work owns application context only; view callbacks are weak and replaceable. */
    static final class Session {
        final Context app;
        final ArrayList<Bundle> cards;
        String aid, name, token = "", uri = "", busy = "", message = "";
        Bitmap image, soft;
        CardCropView.State transform = CardCropView.State.initial();
        WeakReference<CardAppearanceUi> owner = new WeakReference<>(null);
        boolean closed;
        int pickerRequest;
        int scrollY, appearanceScrollY;
        long work;
        PhotoPermission permission;
        private String photoOwner;

        Session(Context app, Bundle state) {
            // Saved editors can contain the catalog plus the separately selected current card.
            this(app, state, CATALOG_LIMIT + 1);
        }

        private Session(Context app, Bundle state, int limit) {
            if (state == null) throw new IllegalArgumentException("缺少卡片");
            this.app = app; aid = Contract.normalizeAid(state.getString("aid"));
            name = state.getString("name", "未命名卡片");
            cards = project(state.getParcelableArrayList("cards", Bundle.class), limit);
            if (cards.stream().noneMatch(card -> aid.equals(card.getString("aid")))) {
                if (cards.size() > CATALOG_LIMIT) cards.remove(CATALOG_LIMIT);
                Bundle current = new Bundle(); current.putString("aid", aid); current.putString("name", name); cards.add(0, current);
            }
            token = state.getString("import", ""); uri = state.getString("uri", "");
            photoOwner = state.getString("photoOwner", "");
            int request = state.getInt("pickerRequest", state.getBoolean("picker") ? FIRST_PHOTO_REQUEST : -1);
            pickerRequest = isPhotoRequest(request) ? request : -1;
            scrollY = state.getInt("scrollY");
            appearanceScrollY = state.getInt("appearanceScrollY", token.isEmpty() && uri.isEmpty() ? scrollY : 0);
            transform = new CardCropView.State(state.getFloat("zoom", 1), state.getFloat("cropX"),
                    state.getFloat("cropY"), state.getBoolean("fit"));
        }

        boolean working() { return !busy.isEmpty(); }
        boolean picking() { return pickerRequest != -1; }
        boolean saving() { return busy.equals("save") || busy.equals("reset"); }

        void save(Bundle state) {
            state.putString("aid", aid); state.putString("name", name); state.putParcelableArrayList("cards", cards);
            if (!photoOwner.isEmpty() && !uri.isEmpty()) state.putString("photoOwner", photoOwner);
            else state.remove("photoOwner");
            state.putString("import", token); state.putString("uri", uri); state.putInt("pickerRequest", pickerRequest);
            state.putInt("scrollY", scrollY); state.putFloat("zoom", transform.zoom());
            state.putInt("appearanceScrollY", appearanceScrollY);
            state.putFloat("cropX", transform.x()); state.putFloat("cropY", transform.y()); state.putBoolean("fit", transform.fit());
        }

        void load() {
            if (working() || closed) return;
            long request = ++work;
            String existing = token, address = uri;
            if (!address.isEmpty() && photoOwner.isEmpty()) photoOwner = java.util.UUID.randomUUID().toString();
            PhotoPermission requestedPermission = new PhotoPermission(app, address, photoOwner);
            permission = requestedPermission;
            busy = "import"; message = ""; notifyImportControls();
            IMAGES.execute(() -> {
                String imported = existing;
                Uri selected = address.isEmpty() ? null : Uri.parse(address);
                try {
                    requestedPermission.acquire();
                    Bitmap imageFromFile = null;
                    if (!imported.isEmpty()) {
                        try { imageFromFile = CardImageProcessor.prepareImport(app, imported); }
                        catch (java.io.IOException invalid) {
                            if (selected == null) throw invalid;
                            CardImageProcessor.discardImport(app, imported);
                        }
                    }
                    if (imageFromFile == null) {
                        imported = CardImageProcessor.persistImport(app, selected);
                        String copied = imported;
                        MAIN.post(() -> { if (!closed && work == request) token = copied; });
                        imageFromFile = CardImageProcessor.prepareImport(app, imported);
                    }
                    String ready = imported;
                    Bitmap decoded = imageFromFile;
                    Bitmap softened = CardAppearanceStore.soften(decoded);
                    MAIN.post(() -> {
                        if (closed || work != request) { discard(ready); requestedPermission.release(); return; }
                        token = ready; image = decoded; soft = softened; busy = ""; notifyView(false);
                    });
                } catch (Exception | OutOfMemoryError failed) {
                    String abandoned = imported;
                    MAIN.post(() -> {
                        discard(abandoned);
                        requestedPermission.release();
                        if (closed || work != request) return;
                        token = uri = busy = ""; message = "照片读取失败，请重新选择"; notifyImportControls();
                    });
                }
            });
        }

        void store(CardCropView.Crop crop) {
            if (working() || image == null || closed) return;
            Bitmap source = image; String target = aid;
            busy = "save"; notifyView(true);
            IMAGES.execute(() -> {
                Bitmap output = null;
                String error = "";
                try {
                    output = crop.render(source);
                    CardAppearanceStore.saveCover(app, target, output, crop.fit() ? "fit" : "fill");
                } catch (Exception | OutOfMemoryError failed) { error = "封面保存失败，原封面已保留，请重试"; }
                finally { if (output != null && output != source) output.recycle(); }
                String failure = error;
                MAIN.post(() -> {
                    busy = "";
                    if (closed) return;
                    if (failure.isEmpty()) { cancel(); message = "封面已保存"; appearanceScrollY = 0; }
                    else message = failure;
                    notifyView(failure.isEmpty() ? false : true);
                });
            });
        }

        void reset() {
            if (working() || picking() || closed) return;
            String target = aid; busy = "reset"; notifyView(true);
            IMAGES.execute(() -> {
                String error = "";
                try { CardAppearanceStore.clearCover(app, target); }
                catch (RuntimeException failed) { error = "恢复默认失败，请重试"; }
                String failure = error;
                MAIN.post(() -> { busy = ""; if (!closed) { message = failure.isEmpty() ? "已恢复默认封面" : failure; notifyView(true); } });
            });
        }

        void cancel() {
            ++work; pickerRequest = -1; discard(token);
            if (permission != null) { permission.release(); permission = null; }
            photoOwner = token = uri = busy = ""; image = soft = null;
            transform = CardCropView.State.initial(); scrollY = 0;
        }

        void discard(String value) {
            if (value != null && !value.isEmpty()) IMAGES.execute(() -> CardImageProcessor.discardImport(app, value));
        }

        void close() { closed = true; cancel(); owner.clear(); }

        void notifyImportControls() {
            CardAppearanceUi activity = owner.get();
            if (activity != null) activity.updateImportControls();
        }

        void notifyView(boolean preserve) {
            CardAppearanceUi activity = owner.get();
            if (activity != null) activity.render(preserve);
        }
    }
}
