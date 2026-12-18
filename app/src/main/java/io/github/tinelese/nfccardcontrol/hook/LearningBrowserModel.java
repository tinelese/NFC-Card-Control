package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

/** Read-only projections of saved evidence, plus exact, revision-checked history controls.
 * The coordinator owns serialization, cancellation of in-flight learning and persistence.
 */
public final class LearningBrowserModel {
    public record State(ObservationLedger ledger, SmartEngine engine, DailyLearning daily,
                        List<SmartEngine.Card> cards, long wall) {
        public State {
            Objects.requireNonNull(ledger); Objects.requireNonNull(engine); Objects.requireNonNull(daily);
            cards = List.copyOf(cards);
        }
    }
    private record Item(String id, ObservationLedger.Visit visit, SmartEngine.Sample sample, DailyLearning.Observation pending, ContactEvidence contact) {
        Item(String id, ObservationLedger.Visit visit, SmartEngine.Sample sample, DailyLearning.Observation pending) { this(id, visit, sample, pending, null); }
        String aid() { return visit != null ? visit.aid() : sample != null ? sample.aid() : pending.aid(); }
        long wall() { return contact != null ? contact.wall() : visit != null ? visit.wall() : sample != null ? sample.time() : pending.wall(); }
        Map<String,Integer> signals() { return contact != null ? contact.frame().signals() : visit != null ? visit.frame().signals() : sample != null ? sample.signals() : pending.frame().signals(); }
        SmartEngine.Frame frame() { return contact != null ? contact.frame() : visit != null ? visit.frame() : pending != null ? pending.frame() : null; }
        EvidenceIdentity identity() { return contact != null ? contact.identity() : visit != null ? visit.identity() : sample != null ? sample.identity() : pending.identity(); }
        Map<String,Map<String,String>> rawDetails() { return contact != null ? contact.rawDetails() : visit != null ? visit.rawDetails() : Map.of(); }
    }
    /** Exactly the identity used by matchesObservation/Visit.owns. Missing IDs
     * never match one another; provenance remains on each original object. */
    private record Acquisition(String aid, String contact, String measurement, long wall) {
        static Acquisition of(String aid, EvidenceIdentity identity, long wall) {
            return identity.contactId().isEmpty() || identity.measurementId().isEmpty() ? null
                : new Acquisition(aid, identity.contactId(), identity.measurementId(), wall);
        }
    }
    private static final class Index {
        final State state;
        final List<SmartEngine.Sample> all;
        Set<String> participatingIds;
        final Map<String,Item> items = new LinkedHashMap<>();
        final Map<Acquisition,ObservationLedger.Visit> visits = new HashMap<>();
        final Map<Acquisition,List<SmartEngine.Sample>> samples = new HashMap<>();
        Index(State state) {
            this.state = state; this.all = allSamples(state);
            for (ObservationLedger.Visit visit : state.ledger().visits) {
                items.put(observationId(visit), new Item(observationId(visit), visit, null, null));
                Acquisition key = Acquisition.of(visit.aid(), visit.learningIdentity(), visit.learningWall());
                if (key != null) visits.merge(key, visit, (found, next) ->
                    found.isActive() && !next.isActive()
                        || found.isActive() == next.isActive() && found.revision() < next.revision() ? next : found);
            }
            for (SmartEngine.Sample sample : all) {
                Acquisition key = Acquisition.of(sample.aid(), sample.identity(), sample.time());
                if (key != null) samples.computeIfAbsent(key, ignored -> new ArrayList<>()).add(sample);
                if (visitFor(sample.aid(), sample.identity(), sample.time()) != null) continue;
                String id = sampleId(sample); Item previous = items.get(id);
                if (previous == null || better(sample, previous.sample())) items.put(id, new Item(id, null, sample, null));
            }
            for (DailyLearning.Observation pending : state.daily().tentative) {
                if (visitFor(pending.aid(), pending.identity(), pending.wall()) != null
                        || samples.containsKey(Acquisition.of(pending.aid(), pending.identity(), pending.wall()))) continue;
                String id = pendingId(pending); items.putIfAbsent(id, new Item(id, null, null, pending));
            }
        }
        ObservationLedger.Visit visitFor(String aid, EvidenceIdentity identity, long wall) {
            return visits.get(Acquisition.of(aid, identity, wall));
        }
    }
    public static String observationId(ObservationLedger.Visit visit) { return "observation:" + visit.recordId(); }
    public static String sampleId(SmartEngine.Sample sample) {
        return "sample:" + stableId(sample.aid(), sample.identity(), sample.time(), sample.hour(), sample.signals());
    }
    private static String pendingId(DailyLearning.Observation observation) {
        return "pending:" + stableId(observation.aid(), observation.identity(), observation.wall(), observation.frame().hour(), observation.frame().signals());
    }
    private static String stableId(String aid, EvidenceIdentity identity, long wall, int hour, Map<String,Integer> signals) {
        List<String> parts = new ArrayList<>(List.of(aid, identity.contactId(), identity.visitId(), identity.measurementId(),
            identity.selectionEpisodeId(), Long.toString(wall), Integer.toString(hour)));
        if (identity.contactId().isEmpty() || identity.measurementId().isEmpty())
            new TreeMap<>(signals).forEach((key, value) -> { parts.add(key); parts.add(Integer.toString(value)); });
        StringBuilder encoded = new StringBuilder();
        for (String part : parts) encoded.append(part.length()).append(':').append(part);
        return UUID.nameUUIDFromBytes(encoded.toString().getBytes(StandardCharsets.UTF_8)).toString();
    }
    private static boolean better(SmartEngine.Sample next, SmartEngine.Sample previous) {
        if (previous == null) return true;
        if (next.identity().qualityRank() != previous.identity().qualityRank())
            return next.identity().qualityRank() > previous.identity().qualityRank();
        if (next.signals().size() != previous.signals().size()) return next.signals().size() > previous.signals().size();
        if (MemoryPolicy.established(next) != MemoryPolicy.established(previous)) return MemoryPolicy.established(next);
        return next.lastSeen() > previous.lastSeen();
    }
    public static ArrayList<Bundle> historyRows(State state) {
        Index index = new Index(state); ArrayList<Bundle> result = new ArrayList<>();
        for (Item item : index.items.values()) result.add(metadata(index, item));
        sortRows(result); return result;
    }
    public static Bundle metadata(State state, String id) {
        Index index = new Index(state); Item item = index.items.get(id);
        return item == null ? null : metadata(index, item);
    }
    public static Bundle metadata(State state, ObservationLedger.Visit visit) { return metadata(state, observationId(visit)); }
    public static Bundle record(State state, String id) {
        Index index = new Index(state); Item item = index.items.get(id);
        return item == null ? null : record(index, item);
    }
    private static Set<String> activeRadioIds(Index index) {
        if (index.participatingIds != null) return index.participatingIds;
        Set<String> ids = new LinkedHashSet<>();
        for (SmartEngine.Sample sample : index.all) {
            if (!usable(index.state, sample)) continue;
            ObservationLedger.Visit visit = index.visitFor(sample.aid(), sample.identity(), sample.time());
            if (visit != null && !visit.isActive()) continue;
            String id = visit == null ? sampleId(sample) : observationId(visit);
            if (index.items.containsKey(id)) ids.add(id);
        }
        index.participatingIds = ids;
        return ids;
    }
    static boolean needsReview(String status) {
        return "conflict".equals(status);
    }
    record Overview(ArrayList<Bundle> history, int radioCount, int pendingCount) {}
    static Overview overview(State state) {
        Index index = new Index(state);
        ArrayList<Bundle> history = new ArrayList<>();
        int pending = 0;
        for (Item item : index.items.values()) {
            String stateName = status(index, item);
            if (needsReview(stateName)) pending++;
            if (item.visit() != null) history.add(metadata(index, item, stateName));
        }
        return new Overview(history, activeRadioIds(index).size(), pending);
    }
    /** Flat, browsable rows. Every counted radio row owns a currently usable real sample. */
    public static ArrayList<Bundle> groupRows(State state, String kind) {
        Index index = new Index(state);
        ArrayList<Bundle> result = new ArrayList<>();
        if ("radio".equals(kind)) {
            for (String id : activeRadioIds(index)) result.add(metadata(index, index.items.get(id)));
        } else if ("pending".equals(kind)) {
            for (Item item : index.items.values()) {
                String stateName = status(index, item);
                if (needsReview(stateName)) result.add(metadata(index, item, stateName));
            }
        }
        sortRows(result);
        return result;
    }
    private static void sortRows(List<Bundle> rows) {
        rows.sort(Comparator.comparingLong((Bundle row) -> row.getLong("wall")).reversed()
            .thenComparing(row -> row.getString("id", "")));
    }
    private static Bundle metadata(Index index, Item item) {
        return metadata(index, item, status(index, item));
    }
    private static Bundle metadata(Index index, Item item, String status) {
        Bundle row = new Bundle(); State state = index.state; ObservationLedger.Visit visit = item.visit();
        row.putString("id", item.id()); row.putString("kind", visit == null ? "sample" : "radio");
        row.putString("aid", item.aid()); row.putString("name", name(state, item.aid())); row.putLong("wall", item.wall());
        row.putBoolean("participates", activeRadioIds(index).contains(item.id()));
        row.putString("status", status);
        row.putString("reason", visit != null ? visit.reason() : item.pending() != null ? "保留的原始待确认观察" : "当前模型保存的原始样本");
        row.putLong("revision", visit == null ? 0 : visit.revision());
        boolean actualLocation = visit != null && visit.rawDetails().containsKey(ObservationLedger.LOCATION_RAW_KEY);
        String summary = summary(item.signals(), actualLocation || item.frame() == null ? Set.of() : item.frame().near());
        if (actualLocation)
            summary = summary.equals("未保存可展示的现场线索") ? "定位 1" : summary + " · 定位 1";
        if (visit != null && visit.contactEvidence() != null)
            summary += " · 感应期新增采样 " + visit.contactEvidence().frame().signals().size();
        row.putString("summary", summary);
        EvidenceIdentity effective = visit == null ? item.identity() : visit.learningIdentity();
        String detail = origin(effective.origin());
        if (status.equals("trial")) detail += "；已保存可试用关联，仍按现场竞争条件匹配；门控结果未确认";
        if (visit != null && visit.rawDetails().values().stream().anyMatch(raw -> raw.containsKey("brokerReceivedElapsed")))
            detail += "；含交互前采样、稍后送达的无线，采样及送达时刻分别保留";
        if (visit != null && visit.contactEvidence() != null)
            detail += visit.contactEvidence().usedForLearning() ? "；交互后仍在感应区的新采样用于本次一次弱学习"
                : "；交互后仍在感应区的新采样单独存档，未用于训练";
        if (visit != null) {
            int budget = visit.rawBudgetOmitted() + (visit.contactEvidence() == null ? 0 : visit.contactEvidence().rawBudgetOmitted());
            if (budget > 0) detail += "；单条资料容量省略 " + budget + " 项";
            if (visit.rawHistoryOmitted() > 0) detail += "；历史资料容量省略 " + visit.rawHistoryOmitted() + " 项";
            row.putInt("rawBudgetOmitted", budget); row.putInt("rawHistoryOmitted", visit.rawHistoryOmitted());
        }
        if (visit != null && !visit.identity().equals(effective)) detail += "；原采集来源：" + origin(visit.identity().origin());
        if (!available(state, item.aid())) detail += "；原卡片目前不可用";
        if (visit == null) detail += "；原证据只读";
        else if (visit.isActive() && ownSamples(index, visit).isEmpty() && !visit.samples().isEmpty()) detail += "；当前模型未使用这条原样本";
        if (status.equals("expired")) detail += "；当前时效或证据条件不满足";
        row.putString("detail", detail);
        row.putBoolean("canRevoke", visit != null && visit.state() != ObservationLedger.State.REVOKED);
        row.putBoolean("canRestore", visit != null && !visit.isActive());
        return row;
    }
    private static String status(Index index, Item item) {
        ObservationLedger.Visit visit = item.visit(); long wall = index.state.wall();
        if (visit != null) {
            if (visit.state() == ObservationLedger.State.REVOKED) return "revoked";
            if (visit.state() == ObservationLedger.State.CONFLICT) return "conflict";
            if (!available(index.state, visit.aid())) return "pending";
            List<SmartEngine.Sample> current = ownSamples(index, visit);
            if (!current.isEmpty()) return sampleStatus(current, index.state);
            if (!visit.samples().isEmpty() && visit.samples().stream().noneMatch(s -> MemoryPolicy.usable(s, wall))) return "expired";
            return !visit.samples().isEmpty() || MemoryPolicy.observationActive(visit.wall(), wall) ? "pending" : "expired";
        }
        if (!available(index.state, item.aid())) return "pending";
        if (item.sample() != null) return sampleStatus(List.of(item.sample()), index.state);
        return MemoryPolicy.observationActive(item.wall(), wall) ? "pending" : "expired";
    }
    private static String sampleStatus(List<SmartEngine.Sample> samples, State state) {
        List<SmartEngine.Sample> availableSamples = samples.stream().filter(s -> usable(state, s)).collect(java.util.stream.Collectors.toList());
        if (availableSamples.isEmpty()) return "expired";
        return availableSamples.stream().anyMatch(MemoryPolicy::established) ? "active"
            : availableSamples.stream().anyMatch(MemoryPolicy::trialEvidence) ? "trial" : "pending";
    }
    private static List<SmartEngine.Sample> ownSamples(Index index, ObservationLedger.Visit visit) {
        return index.samples.getOrDefault(Acquisition.of(visit.aid(), visit.learningIdentity(), visit.learningWall()), List.of());
    }
    private static Bundle record(Index index, Item item) {
        Bundle row = metadata(index, item); row.putParcelableArrayList("clues", clues(index.state, item));
        row.putParcelableArrayList("conflicts", item.visit() != null && item.visit().state() == ObservationLedger.State.CONFLICT
            ? conflicts(index, item.visit()) : new ArrayList<>());
        return row;
    }
    private static ArrayList<Bundle> clues(State state, Item item) {
        Map<String,ArrayList<Bundle>> grouped = new LinkedHashMap<>();
        for (var feature : new TreeMap<>(item.signals()).entrySet()) {
            String kind = kind(feature.getKey());
            if (kind.isEmpty() || feature.getKey().startsWith("s:")) continue; // Derived network association, not another observed device.
            Map<String,String> original = item.rawDetails().getOrDefault(feature.getKey(), Map.of());
            ArrayList<Bundle> fields = new ArrayList<>();
            if (original.isEmpty()) fields.add(field("原始资料", "原始资料未保存"));
            else {
                List<String> names = new ArrayList<>(original.keySet());
                names.sort(Comparator.comparingInt(LearningBrowserModel::rawFieldOrder).thenComparing(String::compareTo));
                for (String name : names) fields.add(field(rawFieldLabel(name, kind), original.get(name).isEmpty() ? "未采集" : original.get(name)));
            }
            boolean measuredLevel = feature.getKey().startsWith("w:") || feature.getKey().startsWith("b:") || feature.getKey().startsWith("t:");
            fields.add(field(measuredLevel ? "信号强度" : "保存的特征值", feature.getValue() + (measuredLevel ? " dBm" : "")));
            fields.add(field("单项采样时间", sampledWall(item, feature.getKey())));
            fields.add(field("原记录时间", time(item.wall())));
            if (item.contact() != null) {
                fields.add(field("采集阶段", "交互后，仍在同次感应的同一目标阶段"));
                fields.add(field("原HCI时间", time(item.visit().wall())));
                fields.add(field("实际送达时刻（开机后毫秒）", Long.toString(item.contact().received().get(feature.getKey()))));
                fields.add(field("用于学习", item.contact().usedForLearning() ? "本次一次弱学习，不计门控成功" : "仅存档"));
            }
            Bundle entry = new Bundle(); entry.putString("title", featureTitle(feature.getKey(), original));
            entry.putString("phase", item.contact() == null ? "preHci" : "contact");
            entry.putString("id", entryId(item, feature.getKey()));
            entry.putString("identity", entryIdentity(feature.getKey(), original));
            entry.putLong("sampledWall", sampledWallValue(item, feature.getKey()));
            entry.putString("groupTitle", kind.equals("wifi") ? RadioIdentity.ssidValue(firstRaw(original, "ssid")) : "");
            entry.putString("displayTitle", displayTitle(feature.getKey(), original));
            entry.putParcelableArrayList("fields", fields); grouped.computeIfAbsent(kind, ignored -> new ArrayList<>()).add(entry);
        }
        Map<String,String> fix = item.rawDetails().getOrDefault(ObservationLedger.LOCATION_RAW_KEY, Map.of());
        if (!fix.isEmpty()) {
            Bundle entry = new Bundle(); entry.putString("title", "该次定位"); entry.putString("displayTitle", "该次定位");
            entry.putString("id", entryId(item, ObservationLedger.LOCATION_RAW_KEY)); entry.putString("identity", "");
            entry.putString("groupTitle", ""); long sampledWall = locationSampledWall(item, fix);
            entry.putLong("sampledWall", sampledWall);
            ArrayList<Bundle> fields = new ArrayList<>();
            fields.add(field("纬度", fix.get("latitude"))); fields.add(field("经度", fix.get("longitude")));
            fields.add(field("水平精度", fix.get("accuracy") + " 米")); fields.add(field("定位来源", fix.get("provider")));
            fields.add(field("定位采样时间", sampledWall < 0 ? "未知（原记录时钟不足）" : time(sampledWall)));
            fields.add(field("原始采样时钟（开机后纳秒）", fix.get("sampledElapsedNanos")));
            fields.add(field("实际送达时刻（开机后毫秒）", fix.get("receivedElapsed")));
            if (Long.parseLong(fix.get("receivedElapsed")) > item.frame().elapsed())
                fields.add(field("时序", "交互前已定位，稍后送达；未使用交互后的定位"));
            fields.add(field("原记录时间", time(item.wall())));
            for (String aid : new TreeSet<>(item.frame().near()))
                fields.add(field("接近标记", name(state, aid) + "（卡片 AID：" + aid + "）"));
            fields.add(field("用途", "保留当时定位资料，不新增训练信号或放行确认"));
            entry.putParcelableArrayList("fields", fields);
            grouped.computeIfAbsent("location", ignored -> new ArrayList<>()).add(entry);
        }
        if (fix.isEmpty() && item.frame() != null && !item.frame().near().isEmpty()) for (String aid : new TreeSet<>(item.frame().near())) {
            Bundle entry = new Bundle(); entry.putString("title", "接近已设置地点的卡片：" + name(state, aid));
            entry.putString("id", entryId(item, "location:" + aid)); entry.putString("identity", "");
            entry.putLong("sampledWall", -1); entry.putString("groupTitle", "");
            entry.putString("displayTitle", entry.getString("title"));
            ArrayList<Bundle> fields = new ArrayList<>(); fields.add(field("卡片 AID", aid));
            fields.add(field("当时的位置线索", "记录保存了接近标记，未保存坐标或独立定位采样时间"));
            fields.add(field("原记录时间", time(item.wall()))); entry.putParcelableArrayList("fields", fields);
            grouped.computeIfAbsent("location", ignored -> new ArrayList<>()).add(entry);
        }
        ArrayList<Bundle> result = new ArrayList<>();
        for (String kind : List.of("wifi", "bluetooth", "cell", "reader", "location")) {
            ArrayList<Bundle> entries = grouped.get(kind); if (entries == null || entries.isEmpty()) continue;
            Bundle clue = new Bundle(); clue.putString("id", kind); clue.putString("kind", kind); clue.putString("title", title(kind));
            int count = clueEntityCount(entries);
            clue.putString("summary", "保存了 " + count + " 项现场线索"); clue.putInt("count", count);
            clue.putParcelableArrayList("entries", entries); result.add(clue);
        }
        if (item.contact() == null && item.visit() != null && item.visit().contactEvidence() != null) {
            for (Bundle addition : clues(state, new Item(item.id() + ":contact", item.visit(), null, null, item.visit().contactEvidence()))) {
                Bundle existing = result.stream().filter(clue -> clue.getString("kind").equals(addition.getString("kind"))).findFirst().orElse(null);
                if (existing == null) result.add(addition);
                else {
                    ArrayList<Bundle> entries = existing.getParcelableArrayList("entries");
                    entries.addAll(addition.getParcelableArrayList("entries")); int count = clueEntityCount(entries);
                    existing.putInt("count", count);
                    existing.putString("summary", "保存了 " + count + " 项现场线索（含感应期采样）");
                }
            }
        }
        if (item.contact() == null) addCollectionStatus(result, item);
        return result;
    }
    private static final class DiagnosticLabels {
        static final Map<String,SortedMap<String,String>> COLLECTION = Map.of(
            "wifi", new TreeMap<>(Map.ofEntries(Map.entry("wifiScanReceived", "扫描收到的接入点"),
                Map.entry("wifiScanUsable", "扫描保留的接入点"), Map.entry("wifiScanEligible", "过滤后有效的接入点"),
                Map.entry("wifiScanOmitted", "因扫描容量省略"), Map.entry("wifiFilteredStale", "扫描时间不合格"),
                Map.entry("wifiFilteredInvalid", "扫描身份或时间无效"), Map.entry("wifiFilteredWeak", "扫描信号过弱"),
                Map.entry("wifiError", "扫描读取结果"), Map.entry("wifiConnectionError", "连接资料读取结果"),
                Map.entry("wifiRequestError", "扫描请求错误"), Map.entry("wifiExpiredCount", "本次归档因过期过滤"))),
            "bluetooth", new TreeMap<>(Map.of("bleWindowCount", "本窗口广播数量", "bleError", "扫描结果", "bleExpiredCount", "本次归档因过期过滤")),
            "cell", new TreeMap<>(Map.of("cellReceived", "收到的基站", "cellCount", "有效的基站", "cellStale", "已过期的基站",
                "cellInvalid", "身份无效的基站", "cellWeak", "信号无效的基站", "cellUnsupported", "类型不支持的基站",
                "cellStatus", "当时基站读取结果", "cellListener", "当时订阅与请求状态")));
        static final SortedMap<String,String> WIFI = new TreeMap<>(RadioAcquisition.WIFI_DIAGNOSTIC_LABELS);
    }

