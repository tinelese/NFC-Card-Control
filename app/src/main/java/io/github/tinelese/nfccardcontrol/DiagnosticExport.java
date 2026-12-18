package io.github.tinelese.nfccardcontrol;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** One user-selected document per frozen report; no directory or persistent URI permission. */
final class DiagnosticExport {
    private static final int FIRST_REQUEST = 0x4000, LAST_REQUEST = 0x7fff;
    private static final String STATE_REQUEST = "diagnosticExportRequest";
    private static final String STATE_TOKEN = "diagnosticExportToken";
    private static final String STATE_DIGEST = "diagnosticExportDigest";
    private static final String STATE_PREPARE = "diagnosticExportPreparing";
    private static final String TASK = "diagnosticExport";
    private static final String FAILED = "诊断文件导出失败，请重新选择保存位置";
    private static final String EXPIRED = "临时诊断文本已失效，请重新导出";
    private static final long CACHE_AGE = 24 * 60 * 60 * 1000L;
    private final Context app;
    private final UiTasks tasks;
    private final Handler main;
    private final Executor worker;
    private final AsyncLane lane;
    private Session pending;
    private String consumedToken;
    private int lastRequest = FIRST_REQUEST - 1;

    private static final class Session {
        final String token;
        final int requestCode;
        final long feedback;
        WeakReference<Activity> owner;
        boolean waiting, ready, writing, foreground = true;
        byte[] digest;

        Session(String token, int requestCode, long feedback, Activity owner) {
            this.token = token;
            this.requestCode = requestCode;
            this.feedback = feedback;
            this.owner = new WeakReference<>(owner);
        }
    }

    DiagnosticExport(Context app, UiTasks tasks, Handler main, Executor worker) {
        this.app = app.getApplicationContext();
        this.tasks = tasks;
        this.main = main;
        this.worker = worker;
        lane = new AsyncLane(worker, main);
    }

    void start(Activity owner, String frozenText) {
        if (owner == null || owner.isFinishing() || owner.isDestroyed()) {
            tasks.notice("页面已关闭，请重新打开后导出");
            return;
        }
        if (frozenText == null || frozenText.isEmpty()) {
            tasks.notice("暂无可导出的诊断文本");
            return;
        }
        if (pending != null && pending.owner.get() == null && !pending.writing && !lane.occupied())
            finish(pending, "原页面的诊断导出已结束");
        if (pending != null || lane.occupied()) {
            tasks.notice("已有诊断导出正在处理，请完成后再试");
            return;
        }
        long id = tasks.begin(TASK, "正在准备诊断文件");
        if (id < 0) return;
        lastRequest = lastRequest == LAST_REQUEST ? FIRST_REQUEST : lastRequest + 1;
        Session session = new Session(UUID.randomUUID().toString(), lastRequest, id, owner);
        pending = session;
        AtomicReference<byte[]> preparedDigest = new AtomicReference<>();
        run(session, () -> {
            File directory = directory();
            if (!directory.isDirectory() && !directory.mkdirs())
                throw new IOException("cache unavailable");
            prune(directory);
            MessageDigest digest = sha256();
            try (OutputStreamWriter output = new OutputStreamWriter(new DigestOutputStream(
                    new FileOutputStream(file(session, ".tmp")), digest), StandardCharsets.UTF_8)) {
                output.write(frozenText);
            }
            byte[] checksum = digest.digest();
            // The activity may already have saved its state while this worker was writing.
            // Publish the text only after its checksum can be recovered by a new process.
            try (FileOutputStream output = new FileOutputStream(file(session, ".sha256"))) {
                output.write(checksum);
            }
            if (!file(session, ".tmp").renameTo(file(session, ".txt")))
                throw new IOException("cache unavailable");
            preparedDigest.set(checksum);
            return null;
        }, problem -> {
            if (problem != null) {
                finish(session, "诊断文本准备失败，请重试");
                return;
            }
            session.digest = preparedDigest.get();
            session.ready = true;
            launchPicker(session);
        });
    }

    void setForeground(Activity owner, boolean foreground) {
        Session session = pending;
        if (session == null || session.owner.get() != owner) return;
        session.foreground = foreground;
        if (foreground && session.ready) launchPicker(session);
    }

