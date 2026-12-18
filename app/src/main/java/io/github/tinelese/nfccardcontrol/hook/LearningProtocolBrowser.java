package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.ResultReceiver;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.IpcReceivers;
import io.github.tinelese.nfccardcontrol.core.ReaderProfileMatcher;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Pure protocol-history presentation, plus a bounded bridge used only by background RPC callers. */
public final class LearningProtocolBrowser {
    private static final Uri PROVIDER = Uri.parse("content://" + EnvironmentProvider.AUTHORITY);
    private static final long WAIT_NANOS = TimeUnit.SECONDS.toNanos(16);
    private LearningProtocolBrowser() {}

    public static Bundle metadata(Bundle raw, List<SmartEngine.Card> cards) {
        if (!validRow(raw)) return new Bundle();
        String aid = raw.getString("aid"), nativeStatus = raw.getString("status"), origin = raw.getString("source");
        String id = raw.getString("id"); Bundle row = new Bundle();
        row.putString("id", id.startsWith("protocol:") ? id : "protocol:" + id);
        row.putString("kind", "protocol"); row.putString("aid", aid); row.putString("name", name(cards, aid));
        row.putLong("wall", raw.getLong("wall")); row.putLong("revision", raw.getLong("revision"));
        row.putString("source", origin); row.putString("contact", raw.getString("contact"));
        boolean available = cards != null && cards.stream().anyMatch(card -> aid.equals(card.aid()) && card.eligible());
        boolean settled = raw.getBoolean("settled"), trial = raw.getBoolean("trialEligible");
        long now = System.currentTimeMillis(), seen = raw.getLong("lastSeen"), wall = raw.getLong("wall");
        boolean mature = settled && Set.of("PASSIVE", "MANUAL", "NATIVE_RESULT").contains(origin);
        boolean trialCurrent = trial && !settled && seen >= wall && now >= seen && now - seen <= ReaderProfileMatcher.TRIAL_MAX_AGE_MS;
        String status = status(nativeStatus, available, mature, trial, settled, trialCurrent, wall, seen, now);
        row.putBoolean("participates", status.equals("active") || status.equals("trial"));
        row.putString("status", status); row.putString("reason", raw.getString("reason", ""));
        row.putBoolean("canRevoke", nativeStatus.equals("active") || nativeStatus.equals("quarantined"));
        row.putBoolean("canRestore", nativeStatus.equals("withdrawn") || nativeStatus.equals("quarantined"));
        int count = raw.getInt("eventCount"); String technology = raw.getString("technologies", "");
        row.putString("summary", "协议关联 · " + count + " 个事件" + (technology.isEmpty() ? "" : " · 技术 " + technology));
        String detail = "原始来源：" + source(origin) + "；" + (mature ? "已保存协议关联" : trial ? "临时试用关联，未确认放行" : "原始观察，尚未用于协议匹配");
        if (!available) detail += "；原卡片目前不可用";
        else if (nativeStatus.equals("active") && trial && !trialCurrent) detail += "；原试用关联当前不满足时效条件";
        if (wall > now) detail += "；原观察时间晚于当前时间，等待复核";
        if (raw.getBoolean("eventsTruncated")) detail += "；这里只包含事件摘要，需读取完整详情";
        if (nativeStatus.equals("quarantined") && !raw.getBoolean("conflictsComplete", false))
            detail += "；冲突对手清单尚未读全";
        row.putString("detail", detail); return row;
    }

    /** State-only callers use the same validation and clock rules without building display metadata. */
    static String status(Bundle raw, List<SmartEngine.Card> cards) {
        if (!validRow(raw)) return "";
        String aid = raw.getString("aid");
        boolean available = cards != null && cards.stream().anyMatch(card -> aid.equals(card.aid()) && card.eligible());
        boolean settled = raw.getBoolean("settled"), trial = raw.getBoolean("trialEligible");
        long now = System.currentTimeMillis(), seen = raw.getLong("lastSeen"), wall = raw.getLong("wall");
        boolean mature = settled && Set.of("PASSIVE", "MANUAL", "NATIVE_RESULT").contains(raw.getString("source"));
        boolean trialCurrent = trial && !settled && seen >= wall && now >= seen && now - seen <= ReaderProfileMatcher.TRIAL_MAX_AGE_MS;
        return status(raw.getString("status"), available, mature, trial, settled, trialCurrent, wall, seen, now);
    }
    private static String status(String nativeStatus, boolean available, boolean mature, boolean trial, boolean settled,
                                 boolean trialCurrent, long wall, long seen, long now) {
        return switch (nativeStatus) {
            case "withdrawn" -> "revoked";
            case "quarantined" -> "conflict";
            default -> available && wall <= now && mature ? "active"
                : available && wall <= now && trialCurrent ? "trial"
                : trial && !settled && seen >= wall && now >= seen && now - seen > ReaderProfileMatcher.TRIAL_MAX_AGE_MS
                    ? "expired" : "pending";
        };
    }

