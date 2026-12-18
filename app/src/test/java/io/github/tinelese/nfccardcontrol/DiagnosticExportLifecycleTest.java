package io.github.tinelese.nfccardcontrol;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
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
public class DiagnosticExportLifecycleTest {
    private final ArrayDeque<Runnable> work = new ArrayDeque<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final UiTasks tasks = new UiTasks(main, () -> {});
    private void drain() {
        while (!work.isEmpty()) { work.remove().run(); shadowOf(Looper.getMainLooper()).idle(); }
    }
    @Test public void savedDuringPreparationCanRecoverAfterWorkerFinishesInBackground() throws Exception {
        checkEarlyCheckpoint(false);
    }

    @Test public void savedDuringPreparationRejectsChangedBytesOnRecovery() throws Exception {
        checkEarlyCheckpoint(true);
    }

    private void checkEarlyCheckpoint(boolean damage) throws Exception {
        var app = RuntimeEnvironment.getApplication();
        try (var old = Robolectric.buildActivity(Activity.class).setup();
             var next = Robolectric.buildActivity(Activity.class).setup()) {
            var first = new DiagnosticExport(app, tasks, main, work::add);
            first.start(old.get(), "frozen before stop");
            first.setForeground(old.get(), false);
            Bundle state = new Bundle();
            first.save(old.get(), state);
            assertFalse(state.containsKey("diagnosticExportDigest"));
            first.detach(old.get()); drain();
            assertNull(shadowOf(old.get()).getNextStartedActivityForResult());
            if (damage) {
                var snapshot = new java.io.File(app.getCacheDir(), "diagnostic-export/"
                        + state.getString("diagnosticExportPreparing") + ".txt");
                java.nio.file.Files.writeString(snapshot.toPath(), "changed after stop");
            }
            UiTasks resumed = new UiTasks(main, () -> {});
            var restored = new DiagnosticExport(app, resumed, main, work::add);
            restored.restore(next.get(), state, false); drain();
            assertNull(shadowOf(next.get()).getNextStartedActivityForResult());
            restored.setForeground(next.get(), true);
            var picker = shadowOf(next.get()).getNextStartedActivityForResult();
            if (damage) {
                assertNull(picker);
                assertTrue(resumed.text, resumed.text.contains("失效"));
                assertFalse(resumed.active("diagnosticExport"));
            } else {
                assertNotNull(picker);
                var dest = Uri.parse("content://diagnostic-tests/early-checkpoint");
                var bytes = new ByteArrayOutputStream();
                shadowOf(app.getContentResolver()).registerOutputStream(dest, bytes);
                restored.complete(next.get(), picker.requestCode, Activity.RESULT_OK, new Intent().setData(dest));
                drain();
                assertEquals("frozen before stop", bytes.toString(StandardCharsets.UTF_8));
                assertFalse(resumed.active("diagnosticExport"));
            }
        }
    }

