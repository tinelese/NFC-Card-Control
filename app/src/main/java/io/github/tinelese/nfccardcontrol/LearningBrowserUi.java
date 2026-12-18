package io.github.tinelese.nfccardcontrol;

import static io.github.tinelese.nfccardcontrol.UiState.currentMetadata;
import static io.github.tinelese.nfccardcontrol.UiState.compareProtocolProjection;
import static io.github.tinelese.nfccardcontrol.UiState.hasProtocolProjection;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** The browser only presents archived evidence returned by the learning owner. */
final class LearningBrowserUi {
    private static final String RECORD = "learning_record:";
    private static final String GROUP = "learning_group:";

    private static final class ReadState {
        boolean loading;
        boolean loaded;
        boolean hasData;
        boolean invalidated;
        boolean notFound;
        String message = "";
        long request;
        List<Bundle> rows = List.of();
        int total;
        int activeCount;
        private static final java.util.Comparator<Bundle> ORDER = java.util.Comparator
                .comparingLong((Bundle row) -> row.getLong("wall")).reversed()
                .thenComparing(row -> row.getString("id", ""));

        void setRows(ArrayList<Bundle> updated, boolean review) {
            updated.sort(ORDER);
            acceptRows(updated, review);
        }

        private void acceptRows(ArrayList<Bundle> updated, boolean review) {
            rows = updated;
            total = updated.size();
            activeCount = review ? total : 0;
            if (!review) for (Bundle row : updated) if (participates(row)) activeCount++;
        }

        void updateRows(String id, Bundle replacement, boolean insertIfMissing, boolean review) {
            int first = 0;
            while (first < rows.size() && !id.equals(rows.get(first).getString("id", ""))) first++;
            if (first == rows.size()) {
                if (insertIfMissing) {
                    ArrayList<Bundle> revised = new ArrayList<>(rows);
                    revised.add(0, replacement);
                    setRows(revised, review);
                }
                return;
            }
            ArrayList<Bundle> revised = new ArrayList<>(rows.size());
            boolean reorder = false;
            for (int i = 0; i < rows.size(); i++) {
                Bundle row = rows.get(i);
                if (i >= first && id.equals(row.getString("id", ""))) {
                    if (replacement == null) continue;
                    reorder |= ORDER.compare(row, replacement) != 0;
                    row = replacement;
                }
                revised.add(row);
            }
            if (reorder) revised.sort(ORDER);
            acceptRows(revised, review);
        }
        long requestedProtocolRevision;
        long requestedProtocolGeneration = Long.MIN_VALUE;
        long notFoundProtocolRevision;
        long notFoundProtocolGeneration = Long.MIN_VALUE;
        ProbeController.LearningRead ticket;
    }

    private record ReaderRetry(String source, String owner, long epoch, long revision, long generation) {}

    private final Context context;
    private final ProbeController controller;
    private final Consumer<String> navigate;
    private final Runnable changed;
    private final Runnable back;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Bundle> records = new HashMap<>();
    private final Map<String, List<Bundle>> conflicts = new HashMap<>();
    private final Map<String, ReadState> reads = new HashMap<>();
    private final Map<String, String> queries = new HashMap<>();
    private final Map<String, String> filters = new HashMap<>();
    private final Map<String, Boolean> actions = new HashMap<>();
    private final Map<String, String> groupUpdates = new HashMap<>();
    private final Map<String, String> selectedClues = new HashMap<>();
    private final Map<String, Set<String>> expandedEntries = new HashMap<>();
    private final Set<String> expandedCollections = new LinkedHashSet<>();
    private final Map<String, Integer> clueOffsets = new HashMap<>();
    private long revision;
    private long learningGeneration = Long.MIN_VALUE;
    private String walletGeneration = "";
    private long observedLearningUpdate;
    private long cacheEpoch, observedWalletEpoch;
    private String activeRoute = "";
    private String readingKey = "";
    private ReaderRetry readerRetry;
    private boolean suspended, disposed;
    private boolean groupRefreshPosted;
    private record GroupMembership(long radio, long protocol, long pending, String[] ids) {
        boolean sameOrder(List<Bundle> rows) {
            if (rows.size() != ids.length) return false;
            for (int i = 0; i < ids.length; i++)
                if (!ids[i].equals(rows.get(i).getString("id", ""))) return false;
            return true;
        }

        boolean sameMembers(String[] next) {
            if (ids.length != next.length) return false;
            String[] a = ids.clone(), b = next.clone();
            java.util.Arrays.sort(a);
            java.util.Arrays.sort(b);
            return java.util.Arrays.equals(a, b);
        }
    }
    private GroupMembership membership;
    private final Runnable refreshVisibleGroup = () -> {
        groupRefreshPosted = false;
        if (!activeRoute.startsWith(GROUP)) return;
        String kind = groupKind(activeRoute);
        ReadState group = state("group", kind);
        if (!group.loaded && !group.loading) read("group", kind, true);
    };

    LearningBrowserUi(
            Context context, ProbeController controller, Consumer<String> navigate, Runnable changed) {
        this(context, controller, navigate, changed, () -> {});
    }

    LearningBrowserUi(
            Context context, ProbeController controller, Consumer<String> navigate, Runnable changed,
            Runnable back) {
        this.context = context;
        this.controller = controller;
        observedWalletEpoch = controller.snapshot.getString("generation", "").isEmpty() ? -1 : controller.walletEpoch();
        this.navigate = navigate;
        this.changed = changed;
        this.back = back;
    }

    static boolean handles(String route) {
        return route.startsWith(RECORD) || route.startsWith(GROUP);
    }

    static String statusLabel(String status) {
        return switch (status) {
            case "active" -> "有效关联";
            case "trial" -> "可试用关联";
            case "revoked" -> "已撤销";
            case "conflict" -> "待复核";
            case "pending" -> "待佐证";
            case "expired" -> "证据已过期";
            default -> "待确认";
        };
    }

    /** The visible row is the hit target; text and decorative children cannot consume it. */
    static void clickTarget(View view, Runnable action) {
        passiveChildren(view);
        view.setMinimumHeight(Math.max(view.getMinimumHeight(), Ui.dp(view.getContext(), 48)));
        view.setFocusable(true);
        Ui.click(view, action);
        Ui.press(view);
    }