    public static Bundle record(Bundle raw, List<SmartEngine.Card> cards) {
        Bundle row = metadata(raw, cards); if (row.isEmpty()) return row;
        boolean complete = !raw.getBoolean("eventsTruncated") && !raw.getString("protocolEvents", "").isEmpty();
        boolean conflictsComplete = !raw.getString("status").equals("quarantined") || raw.getBoolean("conflictsComplete", false);
        row.putBoolean("detailComplete", complete && conflictsComplete); row.putBoolean("conflictsComplete", conflictsComplete);
        ArrayList<Bundle> entries = new ArrayList<>();
        entries.add(entry("原始协议关联", List.of(field("卡片", row.getString("name")), field("原始来源", source(raw.getString("source"))),
            field("原始记录时间", time(raw.getLong("wall"))), field("最近现场出现时间", time(raw.getLong("lastSeen"))),
            field("原始接触标识", raw.getString("contact")), field("确认范围", "这些协议事件及目标交换不代表门禁已放行"))));
        entries.add(entry(complete ? "保存的协议事件" : "协议事件摘要（尚未读全）", List.of(
            field("事件总数", String.valueOf(raw.getInt("eventCount"))), field("技术编码", value(raw, "technologies")),
            field("命令指纹及次数", value(raw, "commands")), field("事件间隔", value(raw, "intervals")),
            field("原生协议事件", value(raw, "protocolEvents")), field("读取范围", complete ? "已读取这条记录保存的全部事件" : "只展示已返回的摘要，未返回的事件不作推断"))));
        // Both sections describe the original observation, not a later presence refresh.
        for (Bundle entry : entries) entry.putLong("sampledWall", raw.getLong("wall"));
        Bundle clue = new Bundle(); clue.putString("id", "reader"); clue.putString("kind", "reader"); clue.putString("title", "读卡器");
        clue.putString("summary", "保存了 " + raw.getInt("eventCount") + " 个协议事件" + (complete ? "" : "，当前为摘要"));
        clue.putInt("count", raw.getInt("eventCount")); clue.putInt("eventCount", raw.getInt("eventCount"));
        clue.putParcelableArrayList("entries", entries); row.putParcelableArrayList("clues", new ArrayList<>(List.of(clue)));
        row.putParcelableArrayList("conflicts", conflicts(raw, cards)); return row;
    }

    /** A failed full read keeps the known summary explicit; it never upgrades an old preview into a full record. */
    public static Bundle detail(Context context, Bundle raw, List<SmartEngine.Card> cards, long expectedRevision) {
        Bundle result = request(context, raw, "detail", expectedRevision);
        if (result.getBoolean("success") && "detail".equals(result.getString("outcome")) && validRow(result)) {
            Bundle record = record(result, cards); record.putString("detailCode", "OK"); return record;
        }
        Bundle summary = new Bundle(raw == null ? new Bundle() : raw); summary.putBoolean("eventsTruncated", true);
        Bundle fallback = record(summary, cards);
        if (fallback.isEmpty()) return fallback;
        String reason = result.getString("reason", "暂时无法读取完整协议详情");
        String code = result.getString("code", "UNAVAILABLE");
        if (code.equals("RESULT")) code = result.getString("outcome", "UNAVAILABLE").toUpperCase(Locale.ROOT);
        fallback.putBoolean("detailComplete", false); fallback.putString("detailCode", code);
        fallback.putString("detailError", reason);
        fallback.putString("detail", fallback.getString("detail", "") + "；完整详情暂未读全：" + reason); return fallback;
    }

