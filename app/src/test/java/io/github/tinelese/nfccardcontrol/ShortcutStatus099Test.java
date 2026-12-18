package io.github.tinelese.nfccardcontrol;

import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import java.time.Duration;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class ShortcutStatus099Test {
    private EnvironmentProvider provider;
    private ContentObserver observer;
    private int requests;
    @Before public void setup() {
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean self) { requests++; }
        };
        RuntimeEnvironment.getApplication().getContentResolver().registerContentObserver(
            Uri.parse("content://" + EnvironmentProvider.AUTHORITY + "/shortcut"), false, observer);
        ShadowBinder.setCallingUid(Process.myUid());
    }
    @After public void finish() {
        RuntimeEnvironment.getApplication().getContentResolver().unregisterContentObserver(observer);
        ShadowBinder.setCallingUid(Process.myUid());
    }
    private Bundle read() { return provider.call("shortcutStatus", null, null); }
    private void drain() { shadowOf(Looper.getMainLooper()).idle(); }
    @Test public void emptyStatusRequestsOneFreshSystemReportWithoutBackgroundPolling() {
        assertTrue(read().isEmpty()); drain(); assertEquals(1, requests);
        for (int i=0; i<100; i++) assertTrue(read().isEmpty());
        drain(); assertEquals(1, requests);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6));
        assertEquals("Elapsed time alone must not wake the system", 1, requests);
        read(); drain(); assertEquals(2, requests);
        ShadowBinder.setCallingUid(Process.SYSTEM_UID);
        Bundle report = new Bundle(); report.putString("version", "0.9.9"); report.putBoolean("enabled", true);
        provider.call("shortcutStatus", null, report);
        ShadowBinder.setCallingUid(Process.myUid());
        assertTrue(read().getBoolean("enabled"));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6)); read(); drain();
        assertEquals(2, requests);
    }
    @Test public void providerRecreationDoesNotPretendTheOldReportIsStillCurrent() {
        ShadowBinder.setCallingUid(Process.SYSTEM_UID);
        Bundle report = new Bundle(); report.putLong("redirects", 9);
        provider.call("shortcutStatus", null, report);
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        ShadowBinder.setCallingUid(Process.myUid());
        assertTrue(read().isEmpty()); drain(); assertEquals(1, requests);
    }
    @Test public void foreignReadsCannotTriggerSystemWorkAndSystemReadsDoNotLoop() {
        ShadowBinder.setCallingUid(23456);
        assertThrows(SecurityException.class, this::read); drain(); assertEquals(0, requests);
        ShadowBinder.setCallingUid(Process.SYSTEM_UID);
        assertTrue(read().isEmpty()); drain(); assertEquals(0, requests);
        ShadowBinder.setCallingUid(Process.myUid()); read(); drain(); assertEquals(1, requests);
    }
}
