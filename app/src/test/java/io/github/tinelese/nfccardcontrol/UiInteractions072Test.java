package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;

import io.github.tinelese.nfccardcontrol.core.Contract;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowContentResolver;

import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Executor;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class UiInteractions072Test {
    static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    static void render(Object owner) throws Exception {
        Method m = owner.getClass().getDeclaredMethod("render");
        m.setAccessible(true);
        m.invoke(owner);
    }

    static void idle(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();

        public void execute(Runnable r) {
            jobs.add(r);
        }

        void run() {
            jobs.remove().run();
            idle(0);
        }
    }

    static final class Wallet extends ContentProvider {
        final List<String> calls = new ArrayList<>();
        boolean pending;

        @Override
        public boolean onCreate() {
            return true;
        }

        @Override
        public Bundle call(String method, String arg, Bundle input) {
            calls.add(arg);
            Bundle out = UiRedesignTest.demo();
            out.putInt("protocol", Contract.PROTOCOL);
            if ("select".equals(arg)) {
                out.putString("code", "REQUESTED");
                out.putString("id", input.getString("id"));
            } else if ("controlStatus".equals(arg)) {
                out.putBoolean("terminal", !pending);
                out.putString("message", pending ? "正在连接智能卡" : "已收到卡片激活结果");
            }
            return out;
        }

        @Override
        public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
            return null;
        }

        @Override
        public String getType(Uri u) {
            return null;
        }

        @Override
        public Uri insert(Uri u, ContentValues v) {
            return null;
        }

        @Override
        public int delete(Uri u, String s, String[] a) {
            return 0;
        }

        @Override
        public int update(Uri u, ContentValues v, String s, String[] a) {
            return 0;
        }
    }

    @Test
    public void repeatedClicksNeverQueueRootOrRefreshAndSeparateLanesStayUsable() {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        Queue wallet = new Queue(), root = new Queue();
        ProbeController c = new ProbeController(app, wallet, root, new Queue(), new Queue());
        Wallet provider = new Wallet();
        ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, provider);
        for (int i = 0; i < 40; i++) {
            c.rootAction(false);
            c.refresh();
        }
        assertEquals(1, root.jobs.size());
        assertEquals(1, wallet.jobs.size());
        assertFalse(c.busy);
        wallet.run();
        assertTrue(c.connected);
        assertFalse(c.tasks.active("refresh"));
        assertTrue(c.tasks.active("root"));
        c.verifyCurrent();
        assertTrue(c.busy);
        assertEquals(1, wallet.jobs.size());
        wallet.run();
        assertFalse(c.busy);
        c.refresh();
        assertEquals(1, wallet.jobs.size());
        wallet.run();
        assertEquals(3, provider.calls.size());
    }

    @Test
    public void selectClicksSubmitOnceAndCompletionRemainsReadable() {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        Queue wallet = new Queue();
        ProbeController c = new ProbeController(app, wallet, new Queue(), new Queue(), new Queue());
        c.snapshot = UiRedesignTest.demo();
        Wallet provider = new Wallet();
        ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, provider);
        for (int i = 0; i < 30; i++) c.select("A000000002");
        assertEquals(1, wallet.jobs.size());
        wallet.run();
        wallet.run();
        wallet.run();
        assertFalse(c.busy);
        assertEquals(1, Collections.frequency(provider.calls, "select"));
        assertEquals("已收到卡片激活结果", c.tasks.text);
        assertFalse(c.tasks.pending);
        idle(3500);
        assertTrue(c.tasks.visible());
        idle(1000);
        assertFalse(c.tasks.visible());
    }

    @Test
    public void timeoutDoesNotQueueMoreCallsAndLateReplyCannotReplaceResult() {
        Queue queue = new Queue();
        Handler main = new Handler(Looper.getMainLooper());
        AsyncLane lane = new AsyncLane(queue, main);
        List<String> events = new ArrayList<>();
        assertTrue(
                lane.submit(
                        1000,
                        () -> "late",
                        events::add,
                        e -> events.add("error"),
                        () -> events.add("timeout")));
        idle(1001);
        assertEquals(List.of("timeout"), events);
        assertTrue(lane.occupied());
        for (int i = 0; i < 20; i++)
            assertFalse(lane.submit(1000, () -> "duplicate", events::add, e -> {}, () -> {}));
        queue.run();
        assertFalse(lane.occupied());
        assertEquals(List.of("timeout"), events);
        lane.submit(1000, () -> "next", events::add, e -> {}, () -> {});
        queue.run();
        assertEquals(List.of("timeout", "next"), events);
    }

    @Test
    public void unrelatedResultCannotCompleteAnotherTaskOrDisappearOnSnapshot() {
        UiTasks tasks = new UiTasks(new Handler(Looper.getMainLooper()), () -> {});
        long a = tasks.begin("root", "正在等待 Root"), b = tasks.begin("refresh", "正在刷新");
        tasks.finish("refresh", b, "卡片已刷新");
        assertTrue(tasks.active("root"));
        assertFalse(tasks.pending);
        idle(3000);
        assertTrue(tasks.visible());
        tasks.finish("root", a, "Root 权限可用");
        idle(3500);
        assertEquals("Root 权限可用", tasks.text);
        assertTrue(tasks.visible());
        assertEquals(-1, tasks.begin("verify", "正在核验") < 0 ? -1 : tasks.begin("verify", "正在核验"));
    }

    @Test
    public void cardButtonPaddingAndAttachedClickMotionSurviveThirtyRebindings() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity a = life.get();
            a.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", "dark").commit();
            UiRedesignTest.setDemo(a);
            a.navigate("cards", false);
            UiRedesignTest.capture(a, "072-dark-before");
            ProbeController c = ((ProbeApp) a.getApplication()).controller();
            ScrollView scroll = (ScrollView) field(a, "scroll");
            LinearLayout row = scroll.findViewWithTag("card:A000000002");
            Button button = (Button) row.getChildAt(row.getChildCount() - 1);
            int initial = button.getWidth();
            for (int i = 0; i < 30; i++) {
                c.snapshot.putString("eventAid", i % 2 == 0 ? "A000000002" : "A000000001");
                c.snapshot.putLong("eventTime", 1000 + i);
                render(a);
                UiRedesignTest.capture(a, "072-dark-rebound");
                assertSame(
                        button,
                        ((LinearLayout) scroll.findViewWithTag("card:A000000002")).getChildAt(2));
                assertEquals(Ui.dp(a, 14), button.getPaddingLeft());
                assertEquals(initial, button.getWidth());
                assertTrue(button.getWidth() >= Ui.dp(a, 64));
            }
            int[] taps = {0};
            Ui.click(button, () -> taps[0]++);
            button.performClick();
            assertTrue(button.getScaleX() < 1);
            idle(200);
            assertEquals(1f, button.getScaleX(), .001f);
            assertEquals(1, taps[0]);
        }
    }

    @Test
    public void cardMorphOnlyRunsOnAidChangeAndDoesNotDetachHero() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity a = life.get();
            UiRedesignTest.setDemo(a);
            a.navigate("cards", false);
            UiRedesignTest.capture(a, "072-card-before");
            ScrollView scroll = (ScrollView) field(a, "scroll");
            CardHero hero = scroll.findViewWithTag("current-card");
            ProbeController c = ((ProbeApp) a.getApplication()).controller();
            c.snapshot.putString("eventAid", "A000000002");
            c.snapshot.putLong("eventTime", 1000);
            render(a);
            assertTrue(hero.transitioning());
            assertEquals(1f, scroll.getAlpha(), 0);
            assertSame(hero, scroll.findViewWithTag("current-card"));
            idle(280);
            assertFalse(hero.transitioning());
            c.message = "status";
            render(a);
            assertFalse(hero.transitioning());
            UiRedesignTest.capture(a, "072-card-after");
        }
    }

    @Test
    public void allPrimaryRoutesRemoveBackAndEdgeDockMorphStaysContinuous() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity a = life.get();
            UiRedesignTest.setDemo(a);
            a.navigate("settings", false);
            UiRedesignTest.capture(a, "072-settings");
            View selector = (View) field(a, "selector");
            float left = selector.getTranslationX();
            a.navigate("diagnostics", true);
            assertEquals(left, selector.getTranslationX(), 2);
            assertEquals(2, ((FrameLayout) field(a, "host")).getChildCount());
            idle(300);
            UiRedesignTest.capture(a, "072-diagnostics");
            assertEquals(View.VISIBLE, ((View) field(a, "dockBack")).getVisibility());
            for (String route : List.of("settings", "cards", "learning", "settings")) {
                a.navigate(route, true);
                idle(300);
                assertEquals(View.GONE, ((View) field(a, "dockBack")).getVisibility());
                assertEquals(1, ((FrameLayout) field(a, "host")).getChildCount());
                assertEquals(0, ((ArrayDeque<?>) field(a, "back")).size());
            }
            a.navigate("diagnostics", true);
            idle(40);
            a.navigate("cards", true);
            idle(40);
            a.navigate("learning", true);
            idle(350);
            assertEquals(1, ((FrameLayout) field(a, "host")).getChildCount());
            assertEquals(View.GONE, ((View) field(a, "dockBack")).getVisibility());
        }
    }

    @Test
    public void powerChooserFeedbackPersistsDuringUpdatesAndMainFeedbackIsOutsideScroll()
            throws Exception {
        try (var life = Robolectric.buildActivity(CardActivity.class).create().visible()) {
            CardActivity a = life.get();
            UiRedesignTest.setDemo(a);
            ProbeController c = ((ProbeApp) a.getApplication()).controller();
            long id = c.tasks.begin("select", "正在切换到小区");
            render(a);
            UiRedesignTest.capture(a, "072-chooser-progress");
            FeedbackBar bar = (FeedbackBar) field(a, "feedback");
            assertEquals(View.VISIBLE, bar.getVisibility());
            c.tasks.finish("select", id, "已收到卡片激活结果");
            render(a);
            for (int i = 0; i < 10; i++) {
                idle(200);
                render(a);
                assertEquals(View.VISIBLE, bar.getVisibility());
            }
            UiRedesignTest.capture(a, "072-chooser-result");
        }
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity a = life.get();
            UiRedesignTest.setDemo(a);
            a.navigate("diagnostics", false);
            ProbeController c = ((ProbeApp) a.getApplication()).controller();
            c.tasks.begin("clearLearning", "正在清空学习数据");
            render(a);
            UiRedesignTest.capture(a, "072-diagnostics-progress");
            FeedbackBar bar = (FeedbackBar) field(a, "feedback");
            assertNotSame(field(a, "host"), bar.getParent());
            assertEquals(View.VISIBLE, bar.getVisibility());
        }
    }

    @Test
    public void nativeMaterialNeverErasesControlPadding() {
        HyperMaterial.testBackend(
                new HyperMaterial.Backend() {
                    public void enable(View v, int r, boolean d) {}

                    public void clear(View v) {}
                });
        HyperMaterial.testSystemReader(Runnable::run, c -> new HyperMaterial.SystemState(true, 0));
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity a = life.get();
            android.provider.Settings.Secure.putInt(
                    a.getContentResolver(), "background_blur_enable", 1);
            Button button = Ui.actionButton(a, "refresh", "刷新", () -> {});
            int left = button.getPaddingLeft();
            a.setContentView(button);
            life.visible();
            for (int i = 0; i < 20; i++) {
                a.getSharedPreferences(Ui.PREFS, 0)
                        .edit()
                        .putBoolean("material", i % 2 == 0)
                        .commit();
                HyperMaterial.refresh(button);
                idle(32);
                assertEquals(left, button.getPaddingLeft());
                assertTrue(left >= Ui.dp(a, 45));
            }
        } finally {
            HyperMaterial.testBackend(null);
        }
    }

    @Test
    public void automaticActivationAnimatesPowerChooserWithoutClickingAnything() throws Exception {
        try (var life = Robolectric.buildActivity(CardActivity.class).create().visible()) {
            CardActivity a = life.get();
            UiRedesignTest.setDemo(a);
            render(a);
            UiRedesignTest.capture(a, "072-auto-before");
            ProbeController c = ((ProbeApp) a.getApplication()).controller();
            CardHero hero = ((View) field(a, "root")).findViewWithTag("current-card");
            UiState.child(UiState.child(c.snapshot, "control"), "last")
                    .putString("source", "automatic");
            c.snapshot.putString("eventAid", "A000000002");
            c.snapshot.putLong("eventTime", 1500);
            render(a);
            assertTrue(hero.transitioning());
            assertSame(hero, ((View) field(a, "root")).findViewWithTag("current-card"));
            idle(280);
            assertFalse(hero.transitioning());
            UiRedesignTest.capture(a, "072-auto-after");
            assertNotNull(UiRedesignTest.findText(hero, "小区"));
        }
    }

    @Test
    public void sceneShowsCellProtocolAndPositionsAndDistinguishesUnknownFromZero()
            throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity a = life.get();
            UiRedesignTest.setDemo(a);
            a.navigate("learning", false);
            UiRedesignTest.capture(a, "072-learning-all-signals");
            View root = a.getWindow().getDecorView();
            assertNotNull(UiRedesignTest.findText(root, "基站 · 1"));
            assertNotNull(UiRedesignTest.findText(root, "读卡器 · 已接入"));
            assertNull(UiRedesignTest.findText(root, "定位 · 已开启"));
            ProbeController c = ((ProbeApp) a.getApplication()).controller();
            Bundle smart = UiState.child(c.snapshot, "smart");
            smart.remove("cellCount");
            smart.putBoolean("wifiEnabled", false);
            render(a);
            assertNotNull(UiRedesignTest.findText(root, "基站 · 待采集"));
            assertNotNull(UiRedesignTest.findText(root, "Wi-Fi · 已关闭"));
            smart.putInt("cellCount", 0);
            render(a);
            assertNotNull(UiRedesignTest.findText(root, "基站 · 0"));
            a.navigate("learning_detail", false);
            UiRedesignTest.capture(a, "072-learning-detail-signals");
            assertNotNull(UiRedesignTest.findText(root, "读卡器协议模板 · 4 份"));
            smart.putBoolean("locationEnabled", true);
            render(a);
            assertNotNull(UiRedesignTest.findText(root, "定位 · 已开启"));
            assertNotNull(UiRedesignTest.findText(root, "小米位置 · 3 处"));
        }
    }

    @Test
    public void learningExpandsInlineWithoutDockBackAndButtonsShareOneRow() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity a = life.get();
            UiRedesignTest.setDemo(a);
            a.navigate("learning", false);
            UiRedesignTest.capture(a, "072-inline-collapsed");
            ScrollView scroll = (ScrollView) field(a, "scroll");
            View link = UiRedesignTest.findText(a.getWindow().getDecorView(), "查看学习详情");
            ((View) link.getParent()).performClick();
            idle(260);
            UiRedesignTest.capture(a, "072-inline-expanded");
            assertSame(scroll, field(a, "scroll"));
            assertEquals("learning", field(a, "page"));
            assertEquals(View.GONE, ((View) field(a, "dockBack")).getVisibility());
            View refresh = UiRedesignTest.findText(a.getWindow().getDecorView(), "刷新环境"),
                    learn = UiRedesignTest.findText(a.getWindow().getDecorView(), "补充现场学习");
            assertSame(refresh.getParent(), learn.getParent());
            assertEquals(
                    LinearLayout.HORIZONTAL, ((LinearLayout) refresh.getParent()).getOrientation());
            ((View) UiRedesignTest.findText(a.getWindow().getDecorView(), "收起学习详情").getParent())
                    .performClick();
            idle(250);
            assertSame(scroll, field(a, "scroll"));
            assertNull(UiRedesignTest.findText(a.getWindow().getDecorView(), "随日常刷卡，逐步熟悉现场"));
        }
    }

    @Test
    public void bannerArtSurvivesNativeMaterialBothEnabledAndDisabled() throws Exception {
        HyperMaterial.testBackend(
                new HyperMaterial.Backend() {
                    public void enable(View v, int r, boolean d) {}

                    public void clear(View v) {}
                });
        HyperMaterial.testSystemReader(Runnable::run, c -> new HyperMaterial.SystemState(true, 0));
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity a = life.get();
            android.provider.Settings.Secure.putInt(
                    a.getContentResolver(), "background_blur_enable", 1);
            View banner = Ui.banner(a, "fingerprint", "正在积累经验", "数据仅保存在本机", null);
            a.setContentView(banner);
            life.visible();
            for (boolean enabled : new boolean[] {true, false, true}) {
                a.getSharedPreferences(Ui.PREFS, 0).edit().putBoolean("material", enabled).commit();
                HyperMaterial.refresh(banner);
                idle(32);
                assertTrue(banner.getBackground() instanceof Ui.BannerSurface);
                assertEquals(enabled, ((Ui.BannerSurface) banner.getBackground()).nativeLayer);
                UiRedesignTest.capture(a, "072-banner-" + enabled);
            }
        } finally {
            HyperMaterial.testBackend(null);
        }
    }
}
