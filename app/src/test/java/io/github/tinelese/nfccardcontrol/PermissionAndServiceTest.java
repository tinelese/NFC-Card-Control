package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.AlertDialog;
import android.content.Intent;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;

import org.junit.Test;
import org.junit.Before;
import org.junit.After;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowSettings;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class PermissionAndServiceTest {
    private ProbeApp app;
    private ProbeController original;
    private java.lang.reflect.Field owner;
    private final UiInteractions072Test.Queue permission = new UiInteractions072Test.Queue();

    @Before
    public void useControlledPermissionWorker() throws Exception {
        app = (ProbeApp) org.robolectric.RuntimeEnvironment.getApplication();
        original = app.controller();
        java.util.concurrent.Executor other = task -> {};
        ProbeController controller = new ProbeController(app, other, other, other, other, other,
                other, permission, other);
        owner = ProbeApp.class.getDeclaredField("controller");
        owner.setAccessible(true);
        owner.set(app, controller);
    }

    @After
    public void restoreController() throws Exception {
        owner.set(app, original);
    }

    @Test
    public void moduleDoesNotRequestWakePermissionOwnedByInjectedHosts() throws Exception {
        String[] permissions = app.getPackageManager().getPackageInfo(app.getPackageName(),
                android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions;
        assertFalse(java.util.Arrays.asList(permissions == null ? new String[0] : permissions)
                .contains("android.permission.WAKE_LOCK"));
    }

    @Test
    public void deniedPermissionShowsAnExplanationAndDoesNotStartAService() {
        ShadowSettings.setCanDrawOverlays(false);
        try (var lifecycle = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = lifecycle.get();
            findButton(activity.getWindow().getDecorView(), "开启悬浮窗").performClick();
            assertEquals(1, permission.jobs.size());
            permission.run();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            shadowOf(android.os.Looper.getMainLooper()).idle();
            assertNull(shadowOf(activity).getNextStartedService());
        }
    }

    @Test
    public void permissionActionOpensSystemSettingsForThisApp() {
        ShadowSettings.setCanDrawOverlays(false);
        try (var lifecycle = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = lifecycle.get();
            findButton(activity.getWindow().getDecorView(), "开启悬浮窗").performClick();
            assertEquals(1, permission.jobs.size());
            permission.run();
            ShadowAlertDialog.getLatestAlertDialog()
                    .getButton(AlertDialog.BUTTON_POSITIVE)
                    .performClick();
            shadowOf(android.os.Looper.getMainLooper()).idle();
            Intent intent = shadowOf(activity).getNextStartedActivity();
            assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, intent.getAction());
            assertEquals("package:io.github.tinelese.nfccardcontrol", intent.getDataString());
            assertNull(shadowOf(activity).getNextStartedService());
        }
    }

    @Test
    public void serviceStopsItselfIfOverlayPermissionWasRevoked() {
        ShadowSettings.setCanDrawOverlays(false);
        var lifecycle = Robolectric.buildService(OverlayService.class).create();
        assertTrue(shadowOf(lifecycle.get()).isStoppedBySelf());
        lifecycle.destroy();
        assertTrue(shadowOf(lifecycle.get()).isForegroundStopped());
        assertFalse(shadowOf(lifecycle.get()).isLastForegroundNotificationAttached());
    }

    @Test
    public void notificationStopActionRemovesForegroundService() {
        ShadowSettings.setCanDrawOverlays(true);
        var lifecycle = Robolectric.buildService(OverlayService.class).create();
        OverlayService service = lifecycle.get();
        assertFalse(shadowOf(service).isStoppedBySelf());
        assertNotNull(shadowOf(service).getLastForegroundNotification());
        service.onStartCommand(new Intent().setAction("STOP"), 0, 1);
        UiInteractions072Test.idle(180);
        assertTrue(shadowOf(service).isStoppedBySelf());
        lifecycle.destroy();
        assertTrue(shadowOf(service).isForegroundStopped());
        assertFalse(shadowOf(service).isLastForegroundNotificationAttached());
    }

    private static Button findButton(View view, String label) {
        if (view instanceof Button b && label.contentEquals(b.getText())) return b;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = findButton(group.getChildAt(i), label);
                if (found != null) return found;
            }
        return null;
    }
}
