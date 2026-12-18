package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SceneIcons0924Test {
    @Test public void stableCatalogAndUnknownValuesUseTheGenericCard() {
        assertEquals(List.of("card", "home", "office", "elevator", "gate", "scooter", "car", "parking",
            "metro", "bus", "campus", "gym"), SceneIcons.entries().stream().map(SceneIcons.Entry::id).toList());
        assertEquals(List.of("通用卡", "家", "公司", "电梯", "小区门", "电动车", "汽车", "停车场", "地铁", "公交", "校园", "健身"),
            SceneIcons.entries().stream().map(SceneIcons.Entry::label).toList());
        assertEquals(12, new HashSet<>(SceneIcons.entries().stream().map(SceneIcons.Entry::id).toList()).size());
        for (SceneIcons.Entry entry : SceneIcons.entries()) {
            assertTrue(SceneIcons.valid(entry.id())); assertEquals(entry.label(), SceneIcons.label(entry.id()));
        }
        assertFalse(SceneIcons.valid(null)); assertFalse(SceneIcons.valid("")); assertFalse(SceneIcons.valid("unknown"));
        assertEquals("通用卡", SceneIcons.label(null)); assertEquals("通用卡", SceneIcons.label("unknown"));
        Bitmap generic = draw(SceneIcons.drawable("card", Color.BLACK), 48, 48);
        assertTrue(generic.sameAs(draw(SceneIcons.drawable(null, Color.BLACK), 48, 48)));
        assertTrue(generic.sameAs(draw(SceneIcons.drawable("unknown", Color.BLACK), 48, 48)));
    }

    @Test public void allSymbolsRenderDistinctVisibleUnclippedStrokesAtListSize() {
        Set<Integer> silhouettes = new HashSet<>();
        for (SceneIcons.Entry entry : SceneIcons.entries()) {
            Bitmap bitmap = draw(SceneIcons.drawable(entry.id(), 0xff1c7e70), 48, 48);
            int[] pixels = pixels(bitmap); int visible = 0;
            for (int pixel : pixels) if (Color.alpha(pixel) > 0) visible++;
            assertTrue(entry.id() + " must produce a legible outline", visible > 150);
            assertTrue(entry.id() + " must retain negative space", visible < 1800);
            for (int i = 0; i < 48; i++) {
                assertEquals(entry.id(), 0, bitmap.getPixel(i, 0));
                assertEquals(entry.id(), 0, bitmap.getPixel(i, 47));
                assertEquals(entry.id(), 0, bitmap.getPixel(0, i));
                assertEquals(entry.id(), 0, bitmap.getPixel(47, i));
            }
            assertTrue(entry.id() + " must have its own silhouette", silhouettes.add(Arrays.hashCode(pixels)));
        }
    }

    @Test public void callerColorTintAndAlphaWorkWithoutStretchingTheViewport() {
        Drawable icon = SceneIcons.drawable("scooter", 0xff91dfcd);
        Bitmap square = draw(icon, 48, 48);
        assertEquals(0xff91dfcd, opaquePixel(square));
        Bitmap wide = draw(icon, 72, 48);
        assertTrue(square.sameAs(Bitmap.createBitmap(wide, 12, 0, 48, 48)));
        icon.setTintList(ColorStateList.valueOf(0xff1c7e70));
        assertEquals(0xff1c7e70, opaquePixel(draw(icon, 48, 48)));
        icon.setAlpha(128);
        assertEquals(128, icon.getAlpha());
        assertEquals(128, Arrays.stream(pixels(draw(icon, 48, 48))).map(Color::alpha).max().orElse(-1));
        icon.setAlpha(0);
        assertTrue(Arrays.stream(pixels(draw(icon, 48, 48))).allMatch(pixel -> Color.alpha(pixel) == 0));
    }

    private static Bitmap draw(Drawable icon, int width, int height) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        icon.setBounds(0, 0, width, height); icon.draw(new Canvas(bitmap)); return bitmap;
    }
    private static int[] pixels(Bitmap bitmap) {
        int[] pixels = new int[bitmap.getWidth() * bitmap.getHeight()];
        bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight()); return pixels;
    }
    private static int opaquePixel(Bitmap bitmap) {
        return Arrays.stream(pixels(bitmap)).filter(pixel -> Color.alpha(pixel) == 255).findFirst().orElse(0);
    }
}