    private void launchPicker(Session session) {
        if (!session.foreground) return;
        Activity target = session.owner.get();
        if (target == null || target.isChangingConfigurations()) return;
        if (target.isFinishing() || target.isDestroyed()) {
            finish(session, "页面已关闭，请重新打开后导出");
            return;
        }
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TITLE, "NFC-diagnostics-"
                            + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
                                    .format(new Date()) + ".txt");
        try {
            session.ready = false;
            session.waiting = true;
            target.startActivityForResult(create, session.requestCode);
            tasks.progress(TASK, "请选择诊断文件的保存位置");
        } catch (ActivityNotFoundException unavailable) {
            finish(session, "系统文件选择器不可用，无法导出诊断文件");
        } catch (RuntimeException unavailable) {
            finish(session, "无法打开文件选择器，请稍后重试");
        }
    }

    boolean complete(Activity owner, int requestCode, int resultCode, Intent data) {
        if (requestCode < FIRST_REQUEST || requestCode > LAST_REQUEST) return false;
        Session session = pending;
        // Consume a result before submitting work, including repeated cancellation callbacks.
        if (session == null || session.requestCode != requestCode
                || !session.waiting || session.owner.get() != owner) return true;
        session.waiting = false;
        if (resultCode == Activity.RESULT_CANCELED) {
            finish(session, "已取消导出");
            return true;
        }
        Uri destination = data == null ? null : data.getData();
        if (resultCode != Activity.RESULT_OK || destination == null
                || !"content".equals(destination.getScheme())
                || destination.getAuthority() == null || destination.getAuthority().isEmpty()) {
            finish(session, "未获得可写入的文件位置，请重新导出");
            return true;
        }
        session.writing = true;
        tasks.progress(TASK, "正在保存诊断文件");
        run(session, () -> write(session, destination), problem ->
                finish(session, problem == null ? "诊断 TXT 文件已保存到所选位置" : problem));
        return true;
    }

    void save(Activity owner, Bundle out) {
        out.remove(STATE_DIGEST);
        out.remove(STATE_TOKEN);
        out.remove(STATE_PREPARE);
        out.remove(STATE_REQUEST);
        if (pending != null && pending.owner.get() == owner && !pending.writing) {
            out.putString(pending.waiting ? STATE_TOKEN : STATE_PREPARE, pending.token);
            out.putInt(STATE_REQUEST, pending.requestCode);
            if (pending.digest != null)
                out.putByteArray(STATE_DIGEST, pending.digest.clone());
        }
    }

    void restore(Activity owner, Bundle saved, boolean foreground) {
        if (saved == null) return;
        String token = saved.getString(STATE_TOKEN, saved.getString(STATE_PREPARE, ""));
        if (!token.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || token.equals(consumedToken)) return;
        if (pending != null) {
            if (pending.token.equals(token)) {
                pending.owner = new WeakReference<>(owner);
                setForeground(owner, foreground);
            }
            return;
        }
        int request = saved.getInt(STATE_REQUEST, -1);
        boolean waiting = saved.containsKey(STATE_TOKEN);
        if (request < FIRST_REQUEST || request > LAST_REQUEST) {
            tasks.notice("诊断导出已中断，请重新导出");
            return;
        }
        long id = tasks.begin(TASK, waiting ? "请选择诊断文件的保存位置" : "正在核对诊断文件");
        if (id < 0) return;
        lastRequest = Math.max(lastRequest, request);
        Session restored = new Session(token, request, id, owner);
        pending = restored;
        if (saved.containsKey(STATE_DIGEST)) {
            byte[] digest = saved.getByteArray(STATE_DIGEST);
            if (digest == null || digest.length != 32) {
                finish(restored, EXPIRED);
                return;
            }
            restored.digest = digest.clone();
        }
        restored.foreground = foreground;
        restored.waiting = waiting;
        // Android can evict the cached report while the process and picker are away.
        // A picker result arriving first still owns the normal write/cancellation path.
        try {
            worker.execute(() -> {
                try {
                    File snapshot = file(restored, ".txt");
                    if (usableSnapshot(snapshot)) {
                        try (FileInputStream input = new FileInputStream(snapshot)) {
                            byte[] expected = restored.digest;
                            if (expected == null && !waiting) {
                                try (FileInputStream proof = new FileInputStream(file(restored, ".sha256"))) {
                                    expected = proof.readNBytes(33);
                                    if (expected.length != 32) throw new IOException("invalid checksum");
                                }
                            }
                            byte[] verified = expected;
                            if (matchesSnapshot(input, verified)) {
                                if (!waiting) main.post(() -> {
                                    if (pending != restored) return;
                                    restored.digest = verified;
                                    restored.ready = true;
                                    launchPicker(restored);
                                });
                                return;
                            }
                        }
                    }
                } catch (IOException | SecurityException ignored) { /* Cache may have been evicted. */ }
                main.post(() -> {
                    if (pending == restored && (!waiting || restored.waiting))
                        finish(restored, EXPIRED);
                });
            });
        } catch (RuntimeException | LinkageError unavailable) {
            if (pending == restored && (!waiting || restored.waiting)) finish(restored, "诊断文本准备失败，请重试");
        }
    }

    void detach(Activity owner) {
        if (pending == null || pending.owner.get() != owner) return;
        pending.owner.clear();
        if (owner.isFinishing() && !pending.writing) finish(pending, "已取消导出");
    }

    private String write(Session session, Uri destination) {
        File snapshot = file(session, ".txt");
        File claimed = file(session, ".writing");
        try {
            // Rename before touching the provider so process/result replay cannot export twice.
            if (!snapshot.renameTo(claimed) || !usableSnapshot(claimed)) return EXPIRED;
            try (FileInputStream input = new FileInputStream(claimed)) {
                if (!matchesSnapshot(input, session.digest)) return EXPIRED;
                input.getChannel().position(0);
                try (OutputStream output = app.getContentResolver().openOutputStream(destination, "wt")) {
                    if (output == null) return "文件提供程序未提供写入流，请重新选择保存位置";
                    input.transferTo(output);
                    output.flush();
                }
            }
            return null; // A successful close is part of a successful export.
        } catch (SecurityException denied) {
            return "所选文件的写入权限已失效，请重新选择保存位置";
        } catch (IOException | RuntimeException failed) {
            return FAILED;
        } finally {
            erase(session);
        }
    }

    private void run(Session session, Callable<String> work, Consumer<String> completion) {
        AtomicReference<String> result = new AtomicReference<>(FAILED);
        boolean accepted = lane.submit(30000, () -> {
            result.set(work.call());
            return true;
        }, ignored -> {}, ignored -> {}, () -> {
            if (pending == session)
                tasks.progress(TASK, "导出仍在处理中，完成后会提示，请勿重复提交");
        }, () -> {
            // AsyncLane suppresses its normal callback after a deadline. Physical completion
            // remains authoritative for this file operation, even if a provider is slow.
            if (pending == session) completion.accept(result.get());
        });
        if (!accepted) finish(session, "导出仍在处理中，请稍后重试");
    }

    private void finish(Session session, String message) {
        if (pending != session) return;
        pending = null;
        consumedToken = session.token;
        tasks.finish(TASK, session.feedback, message);
        try {
            worker.execute(() -> erase(session));
        } catch (RuntimeException | LinkageError rejected) {
            // Unreachable during normal lifetime; a later export prunes abandoned cache files.
        }
    }

    private File directory() {
        return new File(app.getCacheDir(), "diagnostic-export");
    }

    private File file(Session session, String suffix) {
        return new File(directory(), session.token + suffix);
    }

    private static boolean expired(File file) {
        return System.currentTimeMillis() - file.lastModified() > CACHE_AGE;
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static boolean matchesSnapshot(FileInputStream input, byte[] expected) throws IOException {
        // Pickers opened on older versions only saved the token and request code.
        if (expected == null) return true;
        MessageDigest digest = sha256();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        return MessageDigest.isEqual(digest.digest(), expected);
    }

    private static boolean usableSnapshot(File file) {
        return file.isFile() && file.length() > 0 && !expired(file);
    }

    private static void prune(File directory) {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) if (file.isFile() && expired(file)) file.delete();
    }

    private void erase(Session session) {
        for (String suffix : new String[]{".tmp", ".txt", ".writing", ".sha256"}) {
            try { file(session, suffix).delete(); }
            catch (RuntimeException ignored) { /* Cache eviction also removes these files. */ }
        }
    }
}
