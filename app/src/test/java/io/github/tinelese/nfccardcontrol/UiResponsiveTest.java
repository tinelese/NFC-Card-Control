package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.content.res.Configuration;
import android.graphics.Rect;
import android.view.*;
import android.widget.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

import java.lang.reflect.Field;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class UiResponsiveTest {
    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    public void narrowPhone() throws Exception {
        verify("narrow", 1f);
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xhdpi")
    public void enlargedDisplayAndFont() throws Exception {
        verify("display-large", 1.3f);
    }

    @Test
    public void maximumFont() throws Exception {
        verify("font-200", 2f);
    }

    @Test
    @Config(qualifiers = "w932dp-h412dp-land-xhdpi")
    public void landscape() throws Exception {
        verify("landscape", 1.3f);
    }

    @Test
    @Config(qualifiers = "w600dp-h960dp-xhdpi")
    public void wideWindow() throws Exception {
        verify("wide", 1.5f);
    }

    @Test
    @Config(qualifiers = "w412dp-h932dp-mdpi")
    public void lowerPixelDensity() throws Exception {
        verify("mdpi", 1f);
    }

    @Test
    @Config(qualifiers = "w412dp-h932dp-xxxhdpi")
    public void higherPixelDensity() throws Exception {
        verify("xxxhdpi", 1f);
    }

    private void verify(String profile, float scale) throws Exception {
        var resources = RuntimeEnvironment.getApplication().getResources();
        Configuration original = new Configuration(resources.getConfiguration());
        Configuration config = new Configuration(original);
        config.fontScale = scale;
        resources.updateConfiguration(config, resources.getDisplayMetrics());
        try (var life = Robolectric.buildActivity(MainActivity.class).create()) {
            MainActivity activity = life.get();
            UiRedesignTest.setDemo(activity);
            for (String route :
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
                activity.navigate(route, false);
                UiRedesignTest.capture(activity, profile + "-" + route);
                ViewGroup content = activity.findViewById(android.R.id.content);
                assertTextBounds(content, profile + "/" + route);
                if (route.equals("learning")) {
                    View link = UiRedesignTest.findText(content, "查看学习详情");
                    assertNotNull(link);
                    Field field = MainActivity.class.getDeclaredField("scroll");
                    field.setAccessible(true);
                    ScrollView page = (ScrollView) field.get(activity);
                    Rect bounds = new Rect();
                    link.getDrawingRect(bounds);
                    page.offsetDescendantRectToMyCoords(link, bounds);
                    assertTrue(
                            profile + " learning details stays accessible on first screen",
                            bounds.bottom <= page.getHeight());
                }
            }
            try (var cardLife = Robolectric.buildActivity(CardActivity.class).create()) {
                CardActivity card = cardLife.get();
                UiRedesignTest.setDemo(card);
                var render = CardActivity.class.getDeclaredMethod("render");
                render.setAccessible(true);
                render.invoke(card);
                var rootField = CardActivity.class.getDeclaredField("root");
                rootField.setAccessible(true);
                View root = (View) rootField.get(card);
                root.animate().cancel();
                root.setAlpha(1);
                root.setTranslationX(0);
                UiRedesignTest.capture(card, profile + "-chooser");
                assertTextBounds(card.findViewById(android.R.id.content), profile + "/chooser");
            }
        } finally {
            resources.updateConfiguration(original, resources.getDisplayMetrics());
        }
    }

    private void assertTextBounds(View view, String context) {
        if (view.getVisibility() == View.GONE) return;
        if (view instanceof TextView text && text.getText().length() > 0) {
            assertTrue(context + " has zero width: " + text.getText(), text.getWidth() > 0);
            int available =
                    text.getWidth()
                            - text.getCompoundPaddingLeft()
                            - text.getCompoundPaddingRight();
            assertTrue(context + " has no text space: " + text.getText(), available > 0);
            if (text.getLayout() != null && text.getEllipsize() == null) {
                for (int line = 0; line < text.getLineCount(); line++)
                    assertTrue(
                            context + " text exceeds width: " + text.getText(),
                            text.getLayout().getLineMax(line) <= available + 2);
                assertTrue(
                        context + " text exceeds height: " + text.getText(),
                        text.getLayout().getHeight()
                                <= text.getHeight()
                                        - text.getCompoundPaddingTop()
                                        - text.getCompoundPaddingBottom()
                                        + 2);
            }
        }
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++)
                assertTextBounds(group.getChildAt(i), context);
    }
}
