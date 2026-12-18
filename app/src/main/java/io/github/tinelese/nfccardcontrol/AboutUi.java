package io.github.tinelese.nfccardcontrol;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** Application identity and bundled release notes; no service or update checks. */
final class AboutUi {
    static final String AUTHOR_URL = "https://github.com/tinelese";
    private final Context context;
    private final Runnable changed;
    private boolean notesExpanded;
    private String notes;
    private long revision;

    AboutUi(Context context, Runnable changed) {
        this.context = context;
        this.changed = changed;
    }

    long revision() { return revision; }

    void restore(Bundle saved) {
        if (saved == null) return;
        notesExpanded = BuildConfig.VERSION_NAME.equals(saved.getString("aboutNotesVersion"))
                && saved.getBoolean("aboutNotesExpanded");
    }

    void save(Bundle saved) {
        saved.putString("aboutNotesVersion", BuildConfig.VERSION_NAME);
        saved.putBoolean("aboutNotesExpanded", notesExpanded);
    }

    void render(LinearLayout root, Runnable openLicenses, Consumer<String> notice) {
        LinearLayout banner = Ui.banner(context, "nfc", "NFC 卡片控制",
                "版本 " + BuildConfig.VERSION_NAME, null);
        banner.setTag("about-banner");
        LinearLayout bannerRow = (LinearLayout) banner.getChildAt(0);
        bannerRow.removeViewAt(0);
        bannerRow.addView(new LauncherIcon(context), 0,
                new LinearLayout.LayoutParams(Ui.dp(context, 54), Ui.dp(context, 54)));
        root.addView(banner);
        Ui.gap(root, 14);

        LinearLayout details = Ui.group(context);
        details.setTag("about-details");
        details.addView(author());
        Ui.separator(details);
        LinearLayout github = action("github", "GitHub", AUTHOR_URL, () -> {
            try {
                context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(AUTHOR_URL)));
            } catch (ActivityNotFoundException unavailable) {
                notice.accept("未找到可打开网页的浏览器");
            }
        });
        github.setTag("about-github");
        trailing(github, new AboutGlyph("external", Ui.palette(context).muted()));
        github.setContentDescription("GitHub，" + AUTHOR_URL + "，在浏览器中打开");
        details.addView(github);
        Ui.separator(details);
        LinearLayout release = action("document", "版本说明", "", () -> {
            notesExpanded = !notesExpanded;
            revision++;
            changed.run();
        });
        release.setTag("about-release-toggle");
        release.setContentDescription("版本说明，" + (notesExpanded ? "收起" : "展开"));
        trailing(release, new Ui.Glyph(notesExpanded ? "up" : "down", Ui.palette(context).muted()));
        details.addView(release);
        ExpansionLayout releaseBody = new ExpansionLayout(context, notesExpanded);
        releaseBody.setTag("about-release-body");
        if (notesExpanded || notes != null) {
            releaseBody.setPadding(Ui.dp(context, 2), 0, Ui.dp(context, 2), Ui.dp(context, 16));
            releaseBody.addView(Ui.title(context, BuildConfig.VERSION_NAME + " 更新", 17));
            Ui.gap(releaseBody, 10);
            TextView content = Ui.text(context, releaseNotes(), 15);
            content.setTag("about-release-text");
            content.setTextIsSelectable(true);
            releaseBody.addView(content);
        }
        details.addView(releaseBody);
        Ui.separator(details);
        LinearLayout licenses = action("document", "开源许可", "", openLicenses);
        licenses.setTag("about-licenses");
        details.addView(licenses);
        root.addView(details);
    }

    private LinearLayout author() {
        boolean stacked = Ui.stack(context);
        LinearLayout row = stacked ? Ui.column(context) : Ui.row(context);
        row.setTag("about-author");
        row.setMinimumHeight(Ui.dp(context, 62));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(context, 2), Ui.dp(context, 14), Ui.dp(context, 2), Ui.dp(context, 14));
        row.addView(Ui.muted(context, "作者", 16));
        TextView name = Ui.text(context, "tinelese", 16);
        if (stacked) {
            Ui.gap(row, 6);
            row.addView(name, new LinearLayout.LayoutParams(-1, -2));
        } else {
            name.setGravity(Gravity.END);
            name.setPadding(Ui.dp(context, 18), 0, 0, 0);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        }
        return row;
    }

    private LinearLayout action(String glyph, String label, String summary, Runnable callback) {
        LinearLayout row = Ui.action(context, "info", label, summary, callback);
        ((ImageView) row.getChildAt(0)).setImageDrawable(new AboutGlyph(glyph, Ui.palette(context).accent()));
        return row;
    }

    private static void trailing(LinearLayout row, Drawable drawable) {
        ((ImageView) row.getChildAt(row.getChildCount() - 1)).setImageDrawable(drawable);
    }

    private String releaseNotes() {
        if (notes != null) return notes;
        try (InputStream input = context.getAssets().open("release-notes/" + BuildConfig.VERSION_NAME + ".txt")) {
            notes = new String(input.readAllBytes(), StandardCharsets.UTF_8).strip();
            return notes;
        } catch (IOException unavailable) {
            return "无法读取本地版本说明，请重新打开此页。";
        }
    }

    /** Display the existing foreground at its visible size, allowing for adaptive-icon padding. */
    private static final class LauncherIcon extends ImageView {
        LauncherIcon(Context context) {
            super(context);
            setImageResource(R.drawable.ic_launcher_foreground);
            setScaleType(ScaleType.MATRIX);
            setTag("about-app-icon");
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            Drawable image = getDrawable();
            float scale = 1.85f * Math.min((float) w / image.getIntrinsicWidth(),
                    (float) h / image.getIntrinsicHeight());
            Matrix matrix = new Matrix();
            matrix.setScale(scale, scale);
            matrix.postTranslate((w - image.getIntrinsicWidth() * scale) / 2,
                    (h - image.getIntrinsicHeight() * scale) / 2);
            setImageMatrix(matrix);
        }
    }

    /** Small page-specific marks share the existing native outline icon style. */
    private static final class AboutGlyph extends Drawable {
        private final String name;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        AboutGlyph(String name, int color) {
            this.name = name;
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.75f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override public void draw(Canvas canvas) {
            canvas.save();
            canvas.translate(getBounds().left, getBounds().top);
            canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
            Path path = new Path();
            if (name.equals("external")) {
                path.moveTo(13, 3); path.lineTo(21, 3); path.lineTo(21, 11);
                path.moveTo(21, 3); path.lineTo(10, 14);
                path.moveTo(9, 5); path.lineTo(4, 5); path.lineTo(4, 21);
                path.lineTo(19, 21); path.lineTo(19, 15);
            } else if (name.equals("github")) {
                path.moveTo(8, 21); path.lineTo(8, 18);
                path.cubicTo(2, 18, 3, 14, 1.5f, 14);
                path.moveTo(16, 21); path.lineTo(16, 18);
                path.cubicTo(16, 16, 15, 15, 14.5f, 15);
                path.cubicTo(19, 14.5f, 21, 13, 21, 9);
                path.cubicTo(21, 7, 20, 6, 19, 5);
                path.lineTo(19, 1.5f); path.lineTo(15, 3);
                path.cubicTo(13, 2.5f, 11, 2.5f, 9, 3);
                path.lineTo(5, 1.5f); path.lineTo(5, 5);
                path.cubicTo(4, 6, 3, 7, 3, 9);
                path.cubicTo(3, 13, 5, 14.5f, 9.5f, 15);
                path.cubicTo(9, 15, 8, 16, 8, 18);
            } else {
                path.moveTo(14, 2); path.lineTo(5, 2); path.lineTo(5, 22);
                path.lineTo(20, 22); path.lineTo(20, 8); path.lineTo(14, 2);
                path.lineTo(14, 8); path.lineTo(20, 8);
                path.moveTo(9, 13); path.lineTo(16, 13);
                path.moveTo(9, 17); path.lineTo(16, 17);
            }
            canvas.drawPath(path, paint);
            canvas.restore();
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
