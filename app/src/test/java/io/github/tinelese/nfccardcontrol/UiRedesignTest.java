package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.Activity;
import android.graphics.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

import java.io.*;
import java.lang.reflect.*;
import java.util.ArrayList;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class UiRedesignTest {
    static Bundle demo() {
        Bundle b = new Bundle();
        b.putString("code", "OK");
        b.putString("generation", "test");
        ArrayList<Bundle> cards = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Bundle card = new Bundle();
            card.putString("aid", i == 0 ? "A000000001" : "A000000002");
            card.putString("name", i == 0 ? "公司" : "小区");
            card.putBoolean("canSwipe", true);
            card.putBoolean("independent", true);
            cards.add(card);
        }
        b.putParcelableArrayList("cards", cards);
        b.putString("eventAid", "A000000001");
        b.putString("eventOperation", "ENABLE_PAY");
        b.putInt("eventResult", 0);
        b.putLong("eventTime", 500);
        b.putString("defaultAid", "A000000002");
        b.putBoolean("simpleSwipeKnown", true);
        b.putBoolean("simpleSwipeEnabled", true);
        Bundle s = new Bundle();
        s.putBoolean("enabled", true);
        s.putInt("settledSamples", 15);
        s.putInt("pendingGroups", 4);
        s.putInt("browserRadioCount", 15);
        s.putInt("browserProtocolCount", 4);
        s.putInt("browserPendingCount", 4);
        s.putLong("learningGeneration", 1);
        s.putInt("unsettledSamples", 2);
        s.putInt("signals", 3);
        s.putLong("age", 1000);
        s.putString("learning", "等待更多独立观察");
        s.putString(
                "learningTrace",
                "1530s #1 公司 · OBSERVATION · 当前现场独立证据 1/2\n"
                        + "1550s #2 小区 · DIRECTED_OBSERVATION · 换卡关联已记录\n"
                        + "1590s #3 公司 · OBSERVATION · 已形成现场关联");
        s.putBoolean("locationEnabled", false);
        s.putInt("wifiSignals", 2);
        s.putInt("bluetoothSignals", 1);
        s.putInt("cellCount", 1);
        s.putLong("cellAge", 18000);
        s.putString("readerVersion", BuildConfig.VERSION_NAME);
        s.putInt("readerProfiles", 4);
        s.putInt("fences", 3);
        s.putBoolean("collectorConnected", true);
        s.putBoolean("wifiEnabled", true);
        s.putBoolean("bluetoothEnabled", true);
        ArrayList<Bundle> learningRows = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Bundle row = new Bundle();
            row.putString("id", "observation:demo-" + i);
            row.putString("kind", "radio");
            row.putString("status", "active");
            row.putLong("revision", 1);
            row.putString("name", i == 1 ? "小区" : "公司");
            row.putString("summary", i == 0 ? "等待更多独立观察" : i == 1 ? "已记录换卡关联" : "现场特征已更新");
            row.putString("detail", row.getString("summary"));
            row.putLong("wall", System.currentTimeMillis() - (3 - i) * 360000);
            learningRows.add(row);
        }
        s.putParcelableArrayList("learningRows", learningRows);
        b.putBundle("smart", s);
        Bundle last = new Bundle();
        last.putString("aid", "A000000001");
        last.putString("stage", "SERVICE_ACCEPTED");
        last.putString("source", "automatic");
        last.putString("decisionSource", "读卡器协议候选");
        last.putLong("startedElapsed", 100);
        last.putLong("executeAt", 108);
        last.putLong("nativeActivationAt", 474);
        last.putLong("serviceReturnedAt", 534);
        last.putBoolean("chipReadSkipped", true);
        Bundle control = new Bundle();
        control.putBundle("last", last);
        b.putBundle("control", control);
        Bundle targets = new Bundle();
        for (String key :
                new String[] {
                    "system", "com.android.nfc", "com.miui.tsmclient", "com.miui.tsmclient:daemon"
                }) targets.putString(key, "已加载");
        b.putBundle("injectionUi", targets);
        return b;
    }

    @Test
    public void cachedDefaultAndServiceAcceptanceNeverBecomeActivationOrDoorSuccess() {
        Bundle b = demo();
        b.remove("eventAid");
        assertTrue(UiState.current(b).status().contains("待确认"));
        assertFalse(UiState.current(b).status().contains("已激活"));
        assertEquals("服务已接受", UiState.stage("SERVICE_ACCEPTED"));
    }

    @Test
    public void nativeActivationBeatsStalePageAndDefault() {
        Bundle b = demo();
        b.putString("selectedAid", "A000000002");
        assertEquals("公司", UiState.current(b).name());
        assertEquals("已激活", UiState.current(b).status());
    }
    @Test public void cardListRefreshDistinguishesAidAndNameBoundaries() {
        Bundle first = new Bundle(); first.putString("aid", "A000000001"); first.putString("name", "AB公司");
        Bundle changed = new Bundle(first); changed.putString("aid", "A000000001AB"); changed.putString("name", "公司");
        StringBuilder a = new StringBuilder(), b = new StringBuilder(), copy = new StringBuilder();
        UiState.appendCardListKey(a, java.util.List.of(first));
        UiState.appendCardListKey(b, java.util.List.of(changed));
        UiState.appendCardListKey(copy, java.util.List.of(new Bundle(first)));
        assertNotEquals(a.toString(), b.toString()); assertEquals(a.toString(), copy.toString());
    }

    @Test public void diagnosticKeyDistinguishesFieldBoundariesListBoundariesAndTypes() {
        Bundle a = new Bundle(), b = new Bundle();
        a.putString("a", "x;b=y"); b.putString("a", "x"); b.putString("b", "y");
        assertNotEquals(UiState.stableKey(a), UiState.stableKey(b));
        a.clear(); b.clear();
        a.putStringArrayList("values", new ArrayList<>(java.util.List.of("ab", "c")));
        b.putStringArrayList("values", new ArrayList<>(java.util.List.of("a", "bc")));
        assertNotEquals(UiState.stableKey(a), UiState.stableKey(b));
        a.putInt("values", 1); b.putString("values", "1");
        assertNotEquals(UiState.stableKey(a), UiState.stableKey(b));
        a.putIntArray("values", new int[]{1, 2}); b.putIntArray("values", new int[]{1, 2});
        assertEquals(UiState.stableKey(a), UiState.stableKey(b));
    }

    @Test public void fullDetailsKeepIncomingRadioRowsWhileResolvingNewerReaderReference() {
        Bundle fresh = new Bundle(), cached = new Bundle(), wifi = new Bundle(), oldWifi = new Bundle(), reader = new Bundle();
        wifi.putString("kind", "wifi"); wifi.putInt("count", 4);
        oldWifi.putString("kind", "wifi"); oldWifi.putInt("count", 1); reader.putString("kind", "reader");
        fresh.putParcelableArrayList("clues", new ArrayList<>(java.util.List.of(wifi)));
        fresh.putLong("protocolHistoryGeneration", 1); fresh.putLong("protocolHistoryRevision", 1);
        fresh.putBoolean("detailComplete", false); fresh.putString("detailError", "现场读取不完整");
        cached.putLong("protocolHistoryGeneration", 1); cached.putLong("protocolHistoryRevision", 2);
        cached.putString("protocolRefId", "r2");
        cached.putParcelableArrayList("clues", new ArrayList<>(java.util.List.of(oldWifi, reader)));
        Bundle result = UiState.currentMetadata(fresh, cached, true);
        assertEquals("r2", result.getString("protocolRefId"));
        assertEquals(java.util.List.of(wifi, reader), UiState.rows(result, "clues"));
        assertFalse(result.getBoolean("detailComplete")); assertEquals("现场读取不完整", result.getString("detailError"));
        cached.remove("protocolRefId"); cached.remove("clues");
        assertEquals(java.util.List.of(wifi), UiState.rows(UiState.currentMetadata(fresh, cached, true), "clues"));
    }

    @Test public void removedCardEvidenceFallsThroughToAnExistingCardWithoutConfirmation() {
        Bundle b = demo(), control = b.getBundle("control");
        UiState.rows(b, "cards").remove(0);
        control.putString("confirmedAid", "A000000001"); control.putLong("confirmedAt", 900);
        b.getBundle("smart").putString("actualAid", "A000000001");
        assertEquals("小区", UiState.current(b).name());
        assertEquals("默认卡 · 待确认", UiState.current(b).status());
        b.putString("defaultAid", "A000000001"); b.putString("selectedAid", "A000000002");
        assertEquals("页面选中 · 待确认", UiState.current(b).status());
        b.remove("selectedAid"); assertEquals("", UiState.current(b).aid());
    }

    @Test public void failedOrUnrelatedWalletEventsPreserveSuccessfulActivation() {
        Bundle b = demo(), last = UiState.child(b.getBundle("control"), "last");
        last.putString("generation", "test"); last.putString("aid", "A000000002");
        last.putLong("nativeActivationAt", 600); last.putLong("nativeActivationResult", 0);
        last.putLong("nativeDeactivationAt", 700); last.putLong("nativeDeactivationResult", 2);
        b.putLong("eventTime", 800); b.putInt("eventResult", 2);
        assertEquals("小区", UiState.current(b).name()); assertEquals("已激活", UiState.current(b).status());
        b.putString("eventOperation", "DISABLE_PAY"); b.putInt("eventResult", 0);
        assertEquals("已激活", UiState.current(b).status());
        b.putString("eventAid", "A000000002");
        assertEquals("默认卡 · 待确认", UiState.current(b).status());
        b.putLong("eventTime", 600);
        assertEquals("默认卡 · 待确认", UiState.current(b).status());
    }

    @Test public void liveChipConfirmationSurvivesClearedDiagnosticsUntilAConflictingSuccess() {
        Bundle b = demo(), control = b.getBundle("control"); control.remove("last");
        String aid = "A000000002";
        control.putString("confirmedAid", aid); control.putLong("confirmedAt", 1000);
        b.putLong("eventTime", 1200); b.putString("eventOperation", "DISABLE_PAY");
        b.putString("eventAid", aid); b.putInt("eventResult", 2);
        assertEquals(aid, UiState.current(b).aid()); assertEquals("已确认激活", UiState.current(b).status());
        b.putInt("eventResult", 0); assertNotEquals("已确认激活", UiState.current(b).status());
        b.putString("eventAid", "A000000001"); b.putString("eventOperation", "ENABLE_PAY");
        assertEquals("A000000001", UiState.current(b).aid()); assertEquals("已激活", UiState.current(b).status());
        control.putString("confirmedAid", ""); b.remove("eventAid");
        Bundle stale = new Bundle(); stale.putString("aid", aid); stale.putString("generation", b.getString("generation"));
        stale.putString("stage", "VERIFIED"); stale.putLong("chipReadAt", 1400); control.putBundle("last", stale);
        assertNotEquals("已确认激活", UiState.current(b).status());
    }

    @Test
    public void deactivationAndOldGenerationCannotPresentOldVerificationAsCurrent() {
        Bundle b = demo();
        b.putString("eventOperation", "DISABLE_PAY");
        Bundle last = UiState.child(UiState.child(b, "control"), "last");
        last.putString("stage", "VERIFIED");
        last.putString("generation", "old");
        last.putLong("chipReadAt", 600);
        assertTrue(UiState.current(b).status().contains("待确认"));
    }

    @Test
    public void settingsHaveDefaultMaterialButNoImmersionSwitch() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create()) {
            MainActivity a = life.get();
            setDemo(a);
            a.navigate("settings", false);
            assertTrue(Ui.material(a));
            assertNull(findText(a.getWindow().getDecorView(), "沉浸式手势区域"));
            assertNotNull(findText(a.getWindow().getDecorView(), "高级材质"));
            assertNull(findText(a.getWindow().getDecorView(), "默认开启"));
            assertFalse(a.getWindow().isNavigationBarContrastEnforced());
        }
    }

    @Test
    public void ordinaryCardPageStaysSecureAndRejectsCommandsInIntent() throws Exception {
        try (var life =
                Robolectric.buildActivity(
                                CardActivity.class,
                                new android.content.Intent()
                                        .putExtra("aid", "A000000002")
                                        .putExtra("select", true))
                        .create()) {
            CardActivity a = life.get();
            assertTrue(
                    (a.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)
                            != 0);
            assertFalse(((ProbeApp) a.getApplication()).controller().busy);
            setDemo(a);
            Method render = CardActivity.class.getDeclaredMethod("render");
            render.setAccessible(true);
            render.invoke(a);
            Field root = CardActivity.class.getDeclaredField("root");
            root.setAccessible(true);
            View body = (View) root.get(a);
            body.animate().cancel();
            body.setAlpha(1);
            body.setTranslationX(0);
            capture(a, "independent-chooser");
        }
    }

    @Test
    public void allPagesRenderInBothThemesAndEmptyState() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create()) {
            MainActivity a = life.get();
            setDemo(a);
            for (String page :
                    new String[] {
                        "cards",
                        "learning",
                        "settings",
                        "diagnostics",
                        "learning_detail",
                        "timeline",
                        "about",
                        "licenses",
                        "raw"
                    }) {
                a.navigate(page, false);
                capture(a, "light-" + page);
            }
            a.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", "dark").commit();
            try (var darkLife = Robolectric.buildActivity(MainActivity.class).create()) {
                MainActivity dark = darkLife.get();
                setDemo(dark);
                dark.navigate("cards", false);
                capture(dark, "dark-cards");
                dark.navigate("learning", false);
                capture(dark, "dark-learning");
                dark.navigate("settings", false);
                capture(dark, "dark-settings");
            }
            a.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", "light").commit();
            ProbeController c = ((ProbeApp) a.getApplication()).controller();
            c.snapshot = new Bundle();
            c.connected = false;
            a.navigate("cards", false);
            capture(a, "empty-cards");
            assertNotNull(findText(a.getWindow().getDecorView(), "等待卡片连接"));
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    public void largeFontNavigationAndDetailsRemainScrollable() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create()) {
            MainActivity a = life.get();
            setDemo(a);
            android.content.res.Configuration cfg =
                    new android.content.res.Configuration(a.getResources().getConfiguration());
            cfg.fontScale = 1.6f;
            a.getResources().updateConfiguration(cfg, a.getResources().getDisplayMetrics());
            a.navigate("diagnostics", false);
            capture(a, "large-font-diagnostics");
            assertNull(findText(a.getWindow().getDecorView(), "复制诊断结果"));
            View report = findText(a.getWindow().getDecorView(), "查看完整诊断");
            assertNotNull(report);
            while (!report.isClickable()) report = (View) report.getParent();
            assertTrue(report.performClick());
            capture(a, "large-font-complete-diagnostics");
            assertNotNull(findText(a.getWindow().getDecorView(), "复制诊断结果"));
            a.navigate("learning", false);
            capture(a, "large-font-learning");
        }
    }

    static void setDemo(Activity a) {
        ProbeController c = ((ProbeApp) a.getApplication()).controller();
        c.snapshot = demo();
        c.connected = true;
        c.message = "";
        c.snapshotAt = android.os.SystemClock.elapsedRealtime();
    }

    @Test
    public void rapidDockNavigationAndLiveUpdatesSettleOnTheLatestPage() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().visible()) {
            MainActivity a = life.get();
            setDemo(a);
            a.navigate("cards", false);
            capture(a, "animation-start");
            a.navigate("learning", true);
            ProbeController controller = ((ProbeApp) a.getApplication()).controller();
            UiState.child(controller.snapshot, "smart").putInt("browserRadioCount", 16);
            Method render = MainActivity.class.getDeclaredMethod("render");
            render.setAccessible(true);
            render.invoke(a);
            a.navigate("settings", true);
            render.invoke(a);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                    .idleFor(java.time.Duration.ofMillis(400));
            capture(a, "animation-settled");
            assertNotNull(findText(a.getWindow().getDecorView(), "高级材质"));
            Field host = MainActivity.class.getDeclaredField("host");
            host.setAccessible(true);
            assertEquals(
                    "Only the destination remains after rapid tab switches",
                    1,
                    ((FrameLayout) host.get(a)).getChildCount());
            a.navigate("learning", false);
            capture(a, "animation-live-update");
            assertNotNull(findText(a.getWindow().getDecorView(), "16"));
        }
    }

    @Test
    public void dockLabelsAreCenteredAndDestinationMatchesSelectionWithoutAnimation()
            throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create()) {
            MainActivity a = life.get();
            setDemo(a);
            a.navigate("cards", false);
            capture(a, "navigation-cards");
            a.navigate("learning", false);
            capture(a, "navigation-learning");
            Field tabs = MainActivity.class.getDeclaredField("tabs");
            tabs.setAccessible(true);
            LinearLayout items = (LinearLayout) tabs.get(a);
            for (int i = 0; i < 3; i++) {
                LinearLayout item = (LinearLayout) items.getChildAt(i);
                TextView label = (TextView) item.getChildAt(2);
                assertEquals(Gravity.CENTER, label.getGravity());
                assertEquals(i == 1, item.isSelected());
            }
        }
    }

    @Test
    public void floatingWindowCanCollapseExpandAndClose() throws Exception {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
        ((ProbeApp) RuntimeEnvironment.getApplication()).controller().snapshot = demo();
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            OverlayService service = life.get();
            Field f = OverlayService.class.getDeclaredField("root");
            f.setAccessible(true);
            LinearLayout root = (LinearLayout) f.get(service);
            UiInteractions072Test.idle(260);
            captureWidget(root, "overlay-expanded", Ui.dp(service, 330));
            findDescription(root, "收起悬浮窗").performClick();
            UiInteractions072Test.idle(350);
            assertEquals(1, root.getChildCount());
            assertTrue(root.getChildAt(0) instanceof ImageView);
            captureWidget(root, "overlay-collapsed", Ui.dp(service, 60));
            root.getChildAt(0).performClick();
            UiInteractions072Test.idle(370);
            assertNotNull(findDescription(root, "关闭悬浮窗"));
            findDescription(root, "关闭悬浮窗").performClick();
            UiInteractions072Test.idle(180);
            assertTrue(org.robolectric.Shadows.shadowOf(service).isStoppedBySelf());
        } finally {
            life.destroy();
        }
    }

    @Test
    public void learningUsesRecordedTimesAndKeepsDetailsInsideScenePanel() throws Exception {
        Bundle b = demo();
        Bundle smart = UiState.child(b, "smart");
        assertEquals(3, UiState.learningRows(smart, 3).size());
        assertTrue(UiState.recordTime(UiState.learningRows(smart, 3).get(0)).contains(":"));
        smart.remove("learningRows");
        assertTrue(UiState.learningRows(smart, 1).isEmpty());
        assertEquals("本次运行", UiState.recordTime(new Bundle()));
        try (var life = Robolectric.buildActivity(MainActivity.class).create()) {
            MainActivity a = life.get();
            setDemo(a);
            a.navigate("learning", false);
            capture(a, "learning-final");
            View link = findText(a.getWindow().getDecorView(), "查看学习详情");
            assertNotNull(link);
            assertNotNull(findText((View) link.getParent().getParent(), "现场线索"));
            ViewGroup records =
                    (ViewGroup)
                            findText(a.getWindow().getDecorView(), "公司")
                                    .getParent()
                                    .getParent()
                                    .getParent();
            assertEquals(
                    "Three recent records fit the standard design viewport",
                    5,
                    records.getChildCount());
            Field sf = MainActivity.class.getDeclaredField("scroll");
            sf.setAccessible(true);
            ScrollView page = (ScrollView) sf.get(a);
            Rect area = new Rect();
            View scene = (View) link.getParent().getParent();
            scene.getDrawingRect(area);
            page.offsetDescendantRectToMyCoords(scene, area);
            assertTrue(
                    "The entire scene panel, including details and rounded bottom, must fit the"
                            + " default viewport",
                    area.bottom <= page.getHeight());
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xhdpi")
    public void compactLearningKeepsSceneAndDetailsVisibleWithFewerRecentRows() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create()) {
            MainActivity a = life.get();
            setDemo(a);
            a.navigate("learning", false);
            capture(a, "compact-learning");
            View link = findText(a.getWindow().getDecorView(), "查看学习详情");
            assertNotNull(link);
            View scene = (View) link.getParent().getParent();
            Field sf = MainActivity.class.getDeclaredField("scroll");
            sf.setAccessible(true);
            ScrollView page = (ScrollView) sf.get(a);
            Rect bounds = new Rect();
            scene.getDrawingRect(bounds);
            page.offsetDescendantRectToMyCoords(scene, bounds);
            assertTrue(
                    "Compact screen retains the complete details panel without shrinking text",
                    bounds.bottom <= page.getHeight());
            ((View) link.getParent()).performClick();
            UiInteractions072Test.idle(260);
            assertNotNull(findText(a.getWindow().getDecorView(), "收起学习详情"));
        }
    }

    @Test
    public void firstOverlayRequestRendersRealPermissionExplanation() throws Exception {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
        ProbeApp app = (ProbeApp) org.robolectric.RuntimeEnvironment.getApplication();
        ProbeController original = app.controller();
        UiInteractions072Test.Queue permission = new UiInteractions072Test.Queue();
        java.util.concurrent.Executor other = task -> {};
        ProbeController controller = new ProbeController(app, other, other, other, other, other,
                other, permission, other);
        java.lang.reflect.Field owner = ProbeApp.class.getDeclaredField("controller");
        owner.setAccessible(true);
        owner.set(app, controller);
        try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume()) {
            MainActivity a = life.get();
            setDemo(a);
            a.navigate("cards", false);
            findText(a.getWindow().getDecorView(), "开启悬浮窗").performClick();
            assertEquals(1, permission.jobs.size());
            permission.run();
            android.app.AlertDialog dialog =
                    org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertNotNull(dialog);
            captureWidget(dialog.getWindow().getDecorView(), "overlay-permission", Ui.dp(a, 350));
            dialog.dismiss();
        } finally {
            owner.set(app, original);
        }
    }

    static void captureWidget(View root, String name, int width) throws Exception {
        root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int height = root.getMeasuredHeight();
        root.layout(0, 0, width, height);
        assertTrue(height > 0);
        String path = System.getenv("NFC_UI_SHOTS");
        if (path == null) return;
        Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(image));
        try (FileOutputStream out = new FileOutputStream(prepareFile(path, name))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        image.recycle();
    }

    static File prepareFile(String directory, String name) {
        File file = new File(directory, name + ".png");
        file.getParentFile().mkdirs();
        return file;
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    public void clippedContentFadesAtScrollEdgesAndNavigationStaysOutsideTheFade()
            throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create()) {
            MainActivity a = life.get();
            setDemo(a);
            a.navigate("learning", false);
            capture(a, "fade-at-top");
            Field sf = MainActivity.class.getDeclaredField("scroll");
            sf.setAccessible(true);
            ScrollView scroll = (ScrollView) sf.get(a);
            assertTrue(scroll.isVerticalFadingEdgeEnabled());
            assertEquals(Ui.dp(a, 24), scroll.getVerticalFadingEdgeLength());
            assertTrue(scroll.canScrollVertically(1));
            assertFalse(scroll.canScrollVertically(-1));
            scroll.scrollTo(0, Ui.dp(a, 130));
            capture(a, "fade-in-middle");
            assertTrue(scroll.canScrollVertically(-1));
            scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
            capture(a, "fade-at-bottom");
            assertFalse(scroll.canScrollVertically(1));
            Field dockField = MainActivity.class.getDeclaredField("dock");
            dockField.setAccessible(true);
            View dock = (View) dockField.get(a);
            assertEquals(1f, dock.getAlpha(), 0f);
            assertNotSame(scroll, dock.getParent());
        }
    }

    static View findDescription(View v, String label) {
        if (label.contentEquals(v.getContentDescription() == null ? "" : v.getContentDescription()))
            return v;
        if (v instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findDescription(group.getChildAt(i), label);
                if (found != null) return found;
            }
        return null;
    }

    @Test
    public void newerControllerActivationSupersedesOlderWalletCallback() {
        Bundle b = demo();
        Bundle last = UiState.child(UiState.child(b, "control"), "last");
        last.putString("generation", "test");
        last.putString("aid", "A000000002");
        last.putLong("nativeActivationAt", 600);
        last.putLong("nativeActivationResult", 0);
        assertEquals("小区", UiState.current(b).name());
        assertEquals("已激活", UiState.current(b).status());
        b.putLong("eventTime", 700);
        b.putString("eventOperation", "DISABLE_PAY");
        b.putString("eventAid", "A000000002");
        assertTrue(UiState.current(b).status().contains("待确认"));
    }

    @Test
    public void acceptedRequestWithoutObservedActivationDoesNotReplaceCurrentCard() {
        Bundle b = demo();
        Bundle last = UiState.child(UiState.child(b, "control"), "last");
        last.putString("generation", "test");
        last.putString("aid", "A000000002");
        last.putLong("serviceReturnedAt", 700);
        assertEquals("公司", UiState.current(b).name());
    }

    static View findText(View v, String label) {
        if (v instanceof TextView t && label.contentEquals(t.getText())) return v;
        if (v instanceof ViewGroup g)
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findText(g.getChildAt(i), label);
                if (found != null) return found;
            }
        return null;
    }

    static void capture(Activity a, String name) throws Exception {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(250));
        ViewGroup content = a.findViewById(android.R.id.content);
        View root = content.getChildAt(0);
        int w =
                Math.round(
                        a.getResources().getConfiguration().screenWidthDp
                                * a.getResources().getDisplayMetrics().density);
        int h =
                Math.round(
                        a.getResources().getConfiguration().screenHeightDp
                                * a.getResources().getDisplayMetrics().density);
        root.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, w, h);
        root.dispatchApplyWindowInsets(
                new WindowInsets.Builder()
                        .setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 48, 0, 48))
                        .build());
        root.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, w, h);
        // Insets change the actual viewport; give its layout listener the same next frames
        // it receives on a device before judging fit or capturing the settled page.
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(32));
        root.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, w, h);
        assertTrue(root.getWidth() > 0);
        String path = System.getenv("NFC_UI_SHOTS");
        if (path != null) {
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            root.draw(new Canvas(b));
            File file = new File(path, name + ".png");
            file.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(file)) {
                assertTrue(b.compress(Bitmap.CompressFormat.PNG, 100, out));
            }
            b.recycle();
        }
    }
    @Test public void laterNativeDeactivationCannotResurrectOlderChipConfirmation() {
        Bundle b = demo(), control = b.getBundle("control"), last = control.getBundle("last");
        String aid = "A000000001";
        control.putString("confirmedAid",aid); control.putLong("confirmedAt",900);
        last.putString("generation","test"); last.putString("aid",aid);
        last.putLong("nativeDeactivationResult",0); last.putLong("nativeDeactivationAt",901);
        assertEquals("默认卡 · 待确认",UiState.current(b).status());
        last.putLong("nativeDeactivationResult",2);
        assertEquals("已确认激活",UiState.current(b).status());
        last.putLong("nativeDeactivationResult",0); last.putString("generation","older");
        assertEquals("已确认激活",UiState.current(b).status());
    }
    @Test public void laterSuccessfulNativeActivationSupersedesOnlyAnOlderConflictingConfirmation() {
        Bundle b = demo(), control = b.getBundle("control"), last = control.getBundle("last");
        control.putString("confirmedAid","A000000001"); control.putLong("confirmedAt",900);
        last.putString("generation","test"); last.putString("aid","A000000002");
        last.putLong("nativeActivationResult",0); last.putLong("nativeActivationAt",901);
        assertEquals("A000000002",UiState.current(b).aid()); assertEquals("已激活",UiState.current(b).status());
        last.putLong("nativeActivationAt",800); assertEquals("已确认激活",UiState.current(b).status());
        last.putLong("nativeActivationAt",999); last.putBoolean("superseded",true);
        assertEquals("已确认激活",UiState.current(b).status());
    }
}