    @Test public void restoredOwnerWritesFrozenTextAndIgnoresOtherWindowsResult() {
        var app = RuntimeEnvironment.getApplication();
        DiagnosticExport export = new DiagnosticExport(app, tasks, main, work::add);
        try (var old = Robolectric.buildActivity(Activity.class).setup();
             var next = Robolectric.buildActivity(Activity.class).setup()) {
            String report = "第一次诊断\nWi-Fi 线索";
            export.start(old.get(), report);
            Bundle state = new Bundle(), unrelated = new Bundle();
            export.save(old.get(), state); export.save(next.get(), unrelated);
            assertTrue(unrelated.isEmpty()); assertFalse(state.isEmpty());
            export.detach(old.get());
            drain();
            assertNull(shadowOf(old.get()).getNextStartedActivityForResult());
            export.restore(next.get(), state, true);
            var picker = shadowOf(next.get()).getNextStartedActivityForResult();
            assertNotNull(picker); assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.intent.getAction());
            export.complete(old.get(), picker.requestCode, Activity.RESULT_CANCELED, null);
            Uri uri = Uri.parse("content://diagnostic-tests/report");
            var output = new ByteArrayOutputStream();
            shadowOf(app.getContentResolver()).registerOutputStream(uri, output);
            export.complete(next.get(), picker.requestCode, Activity.RESULT_OK, new Intent().setData(uri));
            drain();
            assertArrayEquals(report.getBytes(StandardCharsets.UTF_8), output.toByteArray());
            assertFalse(tasks.active("diagnosticExport"));
            assertTrue(tasks.text.contains("已保存"));
        }
    }
    @Test public void newProcessCanFinishPreviouslyLaunchedDocumentPicker() {
        resumePicker(false);
    }

    @Test public void legacyPickerWithoutDigestCanStillFinishAfterUpgrade() {
        resumePicker(true);
    }

    private void resumePicker(boolean legacy) {
        var app = RuntimeEnvironment.getApplication();
        try (var old = Robolectric.buildActivity(Activity.class).setup();
             var next = Robolectric.buildActivity(Activity.class).setup()) {
            DiagnosticExport first = new DiagnosticExport(app, tasks, main, work::add);
            first.start(old.get(), "进程重建"); drain();
            var picker = shadowOf(old.get()).getNextStartedActivityForResult(); assertNotNull(picker);
            Bundle saved = new Bundle(); first.save(old.get(), saved); first.detach(old.get());
            if (legacy) saved.remove("diagnosticExportDigest");
            UiTasks resumedTasks = new UiTasks(main, () -> {});
            DiagnosticExport resumed = new DiagnosticExport(app, resumedTasks, main, work::add);
            resumed.restore(next.get(), saved, true);
            assertNull(shadowOf(next.get()).getNextStartedActivityForResult());
            Uri uri = Uri.parse("content://diagnostic-tests/resumed");
            var output = new ByteArrayOutputStream();
            shadowOf(app.getContentResolver()).registerOutputStream(uri, output);
            resumed.complete(next.get(), picker.requestCode, Activity.RESULT_OK, new Intent().setData(uri));
            drain();
            assertArrayEquals("进程重建".getBytes(StandardCharsets.UTF_8), output.toByteArray());
            assertFalse(resumedTasks.active("diagnosticExport"));
        }
    }
    @Test public void replayFromFirstPickerCannotCancelOrRedirectSecondExport() {
        var app = RuntimeEnvironment.getApplication();
        DiagnosticExport export = new DiagnosticExport(app, tasks, main, work::add);
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity owner = activity.get();
            export.start(owner, "第一份"); drain();
            int first = shadowOf(owner).getNextStartedActivityForResult().requestCode;
            export.complete(owner, first, Activity.RESULT_CANCELED, null); drain();
            export.start(owner, "第二份"); drain();
            int second = shadowOf(owner).getNextStartedActivityForResult().requestCode;
            assertNotEquals(first, second);
            Uri old = Uri.parse("content://diagnostic-tests/old"), current = Uri.parse("content://diagnostic-tests/current");
            var oldOutput = new ByteArrayOutputStream(); var output = new ByteArrayOutputStream();
            shadowOf(app.getContentResolver()).registerOutputStream(old, oldOutput);
            shadowOf(app.getContentResolver()).registerOutputStream(current, output);
            export.complete(owner, first, Activity.RESULT_OK, new Intent().setData(old));
            export.complete(owner, first, Activity.RESULT_CANCELED, null); drain();
            assertTrue(tasks.active("diagnosticExport")); assertEquals(0, oldOutput.size());
            export.complete(owner, second, Activity.RESULT_OK, new Intent().setData(current)); drain();
            assertArrayEquals("第二份".getBytes(StandardCharsets.UTF_8), output.toByteArray());
        }
    }

    @Test public void closingPickerOwnerReleasesTaskForAnotherExport() {
        DiagnosticExport export = new DiagnosticExport(RuntimeEnvironment.getApplication(), tasks, main, work::add);
        try (var old = Robolectric.buildActivity(Activity.class).setup();
             var next = Robolectric.buildActivity(Activity.class).setup()) {
            export.start(old.get(), "original"); drain();
            assertNotNull(shadowOf(old.get()).getNextStartedActivityForResult());
            old.get().finish(); export.detach(old.get()); drain();
            assertFalse(tasks.active("diagnosticExport"));
            export.start(next.get(), "next"); drain();
            var picker = shadowOf(next.get()).getNextStartedActivityForResult(); assertNotNull(picker);
            export.complete(next.get(), picker.requestCode, Activity.RESULT_CANCELED, null); drain();
            assertFalse(tasks.active("diagnosticExport"));
        }
    }

    @Test public void missingSnapshotAfterProcessDeathReleasesExportWithoutWaitingForPicker() {
        verifyLostSnapshot(false);
    }

    @Test public void expiredSnapshotAfterProcessDeathReleasesExportWithoutWaitingForPicker() {
        verifyLostSnapshot(true);
    }

    @Test public void emptySnapshotAtPickerReturnLeavesTheExistingDestinationUntouched() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        try (var owner = Robolectric.buildActivity(Activity.class).setup()) {
            DiagnosticExport export = new DiagnosticExport(app, tasks, main, work::add);
            export.start(owner.get(), "nonempty report"); drain();
            int request = shadowOf(owner.get()).getNextStartedActivityForResult().requestCode;
            Bundle saved = new Bundle(); export.save(owner.get(), saved);
            var staged = new java.io.File(app.getCacheDir(), "diagnostic-export/" + saved.getString("diagnosticExportToken") + ".txt");
            try (var file = new java.io.RandomAccessFile(staged, "rw")) { file.setLength(0); }
            Uri destination = Uri.parse("content://diagnostic-tests/existing");
            boolean[] opened = {false};
            shadowOf(app.getContentResolver()).registerOutputStreamSupplier(destination, () -> {
                opened[0] = true;
                return new ByteArrayOutputStream();
            });
            export.complete(owner.get(), request, Activity.RESULT_OK, new Intent().setData(destination)); drain();
            assertFalse(opened[0]);
            assertTrue(tasks.text.contains("失效"));
            assertFalse(tasks.active("diagnosticExport"));
        }
    }

    @Test public void truncatedNonemptySnapshotDoesNotOpenTheDestination() throws Exception {
        checkCorruptExport(false, false);
    }

    @Test public void sameLengthCorruptionAfterProcessDeathDoesNotOpenTheDestination() throws Exception {
        checkCorruptExport(true, true);
    }

    private void checkCorruptExport(boolean restore, boolean sameLength) throws Exception {
        var app = RuntimeEnvironment.getApplication();
        try (var old = Robolectric.buildActivity(Activity.class).setup();
             var next = Robolectric.buildActivity(Activity.class).setup()) {
            DiagnosticExport export = new DiagnosticExport(app, tasks, main, work::add);
            Activity owner = old.get();
            export.start(owner, "诊断记录 A"); drain();
            int request = shadowOf(owner).getNextStartedActivityForResult().requestCode;
            Bundle state = new Bundle();
            export.save(owner, state);
            var staged = new java.io.File(app.getCacheDir(), "diagnostic-export/" + state.getString("diagnosticExportToken") + ".txt");
            try (var file = new java.io.RandomAccessFile(staged, "rw")) {
                if (sameLength) { file.seek(file.length() - 1); file.writeByte('B'); }
                else file.setLength(4);
            }
            UiTasks feedback = tasks;
            if (restore) {
                export.detach(owner);
                owner = next.get();
                feedback = new UiTasks(main, () -> {});
                export = new DiagnosticExport(app, feedback, main, work::add);
                export.restore(owner, state, true);
            }
            boolean[] opened = {false};
            Uri target = Uri.parse("content://diagnostic-tests/preserve-target");
            shadowOf(app.getContentResolver()).registerOutputStreamSupplier(target, () -> {
                opened[0] = true;
                return new ByteArrayOutputStream();
            });
            export.complete(owner, request, Activity.RESULT_OK, new Intent().setData(target)); drain();
            assertFalse("Existing destination must stay unopened", opened[0]);
            assertTrue(feedback.text.contains("失效"));
            assertFalse(feedback.active("diagnosticExport"));
        }
    }

    private void verifyLostSnapshot(boolean expired) {
        var app = RuntimeEnvironment.getApplication();
        try (var old = Robolectric.buildActivity(Activity.class).setup();
             var next = Robolectric.buildActivity(Activity.class).setup()) {
            DiagnosticExport first = new DiagnosticExport(app, tasks, main, work::add);
            first.start(old.get(), "first"); drain();
            int previous = shadowOf(old.get()).getNextStartedActivityForResult().requestCode;
            Bundle saved = new Bundle();
            first.save(old.get(), saved); first.detach(old.get());
            var staged = new java.io.File(app.getCacheDir(), "diagnostic-export/" + saved.getString("diagnosticExportToken") + ".txt");
            assertTrue(staged.isFile());
            assertTrue(expired ? staged.setLastModified(1L) : staged.delete());
            UiTasks resumedTasks = new UiTasks(main, () -> {});
            DiagnosticExport resumed = new DiagnosticExport(app, resumedTasks, main, work::add);
            resumed.restore(next.get(), saved, true); drain();
            assertFalse(resumedTasks.active("diagnosticExport"));
            assertTrue(resumedTasks.text.contains("失效"));
            resumed.start(next.get(), "replacement"); drain();
            var replacement = shadowOf(next.get()).getNextStartedActivityForResult();
            assertNotNull(replacement);
            resumed.complete(next.get(), previous, Activity.RESULT_CANCELED, null);
            assertTrue(resumedTasks.active("diagnosticExport"));
            resumed.complete(next.get(), replacement.requestCode, Activity.RESULT_CANCELED, null); drain();
        }
    }

    @Test public void explicitNewExportAfterOwnerWasDestroyedCanFinishWithoutItsCheckpoint() {
        var app = RuntimeEnvironment.getApplication();
        var export = new DiagnosticExport(app, tasks, main, work::add);
        try (var old = Robolectric.buildActivity(Activity.class).setup();
             var other = Robolectric.buildActivity(Activity.class).setup()) {
            export.start(old.get(), "old report"); drain();
            var stale = shadowOf(old.get()).getNextStartedActivityForResult();
            Bundle checkpoint = new Bundle(); export.save(old.get(), checkpoint);
            export.detach(old.get());
            export.start(other.get(), "new report"); drain();
            var picker = shadowOf(other.get()).getNextStartedActivityForResult();
            assertNotNull(picker); assertNotEquals(stale.requestCode, picker.requestCode);
            export.restore(old.get(), checkpoint, true);
            export.complete(old.get(), stale.requestCode, Activity.RESULT_CANCELED, null);
            var uri = Uri.parse("content://diagnostic-tests/replacement");
            var bytes = new ByteArrayOutputStream();
            shadowOf(app.getContentResolver()).registerOutputStream(uri, bytes);
            export.complete(other.get(), picker.requestCode, Activity.RESULT_OK, new Intent().setData(uri));
            drain();
            assertEquals("new report", bytes.toString(StandardCharsets.UTF_8));
        }
    }

    @Test public void secondWindowCannotDisplaceALiveDocumentPicker() {
        var app = RuntimeEnvironment.getApplication();
        var export = new DiagnosticExport(app, tasks, main, work::add);
        try (var first = Robolectric.buildActivity(Activity.class).setup();
             var other = Robolectric.buildActivity(Activity.class).setup()) {
            export.start(first.get(), "first"); drain();
            var picker = shadowOf(first.get()).getNextStartedActivityForResult();
            export.start(other.get(), "second"); drain();
            assertNull(shadowOf(other.get()).getNextStartedActivityForResult());
            export.complete(first.get(), picker.requestCode, Activity.RESULT_CANCELED, null);
            assertFalse(tasks.active("diagnosticExport"));
        }
    }

}