    private static void appendSavedFields(List<Bundle> details, Map<String,String> labels, Map<String,String> saved) {
        for (var entry : labels.entrySet()) {
            String value = saved.get(entry.getKey());
            if (value != null) details.add(field(entry.getValue(), value.equals("-1") ? "未知" : value));
        }
    }

    private static void addCollectionStatus(ArrayList<Bundle> clues, Item item) {
        Map<String,String> saved = item.rawDetails().getOrDefault(RadioAcquisition.RAW_KEY, Map.of());
        for (String kind : List.of("wifi", "bluetooth", "cell")) {
            Bundle clue = clues.stream().filter(row -> kind.equals(row.getString("kind"))).findFirst().orElse(null);
            if (clue == null) {
                clue = new Bundle(); clue.putString("id", kind); clue.putString("kind", kind); clue.putString("title", title(kind));
                clue.putInt("count", 0); clue.putParcelableArrayList("entries", new ArrayList<Bundle>()); clues.add(clue);
            }
            ArrayList<Bundle> details = new ArrayList<>();
            String state = saved.getOrDefault(kind.equals("wifi") ? "wifiState" : kind.equals("bluetooth") ? "bleState" : "cellState", "");
            String status = state.isEmpty() ? "当时采集状态未记录" : collectionState(state);
            if (!saved.isEmpty()) {
                long snapshot = Long.parseLong(saved.get("snapshotAt"));
                long elapsed = item.frame() == null ? -1 : item.frame().elapsed();
                long age = elapsed - snapshot;
                details.add(field("状态记录时间", age >= 0 && age <= item.wall() ? time(item.wall() - age) : "未知"));
                details.add(field("状态所属阶段", "本条记录冻结时已收到的采集快照；后续感应期采样单独保存"));
                appendSavedFields(details, DiagnosticLabels.COLLECTION.get(kind), saved);
                if (kind.equals("wifi")) appendSavedFields(details, DiagnosticLabels.WIFI, saved);
                if (kind.equals("wifi") && saved.containsKey("wifiRequestState"))
                    details.add(field("当时最近扫描请求", wifiRequestState(saved.get("wifiRequestState"))));
                if (kind.equals("cell") && state.isEmpty() && saved.containsKey("cellStatus")) status = saved.get("cellStatus");
            }
            details.add(0, field("当时采集状态", status));
            if (saved.isEmpty()) details.add(field("记录说明", "这条记录未保存采集诊断；不能从零条线索推断权限、扫描结果或附近是否有设备"));
            clue.putString("collectionStatus", status); clue.putParcelableArrayList("collectionDetails", details);
            if (clue.getInt("count") == 0) clue.putString("summary", "未保存该类现场线索 · " + status);
        }
    }
    private static String collectionState(String value) {
        return switch (value) {
            case "idle" -> "尚未发起采集"; case "pending" -> "当时仍在等待采集结果";
            case "observed" -> "已收到采集结果"; case "empty" -> "本次采集返回空结果";
            case "denied" -> "采集被拒绝"; case "failed" -> "采集失败"; case "timeout" -> "等待采集结果超时";
            case "cancelled" -> "本次采集已取消";
            case "disabled" -> "无线功能关闭或不可用"; case "unavailable" -> "当时采集结果不可用";
            default -> "当时采集状态未知";
        };
    }
    private static String wifiRequestState(String value) {
        return switch (value) {
            case "accepted" -> "系统已接受请求；扫描是否完成以采集状态为准";
            case "rejected" -> "系统未接受扫描请求";
            case "denied" -> "扫描请求被拒绝"; case "failed" -> "扫描请求失败";
            case "disabled" -> "请求时 Wi-Fi 已关闭或不可用";
            case "unavailable" -> "请求时 Wi-Fi 服务或状态不可用";
            default -> "请求结果未知";
        };
    }
    private static int clueEntityCount(List<Bundle> entries) {
        Set<String> identities = new HashSet<>(); int ordinal = 0;
        for (Bundle entry : entries) {
            String identity = entry.getString("identity", "");
            identities.add(identity.isBlank() ? "entry:" + entry.getString("id", "") + ":" + ordinal : "identity:" + identity); ordinal++;
        }
        return identities.size();
    }
    private static long locationSampledWall(Item item, Map<String,String> fields) {
        long sampled = ObservationLedger.locationSampledElapsed(fields);
        if (item.frame() == null || sampled < 0 || sampled > item.frame().elapsed() || item.wall() < 0) return -1;
        long age = item.frame().elapsed() - sampled;
        return age <= item.wall() ? item.wall() - age : -1;
    }
    private static String sampledWall(Item item, String key) {
        SmartEngine.Frame frame = item.frame();
        if (frame == null) return "未知（未保存单项采样时钟）";
        long wall = sampledWallValue(item, key);
        return wall >= 0 ? time(wall) : "未知（采样时钟不足或无效）";
    }
    private static long sampledWallValue(Item item, String key) {
        SmartEngine.Frame frame = item.frame();
        if (frame == null || item.identity().measurementFor(key).isEmpty()) return -1;
        Long observed = frame.observed().get(key);
        if (observed == null || observed < 0 || frame.elapsed() < observed || item.wall() < 0) return -1;
        long age = frame.elapsed() - observed;
        return age <= item.wall() ? item.wall() - age : -1;
    }
    private static String entryId(Item item, String key) {
        return UUID.nameUUIDFromBytes((item.id() + ":" + key).getBytes(StandardCharsets.UTF_8)).toString();
    }
    /** Presentation grouping uses original device facts, never SSIDs or the model's opaque aliases. */
    private static String entryIdentity(String key, Map<String,String> original) {
        if (key.startsWith("w:")) return RadioIdentity.wifiKey(firstRaw(original, "bssid"));
        if (key.startsWith("b:") || key.startsWith("c:") || key.startsWith("d:")) {
            String source = firstRaw(original, "source").toLowerCase(Locale.ROOT);
            String domain = key.startsWith("b:") ? "advertisement" : key.startsWith("c:") ? "connection" : "";
            if (domain.isEmpty() || !source.isEmpty() && !source.equals(domain)) return "";
            String prefix = "bluetooth:" + domain + ":";
            if (key.startsWith("b:")) {
                String beacon = firstRaw(original, "beaconuuid");
                if (!beacon.isEmpty()) {
                    String major = unsigned(firstRaw(original, "major"), 65535), minor = unsigned(firstRaw(original, "minor"), 65535);
                    if (!beacon.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}") || major.isEmpty() || minor.isEmpty()) return "";
                    if (hasBeaconIdentity(beacon)) return prefix + "ibeacon:" + beacon.toLowerCase(Locale.ROOT) + ":" + major + ":" + minor;
                }
                String namespace = firstRaw(original, "namespace"), instance = firstRaw(original, "instance");
                if (!namespace.isEmpty() || !instance.isEmpty()) {
                    if (!namespace.matches("(?i)[0-9a-f]{20}") || !instance.matches("(?i)[0-9a-f]{12}")) return "";
                    if (hasBeaconIdentity(namespace + instance))
                        return prefix + "eddystone:" + namespace.toLowerCase(Locale.ROOT) + ":" + instance.toLowerCase(Locale.ROOT);
                }
            }
            String address = RadioIdentity.mac(firstRaw(original, "address", "deviceaddress", "mac", "macaddress"));
            return address.isEmpty() ? "" : prefix + "mac:" + address;
        }
        if (!key.startsWith("t:")) return "";
        String type = firstRaw(original, "networktype", "radiotype", "technology", "rat").toUpperCase(Locale.ROOT);
        RadioIdentity.CellTechnology technology = RadioIdentity.CellTechnology.named(type);
        if (technology == null) return "";
        String mcc = firstRaw(original, "mcc"), mnc = firstRaw(original, "mnc");
        String area = unsigned(firstRaw(original, type.equals("LTE") || type.equals("NR") ? "tac" : "lac"), technology.maxArea);
        String cell = unsigned(firstRaw(original, "cellid", "nci", "ci", "cid"), technology.maxId);
        if (!RadioIdentity.validPlmn(mcc, mnc) || area.isEmpty() || cell.isEmpty()) return "";
        // Subscription is the acquisition source; this key identifies the physical cell.
        return "cell:" + type + ":" + mcc + ":" + mnc + ":" + area + ":" + cell;
    }
    /** Live collection also rejects identifiers whose 16 bytes are all zero or all FF. */
    private static boolean hasBeaconIdentity(String hex) {
        boolean nonzero = false, nonff = false;
        for (int i = 0; i < hex.length(); i++) {
            char digit = hex.charAt(i);
            if (digit == '-') continue;
            nonzero |= digit != '0';
            nonff |= digit != 'f' && digit != 'F';
        }
        return nonzero && nonff;
    }
    private static String unsigned(String value, long max) {
        if (value.isEmpty() || !value.matches("[0-9]+")) return "";
        try { long number = Long.parseLong(value); return number <= max ? Long.toString(number) : ""; }
        catch (NumberFormatException invalid) { return ""; }
    }
    private static String displayTitle(String key, Map<String,String> original) {
        if (key.startsWith("w:")) {
            String bssid = RadioIdentity.wifiKey(firstRaw(original, "bssid"));
            return bssid.isEmpty() ? featureTitle(key, original) : bssid.substring(2);
        }
        if (kind(key).equals("bluetooth")) {
            String name = firstRaw(original, "name", "devicename"), address = RadioIdentity.mac(firstRaw(original, "address", "deviceaddress", "mac", "macaddress"));
            String identity = address.isEmpty() ? firstRaw(original, "beaconuuid", "namespace") : address;
            if (!identity.isEmpty()) return name.isEmpty() ? identity : name + " · " + identity;
        }
        if (key.startsWith("t:")) {
            String type = firstRaw(original, "networktype", "radiotype", "technology", "rat"), cell = firstRaw(original, "cellid", "nci", "ci", "cid");
            if (!cell.isEmpty()) return (type.isEmpty() ? "" : type + " · ") + "小区 " + cell;
        }
        return featureTitle(key, original);
    }
    private static String kind(String key) {
        if (key.startsWith("w:") || key.startsWith("s:")) return "wifi";
        if (key.startsWith("b:") || key.startsWith("c:") || key.startsWith("d:")) return "bluetooth";
        if (key.startsWith("t:")) return "cell";
        if (key.startsWith("r:")) return "reader";
        return "";
    }
    private static String title(String kind) {
        return switch (kind) { case "wifi" -> "Wi-Fi 线索"; case "bluetooth" -> "蓝牙线索";
            case "cell" -> "基站线索"; case "reader" -> "冻结读卡器特征"; default -> "位置线索"; };
    }
    private static String featureTitle(String key, Map<String,String> original) {
        String kind = kind(key);
        String name = switch (kind) {
            case "wifi" -> firstRaw(original, "ssid", "bssid", "name");
            case "bluetooth" -> firstRaw(original, "name", "devicename", "address", "deviceaddress", "mac", "uuid");
            case "cell" -> firstRaw(original, "cellid", "nci", "ci", "cid", "operatorname", "operator");
            case "reader" -> firstRaw(original, "name", "readername", "address", "protocol");
            default -> firstRaw(original, "name", "address");
        };
        return name.isEmpty() ? title(kind) + (original.isEmpty() ? "（原始资料未保存）" : "") : name;
    }
    private static String firstRaw(Map<String,String> original, String... names) {
        for (String name : names) for (var field : original.entrySet())
            if (rawFieldKey(field.getKey()).equals(name) && !field.getValue().isBlank()) return field.getValue();
        return "";
    }
    private static String rawFieldKey(String key) { return key.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT); }
    private static int rawFieldOrder(String key) {
        return switch (rawFieldKey(key)) {
            case "ssid", "name", "devicename", "readername" -> 0;
            case "bssid", "address", "deviceaddress", "mac", "macaddress" -> 1;
            case "cellid", "ci", "cid", "nci", "mcc", "mnc", "tac", "lac", "pci", "psc" -> 2;
            default -> 3;
        };
    }
    private static String rawFieldLabel(String key, String kind) {
        return switch (rawFieldKey(key)) {
            case "ssid" -> "SSID"; case "bssid" -> "BSSID";
            case "name", "devicename" -> "设备名称"; case "readername" -> "读卡器名称";
            case "address", "deviceaddress" -> "设备地址"; case "mac", "macaddress" -> "MAC 地址";
            case "cellid", "cid" -> "小区编号"; case "ci" -> "LTE 小区编号"; case "nci" -> "NR 小区编号";
            case "mcc" -> "移动国家码"; case "mnc" -> "移动网络码";
            case "lac" -> "位置区域码"; case "tac" -> "跟踪区域码"; case "pci" -> "物理小区编号"; case "psc" -> "主扰码";
            case "arfcn" -> "频点编号"; case "earfcn" -> "LTE 频点编号"; case "nrarfcn" -> "NR 频点编号";
            case "bsic" -> "基站识别码"; case "networkid" -> "网络编号"; case "systemid" -> "系统编号";
            case "basestationid" -> "基站编号"; case "basestationlatitude" -> "基站纬度"; case "basestationlongitude" -> "基站经度";
            case "type" -> kind.equals("bluetooth") ? "蓝牙类型" : kind.equals("wifi") ? "Wi-Fi 类型"
                : kind.equals("reader") ? "读卡器类型" : "网络制式";
            case "technology", "radiotype", "networktype", "rat" -> "网络制式";
            case "source" -> "资料来源"; case "devicetype" -> "设备类型";
            case "operator", "operatorname" -> "运营商"; case "operatorshort" -> "运营商简称"; case "networkoperator" -> "运营商代码";
            case "subscriptionid", "subid" -> "订阅编号"; case "slotindex", "simslot" -> "卡槽编号";
            case "frequency" -> "频率"; case "channel" -> "信道编号"; case "channelwidth" -> "信道宽度";
            case "band" -> "频段"; case "bandwidth" -> "带宽"; case "cpid" -> "小区参数标识"; case "registered" -> "是否驻留";
            case "capabilities" -> "网络能力"; case "security" -> "安全类型";
            case "uuid", "serviceuuid" -> "服务 UUID"; case "serviceuuids" -> "服务 UUID 列表"; case "beaconuuid" -> "信标 UUID";
            case "namespace" -> "命名空间"; case "instance" -> "实例标识";
            case "manufacturerid" -> "厂商编号"; case "manufacturerdata" -> "厂商数据"; case "servicedata" -> "服务数据";
            case "advertisingdata", "scanrecord" -> "广播数据"; case "major" -> "主编号"; case "minor" -> "次编号";
            case "txpower" -> "发射功率"; case "rssi", "dbm", "level" -> "原始信号强度";
            case "connectable", "isconnectable" -> "可连接状态"; case "connected", "isconnected" -> "连接状态";
            case "protocol" -> "协议"; case "model" -> "设备型号"; case "serial", "serialnumber" -> "设备序列号";
            case "latitude" -> "纬度"; case "longitude" -> "经度"; case "accuracy" -> "定位精度";
            case "brokerreceivedelapsed" -> "实际送达时刻（开机后毫秒，晚于交互）";
            case "hcielapsed" -> "该次交互时刻（开机后毫秒）";
            case "at", "timestamp", "elapsed", "sampledat" -> "原始采集时钟值"; case "wall", "samplewall" -> "原始墙钟值";
            default -> key.codePoints().anyMatch(value -> Character.UnicodeScript.of(value) == Character.UnicodeScript.HAN)
                ? key : "原始字段（" + key + "）";
        };
    }
    private static String summary(Map<String,Integer> signals, Set<String> near) {
        List<String> pieces = new ArrayList<>();
        for (String kind : List.of("wifi", "bluetooth", "cell", "reader")) {
            long count = signals.keySet().stream().filter(key -> !key.startsWith("s:") && kind(key).equals(kind)).count();
            if (count > 0) pieces.add(title(kind) + " " + count);
        }
        if (!near.isEmpty()) pieces.add("位置线索 " + near.size());
        return pieces.isEmpty() ? "未保存可展示的现场线索" : String.join(" · ", pieces);
    }
    private static String origin(EvidenceIdentity.Origin origin) {
        return switch (origin) {
            case MANUAL -> "手动选卡反馈"; case NATIVE_RESULT -> "原生解析反馈（非外部门控回执）";
            case READER_REFERENCE -> "引用已标记的读卡器"; case ASSOCIATION -> "交互关联，结果未知";
            case MODEL -> "自动选择后的观察";
            case EXPLORATION -> "试卡后的观察"; case PASSIVE -> "现场观察"; default -> "来源未确认";
        };
    }
    private static boolean available(State state, String aid) {
        return state.cards().stream().anyMatch(card -> card.aid().equals(aid) && card.eligible());
    }
    private static boolean usable(State state, SmartEngine.Sample sample) {
        return MemoryPolicy.usable(sample, state.wall()) && available(state, sample.aid())
            && state.ledger().allows(sample.aid(), sample.identity());
    }
    private static String name(State state, String aid) {
        return state.cards().stream().filter(card -> card.aid().equals(aid)).map(SmartEngine.Card::name)
            .filter(value -> value != null && !value.isBlank()).findFirst().orElse(aid);
    }
    private static final ThreadLocal<SimpleDateFormat> DATES =
        ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.CHINA));

    private static String time(long wall) {
        if (wall < 0) return "未知";
        SimpleDateFormat format = DATES.get();
        format.setTimeZone(TimeZone.getDefault());
        return format.format(new Date(wall));
    }
    private static Bundle field(String label, String value) {
        Bundle result = new Bundle(); result.putString("label", label); result.putString("value", value); return result;
    }
    public static List<SmartEngine.Sample> allSamples(State state) {
        List<SmartEngine.Sample> result = new ArrayList<>(state.engine().samples);
        for (SceneMemory.Entry entry : state.engine().sceneMemory.snapshot().entries()) result.addAll(entry.witnesses());
        return List.copyOf(result);
    }
    /** Called only at model/learning boundaries, never by read-only browser projections. */
    static void synchronizeDaily(State state) {
        state.daily().synchronizeAnchors(allSamples(state).stream()
            .filter(sample -> state.ledger().allows(sample.aid(), sample.identity()))
            .collect(java.util.stream.Collectors.toList()), state.wall());
    }
    private static ArrayList<Bundle> conflicts(Index index, ObservationLedger.Visit visit) {
        ArrayList<Bundle> result = new ArrayList<>(); Set<String> ids = new HashSet<>();
        List<Map<String,Integer>> originals = visit.samples().isEmpty() ? List.of(visit.learningFrame().signals())
            : visit.samples().stream().map(SmartEngine.Sample::signals).collect(java.util.stream.Collectors.toList());
        for (SmartEngine.Sample rival : index.all) {
            if (rival.aid().equals(visit.aid()) || !MemoryPolicy.usable(rival, index.state.wall())
                    || !index.state.ledger().allows(rival.aid(), rival.identity())) continue;
            ObservationLedger.Visit rivalVisit = index.visitFor(rival.aid(), rival.identity(), rival.time());
            if (rivalVisit != null && !rivalVisit.isActive()) continue;
            if (originals.stream().noneMatch(signals -> !SceneFingerprint.distinctReaderTemplates(signals, rival.signals())
                    && SceneFingerprint.similarity(signals, rival.signals()) >= .75)) continue;
            String id = rivalVisit == null ? sampleId(rival) : observationId(rivalVisit);
            if (!ids.add(id)) continue;
            Bundle row = new Bundle(); row.putString("id", id); row.putString("aid", rival.aid());
            row.putString("name", name(index.state, rival.aid())); row.putString("reason", "与这条原记录的现场特征高度重叠"); result.add(row);
        }
        return result;
    }
    /** Does not grant new evidence: restoration inserts only the saved Sample objects unchanged. */
    public static Bundle action(State state, String id, String action, long revision) {
        Index index = new Index(state); Item item = index.items.get(id);
        if (item == null) return reply("NOT_FOUND", "这条原记录已不存在，请刷新列表", null, new ArrayList<>());
        if (item.visit() == null) return reply("READ_ONLY", "该原始证据没有可操作的历史存档", record(index, item), new ArrayList<>());
        ObservationLedger.Visit visit = item.visit();
        if (visit.revision() != revision) return reply("STALE", "记录状态已经变化，请查看最新内容", record(index, item), new ArrayList<>());
        if (!"revoke".equals(action) && !"restore".equals(action)) return reply("INVALID", "不支持的记录操作", record(index, item), new ArrayList<>());
        if ("revoke".equals(action)) {
            if (visit.state() == ObservationLedger.State.REVOKED)
                return reply("OK", "这条记录已经撤销", record(index, item), new ArrayList<>());
            state.ledger().captureSamples(index.all);
            ObservationLedger.Visit captured = state.ledger().find(visit.recordId());
            if (!state.engine().revokeObservation(captured.aid(), captured.learningIdentity()))
                return reply("CAPACITY", "无法在当前容量内保全其它原始证据，未执行撤销", record(state, id), new ArrayList<>());
            state.daily().revokeObservation(captured.aid(), captured.learningIdentity());
            state.ledger().revoke(captured.recordId(), captured.revision(), "用户手动撤销了这条记录", state.wall());
            synchronizeDaily(state);
            return reply("OK", "已撤销这条记录，原始线索仍保留", record(state, id), new ArrayList<>());
        }
        if (visit.isActive()) return reply(ownSamples(index, visit).isEmpty() ? "STALE" : "OK",
            ownSamples(index, visit).isEmpty() ? "当前模型已经变化，请刷新记录后再操作" : "这条记录已经启用", record(index, item), new ArrayList<>());
        ArrayList<Bundle> rivals = conflicts(index, visit); String reason = "";
        if (state.ledger().referenceBlocked(visit.aid(), visit.evidenceIdentity())) reason = "来源读卡器关联当前不可用，需要重新复核";
        else if (visit.samples().isEmpty()) reason = "未保存可恢复的原训练样本，保留为待复核";
        else if (!available(state, visit.aid()))
            reason = "原卡片目前不可用，恢复前需要复核";
        else if (visit.samples().stream().anyMatch(sample -> !MemoryPolicy.usable(sample, state.wall())))
            reason = "原样本已过期或证据条件不满足，恢复不会刷新采样时间";
        else if (!rivals.isEmpty()) reason = "与其它卡片的现有样本高度重叠，等待复核";
        if (reason.isEmpty()) for (SmartEngine.Sample original : visit.samples())
            if (index.all.stream().anyMatch(current -> SmartEngine.matchesObservation(current, original.aid(), original.identity())
                    && !sameFrozenEvidence(current, original))) { reason = "这次原始采样在当前模型中存在不一致资料，等待复核"; break; }
        if (reason.isEmpty()) {
            long missing = visit.samples().stream().filter(original -> state.engine().samples.stream().noneMatch(
                current -> SmartEngine.matchesObservation(current, original.aid(), original.identity()))).count();
            long own = state.engine().samples.stream().filter(sample -> sample.aid().equals(visit.aid())).count();
            if (state.engine().samples.size() + missing > Math.max(LearningPersistence.MAX_SAMPLES, state.engine().samples.size())
                    || own + missing > Math.max(24L, own))
                return reply("CAPACITY", "当前原样本容量已满，恢复会影响其它记录，尚未执行", record(index, item), rivals);
        }
        ObservationLedger.Visit restored = state.ledger().restore(visit.recordId(), visit.revision(), reason, state.wall());
        if (restored == null) return reply("STALE", "记录状态已经变化，请刷新", record(state, id), rivals);
        if (!restored.isActive()) return reply("CONFLICT", restored.reason(), record(state, id), rivals);
        for (SmartEngine.Sample original : restored.samples()) {
            state.engine().samples.removeIf(current -> SmartEngine.matchesObservation(current, original.aid(), original.identity()));
            state.engine().samples.add(original);
            // Raw samples participate directly in classification. Do not rotate a full scene capsule
            // here: that could evict another original witness merely because the user restored this one.
        }
        state.daily().allowObservation(restored.aid(), restored.learningIdentity());
        for (SmartEngine.Sample original : restored.samples()) state.daily().restorePassiveTrial(original, state.wall());
        // Reuse the complete startup/learning projection; a restored trial adds no mature support.
        synchronizeDaily(state);
        return reply("OK", "已恢复保存时的原样本，采样时间和证据强度保持不变", record(state, id), new ArrayList<>());
    }
    private static boolean sameFrozenEvidence(SmartEngine.Sample current, SmartEngine.Sample original) {
        return current.aid().equals(original.aid()) && current.time() == original.time() && current.hour() == original.hour()
            && current.inferred() == original.inferred() && current.directed() == original.directed()
            && current.settled() == original.settled() && current.lastSeen() == original.lastSeen()
            && current.identity().contactId().equals(original.identity().contactId())
            && current.identity().visitId().equals(original.identity().visitId())
            && current.identity().measurementId().equals(original.identity().measurementId())
            && current.identity().selectionEpisodeId().equals(original.identity().selectionEpisodeId())
            && current.identity().origin() == original.identity().origin()
            && current.identity().referenceId().equals(original.identity().referenceId())
            && original.signals().entrySet().containsAll(current.signals().entrySet())
            && original.identity().featureMeasurements().entrySet().containsAll(current.identity().featureMeasurements().entrySet());
    }
    private static Bundle reply(String code, String message, Bundle row, ArrayList<Bundle> conflicts) {
        Bundle result = new Bundle(); result.putString("code", code); result.putString("message", message);
        if (row != null) result.putBundle("row", row); result.putParcelableArrayList("conflicts", conflicts); return result;
    }
    private LearningBrowserModel() {}
}
