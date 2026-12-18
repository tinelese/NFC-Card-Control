package io.github.tinelese.nfccardcontrol;

import android.os.Bundle;

import java.util.*;

/** Presentation only: a cached card or service response is never a door result. */
final class UiState {
    private static final java.time.format.DateTimeFormatter CLOCK =
            java.time.format.DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA);
    private static final java.time.format.DateTimeFormatter MONTH_DAY_CLOCK =
            java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA);
    static String stableKey(Bundle bundle) {
        StringBuilder out = new StringBuilder();
        appendStableKey(bundle, out);
        return out.toString();
    }

    private static void appendStableKey(Object value, StringBuilder out) {
        if (value == null) { out.append('N'); return; }
        if (value instanceof Bundle bundle) {
            out.append('B').append(bundle.size()).append(':');
            for (String key : new TreeSet<>(bundle.keySet())) {
                appendText(key, out);
                appendStableKey(bundle.get(key), out);
            }
        } else if (value instanceof List<?> list) {
            out.append('L').append(list.size()).append(':');
            for (Object row : list) appendStableKey(row, out);
        } else if (value instanceof String text) {
            out.append('S'); appendText(text, out);
        } else if (value instanceof byte[] bytes) {
            out.append('Y'); appendText(Arrays.toString(bytes), out);
        } else if (value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            out.append('A'); appendText(value.getClass().getName(), out);
            out.append(length).append(':');
            for (int i = 0; i < length; i++) appendStableKey(java.lang.reflect.Array.get(value, i), out);
        } else {
            out.append('V'); appendText(value.getClass().getName(), out); appendText(String.valueOf(value), out);
        }
    }

    static void appendText(String value, StringBuilder out) {
        out.append(value.length()).append(':').append(value);
    }

    record Current(String aid, String name, String type, String status) {
        void appendKey(StringBuilder key) {
            appendText(aid, key);
            appendText(name, key);
            appendText(type, key);
            appendText(status, key);
        }
    }

    /** A lightweight snapshot cannot erase a newer reference learned from full details. */
    static Bundle currentMetadata(Bundle incoming, Bundle cached) {
        return currentMetadata(incoming, cached, false);
    }

    static Bundle currentMetadata(Bundle incoming, Bundle cached, boolean full) {
        String known = cached.getString("protocolRefId", "");
        boolean cachedProjection = hasProtocolProjection(cached);
        boolean knownReference = !known.isBlank();
        if (!cachedProjection && !knownReference) return incoming;
        String offered = incoming.getString("protocolRefId", "");
        boolean incomingProjection = hasProtocolProjection(incoming);
        int projection = incomingProjection && cachedProjection ? compareProtocolProjection(incoming, cached)
                : incomingProjection ? 1 : cachedProjection ? -1 : 0;
        boolean oldProjection = cachedProjection && projection < 0;
        boolean sameGeneration = !(incomingProjection && cachedProjection)
                || incoming.getLong("protocolHistoryGeneration") == cached.getLong("protocolHistoryGeneration");
        boolean oldReference = sameGeneration && knownReference && offered.equals(known)
                && incoming.getLong("protocolRefRevision") < cached.getLong("protocolRefRevision");
        boolean missingProof = !full && knownReference && offered.isBlank() && projection <= 0
                && (cachedProjection || incoming.getLong("revision") == cached.getLong("revision"));
        if (!oldProjection && !oldReference && !missingProof) return incoming;
        Bundle merged = new Bundle(incoming);
        for (String key : List.of("protocolRefId", "protocolRefRevision", "protocolHistoryGeneration", "protocolHistoryRevision"))
            merged.remove(key);
        if (knownReference) {
            merged.putString("protocolRefId", known);
            merged.putLong("protocolRefRevision", cached.getLong("protocolRefRevision"));
        }
        if (cachedProjection) {
            merged.putLong("protocolHistoryGeneration", cached.getLong("protocolHistoryGeneration"));
            merged.putLong("protocolHistoryRevision", cached.getLong("protocolHistoryRevision"));
        }
        // This text also describes the protocol reference; keep it at the same version.
        merged.remove("protocolSummary");
        String protocol = cached.getString("protocolSummary", "");
        if (!protocol.isEmpty()) merged.putString("protocolSummary", protocol);
        if (incoming.containsKey("radioSummary") && cached.containsKey("radioSummary")) {
            String radio = incoming.getString("radioSummary", "");
            merged.putString("summary", protocol.isEmpty() ? radio :
                    radio.isEmpty() || radio.equals("未保存可展示的现场线索") ? protocol : radio + " · " + protocol);
        } else if (cached.containsKey("summary")) merged.putString("summary", cached.getString("summary"));
        if (full) {
            ArrayList<Bundle> clues = new ArrayList<>(rows(incoming, "clues"));
            clues.removeIf(clue -> "reader".equals(clue.getString("kind")));
            Bundle reader = null;
            if (!known.isBlank()) for (Bundle clue : rows(cached, "clues"))
                if ("reader".equals(clue.getString("kind"))) { reader = clue; break; }
            if (reader != null) clues.add(reader);
            merged.putParcelableArrayList("clues", clues);
            if (!known.isBlank() && reader == null) {
                merged.putBoolean("detailComplete", false);
                if (!merged.containsKey("detailError")) merged.putString("detailError", "协议关联已更新，请重新读取完整详情");
            }
        }
        return merged;
    }

    static boolean hasProtocolProjection(Bundle row) {
        return row.get("protocolHistoryGeneration") instanceof Long generation && generation >= 0
                && row.get("protocolHistoryRevision") instanceof Long revision && revision >= 0;
    }

    static int compareProtocolProjection(Bundle a, Bundle b) {
        int generation = Long.compare(a.getLong("protocolHistoryGeneration"), b.getLong("protocolHistoryGeneration"));
        return generation != 0 ? generation
                : Long.compare(a.getLong("protocolHistoryRevision"), b.getLong("protocolHistoryRevision"));
    }

    static Bundle child(Bundle b, String key) {
        Bundle v = b.getBundle(key);
        return v == null ? new Bundle() : v;
    }

    static List<Bundle> rows(Bundle b, String key) {
        ArrayList<Bundle> v = b.getParcelableArrayList(key);
        return v == null ? List.of() : v;
    }

    static Current current(Bundle b) {
        return current(b, child(b, "smart"), rows(b, "cards"));
    }

    static Current current(Bundle b, Bundle smart, List<Bundle> cards) {
        String aid = "", state = "状态待确认";
        Bundle control = child(b, "control"), last = child(control, "last");
        String event = b.getString("eventAid", ""), op = b.getString("eventOperation", "");
        boolean successfulEvent = !event.isEmpty() && b.getInt("eventResult", -1) == 0;
        long eventAt = b.getLong("eventTime", -1);
        if (successfulEvent && "ENABLE_PAY".equals(op)) {
            aid = event;
            state = "已激活";
        }
        String generation = b.getString("generation", "");
        String confirmed = control.getString("confirmedAid", "");
        long confirmedAt = control.getLong("confirmedAt", -1);
        boolean conflictingNative = false;
        if (!generation.isEmpty() && generation.equals(last.getString("generation"))
                && !last.getBoolean("superseded") && last.getBoolean("observationCurrent", true)
                && !"SUPERSEDED".equals(last.getString("stage"))) {
            long activationAt = last.getLong("nativeActivationAt", -1);
            long deactivationAt = last.getLong("nativeDeactivationResult", -1) == 0
                    ? last.getLong("nativeDeactivationAt", -1) : -1;
            long returnedAt = last.getLong("serviceReturnedAt", -1);
            String requested = last.getString("aid", "");
            if (!confirmed.isEmpty() && confirmedAt >= 0 && !requested.isEmpty()) {
                conflictingNative = requested.equalsIgnoreCase(confirmed)
                        ? deactivationAt >= confirmedAt
                        : activationAt > confirmedAt && last.getLong("nativeActivationResult", -1) == 0;
            }
            boolean disabledByEvent = successfulEvent && "DISABLE_PAY".equals(op) && requested.equalsIgnoreCase(event);
            long cardEventAt = disabledByEvent || successfulEvent && "ENABLE_PAY".equals(op) ? eventAt : -1;
            if (deactivationAt >= 0 && deactivationAt >= eventAt && requested.equalsIgnoreCase(aid))
                aid = "";
            if (!requested.isEmpty()
                    && last.getBoolean("walletCacheUpdated")
                    && requested.equalsIgnoreCase(last.getString("activationRecordAid", ""))
                    && returnedAt > cardEventAt
                    && returnedAt > deactivationAt) {
                aid = requested;
                state = "激活记录已更新";
            }
            if (activationAt >= 0
                    && (activationAt > cardEventAt || activationAt == cardEventAt && !disabledByEvent)
                    && activationAt > deactivationAt
                    && last.getLong("nativeActivationResult", -1) == 0) {
                aid = requested;
                state = "已激活";
            }
        }
        boolean conflictingEvent = successfulEvent && eventAt >= confirmedAt
                && ("DISABLE_PAY".equals(op) && confirmed.equalsIgnoreCase(event)
                    || "ENABLE_PAY".equals(op) && !confirmed.equalsIgnoreCase(event));
        if (!confirmed.isEmpty() && confirmedAt >= 0 && !conflictingEvent && !conflictingNative) {
            aid = confirmed;
            state = "已确认激活";
        }
        Bundle card = findCard(cards, aid);
        if (card == null) {
            card = findCard(cards, smart.getString("actualAid", ""));
            state = "后台卡片 · 待确认";
        }
        if (card == null) {
            card = findCard(cards, b.getString("defaultAid", ""));
            state = "默认卡 · 待确认";
        }
        if (card == null) {
            card = findCard(cards, b.getString("selectedAid", ""));
            state = "页面选中 · 待确认";
        }
        if (card == null)
            return new Current("", cards.isEmpty() ? "等待卡片连接" : "请选择卡片", "本机 NFC 卡片", "状态待确认");
        return new Current(card.getString("aid"), card.getString("name", "未命名卡片"),
                card.getBoolean("independent") ? "普通卡" : card.getBoolean("secure") ? "需验证的卡片" : "小米卡片", state);
    }

    static void appendCardListKey(StringBuilder key, List<Bundle> cards) {
        appendCardListKey(key, cards, false);
    }

    static void appendCardListKey(StringBuilder key, List<Bundle> cards, boolean ordinaryOnly) {
        for (Bundle card : cards) {
            boolean ordinary = card.getBoolean("independent");
            if (ordinaryOnly && !ordinary) continue;
            String aid = card.getString("aid", ""), name = card.getString("name", "未命名卡片");
            key.append(':').append(aid.length()).append(':').append(aid)
                    .append(':').append(name.length()).append(':').append(name)
                    .append(card.getBoolean("canSwipe"));
            if (!ordinaryOnly) key.append(ordinary).append(card.getBoolean("secure"));
        }
    }

    private static Bundle findCard(List<Bundle> cards, String aid) {
        if (aid.isEmpty()) return null;
        for (Bundle card : cards)
            if (card != null && aid.equalsIgnoreCase(card.getString("aid"))) return card;
        return null;
    }

    static String stage(String s) {
        return switch (s) {
            case "VERIFIED" -> "激活已确认";
            case "SERVICE_ACCEPTED" -> "服务已接受";
            case "SUPERSEDED" -> "已有更新选卡";
            case "UNVERIFIED" -> "激活待核验";
            case "QUEUED", "REQUESTED" -> "请求已接收";
            case "EXECUTING", "BINDING", "VERIFYING" -> "正在处理";
            case "CANCELLED" -> "激活前取消";
            case "REJECTED" -> "服务拒绝";
            case "ERROR" -> "执行异常";
            case "INTERRUPTED_UNKNOWN" -> "结果未知";
            default -> "等待切卡";
        };
    }

    static String count(Bundle b, String key) {
        return b.containsKey(key) ? String.valueOf(b.getInt(key)) : "—";
    }

    static String smartLabel(Bundle s) {
        return !s.containsKey("enabled")
                ? "正在连接智能选卡"
                : s.getBoolean("enabled") ? "智能选卡已开启" : "智能选卡未开启";
    }

    static List<String> recent(String trace, int n) {
        if (trace == null || trace.isBlank()) return List.of();
        String[] lines = trace.split("\n");
        List<String> out = new ArrayList<>();
        for (int i = lines.length - 1; i >= 0 && out.size() < n; i--)
            if (!lines[i].isBlank()) out.add(lines[i]);
        return out;
    }

    static String age(long ms) {
        return ms < 0
                ? "尚无数据"
                : ms < 1000 ? "刚刚更新" : ms < 60000 ? ms / 1000 + " 秒前更新" : ms / 60000 + " 分钟前更新";
    }

    static List<Bundle> learningRows(Bundle smart, int limit) {
        List<Bundle> stored = rows(smart, "learningRows"), result = new ArrayList<>();
        for (int i = stored.size() - 1; i >= 0 && result.size() < limit; i--)
            result.add(stored.get(i));
        return result;
    }

    static String recordTime(Bundle row) {
        long wall = row.getLong("wall", 0);
        if (wall <= 0) return "本次运行";
        java.time.ZonedDateTime time =
                java.time.Instant.ofEpochMilli(wall).atZone(java.time.ZoneId.systemDefault());
        java.time.LocalDate today = java.time.LocalDate.now(), date = time.toLocalDate();
        if (date.equals(today)) return "今天 " + time.format(CLOCK);
        if (date.equals(today.minusDays(1))) return "昨天 " + time.format(CLOCK);
        return time.format(MONTH_DAY_CLOCK);
    }
}