    /** No smart or UI looper may wait on the native process. The Provider independently expires commands after 15 seconds. */
    public static Bundle request(Context context, Bundle raw, String action, long expectedRevision) {
        if (Looper.myLooper() != null && Looper.myLooper() == Looper.getMainLooper() || Thread.currentThread().getName().startsWith("NfcSmartLearning")
                || Thread.currentThread().getName().startsWith("NfcReaderEvidence"))
            return failure("WRONG_THREAD", "invalid", "协议记录操作只能在后台请求线程等待", raw, action);
        if (context == null || !validRow(raw) || action == null || !Set.of("detail", "revoke", "restore").contains(action)
                || expectedRevision <= 0 || expectedRevision != raw.getLong("revision"))
            return failure("INVALID", "invalid", "协议记录或请求版本无效", raw, action);
        long deadline = System.nanoTime() + WAIT_NANOS;
        try {
            Bundle state = context.getContentResolver().call(PROVIDER, "peek", null, null);
            if (state == null || !(state.get("readerLearningGeneration") instanceof Long generation) || generation < 0)
                return failure("NOT_READY", "missing", "原生协议历史尚未就绪，请稍后刷新", raw, action);
            Bundle current = find(state, raw.getString("id"));
            if (current == null) return failure("NOT_FOUND", "missing", "这条协议记录已不在当前历史中，请刷新", raw, action);
            if (!current.getString("aid").equals(raw.getString("aid")) || !current.getString("contact").equals(raw.getString("contact"))
                    || current.getLong("wall") != raw.getLong("wall") || current.getLong("revision") != expectedRevision)
                return failure("STALE", "stale", "协议记录已变化，请查看最新内容后重试", raw, action);
            ArrayBlockingQueue<Bundle> completed = new ArrayBlockingQueue<>(1);
            Bundle command = new Bundle(); command.putString("recordId", raw.getString("id")); command.putString("aid", raw.getString("aid"));
            command.putString("contact", raw.getString("contact")); command.putString("action", action);
            command.putLong("expectedRevision", expectedRevision); command.putLong("generation", generation);
            command.putParcelable("reply", IpcReceivers.transport(new ResultReceiver(null) {
                @Override protected void onReceiveResult(int code, Bundle data) {
                    if (sameRequest(data, raw, action, generation)) completed.offer(new Bundle(data));
                }
            }));
            Bundle submitted = context.getContentResolver().call(PROVIDER, "readerLearningSubmit", null, command);
            if (submitted == null || !"QUEUED".equals(submitted.getString("code"))) {
                String code = submitted == null ? "UNAVAILABLE" : submitted.getString("code", "INVALID");
                return failure(code, code.equals("STALE_GENERATION") ? "stale" : "invalid", submitReason(code), raw, action);
            }
            String control = submitted.getString("controlId", "");
            if (control.isEmpty() || control.length() > 80) return failure("INVALID_RESPONSE", "invalid", "原生操作未返回有效请求编号", raw, action);
            Bundle query = new Bundle(); query.putString("controlId", control);
            long firstCheck = Math.min(deadline, System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
            // Receiver delivery wakes this wait immediately. Query only once after two
            // seconds and once at the deadline if that delivery is unavailable.
            for (int check = 0; check < 2; check++) {
                long checkpoint = check == 0 ? firstCheck : deadline;
                while (System.nanoTime() < checkpoint) {
                    long remaining = checkpoint - System.nanoTime();
                    if (remaining <= 0) break;
                    Bundle received = completed.poll(remaining, TimeUnit.NANOSECONDS);
                    if (sameRequest(received, raw, action, generation) && control.equals(received.getString("controlId"))) return new Bundle(received);
                }
                Bundle cached = context.getContentResolver().call(PROVIDER, "readerLearningResult", null, query);
                if (sameRequest(cached, raw, action, generation) && control.equals(cached.getString("controlId"))) return new Bundle(cached);
                if (cached != null && "MISSING".equals(cached.getString("code")))
                    return failure("MISSING", "missing", "请求已失效，请刷新记录状态核实操作结果", raw, action);
                if (checkpoint == deadline) break;
            }
            return failure("TIMEOUT", "timeout", "等待原生结果超时，请刷新记录状态核实操作结果", raw, action);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); return failure("INTERRUPTED", "interrupted", "等待已中断，请刷新记录状态核实操作结果", raw, action);
        } catch (RuntimeException unavailable) {
            return failure("UNAVAILABLE", "unavailable", "暂时无法读取原生协议服务，请刷新记录状态", raw, action);
        }
    }

