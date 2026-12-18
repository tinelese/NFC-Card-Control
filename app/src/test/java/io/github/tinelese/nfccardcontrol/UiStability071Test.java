package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.Activity;
import android.os.Bundle;
import android.os.Looper;
import android.view.*;
import android.widget.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

import java.lang.reflect.*;
import java.time.Duration;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class UiStability071Test {
    private static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private static void update(Activity a) throws Exception {
        Method m = a.getClass().getDeclaredMethod("render");
        m.setAccessible(true);
        m.invoke(a);
    }

    @Test
    public void everyPageRetainsViewportAndScrollAcrossLiveUpdates() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity a = life.get();
            UiRedesignTest.setDemo(a);
            ProbeController c = ((ProbeApp) a.getApplication()).controller();
            for (String route :
                    new String[] {
                        "cards",
                        "learning",
                        "learning_detail",
                        "settings",
                        "diagnostics",
                        "timeline",
                        "about",
                        "licenses",
                        "raw"
                    }) {
                a.navigate(route, false);
                UiRedesignTest.capture(a, "071-" + route);
                ScrollView scroll = (ScrollView) field(a, "scroll");
                View content = scroll.getChildAt(0);
                scroll.scrollTo(0, 120);
                int position = scroll.getScrollY();
                for (int i = 0; i < 30; i++) {
                    c.busy = (i % 2 == 0);
                    c.message = "更新阶段 " + i;
                    UiState.child(c.snapshot, "smart").putLong("age", 1000 + i);
                    update(a);
                    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(17));
                    assertSame(route, scroll, field(a, "scroll"));
                    assertSame(route, content, scroll.getChildAt(0));
                    assertEquals(route, position, scroll.getScrollY());
                    assertEquals(route, 1f, scroll.getAlpha(), 0.001f);
                }
                assertEquals(route, 1, ((FrameLayout) field(a, "host")).getChildCount());
            }
        }
    }

    @Test
    public void cardActivationDoesNotAnimateOrDetachEntirePage() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity a = life.get();
            UiRedesignTest.setDemo(a);
            a.navigate("cards", false);
            UiRedesignTest.capture(a, "071-cards-before");
            ScrollView scroll = (ScrollView) field(a, "scroll");
            View hero = scroll.findViewWithTag("current-card");
            Bundle snapshot = ((ProbeApp) a.getApplication()).controller().snapshot;
            snapshot.putString("eventAid", "A000000002");
            snapshot.putLong("eventTime", 1000);
            update(a);
            UiRedesignTest.capture(a, "071-cards-after");
            assertSame(scroll, field(a, "scroll"));
            assertSame(hero, scroll.findViewWithTag("current-card"));
            assertEquals(1f, hero.getAlpha(), 0f);
            assertNotNull(UiRedesignTest.findText(hero, "小区"));
        }
    }

    @Test
    public void detailDockReturnsAndTitleHasSameLeadingEdge() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity a = life.get();
            UiRedesignTest.setDemo(a);
            a.navigate("settings", false);
            UiRedesignTest.capture(a, "071-settings");
            View title = UiRedesignTest.findText(a.getWindow().getDecorView(), "设置");
            int[] first = new int[2];
            title.getLocationInWindow(first);
            View link = UiRedesignTest.findText(a.getWindow().getDecorView(), "诊断与维护");
            ((View) link.getParent().getParent()).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            UiRedesignTest.capture(a, "071-detail");
            View detail = UiRedesignTest.findText(a.getWindow().getDecorView(), "诊断与维护");
            int[] second = new int[2];
            detail.getLocationInWindow(second);
            assertEquals(first[0], second[0]);
            View back = UiRedesignTest.findDescription(a.getWindow().getDecorView(), "返回上一级");
            assertEquals(View.VISIBLE, back.getVisibility());
            back.performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            assertEquals("settings", field(a, "page"));
        }
    }

    @Test
    public void rebindDoesNotFireToggleAndClickUsesLatestAction() {
        Activity a = Robolectric.buildActivity(Activity.class).create().get();
        FrameLayout host = new FrameLayout(a);
        int[] calls = {0};
        LinearLayout original = Ui.toggle(a, "layers", "选项", "", false, true, value -> calls[0]++);
        host.addView(original);
        Ui.reconcile(host, Ui.toggle(a, "layers", "选项", "", true, true, value -> calls[0] += 10));
        assertEquals(0, calls[0]);
        ((CompoundButton) original.getChildAt(original.getChildCount() - 1)).performClick();
        assertEquals(10, calls[0]);
    }

    @Test
    public void walletAlwaysOpensSwipeActivityWithoutPowerRedirect() {
        var app = (ProbeApp) RuntimeEnvironment.getApplication();
        app.controller().openWalletHome();
        android.content.Intent intent = Shadows.shadowOf(app).getNextStartedActivity();
        assertEquals(
                "com.miui.tsmclient.ui.quick.DoubleClickActivity",
                intent.getComponent().getClassName());
        assertNull(intent.getAction());
        assertNull(intent.getStringExtra("event_source"));
    }

    @Test
    public void chooserAndOverlayKeepTheirAttachedControlsDuringStatusUpdates() throws Exception {
        try (var life = Robolectric.buildActivity(CardActivity.class).create().visible()) {
            CardActivity a = life.get();
            UiRedesignTest.setDemo(a);
            update(a);
            UiRedesignTest.capture(a, "071-chooser");
            View root = (View) field(a, "root");
            View hero = root.findViewWithTag("current-card");
            ProbeController c = ((ProbeApp) a.getApplication()).controller();
            for (int i = 0; i < 20; i++) {
                c.busy = (i % 2 == 0);
                c.message = "进度 " + i;
                update(a);
                assertSame(root, field(a, "root"));
                assertSame(hero, root.findViewWithTag("current-card"));
            }
        }
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
        var serviceLife = Robolectric.buildService(OverlayService.class).create();
        try {
            OverlayService service = serviceLife.get();
            View root = (View) field(service, "root");
            View close = UiRedesignTest.findDescription(root, "关闭悬浮窗");
            ProbeController c = ((ProbeApp) service.getApplication()).controller();
            for (int i = 0; i < 20; i++) {
                c.busy = (i % 2 == 0);
                Method render = OverlayService.class.getDeclaredMethod("render");
                render.setAccessible(true);
                render.invoke(service);
                assertSame(root, field(service, "root"));
                assertSame(close, UiRedesignTest.findDescription(root, "关闭悬浮窗"));
            }
        } finally {
            serviceLife.destroy();
        }
    }

    @Test
    public void refreshGlyphUsesPaddedBoundsAndKeepsTheArrowVisible() {
        android.graphics.Bitmap image =
                android.graphics.Bitmap.createBitmap(
                        48, 48, android.graphics.Bitmap.Config.ARGB_8888);
        Ui.Glyph glyph = new Ui.Glyph("refresh", 0xff000000);
        glyph.setBounds(4, 4, 44, 44);
        glyph.draw(new android.graphics.Canvas(image));
        int pixels = 0;
        for (int y = 0; y < 48; y++)
            for (int x = 0; x < 48; x++)
                if (android.graphics.Color.alpha(image.getPixel(x, y)) > 0) {
                    pixels++;
                    assertTrue(x > 0 && x < 47 && y > 0 && y < 47);
                }
        assertTrue(pixels > 100);
        image.recycle();
    }
}
