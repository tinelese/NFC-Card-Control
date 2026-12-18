package io.github.tinelese.nfccardcontrol;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;

/** Restore the real editor route without launching the external photo picker. */
final class AppearanceTestHost {
    static ActivityController<MainActivity> create(Bundle state) {
        if (!state.containsKey("page")) {
            Bundle saved = new Bundle();
            saved.putString("page", CardAppearanceUi.PAGE);
            saved.putBundle("appearance", state);
            state = saved;
        }
        return Robolectric.buildActivity(MainActivity.class).create(state);
    }

    static View scroll(Activity activity) {
        try {
            var field = MainActivity.class.getDeclaredField("scroll");
            field.setAccessible(true);
            return (View) field.get(activity);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
}