    private static Bundle find(Bundle state, String id) {
        Object raw = state.get("readerLearningRows");
        if (!(raw instanceof ArrayList<?> rows) || rows.size() > 240) return null;
        for (Object item : rows) if (item instanceof Bundle row && validRow(row) && id.equals(row.getString("id"))) return new Bundle(row);
        return null;
    }
    private static boolean sameRequest(Bundle reply, Bundle raw, String action, long generation) {
        return reply != null && "RESULT".equals(reply.getString("code")) && reply.get("success") instanceof Boolean
            && reply.get("generation") instanceof Long value && value == generation
            && raw.getString("id").equals(reply.getString("recordId")) && raw.getString("aid").equals(reply.getString("aid"))
            && raw.getString("contact").equals(reply.getString("contact")) && action.equals(reply.getString("action"));
    }
    static boolean validRow(Bundle row) {
        if (row == null) return false;
        for (String key : List.of("id", "aid", "contact", "source", "status"))
            if (!(row.get(key) instanceof String text) || text.isEmpty() || text.length() > 160) return false;
        if (!(row.get("revision") instanceof Long revision) || revision <= 0 || !(row.get("wall") instanceof Long wall) || wall <= 0
                || !(row.get("lastSeen") instanceof Long seen) || seen < wall || !(row.get("settled") instanceof Boolean)
                || !(row.get("trialEligible") instanceof Boolean) || !(row.get("eventCount") instanceof Integer count) || count < 1 || count > 60
                || !(row.get("eventsTruncated") instanceof Boolean) || !Set.of("active", "withdrawn", "quarantined").contains(row.getString("status"))) return false;
        if (!Set.of("PASSIVE", "MANUAL", "NATIVE_RESULT", "MODEL", "EXPLORATION", "UNATTRIBUTED").contains(row.getString("source"))) return false;
        try { return Contract.normalizeAid(row.getString("aid")).equals(row.getString("aid")); }
        catch (IllegalArgumentException invalid) { return false; }
    }
    private static ArrayList<Bundle> conflicts(Bundle raw, List<SmartEngine.Card> cards) {
        ArrayList<Bundle> result = new ArrayList<>(); Object supplied = raw.get("conflicts");
        if (!(supplied instanceof ArrayList<?> items) || items.size() > 32) return result;
        Set<String> ids = new HashSet<>();
        for (Object item : items) if (item instanceof Bundle rival) {
            String id = rival.getString("id", ""), aid = rival.getString("aid", "");
            if (id.isEmpty() || aid.isEmpty() || aid.equals(raw.getString("aid")) || !ids.add(id)) continue;
            Bundle mapped = new Bundle(); mapped.putString("id", id.startsWith("protocol:") ? id : "protocol:" + id);
            mapped.putString("aid", aid); mapped.putString("name", name(cards, aid));
            mapped.putString("reason", rival.getString("reason", "原生匹配发现协议模板重叠")); result.add(mapped);
        }
        return result;
    }
    private static Bundle failure(String code, String outcome, String reason, Bundle raw, String action) {
        Bundle result = new Bundle(); result.putString("code", code); result.putBoolean("success", false);
        result.putString("outcome", outcome); result.putString("reason", reason); result.putString("action", action == null ? "" : action);
        if (raw != null) {
            result.putString("recordId", raw.getString("id", "")); result.putString("aid", raw.getString("aid", ""));
            result.putString("contact", raw.getString("contact", "")); result.putLong("revision", raw.getLong("revision", -1));
        }
        return result;
    }
    private static String submitReason(String code) {
        return switch (code) {
            case "BUSY" -> "原生协议操作队列已满，请稍后重试";
            case "STALE_GENERATION" -> "协议历史已清空或重新建立，请刷新后重试";
            case "INVALID" -> "协议记录请求无效，请刷新后重试";
            default -> "原生协议服务暂时不可用，请稍后刷新";
        };
    }
    private static String name(List<SmartEngine.Card> cards, String aid) {
        return cards == null ? aid : cards.stream().filter(card -> aid.equals(card.aid()) && card.name() != null && !card.name().isEmpty())
            .map(SmartEngine.Card::name).findFirst().orElse(aid);
    }
    private static String source(String code) {
        return switch (code) {
            case "MANUAL" -> "手动选卡"; case "NATIVE_RESULT" -> "原生目标结果"; case "PASSIVE" -> "自然接触推断";
            case "EXPLORATION" -> "探索试用"; case "MODEL" -> "模型建议"; default -> "来源未明确";
        };
    }
    private static String value(Bundle row, String key) { String text = row.getString(key, ""); return text.isEmpty() ? "未记录" : text; }
    private static String time(long wall) { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(wall)); }
    private static Bundle field(String label, String value) { Bundle field = new Bundle(); field.putString("label", label); field.putString("value", value); return field; }
    private static Bundle entry(String title, List<Bundle> fields) {
        Bundle entry = new Bundle(); entry.putString("title", title); entry.putParcelableArrayList("fields", new ArrayList<>(fields)); return entry;
    }
}