    private static void passiveChildren(View view) {
        if (!(view instanceof ViewGroup group)) return;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            child.setClickable(false);
            child.setLongClickable(false);
            child.setFocusable(false);
            passiveChildren(child);
        }
    }

    static String recordRoute(String id) {
        return RECORD + Uri.encode(id);
    }

    static String groupRoute(String kind) {
        return GROUP + Uri.encode(kind);
    }

    private static String recordId(String route) {
        return route.startsWith(RECORD) ? Uri.decode(route.substring(RECORD.length())) : "";
    }

    private static String groupKind(String route) {
        return route.startsWith(GROUP) ? Uri.decode(route.substring(GROUP.length())) : "";
    }

    long revision() {
        return revision;
    }

    void openRecord(Bundle metadata) {
        String id = metadata.getString("id", "");
        if (!id.isBlank()) remember(metadata);
        openRecordById(id);
    }

    void openRecordById(String id) {
        if (id.isBlank()) {
            controller.tasks.notice("这条记录尚无可浏览的存档，请刷新学习记录");
            return;
        }
        navigate.accept(recordRoute(id));
    }

    private void remember(Bundle metadata) {
        String id = metadata.getString("id", "");
        if (id.isBlank()) return;
        Bundle previous = records.get(id);
        if (previous != null) metadata = currentMetadata(metadata, previous);
        if (previous == null) records.put(id, new Bundle(metadata));
        else if (metadataChanged(metadata, previous)) {
            boolean evidenceChanged = modelChanged(metadata, previous) || protocolChanged(metadata, previous);
            Bundle merged = mergeMetadata(previous, metadata);
            records.put(id, merged);
            if (evidenceChanged) invalidateRecordRead(id);
            if (evidenceChanged && id.equals(recordId(activeRoute))) read("record", id, true);
        }
    }

    void openGroup(String kind) {
        navigate.accept(groupRoute(kind));
    }

    /** Navigation requests data; rendering itself never starts work. */
    void activate(String route) {
        activeRoute = route;
        if (readerRetry != null && !readerRetry.source().equals(recordId(route))) readerRetry = null;
        if (suspended || disposed) return;
        String next = route.startsWith(GROUP) ? "group:" + groupKind(route)
                : handles(route) ? "record:" + recordId(route) : "";
        if (!next.equals(readingKey)) cancelReadsExcept(next);
        readingKey = next;
        if (!handles(route)) return;
        if (route.startsWith(GROUP)) read("group", groupKind(route), true);
        else {
            read("record", recordId(route), true);
            loadLinkedReader(false);
        }
    }

    /** Late actions also arrive through bounded controller notifications for older history. */
    void observeSnapshot(Bundle smart, String route) {
        activeRoute = route;
        String owner = controller.snapshot.getString("generation", "");
        long wallet = controller.walletEpoch();
        boolean replaced = observedWalletEpoch >= 0 && observedWalletEpoch != wallet
                || !owner.isEmpty() && !walletGeneration.isEmpty() && !owner.equals(walletGeneration);
        if (!owner.isEmpty() || observedWalletEpoch >= 0) observedWalletEpoch = wallet;
        if (!owner.isEmpty()) walletGeneration = owner;
        long next = smart.getLong("learningGeneration", Long.MIN_VALUE);
        boolean cleared = next != Long.MIN_VALUE && learningGeneration != Long.MIN_VALUE && next != learningGeneration;
        if (replaced || next != Long.MIN_VALUE) learningGeneration = next;
        if (replaced || cleared) {
            ++cacheEpoch;
            readerRetry = null;
            cancelReadsExcept("");
            main.removeCallbacks(refreshVisibleGroup);
            groupRefreshPosted = false;
            records.clear();
            conflicts.clear();
            reads.clear();
            actions.clear();
            groupUpdates.clear();
            selectedClues.clear();
            expandedEntries.clear();
            expandedCollections.clear();
            clueOffsets.clear();
            membership = null;
            updateMembership(smart);
            touch();
            activate(route);
            return;
        }
        if (updateMembership(smart)) invalidateGroups();
        List<ProbeController.LearningUpdate> updates = controller.learningUpdatesAfter(observedLearningUpdate);
        if (!updates.isEmpty()) observedLearningUpdate = updates.get(updates.size() - 1).sequence();
        if (records.isEmpty()) return;
        boolean any = false, current = false;
        String selected = recordId(route);
        List<Bundle> metadataRows = UiState.rows(smart, "learningRows");
        if (!updates.isEmpty()) {
            metadataRows = new ArrayList<>(metadataRows);
            for (ProbeController.LearningUpdate update : updates) metadataRows.add(update.metadata());
        }
        for (Bundle metadata : metadataRows) {
            String id = metadata.getString("id", "");
            Bundle selectedRow = records.get(selected);
            if (selectedRow != null && selected.equals(metadata.getString("protocolRefId", ""))
                    && metadata.getLong("protocolRefRevision") > selectedRow.getLong("revision")) {
                ReadState target = state("record", selected);
                long wanted = metadata.getLong("protocolRefRevision");
                if (wanted > target.requestedProtocolRevision) {
                    target.requestedProtocolRevision = wanted;
                    invalidateRecordRead(selected);
                    current = true;
                }
            }
            Bundle old = records.get(id);
            if (old != null) metadata = currentMetadata(metadata, old);
            if (old == null || !metadataChanged(metadata, old)) continue;
            boolean modelChanged = modelChanged(metadata, old);
            boolean evidenceChanged = modelChanged || protocolChanged(metadata, old);
            Bundle merged = mergeMetadata(old, metadata);
            records.put(id, merged);
            if (evidenceChanged) invalidateRecordRead(id);
            if (!"conflict".equals(merged.getString("status"))) conflicts.remove(id);
            if (modelChanged) updateGroups(id, merged);
            else replaceGroupMetadata(id, merged);
            any = true;
            current |= evidenceChanged && id.equals(selected);
        }
        if (!any && !current) return;
        if (any) touch();
        if (current) read("record", selected, true);
        loadLinkedReader(false);
    }

    private void invalidateRecordRead(String id) {
        ReadState record = reads.get("record:" + id);
        if (record == null) return;
        controller.cancelLearningRead(record.ticket);
        record.ticket = null;
        record.hasData |= record.loaded;
        record.loaded = false;
        record.invalidated = true;
        ++record.request;
        record.loading = false;
    }

    private static boolean modelChanged(Bundle next, Bundle old) {
        return next.getLong("revision") != old.getLong("revision")
                || !next.getString("status", "").equals(old.getString("status", ""));
    }

    private static boolean protocolChanged(Bundle next, Bundle old) {
        return !next.getString("protocolRefId", "").equals(old.getString("protocolRefId", ""))
                || next.getLong("protocolRefRevision") != old.getLong("protocolRefRevision");
    }


    private static Bundle mergeMetadata(Bundle previous, Bundle metadata) {
        Bundle merged = new Bundle(previous);
        if (protocolChanged(metadata, previous) && !metadata.containsKey("clues") && previous.containsKey("clues")) {
            var clues = new ArrayList<>(UiState.rows(previous, "clues"));
            clues.removeIf(clue -> "reader".equals(clue.getString("kind")));
            merged.putParcelableArrayList("clues", clues);
        }
        // An accepted newer projection can prove absence; putAll alone cannot remove keys.
        for (String key : List.of("protocolRefId", "protocolRefRevision", "protocolHistoryGeneration", "protocolHistoryRevision", "protocolSummary"))
            merged.remove(key);
        merged.putAll(metadata);
        return merged;
    }


    private static boolean participates(Bundle row) {
        String status = row.getString("status", "");
        return row.getBoolean("participates", "active".equals(status) || "trial".equals(status));
    }

    private static boolean metadataChanged(Bundle next, Bundle old) {
        if (next.getLong("revision") < old.getLong("revision")) return false;
        if (modelChanged(next, old) || protocolChanged(next, old) || participates(next) != participates(old)) return true;
        if (next.containsKey("wall") && next.getLong("wall") != old.getLong("wall")
                || next.containsKey("aid") && !next.getString("aid", "").equals(old.getString("aid", ""))
                || next.containsKey("canRevoke") && next.getBoolean("canRevoke") != old.getBoolean("canRevoke")
                || next.containsKey("canRestore") && next.getBoolean("canRestore") != old.getBoolean("canRestore"))
            return true;
        if (hasProtocolProjection(next) != hasProtocolProjection(old)
                || hasProtocolProjection(next) && compareProtocolProjection(next, old) != 0) return true;
        for (String key : List.of("name", "summary", "detail", "reason"))
            if (!next.getString(key, "").equals(old.getString(key, ""))) return true;
        return false;
    }

    private static long groupCount(Bundle smart, String key) {
        return smart.containsKey(key) ? smart.getInt(key) : Long.MIN_VALUE;
    }

    private boolean updateMembership(Bundle smart) {
        long radio = groupCount(smart, "browserRadioCount");
        long protocol = groupCount(smart, "browserProtocolCount");
        long pending = groupCount(smart, "browserPendingCount");
        List<Bundle> rows = UiState.rows(smart, "learningRows");
        GroupMembership old = membership;
        boolean sameCounts = old != null && old.radio == radio && old.protocol == protocol && old.pending == pending;
        if (old != null && old.sameOrder(rows)) {
            if (!sameCounts) membership = new GroupMembership(radio, protocol, pending, old.ids);
            return !sameCounts;
        }
        String[] ids = new String[rows.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = rows.get(i).getString("id", "");
        membership = new GroupMembership(radio, protocol, pending, ids);
        return old != null && (!sameCounts || !old.sameMembers(ids));
    }

    private void invalidateGroups() {
        for (Map.Entry<String, ReadState> entry : reads.entrySet()) {
            if (!entry.getKey().startsWith("group:")) continue;
            ReadState group = entry.getValue();
            controller.cancelLearningRead(group.ticket);
            group.ticket = null;
            group.hasData |= group.loaded;
            group.loaded = false;
            ++group.request;
            group.loading = false;
        }
        scheduleGroupRefresh();
    }

    private void replaceGroupMetadata(String id, Bundle updated) {
        for (Map.Entry<String, ReadState> entry : reads.entrySet()) {
            if (!entry.getKey().startsWith("group:")) continue;
            entry.getValue().updateRows(id, updated, false, entry.getKey().equals("group:pending"));
        }
    }

    private ReadState state(String kind, String id) {
        return reads.computeIfAbsent(kind + ":" + id, ignored -> new ReadState());
    }

    private static boolean validGroupRows(Bundle reply) {
        if (!(reply.get("rows") instanceof ArrayList<?> rows)) return false;
        for (Object item : rows)
            if (!(item instanceof Bundle row) || row.getString("id", "").isBlank()) return false;
        return true;
    }

    private void read(String kind, String id, boolean refresh) {
        if (suspended || disposed) return;
        ReadState state = state(kind, id);
        if (state.loading || state.loaded && !refresh) return;
        state.loading = true;
        state.message = "";
        long request = ++state.request;
        long epoch = cacheEpoch;
        long protocolRevision = state.requestedProtocolRevision;
        long protocolGeneration = state.requestedProtocolGeneration;
        readChanged(kind, id);
        state.ticket = controller.learningRead(
                kind,
                id,
                response -> {
                    if (state.request != request || epoch != cacheEpoch) return;
                    state.ticket = null;
                    state.loading = false;
                    Bundle row = response == null ? null : response.getBundle("row");
                    boolean success =
                            response != null
                                    && "OK".equals(response.getString("code"))
                                    && (kind.equals("record")
                                            ? row != null && id.equals(row.getString("id", ""))
                                            : validGroupRows(response));
                    Bundle known = kind.equals("record") ? records.get(id) : null;
                    boolean older = success && known != null && row.getLong("revision") < known.getLong("revision");
                    if (older) success = false;
                    state.loaded = success;
                    state.hasData |= success;
                    state.notFound = !success && response != null && "NOT_FOUND".equals(response.getString("code"));
                    state.message =
                            success ? "" : older ? "记录已有较新版本，请重新读取"
                                : response != null && "OK".equals(response.getString("code"))
                                        ? "学习资料应答不完整，请重新读取" : message(response, "读取失败，请稍后重试");
                    if (state.notFound) {
                        state.notFoundProtocolRevision = protocolRevision;
                        state.notFoundProtocolGeneration = protocolGeneration;
                        state.invalidated = false;
                        if ("record".equals(kind)) forgetRecord(id);
                    }
                    if (success && kind.equals("record")) acceptRow(id, row, response);
                    if (success && kind.equals("group")) {
                        boolean review = id.equals("pending");
                        ArrayList<Bundle> current = new ArrayList<>();
                        for (Bundle item : UiState.rows(response, "rows")) {
                            Bundle previous = records.get(item.getString("id", ""));
                            Bundle metadata = previous == null ? item
                                    : previous.getLong("revision") > item.getLong("revision") ? currentMetadata(previous, item)
                                    : currentMetadata(item, previous);
                            remember(metadata);
                            if (!review || "conflict".equals(metadata.getString("status"))) current.add(metadata);
                        }
                        state.setRows(current, review);
                    }
                    readChanged(kind, id);
                    if (kind.equals("record") && id.equals(recordId(activeRoute)))
                        loadLinkedReader(false);
                });
    }

    /** Linked protocol data updates only the original record's evidence region. */
    private void readChanged(String kind, String id) {
        String current = recordId(activeRoute);
        Bundle attachment = clue(records.get(current), "reader");
        if (kind.equals("record") && !id.equals(current) && attachment != null
                && id.equals(attachment.getString("recordId", ""))) {
            ++revision;
            View currentView = visibleEvidence(current);
            if (currentView != null && !suspended && !disposed) Ui.update(currentView, evidence(records.get(current)));
        } else touch();
    }

    private void acceptRow(String id, Bundle row, Bundle response) {
        Bundle previous = records.get(id);
        if (previous != null && row.getLong("revision") < previous.getLong("revision")) return;
        if (previous != null) row = currentMetadata(row, previous, true);
        records.put(id, new Bundle(row));
        state("record", id).invalidated = false;
        if (response.containsKey("conflicts"))
            conflicts.put(id, new ArrayList<>(UiState.rows(response, "conflicts")));
        else if (row.containsKey("conflicts"))
            conflicts.put(id, new ArrayList<>(UiState.rows(row, "conflicts")));
        else if (!"conflict".equals(row.getString("status"))) conflicts.remove(id);
    }

    private void forgetRecord(String id) {
        records.remove(id);
        conflicts.remove(id);
        groupUpdates.remove(id);
        for (Map.Entry<String, ReadState> entry : reads.entrySet()) {
            if (entry.getKey().startsWith("group:"))
                entry.getValue().updateRows(id, null, false, entry.getKey().equals("group:pending"));
        }
    }

    private Runnable inDisplayedStore(Runnable operation) {
        String wallet = controller.snapshot.getString("generation", "");
        long generation = UiState.child(controller.snapshot, "smart").getLong("learningGeneration", Long.MIN_VALUE);
        long browser = cacheEpoch, store = controller.learningStoreEpoch();
        return () -> {
            if (disposed || suspended) return;
            if (browser != cacheEpoch || store != controller.learningStoreEpoch() || controller.tasks.active("clearLearning")
                    || !wallet.equals(controller.snapshot.getString("generation", ""))
                    || generation != UiState.child(controller.snapshot, "smart").getLong("learningGeneration", Long.MIN_VALUE)) {
                controller.notice("学习数据已更新，请重新选择记录");
                return;
            }
            operation.run();
        };
    }

    private Runnable recordAction(Bundle displayed, String operation) {
        String id = displayed.getString("id", "");
        long revision = displayed.getLong("revision");
        return inDisplayedStore(() -> {
            Bundle current = records.get(id);
            if (current == null || current.getLong("revision") != revision || !recordRoute(id).equals(activeRoute)) {
                controller.notice("学习记录已更新，请重新确认操作");
                return;
            }
            action(id, operation);
        });
    }

    private void action(String id, String action) {
        if (Boolean.TRUE.equals(actions.get(id))) return;
        Bundle row = records.get(id);
        if (row == null || !state("record", id).loaded || !row.getBoolean("detailComplete", true)) return;
        String permission = action.equals("revoke") ? "canRevoke" : "canRestore";
        if (!row.getBoolean(permission)) return;
        actions.put(id, true);
        long epoch = cacheEpoch;
        touch();
        controller.learningAction(
                id,
                action,
                row.getLong("revision"),
                response -> {
                    if (epoch != cacheEpoch) return;
                    actions.remove(id);
                    Bundle updated = response == null ? null : response.getBundle("row");
                    Bundle current = records.get(id);
                    String code = response == null ? "" : response.getString("code", "");
                    boolean missing = "NOT_FOUND".equals(code);
                    if (missing && (current == null || current.getLong("revision") <= row.getLong("revision"))) {
                        invalidateRecordRead(id);
                        ReadState record = state("record", id);
                        record.notFound = true;
                        record.hasData = record.invalidated = false;
                        record.notFoundProtocolRevision = record.requestedProtocolRevision;
                        record.notFoundProtocolGeneration = record.requestedProtocolGeneration;
                        record.message = message(response, "记录已不存在，请刷新列表");
                        forgetRecord(id);
                    } else if (ProbeController.hasLearningResult(code) && updated != null && id.equals(updated.getString("id"))
                            && (current == null || updated.getLong("revision") >= current.getLong("revision"))) {
                        acceptRow(id, updated, response);
                        ReadState record = state("record", id);
                        // An older read must not resurrect the state from before this action.
                        controller.cancelLearningRead(record.ticket);
                        record.ticket = null;
                        ++record.request;
                        record.loading = false;
                        record.loaded = true;
                        record.hasData = true;
                        record.message = "";
                        updateGroups(id, updated);
                    } else if (missing || ProbeController.hasLearningResult(code) && updated != null) {
                        if (recordRoute(id).equals(activeRoute) && (missing || !state("record", id).loaded)) {
                            // Reads started before the mutation settled carry the old learning epoch.
                            invalidateRecordRead(id);
                            read("record", id, true);
                        }
                    } else if ("TIMEOUT".equals(code) || "IN_FLIGHT".equals(code) || "STALE".equals(code)
                            || "CONNECTION".equals(code) || "INVALID_RESPONSE".equals(code) || updated != null) {
                        ReadState record = state("record", id);
                        record.loaded = false;
                        record.message = message(response, "操作结果待确认，请重新读取记录");
                    }
                    touch();
                    loadLinkedReader(false);
                });
    }

    private void updateGroups(String id, Bundle updated) {
        Bundle newest = records.get(id);
        if (newest != null && updated.getLong("revision") < newest.getLong("revision")) return;
        String version = updated.getLong("revision") + ":" + updated.getString("status", "");
        if (version.equals(groupUpdates.put(id, version))) return;
        for (Map.Entry<String, ReadState> entry : reads.entrySet()) {
            if (!entry.getKey().startsWith("group:")) continue;
            ReadState group = entry.getValue();
            controller.cancelLearningRead(group.ticket);
            group.ticket = null;
            boolean pendingGroup = entry.getKey().equals("group:pending");
            boolean conflict = "conflict".equals(updated.getString("status"));
            group.updateRows(id, pendingGroup && !conflict ? null : updated, pendingGroup && conflict, pendingGroup);
            group.hasData |= group.loaded;
            group.loaded = false;
            ++group.request;
            group.loading = false;
        }
        scheduleGroupRefresh();
    }

    private void scheduleGroupRefresh() {
        if (suspended || disposed || !activeRoute.startsWith(GROUP) || groupRefreshPosted) return;
        groupRefreshPosted = true;
        main.post(refreshVisibleGroup);
    }

    private void cancelReadsExcept(String... keep) {
        for (Map.Entry<String, ReadState> entry : reads.entrySet()) {
            if (java.util.Arrays.asList(keep).contains(entry.getKey())) continue;
            ReadState state = entry.getValue();
            controller.cancelLearningRead(state.ticket);
            state.ticket = null;
            if (state.loading) {
                ++state.request;
                state.loading = false;
                state.hasData |= state.loaded;
            }
        }
    }

    void suspend() {
        suspended = true;
        readerRetry = null;
        readingKey = "";
        activeRoute = "";
        cancelReadsExcept("");
        main.removeCallbacks(refreshVisibleGroup);
        groupRefreshPosted = false;
    }

    void resume(String route) {
        if (disposed) return;
        suspended = false;
        activate(route);
    }

    void dispose() {
        suspend();
        disposed = true;
        ++cacheEpoch;
    }

    private static String message(Bundle response, String fallback) {
        if (response == null) return fallback;
        String value = response.getString("message", "");
        return value.isBlank() ? fallback : value;
    }

    private void touch() {
        ++revision;
        if (!suspended && !disposed) changed.run();
    }

    void save(Bundle state) {
        if (!walletGeneration.isEmpty()) state.putString("learningBrowserWallet", walletGeneration);
        if (learningGeneration != Long.MIN_VALUE) state.putLong("learningBrowserGeneration", learningGeneration);
        Bundle savedQueries = new Bundle(), savedFilters = new Bundle(), selected = new Bundle();
        Bundle expanded = new Bundle(), offsets = new Bundle();
        for (Map.Entry<String, String> entry : queries.entrySet())
            savedQueries.putString(entry.getKey(), entry.getValue());
        for (Map.Entry<String, String> entry : filters.entrySet())
            savedFilters.putString(entry.getKey(), entry.getValue());
        state.putBundle("learningQueries", savedQueries);
        state.putBundle("learningFilters", savedFilters);
        selectedClues.forEach(selected::putString);
        expandedEntries.forEach((key, value) -> expanded.putStringArrayList(key, new ArrayList<>(value)));
        clueOffsets.forEach(offsets::putInt);
        state.putBundle("learningSelectedClues", selected);
        state.putBundle("learningExpandedEntries", expanded);
        state.putStringArrayList("learningExpandedCollections", new ArrayList<>(expandedCollections));
        state.putBundle("learningClueOffsets", offsets);
    }

    void restore(Bundle state) {
        if (state == null) return;
        walletGeneration = state.getString("learningBrowserWallet", "");
        learningGeneration = state.getLong("learningBrowserGeneration", Long.MIN_VALUE);
        Bundle savedQueries = UiState.child(state, "learningQueries");
        Bundle savedFilters = UiState.child(state, "learningFilters");
        for (String key : savedQueries.keySet()) queries.put(key, savedQueries.getString(key, ""));
        for (String key : savedFilters.keySet()) filters.put(key, savedFilters.getString(key, "all"));
        Bundle selected = UiState.child(state, "learningSelectedClues");
        Bundle expanded = UiState.child(state, "learningExpandedEntries");
        Bundle offsets = UiState.child(state, "learningClueOffsets");
        for (String key : selected.keySet()) selectedClues.put(key, selected.getString(key, ""));
        for (String key : expanded.keySet()) {
            ArrayList<String> ids = expanded.getStringArrayList(key);
            if (ids != null) expandedEntries.put(key, new LinkedHashSet<>(ids));
        }
        ArrayList<String> collections = state.getStringArrayList("learningExpandedCollections");
        if (collections != null) expandedCollections.addAll(collections);
        for (String key : offsets.keySet()) clueOffsets.put(key, Math.max(0, offsets.getInt(key)));
    }

    static boolean matches(Bundle row, String query, String status) {
        if (!status.equals("all") && !status.equals(row.getString("status", "")))
            return false;
        String needle = query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return true;
        StringBuilder words = new StringBuilder();
        for (String key : new String[] {"name", "aid", "summary", "detail", "reason"})
            words.append(row.getString(key, "")).append(' ');
        return words.toString().toLowerCase(Locale.ROOT).contains(needle);
    }

    String title(String route) {
        if (route.startsWith(GROUP)) return switch (groupKind(route)) {
            case "radio" -> "现场关联";
            case "protocol" -> "协议关联";
            default -> "待复核";
        };
        return "学习记录详情";
    }

    void render(LinearLayout root, String route) {
        activeRoute = route;
        if (route.startsWith(RECORD)) recordPage(root, recordId(route));
        else if (route.startsWith(GROUP)) groupPage(root, groupKind(route));
    }

    private void recordPage(LinearLayout root, String id) {
        ReadState state = state("record", id);
        Bundle row = records.get(id);
        if (row != null) {
            root.addView(recordBanner(row));
            Ui.gap(root, 16);
        }
        readNotice(root, state, () -> read("record", id, true));
        if (row == null) return;
        if (!row.getBoolean("detailComplete", true)) {
            LinearLayout incomplete = Ui.panel(context);
            incomplete.setTag("learning-detail-incomplete:" + id);
            incomplete.addView(Ui.muted(context,
                    row.getString("detailError", "完整线索暂不可用，当前仅展示已同步记录"), 14));
            Ui.gap(incomplete, 12);
            incomplete.addView(Ui.actionButton(context, "refresh", "重读完整详情",
                    () -> read("record", id, true)), new LinearLayout.LayoutParams(-1, -2));
            root.addView(incomplete);
            Ui.gap(root, 12);
        }
        if (!row.containsKey("clues") && row.getString("protocolRefId", "").isBlank()) return;
        root.addView(evidence(row));
        if (!row.containsKey("clues")) return;
        Ui.gap(root, 20);
        String status = row.getString("status", "pending");
        boolean working = Boolean.TRUE.equals(actions.get(id));
        boolean actionable = state.loaded && row.getBoolean("detailComplete", true);
        boolean protocol = id.startsWith("protocol:");
        boolean linked = !row.getString("protocolRefId", "").isBlank();
        String scope = protocol ? "协议关联" : linked ? "现场记录" : "这条学习";
        if (status.equals("conflict")) {
            conflictPanel(root, id, row, actionable, working);
        } else if (row.getBoolean("canRevoke") && actionable) {
            Button revoke = Ui.actionButton(context, "trash", working ? "正在撤销…" : "撤销" + scope,
                    recordAction(row, "revoke"));
            revoke.setTag("learning-revoke:" + id);
            revoke.setEnabled(!working);
            root.addView(revoke, new LinearLayout.LayoutParams(-1, -2));
            operationNote(root, protocol ? "撤销后这条协议关联不再参与匹配，原始记录保留"
                    : linked ? "现场记录与读卡器关联分别管理"
                    : "撤销后不再参与匹配，历史线索仍会保留");
        } else if (row.getBoolean("canRestore") && actionable) {
            Button restore = Ui.actionButton(context, "refresh", working ? "正在恢复…" : "恢复" + scope,
                    recordAction(row, "restore"));
            restore.setTag("learning-restore:" + id);
            restore.setEnabled(!working);
            root.addView(restore, new LinearLayout.LayoutParams(-1, -2));
            operationNote(root, protocol ? "按原证据和原时间恢复协议关联"
                    : linked ? "现场记录与读卡器关联分别管理"
                    : "按原证据和原时间恢复，不新增一次刷卡");
        }
    }

    /** The segment and its raw observations live inside the existing record viewport. */
    private LinearLayout evidence(Bundle record) {
        String id = record.getString("id", "");
        List<Bundle> clues = displayClues(record);
        String selected = selectedClues.getOrDefault(id, "");
        boolean selectedAvailable = false;
        for (Bundle item : clues)
            if (selected.equals(item.getString("kind"))) selectedAvailable = true;
        if (!selectedAvailable) {
            selected = clues.isEmpty() ? "" : clues.get(0).getString("kind", "");
            // Preserve the original default when a record now also exposes empty
            // wireless types solely to explain their archived collection state.
            for (Bundle item : clues) if (!UiState.rows(item, "entries").isEmpty() || linkedReader(item)) {
                selected = item.getString("kind", ""); break;
            }
        }
        selectedClues.put(id, selected);
        LinearLayout evidence = Ui.column(context);
        evidence.setTag("learning-evidence:" + id);
        if (!clues.isEmpty()) {
            LinearLayout panel = Ui.panel(context);
            panel.setPadding(Ui.dp(context, 4), Ui.dp(context, 4), Ui.dp(context, 4), Ui.dp(context, 4));
            ClueTabs tabs = new ClueTabs(context);
            tabs.setTag("learning-clue-tabs:" + id);
            for (Bundle item : clues) tabs.addView(clueTab(record, item, selected));
            panel.addView(tabs, new LinearLayout.LayoutParams(-1, -2));
            evidence.addView(panel, new LinearLayout.LayoutParams(-1, -2));
            Ui.gap(evidence, 16);
        }
        Bundle chosen = null;
        for (Bundle item : clues) if (selected.equals(item.getString("kind", ""))) chosen = item;
        if (chosen == null) {
            empty(evidence, record.getBoolean("detailComplete", true)
                    ? "未保存线索" : "线索尚未完整同步，请重读完整详情");
        } else if (linkedReader(chosen) && !chosen.getString("recordId", "").equals(id)
                && UiState.rows(chosen, "entries").isEmpty()) readerEvidence(evidence, record, chosen);
        else clueObservations(evidence, id, chosen);
        return evidence;
    }

    private boolean hasObservations(Bundle record, Bundle clue) {
        if (!UiState.rows(clue, "entries").isEmpty()) return true;
        if (wireless(clue.getString("kind", "")) && !clue.getString("collectionStatus", "").isBlank()) return true;
        if (!linkedReader(clue)) return false;
        String owner = clue.getString("recordId", "");
        if (owner.equals(record.getString("id", ""))) return false;
        ReadState target = reads.get("record:" + owner);
        long expected = record.getLong("protocolRefRevision");
        if (target != null && !target.invalidated && target.notFound
                && target.notFoundProtocolGeneration == record.getLong("protocolHistoryGeneration", Long.MIN_VALUE)
                && target.notFoundProtocolRevision >= expected) return false;
        Bundle cached = currentReader(record, clue);
        return cached == null || !cached.getBoolean("detailComplete", true)
                || hasEntries(clue(cached, "reader"));
    }

    private static boolean hasEntries(Bundle clue) {
        return clue != null && !UiState.rows(clue, "entries").isEmpty();
    }

    private static boolean linkedReader(Bundle clue) {
        return clue != null && "reader".equals(clue.getString("kind", ""))
                && !clue.getString("recordId", "").isBlank();
    }

    private Bundle currentReader(Bundle record, Bundle attachment) {
        String owner = attachment.getString("recordId", "");
        ReadState target = reads.get("record:" + owner);
        Bundle cached = records.get(owner);
        return cached != null && cached.containsKey("clues")
                && (target == null || !target.invalidated && !target.notFound
                        && target.requestedProtocolGeneration == record.getLong("protocolHistoryGeneration", Long.MIN_VALUE))
                && cached.getLong("revision") >= record.getLong("protocolRefRevision") ? cached : null;
    }

    private boolean readerRetryMatches(Bundle record, Bundle attachment) {
        return readerRetry != null && record != null && attachment != null
                && readerRetry.epoch() == cacheEpoch
                && readerRetry.source().equals(record.getString("id", ""))
                && readerRetry.owner().equals(attachment.getString("recordId", ""))
                && readerRetry.revision() == record.getLong("protocolRefRevision")
                && readerRetry.generation() == record.getLong("protocolHistoryGeneration", Long.MIN_VALUE);
    }

    /** Resolve the visible record's archive count without waiting for a tab selection.
     * Navigation, accepted metadata and data completion own this bounded read; rendering is passive. */
    private void loadLinkedReader(boolean retry) {
        String id = recordId(activeRoute);
        if (id.isBlank()) return;
        Bundle record = records.get(id), attachment = clue(record, "reader");
        if (!readerRetryMatches(record, attachment)) readerRetry = null;
        if (record == null || !linkedReader(attachment)
                || id.equals(attachment.getString("recordId", ""))
                || !UiState.rows(attachment, "entries").isEmpty()) {
            readerRetry = null;
            // A removed or replaced attachment cannot complete against the visible record.
            cancelReadsExcept("record:" + id);
            return;
        }
        String owner = attachment.getString("recordId", "");
        cancelReadsExcept("record:" + id, "record:" + owner);
        ReadState target = state("record", owner);
        long generation = record.getLong("protocolHistoryGeneration", Long.MIN_VALUE);
        if (target.requestedProtocolGeneration != generation) {
            // An archive generation may reuse an ID and a revision. Its old absence, fields
            // and in-flight completion are not evidence about the new reference.
            controller.cancelLearningRead(target.ticket);
            target.ticket = null;
            ++target.request;
            target.loading = target.loaded = target.hasData = target.notFound = false;
            target.invalidated = true;
            target.message = "";
            target.requestedProtocolRevision = 0;
            records.remove(owner);
            conflicts.remove(owner);
        }
        long expected = record.getLong("protocolRefRevision");
        if (target.loading) {
            if (target.requestedProtocolRevision >= expected) return;
            // A newer reference supersedes its older in-flight read even on a different tab.
            controller.cancelLearningRead(target.ticket);
            target.ticket = null;
            ++target.request;
            target.loading = false;
            target.invalidated = true;
            target.message = "";
        }
        retry |= readerRetryMatches(record, attachment);
        if (!retry && !hasObservations(record, attachment)) return;
        // The controller has one pending read slot. Let the source finish first so an
        // attachment refresh cannot replace the source's queued full-detail request.
        if (state("record", id).loading) {
            if (retry && readerRetry == null) {
                readerRetry = new ReaderRetry(id, owner, cacheEpoch, expected, generation);
                readChanged("record", owner);
            }
            return;
        }
        readerRetry = null;
        Bundle cached = records.get(owner), cachedClue = clue(cached, "reader");
        if (!retry && !target.invalidated && cached != null && cached.getLong("revision") >= expected
                && cached.getBoolean("detailComplete", true) && cachedClue != null
                && !UiState.rows(cachedClue, "entries").isEmpty()) return;
        long wanted = cached == null ? expected : Math.max(expected, cached.getLong("revision"));
        // A failed or partial read waits for explicit retry. A newer reference gets one new read.
        if (!retry && target.request > 0 && target.requestedProtocolRevision >= wanted
                && (target.loaded || !target.message.isBlank())) return;
        target.requestedProtocolRevision = wanted;
        target.requestedProtocolGeneration = generation;
        read("record", owner, true);
    }

    private void readerEvidence(LinearLayout root, Bundle record, Bundle attachment) {
        String id = record.getString("id", ""), owner = attachment.getString("recordId", "");
        ReadState target = state("record", owner);
        Bundle cached = currentReader(record, attachment);
        Bundle savedClue = clue(cached, "reader");
        boolean waiting = readerRetryMatches(record, attachment);
        boolean available = savedClue != null && !UiState.rows(savedClue, "entries").isEmpty();
        boolean complete = available && cached.getBoolean("detailComplete", true);
        if (target.loading || waiting || !target.message.isBlank() || !complete) {
            LinearLayout notice = Ui.panel(context);
            notice.setTag("learning-reader-status:" + id);
            if (!available) {
                notice.addView(typeHeading("reader", ""));
                Ui.gap(notice, 12);
            }
            if (target.loading || waiting) {
                LinearLayout loading = Ui.row(context);
                loading.addView(new ProgressRing(context),
                        new LinearLayout.LayoutParams(Ui.dp(context, 22), Ui.dp(context, 22)));
                TextView label = Ui.muted(context, waiting ? "等待记录读取完成后重读读卡器资料" : "正在读取读卡器资料", 14);
                label.setPadding(Ui.dp(context, 10), 0, 0, 0);
                loading.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                notice.addView(loading);
            } else {
                String message = !target.message.isBlank() ? target.message
                        : cached != null && !cached.getBoolean("detailComplete", true)
                                ? cached.getString("detailError", "读卡器资料尚未完整同步")
                        : records.containsKey(owner) && cached == null ? "关联已更新，请重读读卡器资料"
                        : "读卡器资料尚未读取";
                notice.addView(Ui.muted(context, message, 14));
                Ui.gap(notice, 10);
                Button retry = Ui.actionButton(context, "refresh", "重读读卡器资料", () -> loadLinkedReader(true));
                retry.setTag("learning-reader-retry:" + id);
                notice.addView(retry, new LinearLayout.LayoutParams(-1, -2));
            }
            if (!available && attachment.getInt("eventCount", attachment.getInt("count")) > 0) {
                Ui.gap(notice, 10);
                notice.addView(Ui.muted(context, "保存了 "
                        + attachment.getInt("eventCount", attachment.getInt("count")) + " 个协议事件", 14));
            }
            root.addView(notice, new LinearLayout.LayoutParams(-1, -2));
            Ui.gap(root, 12);
        }
        if (available) {
            Bundle linked = new Bundle(savedClue);
            linked.putString("recordId", owner);
            clueObservations(root, id, linked);
        } else readerManagement(root, id, owner);
    }

    private View clueTab(Bundle record, Bundle clue, String selected) {
        String kind = clue.getString("kind", "reader");
        boolean chosen = selected.equals(kind);
        LinearLayout tab = Ui.row(context);
        tab.setTag("learning-clue-tab:" + kind);
        tab.setGravity(Gravity.CENTER);
        tab.setMinimumWidth(Ui.dp(context, 48));
        tab.setMinimumHeight(Ui.dp(context, 48));
        tab.setPadding(Ui.dp(context, 6), Ui.dp(context, 10), Ui.dp(context, 6), Ui.dp(context, 10));
        tab.setSelected(chosen);
        int color = chosen ? Ui.palette(context).accent() : Ui.palette(context).muted();
        if (chosen) {
            android.graphics.drawable.GradientDrawable tint = Ui.background(Ui.palette(context).tint(), context);
            tint.setCornerRadius(Ui.dp(context, 14));
            tab.setBackground(tint);
        }
        tab.addView(Ui.icon(context, glyph(kind), 22, color));
        Bundle cached = kind.equals("reader") ? currentReader(record, clue) : null;
        boolean pending = kind.equals("reader") && UiState.rows(clue, "entries").isEmpty()
                && !hasEntries(clue(cached, "reader"));
        String count = kind.equals("reader") ? pending ? "…" : "1"
                : Integer.toString(LearningClueRows.count(clue));
        TextView amount = Ui.text(context, count, 16);
        amount.setTextColor(color);
        amount.setGravity(Gravity.CENTER);
        amount.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams amountLp = new LinearLayout.LayoutParams(-2, -2);
        amountLp.leftMargin = Ui.dp(context, 8);
        tab.addView(amount, amountLp);
        ReadState reader = reads.get("record:" + clue.getString("recordId", ""));
        String spokenCount = kind.equals("reader") ? pending
                ? readerRetryMatches(record, clue) ? "等待记录读取完成后重读存档"
                : reader != null && reader.loading ? "正在加载存档"
                : reader != null && !reader.message.isBlank() ? "存档读取失败，可重试" : "存档待加载"
                : "1 份协议存档" : count + " 条";
        tab.setContentDescription(clueLabel(kind) + "，" + spokenCount
                + (chosen ? "，已选中" : "，切换线索类型"));
        clickTarget(tab, () -> selectClue(record.getString("id", ""), kind));
        return tab;
    }

    /** Kept package-visible so callers can select a type without adding a navigation level. */
    void selectClue(String id, String kind) {
        Bundle record = records.get(id), selected = clue(record, kind);
        if (record == null || selected == null || !hasObservations(record, selected)) return;
        if (kind.equals(selectedClues.get(id))) return;
        View current = visibleEvidence(id);
        ScrollView scroll = parentScroll(current);
        String previous = selectedClues.getOrDefault(id, "");
        if (scroll != null) clueOffsets.put(id + ":" + previous, scroll.getScrollY());
        selectedClues.put(id, kind);
        ++revision;
        if (current == null) return;
        // The banner, actions, scroll view and MainActivity back stack retain their identities.
        Ui.update(current, evidence(record));
        if (scroll != null) {
            int offset = clueOffsets.getOrDefault(id + ":" + kind, scroll.getScrollY());
            // Restore after measuring the new contents; scrollTo before layout would clamp a
            // returning long tab against the previous short tab's height and lose its position.
            current.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    if (current.getViewTreeObserver().isAlive())
                        current.getViewTreeObserver().removeOnPreDrawListener(this);
                    if (current.isAttachedToWindow() && recordRoute(id).equals(activeRoute)
                            && kind.equals(selectedClues.get(id))) scroll.scrollTo(0, offset);
                    return true;
                }
            });
        }
    }

    private View visibleEvidence(String id) {
        if (!(context instanceof android.app.Activity activity) || !recordRoute(id).equals(activeRoute)) return null;
        return attachedTag(activity.getWindow().getDecorView(), "learning-evidence:" + id);
    }

    private static ScrollView parentScroll(View view) {
        for (android.view.ViewParent parent = view == null ? null : view.getParent(); parent != null; parent = parent.getParent())
            if (parent instanceof ScrollView scroll) return scroll;
        return null;
    }

    private void clueObservations(LinearLayout root, String id, Bundle clue) {
        String kind = clue.getString("kind", "reader");
        List<LearningClueRows.Row> rows = LearningClueRows.rows(clue);
        if (!expandedEntries.containsKey(id) && !rows.isEmpty()) {
            Set<String> initiallyOpen = new LinkedHashSet<>();
            initiallyOpen.add(kind + ":" + rows.get(0).key());
            expandedEntries.put(id, initiallyOpen);
        }
        LinearLayout content = Ui.column(context);
        content.setTag("learning-observations:" + id + ":" + kind);
        LinearLayout panel = Ui.panel(context);
        boolean identities = rows.stream().allMatch(item -> item.key().startsWith("identity:"));
        String amount = kind.equals("reader") ? "1 份协议存档"
                : rows.size() + (kind.equals("wifi") && identities ? " 个接入点"
                : kind.equals("bluetooth") && identities ? " 个设备" : " 条观察");
        panel.addView(typeHeading(kind, amount));
        Ui.gap(panel, 12);
        if (wireless(kind)) {
            panel.addView(collectionState(id, kind, clue), new LinearLayout.LayoutParams(-1, -2));
            if (!rows.isEmpty()) Ui.gap(panel, 12);
        }
        if (kind.equals("reader") && clue.containsKey("eventCount")) {
            panel.addView(Ui.muted(context, "保存了 " + clue.getInt("eventCount") + " 个协议事件", 14));
            Ui.gap(panel, 12);
        }
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) Ui.gap(panel, 10);
            panel.addView(observation(id, kind, rows.get(i)), new LinearLayout.LayoutParams(-1, -2));
        }
        content.addView(panel, new LinearLayout.LayoutParams(-1, -2));
        root.addView(content, new LinearLayout.LayoutParams(-1, -2));
        if (kind.equals("reader")) readerManagement(root, id, clue.getString("recordId", ""));
    }

    private static boolean wireless(String kind) {
        return kind.equals("wifi") || kind.equals("bluetooth") || kind.equals("cell");
    }

    /** Collection state explains this archived snapshot; it is never an observation. */
    private View collectionState(String id, String kind, Bundle clue) {
        LinearLayout box = Ui.column(context);
        box.setTag("learning-collection-state:" + kind);
        box.addView(Ui.muted(context, "当时采集状态", 13));
        Ui.gap(box, 5);
        String status = clue.getString("collectionStatus", "");
        if (status.isBlank()) status = "当时采集状态未记录";
        box.addView(rawText(status, 15, false), new LinearLayout.LayoutParams(-1, -2));
        List<Bundle> fields = UiState.rows(clue, "collectionDetails");
        if (fields.isEmpty()) return box;
        String key = id + ":" + kind;
        boolean expanded = expandedCollections.contains(key);
        LinearLayout toggle = Ui.row(context);
        toggle.setTag("learning-collection-toggle:" + kind);
        toggle.setPadding(0, Ui.dp(context, 6), 0, Ui.dp(context, 6));
        String label = expanded ? "收起采集详情" : "查看采集详情";
        toggle.addView(Ui.muted(context, label, 13), new LinearLayout.LayoutParams(0, -2, 1));
        toggle.addView(Ui.icon(context, expanded ? "up" : "down", 18, Ui.palette(context).muted()));
        toggle.setSelected(expanded);
        toggle.setContentDescription(clueLabel(kind) + "，" + label);
        clickTarget(toggle, () -> {
            if (!expandedCollections.remove(key)) expandedCollections.add(key);
            ++revision;
            View current = visibleEvidence(id); Bundle record = records.get(id);
            if (current != null && record != null) Ui.update(current, evidence(record));
        });
        box.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
        ExpansionLayout details = new ExpansionLayout(context, expanded);
        details.storeEpoch = controller.learningStoreEpoch();
        details.setTag("learning-collection-details:" + kind);
        if (expanded) {
            for (Bundle field : fields) {
                Ui.separator(details);
                LinearLayout line = Ui.column(context);
                line.setPadding(0, Ui.dp(context, 8), 0, Ui.dp(context, 8));
                line.addView(Ui.muted(context, field.getString("label", "资料"), 13));
                Ui.gap(line, 4);
                line.addView(rawText(field.getString("value", "未记录"), 15, false), new LinearLayout.LayoutParams(-1, -2));
                details.addView(line, new LinearLayout.LayoutParams(-1, -2));
            }
        }
        box.addView(details, new LinearLayout.LayoutParams(-1, -2));
        return box;
    }

    private LinearLayout typeHeading(String kind, String amount) {
        boolean stacked = Ui.stack(context);
        LinearLayout heading = stacked ? Ui.column(context) : Ui.row(context);
        heading.setTag("learning-clue-heading:" + kind);
        heading.addView(Ui.title(context, clueLabel(kind), 19),
                new LinearLayout.LayoutParams(stacked ? -1 : 0, -2, stacked ? 0 : 1));
        if (!amount.isBlank()) {
            TextView count = Ui.muted(context, amount, 13);
            count.setPadding(Ui.dp(context, stacked ? 0 : 8), Ui.dp(context, stacked ? 5 : 0), 0, 0);
            heading.addView(count);
        }
        return heading;
    }

    private void readerManagement(LinearLayout root, String id, String owner) {
        if (!owner.isBlank() && !owner.equals(id)) {
            Ui.gap(root, 12);
            Button manage = Ui.actionButton(context, "nfc", "管理这条协议关联",
                    inDisplayedStore(() -> navigate.accept(recordRoute(owner))));
            manage.setTag("learning-protocol-management:" + owner);
            root.addView(manage, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private View observation(String id, String kind, LearningClueRows.Row row) {
        String key = kind + ":" + row.key();
        boolean expanded = expandedEntries.getOrDefault(id, Set.of()).contains(key);
        LinearLayout box = Ui.column(context);
        box.setTag("learning-clue-entry:" + key);
        box.setBackground(Ui.surface(context, 12));
        HyperMaterial.bind(box, 12);
        LinearLayout header = Ui.row(context);
        header.setTag("learning-clue-entry-toggle:" + key);
        header.setPadding(Ui.dp(context, 12), Ui.dp(context, 12), Ui.dp(context, 12), Ui.dp(context, 12));
        header.addView(Ui.icon(context, glyph(kind), 22, Ui.palette(context).accent()));
        LinearLayout words = Ui.column(context);
        words.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 8), 0);
        TextView title = rawText(row.title(), 16, true);
        title.setAccessibilityHeading(false);
        words.addView(title, new LinearLayout.LayoutParams(-1, -2));
        if (!row.summary().isBlank()) {
            Ui.gap(words, 4);
            TextView summary = rawText(row.summary(), 13, false);
            summary.setTextColor(Ui.palette(context).muted());
            words.addView(summary, new LinearLayout.LayoutParams(-1, -2));
        }
        header.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(Ui.icon(context, expanded ? "up" : "down", 18, Ui.palette(context).muted()));
        header.setContentDescription(row.title() + (expanded ? "，收起原始资料" : "，展开原始资料"));
        header.setSelected(expanded);
        clickTarget(header, () -> toggleObservation(id, kind, row.key()));
        box.addView(header, new LinearLayout.LayoutParams(-1, -2));
        // Details are siblings of the hit target. Never pass this container to clickTarget.
        ExpansionLayout details = new ExpansionLayout(context, expanded);
        details.storeEpoch = controller.learningStoreEpoch();
        details.setTag("learning-clue-entry-fields:" + key);
        details.setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 12), Ui.dp(context, 12));
        if (expanded) {
            for (Bundle field : row.fields()) {
                String label = field.getString("label", ""), value = field.getString("value", "");
                // Already visible without loss in the header; all identities, timestamps and
                // other original fields stay expanded, including the full timestamp precision.
                if ((label.equals("SSID") || label.equals("设备名称")) && value.equals(row.title())) continue;
                if ((label.equals("信号强度") || label.equals("采样强度")) && !value.isBlank()
                        && (row.summary().equals(value) || row.summary().startsWith(value + " · "))) continue;
                Ui.separator(details);
                LinearLayout line = Ui.column(context);
                line.setPadding(0, Ui.dp(context, 10), 0, Ui.dp(context, 10));
                line.addView(Ui.muted(context, field.getString("label", "资料"), 13));
                Ui.gap(line, 5);
                line.addView(rawText(field.getString("value", "未保存"), 16, false),
                        new LinearLayout.LayoutParams(-1, -2));
                details.addView(line, new LinearLayout.LayoutParams(-1, -2));
            }
        }
        box.addView(details, new LinearLayout.LayoutParams(-1, -2));
        return box;
    }

    private TextView rawText(String text, int size, boolean title) {
        TextView value = title ? Ui.title(context, text, size) : Ui.text(context, text, size);
        value.setSingleLine(false);
        value.setHorizontallyScrolling(false);
        value.setMaxLines(Integer.MAX_VALUE);
        value.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        value.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        return value;
    }

    private void toggleObservation(String id, String kind, String key) {
        Set<String> expanded = expandedEntries.computeIfAbsent(id, ignored -> new LinkedHashSet<>());
        String identity = kind + ":" + key;
        if (!expanded.remove(identity)) expanded.add(identity);
        ++revision;
        View current = visibleEvidence(id);
        Bundle record = records.get(id);
        if (current != null && record != null) Ui.update(current, evidence(record));
    }

    /** Equal-width segments wrap before text or touch targets become too narrow. */
    private static final class ClueTabs extends ViewGroup {
        private int columns = 1;
        ClueTabs(Context context) { super(context); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            // Measure the actual icon/count pair; three-digit counts and enlarged text
            // must wrap whole segments, never squeeze their label or their hit area.
            int minimum = Ui.dp(getContext(), 64);
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                child.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                minimum = Math.max(minimum, child.getMeasuredWidth());
            }
            columns = Math.max(1, Math.min(getChildCount(), width / Math.max(1, minimum)));
            int cell = width / columns, height = 0;
            for (int first = 0; first < getChildCount(); first += columns) {
                int rowHeight = 0;
                for (int i = first; i < Math.min(first + columns, getChildCount()); i++) {
                    View child = getChildAt(i);
                    child.measure(MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                    rowHeight = Math.max(rowHeight, child.getMeasuredHeight());
                }
                height += rowHeight;
            }
            setMeasuredDimension(resolveSize(width, widthSpec), resolveSize(height, heightSpec));
        }
        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int cell = getWidth() / columns, y = 0;
            for (int first = 0; first < getChildCount(); first += columns) {
                int height = 0;
                for (int i = first; i < Math.min(first + columns, getChildCount()); i++)
                    height = Math.max(height, getChildAt(i).getMeasuredHeight());
                for (int i = first; i < Math.min(first + columns, getChildCount()); i++) {
                    int x = (i - first) * cell;
                    getChildAt(i).layout(x, y, x + cell, y + height);
                }
                y += height;
            }
        }
        @Override protected LayoutParams generateDefaultLayoutParams() {
            return new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        }
    }

    private void groupPage(LinearLayout root, String kind) {
        ReadState state = state("group", kind);
        String query = queries.getOrDefault(kind, ""), filter = filters.getOrDefault(kind, "all");
        EditText search = new EditText(context);
        search.setTag("learning-search:" + kind);
        search.setTextSize(16);
        search.setTextColor(Ui.palette(context).ink());
        search.setHintTextColor(Ui.palette(context).muted());
        search.setHint("搜索卡片或记录内容");
        search.setContentDescription("搜索学习记录");
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setBackground(Ui.surface(context, 18));
        HyperMaterial.bind(search, 18);
        search.setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12));
        search.setMinimumHeight(Ui.dp(context, 52));
        search.setText(query);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                String value = text.toString();
                if (value.equals(queries.getOrDefault(kind, ""))) return;
                queries.put(kind, value);
                touch();
            }
        });
        root.addView(search, new LinearLayout.LayoutParams(-1, -2));
        Ui.gap(root, 12);
        ArrayList<Bundle> visible = new ArrayList<>();
        for (Bundle row : state.rows) if (matches(row, query, filter)) visible.add(row);
        LinearLayout tools = Ui.column(context);
        Button status = Ui.button(context, "状态：" + filterLabel(filter) + "  ▾", () -> {});
        status.setTag("learning-status-filter:" + kind);
        Ui.click(status, () -> chooseFilter(kind));
        tools.addView(status, new LinearLayout.LayoutParams(-2, -2));
        if (state.hasData || state.loaded || !state.rows.isEmpty()) {
            String counts = kind.equals("pending") ? "待复核 " + state.total
                    : "参与匹配 " + state.activeCount + " · 全部记录 " + state.total;
            if (!query.isBlank() || !filter.equals("all")) counts += " · 当前显示 " + visible.size();
            TextView count = Ui.muted(context, counts, 14);
            count.setPadding(Ui.dp(context, 10), Ui.dp(context, 10), Ui.dp(context, 4), Ui.dp(context, 4));
            tools.addView(count, new LinearLayout.LayoutParams(-1, -2));
        }
        root.addView(tools);
        Ui.gap(root, 12);
        readNotice(root, state, () -> read("group", kind, true));
        if (visible.isEmpty()) {
            if (state.hasData || state.loaded || !state.rows.isEmpty())
                empty(root, query.isBlank() && filter.equals("all") ? "暂无这类学习记录" : "没有符合条件的记录");
            return;
        }
        LinearLayout list = Ui.listPanel(context);
        list.setTag("learning-group-rows:" + kind);
        for (int i = 0; i < visible.size(); i++) {
            if (i > 0) Ui.separator(list);
            list.addView(browserRow(visible.get(i)));
        }
        root.addView(list);
    }

    private void chooseFilter(String kind) {
        if (!(context instanceof android.app.Activity activity)
                || !groupRoute(kind).equals(activeRoute)) return;
        // Ui.reconcile adopts the action on the old attached button. Resolve its current view
        // at click time instead of retaining the detached button from the fresh render tree.
        View anchor = attachedTag(activity.getWindow().getDecorView(), "learning-status-filter:" + kind);
        if (anchor == null) return;
        PopupMenu popup = new PopupMenu(context, anchor);
        String[] values = {"all", "active", "trial", "revoked", "pending", "conflict", "expired"};
        for (int i = 0; i < values.length; i++) {
            String value = values[i];
            popup.getMenu().add(0, i, i, filterLabel(value))
                    .setCheckable(true).setChecked(value.equals(filters.getOrDefault(kind, "all")))
                    .setOnMenuItemClickListener(item -> {
                        filters.put(kind, value);
                        touch();
                        return true;
                    });
        }
        popup.show();
    }

    private static View attachedTag(View view, String tag) {
        if (tag.equals(view.getTag()) && view.isAttachedToWindow() && view.isShown()) return view;
        if (view instanceof ViewGroup group)
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View found = attachedTag(group.getChildAt(i), tag);
                if (found != null) return found;
            }
        return null;
    }

    private View browserRow(Bundle row) {
        String id = row.getString("id", ""), status = row.getString("status", "pending");
        boolean revoked = status.equals("revoked");
        int color = revoked ? Ui.palette(context).muted() : Ui.palette(context).accent();
        LinearLayout item = Ui.row(context);
        item.setTag("browser-record:" + id);
        item.setMinimumHeight(Ui.dp(context, 80));
        item.setPadding(Ui.dp(context, 4), Ui.dp(context, 10), Ui.dp(context, 4), Ui.dp(context, 10));
        FrameLayout tile = new FrameLayout(context);
        android.graphics.drawable.GradientDrawable tileBg =
                Ui.background(revoked ? Ui.palette(context).line() : Ui.palette(context).tint(), context);
        tileBg.setCornerRadius(Ui.dp(context, 9));
        tile.setBackground(tileBg);
        ImageView scene = new ImageView(context);
        scene.setImageDrawable(SceneIcons.drawable(CardAppearanceStore.scene(context, row.getString("aid", "")), color));
        scene.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tile.addView(scene,
                new FrameLayout.LayoutParams(Ui.dp(context, 22), Ui.dp(context, 22), Gravity.CENTER));
        item.addView(tile, new LinearLayout.LayoutParams(Ui.dp(context, 36), Ui.dp(context, 36)));
        LinearLayout words = Ui.column(context);
        words.setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 8), 0);
        TextView name = Ui.title(context, row.getString("name", "卡片"), 17);
        name.setAccessibilityHeading(false);
        if (revoked) name.setTextColor(Ui.palette(context).muted());
        words.addView(name);
        Ui.gap(words, 5);
        String time = UiState.recordTime(row);
        words.addView(Ui.muted(context, time, 13));
        String summary = row.getString("summary", "");
        if (!summary.isBlank()) {
            Ui.gap(words, 5);
            words.addView(Ui.muted(context, summary, 14));
        }
        TextView badge = Ui.chip(context, statusLabel(status));
        if (revoked) badge.setTextColor(Ui.palette(context).muted());
        item.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (Ui.stack(context)) {
            Ui.gap(words, 6);
            words.addView(badge, new LinearLayout.LayoutParams(-2, -2));
        } else item.addView(badge);
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(Ui.dp(context, 18), Ui.dp(context, 18));
        arrowLp.leftMargin = Ui.dp(context, 8);
        item.addView(Ui.icon(context, "chevron", 18, Ui.palette(context).muted()), arrowLp);
        item.setContentDescription(row.getString("name", "卡片") + "，" + statusLabel(status) + "，"
                + time + "，" + summary + "，查看学习记录");
        clickTarget(item, inDisplayedStore(() -> openRecordById(id)));
        return item;
    }

    private void conflictPanel(LinearLayout root, String id, Bundle row, boolean actionable, boolean working) {
        LinearLayout panel = Ui.panel(context);
        panel.setTag("learning-conflict:" + id);
        panel.addView(Ui.title(context, "恢复存在冲突", 19));
        List<Bundle> alternatives = conflicts.getOrDefault(id, UiState.rows(row, "conflicts"));
        String reason = row.getString("reason", "");
        if (alternatives.isEmpty()) {
            Ui.gap(panel, 8);
            panel.addView(Ui.muted(context, reason.isBlank() ? "冲突资料尚未完整同步" : reason, 14));
        } else for (Bundle alternative : alternatives) {
            Ui.gap(panel, 12);
            String explanation = alternative.getString("reason", reason);
            String otherId = alternative.getString("id", "");
            Runnable open = otherId.isBlank() ? null : inDisplayedStore(() -> openRecord(alternative));
            LinearLayout other = Ui.action(context, "card",
                    "已有卡片：" + alternative.getString("name", "未命名卡片"),
                    explanation.isBlank() ? "" : "原因：" + explanation,
                    open);
            other.setTag("learning-conflict-record:" + otherId);
            if (open != null) clickTarget(other, open);
            panel.addView(other);
        }
        Ui.gap(panel, 16);
        if (actionable && row.getBoolean("canRestore")) {
            Button retry = Ui.actionButton(context, "refresh", working ? "正在处理…" : "再次尝试恢复",
                    recordAction(row, "restore"));
            retry.setTag("learning-restore:" + id);
            retry.setEnabled(!working);
            panel.addView(retry, new LinearLayout.LayoutParams(-1, -2));
            Ui.gap(panel, 10);
        }
        Button keep = Ui.button(context, actionable && !working ? "保持待复核" : "返回上一级", true, back);
        keep.setTag("learning-keep-conflict:" + id);
        panel.addView(keep, new LinearLayout.LayoutParams(-1, -2));
        if (actionable && row.getBoolean("canRevoke")) {
            Ui.gap(panel, 10);
            Button cancelRestore = Ui.actionButton(context, "trash",
                    working ? "正在处理…" : "撤销此次恢复", recordAction(row, "revoke"));
            cancelRestore.setTag("learning-revoke:" + id);
            cancelRestore.setEnabled(!working);
            panel.addView(cancelRestore, new LinearLayout.LayoutParams(-1, -2));
        }
        root.addView(panel);
    }

    private void empty(LinearLayout root, String message) {
        LinearLayout panel = Ui.panel(context);
        panel.setTag("learning-empty");
        panel.addView(Ui.muted(context, message, 15));
        root.addView(panel);
    }

    private static String filterLabel(String value) {
        return value.equals("all") ? "全部" : statusLabel(value);
    }

    private LinearLayout recordBanner(Bundle row) {
        LinearLayout banner = Ui.banner(context, "card", row.getString("name", "卡片"),
                (row.getString("id", "").startsWith("protocol:") ? "协议关联" : "现场关联")
                        + " · " + (row.getLong("wall") <= 0 ? "未保存记录时间"
                        : LearningClueRows.compactTime(row.getLong("wall"), System.currentTimeMillis())), null);
        banner.setTag("learning-record-banner:" + row.getString("id", ""));
        LinearLayout bannerRow = (LinearLayout) banner.getChildAt(0);
        LinearLayout words = (LinearLayout) bannerRow.getChildAt(1);
        TextView name = (TextView) words.getChildAt(0);
        name.setAccessibilityHeading(false);
        words.removeViewAt(0);
        String status = row.getString("status", "pending");
        TextView badge = Ui.chip(context, statusLabel(status));
        ((ImageView) bannerRow.getChildAt(0)).setImageDrawable(SceneIcons.drawable(
                CardAppearanceStore.scene(context, row.getString("aid", "")),
                status.equals("revoked") ? Ui.palette(context).muted() : Ui.palette(context).accent()));
        if (status.equals("revoked")) {
            name.setTextColor(Ui.palette(context).muted());
            badge.setTextColor(Ui.palette(context).muted());
        }
        if (Ui.stack(context)) {
            words.addView(name, 0);
            LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(-2, -2);
            statusLp.topMargin = Ui.dp(context, 8);
            words.addView(badge, 1, statusLp);
        } else {
            LinearLayout heading = Ui.row(context);
            heading.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(-2, -2);
            statusLp.leftMargin = Ui.dp(context, 10);
            heading.addView(badge, statusLp);
            words.addView(heading, 0);
        }
        return banner;
    }

    private void operationNote(LinearLayout root, String text) {
        Ui.gap(root, 10);
        TextView note = Ui.muted(context, text, 14);
        note.setGravity(Gravity.CENTER);
        note.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0);
        root.addView(note, new LinearLayout.LayoutParams(-1, -2));
    }

    private void readNotice(LinearLayout root, ReadState state, Runnable retry) {
        if (state.loading) {
            if (state.hasData || state.loaded) return;
            LinearLayout loading = Ui.row(context);
            loading.setTag("learning-loading");
            loading.setMinimumHeight(Ui.dp(context, 48));
            loading.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0);
            loading.addView(new ProgressRing(context), new LinearLayout.LayoutParams(Ui.dp(context, 22), Ui.dp(context, 22)));
            TextView label = Ui.muted(context, state.loaded ? "正在更新记录" : "正在读取记录", 14);
            label.setPadding(Ui.dp(context, 10), 0, 0, 0);
            loading.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            root.addView(loading);
            Ui.gap(root, 10);
        } else if (!state.message.isBlank()) {
            LinearLayout failure = Ui.panel(context);
            failure.setTag("learning-read-error");
            failure.addView(Ui.text(context, state.message, 15));
            Ui.gap(failure, 10);
            failure.addView(Ui.actionButton(context, "refresh", "重新读取", retry),
                    new LinearLayout.LayoutParams(-1, -2));
            root.addView(failure);
            Ui.gap(root, 12);
        }
    }

    private static Bundle clue(Bundle row, String id) {
        if (row == null) return null;
        for (Bundle clue : UiState.rows(row, "clues"))
            if (id.equals(clue.getString("kind", ""))) {
                if (id.equals("reader") && linkedReader(clue)
                        && !row.getString("id", "").equals(clue.getString("recordId"))
                        && hasProtocolProjection(row) && row.getString("protocolRefId", "").isBlank()) return null;
                if (id.equals("reader") && !row.getString("protocolRefId", "").isBlank()
                        && !row.getString("protocolRefId").equals(clue.getString("recordId", ""))) break;
                return clue;
            }
        if (id.equals("reader") && !row.getString("protocolRefId", "").isBlank()) {
            Bundle reference = new Bundle();
            reference.putString("id", "reader");
            reference.putString("kind", "reader");
            reference.putString("recordId", row.getString("protocolRefId"));
            return reference;
        }
        return null;
    }

    private List<Bundle> displayClues(Bundle row) {
        ArrayList<Bundle> result = new ArrayList<>();
        for (String kind : List.of("wifi", "bluetooth", "cell", "reader", "location")) {
            Bundle found = clue(row, kind);
            if (found != null && hasObservations(row, found)) result.add(found);
        }
        return result;
    }

    private static String clueLabel(String kind) {
        return switch (kind) {
            case "wifi" -> "Wi-Fi";
            case "bluetooth" -> "蓝牙";
            case "cell" -> "基站";
            case "reader" -> "读卡器";
            case "location" -> "定位";
            default -> "该类型";
        };
    }

    private static String glyph(String kind) {
        return switch (kind) {
            case "wifi", "bluetooth", "cell", "location" -> kind;
            default -> "nfc";
        };
    }

}
