package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.content.ActivityNotFoundException;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;

/** Identity, local release notes and independent license reading positions. Cloud execution only. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class About099Test {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable command) { jobs.addLast(command); }
    }

    private ProbeApp app;
    private ProbeController controller, original;
    private Field controllerField;

    @Before public void setup() throws Exception {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        app = (ProbeApp) RuntimeEnvironment.getApplication();
        original = app.controller();
        controller = new ProbeController(app, new Queue(), new Queue(), new Queue(), new Queue(),
                new Queue(), new Queue(), new Queue(), new Queue(), new Queue(), new Queue(), new Queue());
        controller.snapshot = UiRedesignTest.demo();
        controller.connected = true;
        controllerField = ProbeApp.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        controllerField.set(app, controller);
        app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", "light")
                .putBoolean("material", true).commit();
        HyperMaterial.testBackend(new HyperMaterial.Backend() {
            @Override public void enable(View view, int radius, boolean dark) {}
            @Override public void clear(View view) {}
        });
        HyperMaterial.testSystemReader(new Queue(), context -> new HyperMaterial.SystemState(true, 0));
    }

    @After public void cleanup() throws Exception {
        HyperMaterial.testBackend(null);
        controllerField.set(app, original);
        RuntimeEnvironment.setFontScale(1f);
    }

    @Test public void bothThemesUseTheOriginalAppIconAndRetainTheThreeDockTabs() throws Exception {
        for (String theme : List.of("light", "dark")) {
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).commit();
            try (var life = activity(null)) {
                MainActivity activity = life.get();
                activity.navigate("about", false);
                frames(20);
                View body = body(activity);
                ImageView icon = body.findViewWithTag("about-app-icon");
                assertNotNull(icon);
                assertTrue(icon.getDrawable() instanceof BitmapDrawable);
                assertTrue("Reuse the packaged double-card artwork without replacing its pixels",
                        ((BitmapDrawable) icon.getDrawable()).getBitmap().sameAs(
                                BitmapFactory.decodeResource(activity.getResources(), R.drawable.ic_launcher_foreground)));
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, icon.getImportantForAccessibility());
                assertFalse(body.findViewWithTag("about-author").isClickable());
                for (String action : List.of("about-github", "about-release-toggle", "about-licenses")) {
                    View row = body.findViewWithTag(action);
                    assertTrue(action, row.isClickable());
                    assertTrue(action, row.isFocusable());
                    assertTrue(action, row.getHeight() >= Ui.dp(activity, 48));
                }
                LinearLayout tabs = (LinearLayout) field(activity, "tabs");
                assertEquals(3, tabs.getChildCount());
                assertTrue(tabs.getChildAt(2).isSelected());
                for (String label : List.of("卡片", "学习", "设置"))
                    assertNotNull(UiRedesignTest.findText(tabs, label));
                assertEquals(View.VISIBLE, ((View) field(activity, "dockBack")).getVisibility());
                UiRedesignTest.capture(activity, "099-about-" + theme);
            }
        }
    }

    @Test public void releaseNotesAreLocalAndKeepTheirExpansionAcrossUpdatesNavigationAndRecreation() throws Exception {
        String bundled;
        try (var input = app.getAssets().open("release-notes/" + BuildConfig.VERSION_NAME + ".txt")) {
            bundled = new String(input.readAllBytes(), StandardCharsets.UTF_8).strip();
        }
        Bundle saved = new Bundle();
        try (var life = activity(null)) {
            MainActivity activity = life.get();
            activity.navigate("about", false);
            assertNull(body(activity).findViewWithTag("about-release-text"));
            clickTag(activity, "about-release-toggle");
            assertEquals("about", field(activity, "page"));
            assertTrue(releaseBody(activity).expanded);
            assertEquals("版本说明，收起", body(activity).findViewWithTag("about-release-toggle").getContentDescription());
            TextView text = body(activity).findViewWithTag("about-release-text");
            assertEquals(bundled, text.getText().toString());
            assertTrue(text.isTextSelectable());
            assertNull("Bundled notes must not start an external activity", Shadows.shadowOf(activity).getNextStartedActivity());
            controller.connected = false;
            UiInteractions072Test.render(activity);
            frames(20);
            assertTrue(releaseBody(activity).expanded);
            clickTag(activity, "about-licenses");
            assertEquals("licenses", field(activity, "page"));
            ((View) field(activity, "dockBack")).performClick();
            frames(20);
            assertEquals("about", field(activity, "page"));
            assertTrue(releaseBody(activity).expanded);
            activity.onSaveInstanceState(saved);
            UiRedesignTest.capture(activity, "099-about-release-notes-light");
        }
        try (var life = activity(saved)) {
            MainActivity activity = life.get();
            assertEquals("about", field(activity, "page"));
            assertTrue(releaseBody(activity).expanded);
            assertEquals(bundled, ((TextView) body(activity).findViewWithTag("about-release-text")).getText().toString());
            clickTag(activity, "about-release-toggle");
            assertFalse(releaseBody(activity).expanded);
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                    releaseBody(activity).getImportantForAccessibility());
        }
    }

    @Test public void eachLicenseKeepsItsOwnOffsetAcrossCollapseNavigationAndRecreation() throws Exception {
        Bundle saved = new Bundle();
        int serviceY, interfaceY;
        try (var life = activity(null)) {
            MainActivity activity = life.get();
            activity.navigate("about", false);
            clickTag(activity, "about-licenses");
            clickText(activity, "libxposed Service");
            ScrollView service = legal(activity, "service");
            service.scrollTo(0, Ui.dp(activity, 210));
            serviceY = service.getScrollY();
            assertTrue(serviceY > 0);
            clickText(activity, "libxposed Interface");
            ScrollView second = legal(activity, "interface");
            second.scrollTo(0, Ui.dp(activity, 370));
            interfaceY = second.getScrollY();
            assertTrue(interfaceY > serviceY);
            assertEquals(serviceY, legal(activity, "service").getScrollY());
            clickText(activity, "libxposed Service");
            clickText(activity, "libxposed Service");
            assertEquals(serviceY, legal(activity, "service").getScrollY());
            assertEquals(interfaceY, legal(activity, "interface").getScrollY());
            ((View) field(activity, "dockBack")).performClick();
            frames(20);
            clickTag(activity, "about-licenses");
            assertEquals(serviceY, legal(activity, "service").getScrollY());
            assertEquals(interfaceY, legal(activity, "interface").getScrollY());
            activity.onSaveInstanceState(saved);
            assertEquals(serviceY, saved.getBundle("licenseScrollOffsets").getInt("service"));
            assertEquals(interfaceY, saved.getBundle("licenseScrollOffsets").getInt("interface"));
        }
        try (var life = activity(saved)) {
            MainActivity activity = life.get();
            assertEquals("licenses", field(activity, "page"));
            assertEquals(serviceY, legal(activity, "service").getScrollY());
            assertEquals(interfaceY, legal(activity, "interface").getScrollY());
            assertTrue(((ExpansionLayout) body(activity).findViewWithTag("license-body:service")).expanded);
            assertTrue(((ExpansionLayout) body(activity).findViewWithTag("license-body:interface")).expanded);
        }
    }

    @Test public void licenseRestoreBoundsOffsetsToKnownComponentsAndCurrentContent() throws Exception {
        Bundle saved = new Bundle(), positions = new Bundle();
        saved.putString("page", "licenses");
        saved.putStringArrayList("licenseExpanded", new ArrayList<>(List.of("service", "interface", "unknown")));
        positions.putInt("service", Integer.MAX_VALUE);
        positions.putInt("interface", -100);
        positions.putInt("unknown", 20);
        saved.putBundle("licenseScrollOffsets", positions);
        try (var life = activity(saved)) {
            MainActivity activity = life.get();
            ScrollView service = legal(activity, "service");
            assertTrue(service.getScrollY() > 0);
            assertTrue(service.getScrollY() < Integer.MAX_VALUE);
            assertFalse(service.canScrollVertically(1));
            assertEquals(0, legal(activity, "interface").getScrollY());
            Bundle clean = new Bundle();
            activity.onSaveInstanceState(clean);
            assertFalse(clean.getStringArrayList("licenseExpanded").contains("unknown"));
            assertFalse(clean.getBundle("licenseScrollOffsets").containsKey("unknown"));
        }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi")
    public void largeTextAndNarrowWidthKeepFullUrlAndReleaseNotesReadable() throws Exception {
        RuntimeEnvironment.setFontScale(1.5f);
        for (String theme : List.of("light", "dark")) {
            app.getSharedPreferences(Ui.PREFS, 0).edit().putString("theme", theme).commit();
            try (var life = activity(null)) {
                MainActivity activity = life.get();
                activity.navigate("about", false);
                clickTag(activity, "about-release-toggle");
                View page = body(activity);
                TextView url = (TextView) UiRedesignTest.findText(page, AboutUi.AUTHOR_URL);
                assertNotNull(url);
                assertNull(url.getEllipsize());
                assertTrue(url.getLineCount() > 1);
                assertReadable(page);
                UiRedesignTest.capture(activity, "099-about-large-font-" + theme);
            }
        }
    }

    @Test public void unavailableBrowserReportsFailureWithoutChangingTheLocalPage() {
        List<String> notices = new ArrayList<>();
        ContextWrapper noBrowser = new ContextWrapper(app) {
            @Override public void startActivity(Intent intent) {
                assertEquals(Intent.ACTION_VIEW, intent.getAction());
                assertEquals(AboutUi.AUTHOR_URL, intent.getDataString());
                throw new ActivityNotFoundException("No browser");
            }
        };
        LinearLayout page = Ui.column(noBrowser);
        new AboutUi(noBrowser, () -> {}).render(page, () -> fail("License action was not selected"), notices::add);
        assertTrue(page.findViewWithTag("about-github").performClick());
        assertEquals(List.of("未找到可打开网页的浏览器"), notices);
        assertFalse(((ExpansionLayout) page.findViewWithTag("about-release-body")).expanded);
    }

    @Test public void localPagesKeepTheirRenderKeyWhenLiveCardDataChanges() throws Exception {
        try (var life = activity(null)) {
            MainActivity activity = life.get();
            for (String page : List.of("about", "licenses")) {
                activity.navigate(page, false);
                frames(20);
                Object before = field(activity, "renderedPageKey");
                controller.connected = !controller.connected;
                controller.busy = !controller.busy;
                controller.snapshot.putString("eventAid", page);
                ((Runnable)field(activity, "observer")).run();
                assertEquals(before, field(activity, "renderedPageKey"));
            }
        }
    }

    private ActivityController<MainActivity> activity(Bundle saved) {
        var life = Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible();
        frames(20);
        return life;
    }

    private static Object field(Object owner, String name) throws Exception {
        return UiInteractions072Test.field(owner, name);
    }

    private static View body(MainActivity activity) throws Exception {
        return ((ScrollView) field(activity, "scroll")).getChildAt(0);
    }

    private static ExpansionLayout releaseBody(MainActivity activity) throws Exception {
        return body(activity).findViewWithTag("about-release-body");
    }

    private static ScrollView legal(MainActivity activity, String id) throws Exception {
        ScrollView legal = body(activity).findViewWithTag("license-scroll:" + id);
        assertNotNull(legal);
        return legal;
    }

    private static void clickTag(MainActivity activity, String tag) throws Exception {
        View target = body(activity).findViewWithTag(tag);
        assertNotNull(tag, target);
        assertTrue(target.performClick());
        frames(20);
    }

    private static void clickText(MainActivity activity, String label) throws Exception {
        View target = UiRedesignTest.findText(body(activity), label);
        while (target != null && !target.isClickable())
            target = target.getParent() instanceof View parent ? parent : null;
        assertNotNull(label, target);
        assertTrue(target.performClick());
        frames(20);
    }

    private static void frames(int count) {
        for (int i = 0; i < count; i++)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
    }

    private static void assertReadable(View view) {
        if (view.getVisibility() == View.GONE || view instanceof ExpansionLayout panel && !panel.expanded) return;
        if (view instanceof TextView text && text.length() > 0) {
            int width = text.getWidth() - text.getCompoundPaddingLeft() - text.getCompoundPaddingRight();
            assertTrue(text.getText().toString(), width > 0);
            assertNotNull(text.getLayout());
            for (int line = 0; line < text.getLineCount(); line++) {
                assertEquals(text.getText().toString(), 0, text.getLayout().getEllipsisCount(line));
                assertTrue(text.getText().toString(), text.getLayout().getLineMax(line) <= width + 2);
            }
            assertTrue(text.getText().toString(), text.getLayout().getHeight() <= text.getHeight()
                    - text.getCompoundPaddingTop() - text.getCompoundPaddingBottom() + 2);
        }
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) assertReadable(group.getChildAt(i));
    }
}
