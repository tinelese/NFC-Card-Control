package io.github.tinelese.nfccardcontrol;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class DiagnosticExportAdmissionTest {
    @Test public void unavailableWorkerReportsFailureAndCanExportAfterRecovery() {
        var main = new Handler(Looper.getMainLooper());
        var tasks = new UiTasks(main, () -> {});
        var jobs = new ArrayDeque<Runnable>();
        boolean[] unavailable = {true};
        Executor worker = job -> {
            if (unavailable[0]) throw new NoClassDefFoundError("export worker dependency");
            jobs.add(job);
        };
        var export = new DiagnosticExport(RuntimeEnvironment.getApplication(), tasks, main, worker);
        try (var life = Robolectric.buildActivity(Activity.class).setup()) {
            export.start(life.get(), "frozen report");
            assertFalse(tasks.active("diagnosticExport"));
            assertEquals("诊断文本准备失败，请重试", tasks.text);
            assertNull(shadowOf(life.get()).getNextStartedActivityForResult());
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30001));
            assertFalse(tasks.active("diagnosticExport"));
            unavailable[0] = false;
            export.start(life.get(), "retry report");
            assertTrue(tasks.active("diagnosticExport"));
            jobs.remove().run(); shadowOf(Looper.getMainLooper()).idle();
            var picker = shadowOf(life.get()).getNextStartedActivityForResult(); assertNotNull(picker);
            export.complete(life.get(), picker.requestCode, Activity.RESULT_CANCELED, null);
            while (!jobs.isEmpty()) jobs.remove().run();
            assertFalse(tasks.active("diagnosticExport"));
        }
    }
    @Test public void cleanupAdmissionFailureDoesNotCrashCancellationOrKeepTheExportBusy() {
        var main = new Handler(Looper.getMainLooper());
        var tasks = new UiTasks(main, () -> {});
        var jobs = new ArrayDeque<Runnable>();
        boolean[] rejectCleanup = {false};
        Executor worker = job -> {
            if (rejectCleanup[0]) throw new NoClassDefFoundError("cleanup worker dependency");
            jobs.add(job);
        };
        var export = new DiagnosticExport(RuntimeEnvironment.getApplication(), tasks, main, worker);
        try (var life = Robolectric.buildActivity(Activity.class).setup()) {
            export.start(life.get(), "frozen report");
            jobs.remove().run(); shadowOf(Looper.getMainLooper()).idle();
            var picker = shadowOf(life.get()).getNextStartedActivityForResult(); assertNotNull(picker);
            rejectCleanup[0] = true;
            assertTrue(export.complete(life.get(), picker.requestCode, Activity.RESULT_CANCELED, null));
            assertFalse(tasks.active("diagnosticExport")); assertEquals("已取消导出", tasks.text);
            rejectCleanup[0] = false;
            export.start(life.get(), "next");
            jobs.remove().run(); shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(shadowOf(life.get()).getNextStartedActivityForResult());
            life.get().finish(); export.detach(life.get());
            while (!jobs.isEmpty()) jobs.remove().run();
        }
    }
}
