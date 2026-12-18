package io.github.tinelese.nfccardcontrol.hook;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import android.telephony.*;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import io.github.tinelese.nfccardcontrol.core.RadioIdentity;
import java.util.*;

/** Model identities and local display facts come from the same CellInfo measurement. */
@SuppressLint("MissingPermission")
final class CellEnvironment {
    private static final String MEASUREMENT_SESSION = UUID.randomUUID().toString();
    private record Observation(String key, int dbm, long at, boolean registered, CellInfo cell) {}
    /** Incoming membership is authoritative; only an older valid measurement of a present cell is replaced. */
    static List<CellInfo> retainNewerMeasurements(List<CellInfo> incoming, List<CellInfo> previous, long now) {
        if (incoming == null || incoming.isEmpty() || previous == null || previous.isEmpty()) return incoming;
        Map<String, CellInfo> retained = new HashMap<>();
        for (CellInfo cell : previous) {
            String key = eligibleKey(cell, now);
            if (!key.isEmpty() && preferred(cell, retained.get(key))) retained.put(key, cell);
        }
        // An equal/newer incoming duplicate must keep the existing list's tie-breaking semantics.
        // Replacing another older duplicate first would incorrectly enter cached data in that tie.
        for (CellInfo cell : incoming) {
            String key = eligibleKey(cell, now);
            CellInfo old = retained.get(key);
            if (old != null && cell.getTimestampMillis() >= old.getTimestampMillis())
                retained.remove(key);
        }
        if (retained.isEmpty()) return incoming;
        List<CellInfo> resolved = null;
        for (int i = 0; i < incoming.size(); i++) {
            CellInfo old = retained.get(eligibleKey(incoming.get(i), now));
            if (old == null) continue;
            if (resolved == null) resolved = new ArrayList<>(incoming);
            resolved.set(i, old);
        }
        return resolved == null ? incoming : resolved;
    }
    private static boolean fresh(long at, long now) { return at > 0 && at <= now && now - at <= 120000; }
    private static boolean supported(CellInfo cell) {
        return cell instanceof CellInfoLte || cell instanceof CellInfoNr || cell instanceof CellInfoWcdma
            || cell instanceof CellInfoGsm || cell instanceof CellInfoTdscdma;
    }
    private static boolean usableSignal(int dbm) { return RadioIdentity.validCellDbm(dbm); }
    static boolean hasUsableMeasurement(List<CellInfo> cells, long now) {
        if (cells != null) for (CellInfo cell : cells) if (!eligibleKey(cell, now).isEmpty()) return true;
        return false;
    }
    static boolean hasRecentMeasurement(List<CellInfo> cells, long now, long maxAge) {
        if (cells != null) for (CellInfo cell : cells)
            if (!eligibleKey(cell, now).isEmpty() && now - cell.getTimestampMillis() < maxAge) return true;
        return false;
    }
    private static String eligibleKey(CellInfo cell, long now) {
        if (cell == null || !fresh(cell.getTimestampMillis(), now) || !supported(cell)
                || !usableSignal(cell.getCellSignalStrength().getDbm())) return "";
        return identity(cell);
    }
    private static boolean preferred(CellInfo cell, CellInfo previous) {
        if (previous == null) return true;
        long at = cell.getTimestampMillis(), old = previous.getTimestampMillis();
        return at > old || at == old && (cell.isRegistered() && !previous.isRegistered()
            || cell.isRegistered() == previous.isRegistered()
                && cell.getCellSignalStrength().getDbm() > previous.getCellSignalStrength().getDbm());
    }
    static List<CellInfo> read(Context context, Bundle signals, Bundle times, Bundle diagnostics, long now) {
        try {
            TelephonyManager phone = context.getSystemService(TelephonyManager.class);
            List<CellInfo> cells = phone == null ? null : phone.getAllCellInfo();
            List<CellInfo> snapshot = cells == null ? null : new ArrayList<>(cells);
            read(snapshot, signals, times, diagnostics, Math.max(now, SystemClock.elapsedRealtime()), phone == null ? "电话服务不可用" : "缓存");
            return snapshot;
        } catch (RuntimeException e) {
            read(null, signals, times, diagnostics, now, "缓存读取失败：" + e.getClass().getSimpleName());
            return null;
        }
    }
    static void read(List<CellInfo> cells, Bundle signals, Bundle times, Bundle diagnostics, long now, String source) {
            signals.keySet().removeIf(key -> key.startsWith("t:"));
            times.keySet().removeIf(key -> key.startsWith("t:"));
            Bundle previousMeasurements = diagnostics.getBundle("signalMeasurements");
            Bundle measurements = previousMeasurements == null ? new Bundle() : new Bundle(previousMeasurements);
            measurements.keySet().removeIf(key -> key.startsWith("t:"));
            Bundle details = RawEnvironmentDetails.copyRowsExcept(diagnostics.getBundle("signalDetails"), "t:");
            int stale = 0, invalid = 0, weak = 0, unsupported = 0; long newest = -1;
            Map<String, Observation> unique = new HashMap<>();
            if (cells != null) for (CellInfo cell : cells) {
                if (cell == null) { invalid++; continue; }
                long at = cell.getTimestampMillis();
                if (!fresh(at, now)) { stale++; continue; }
                if (!supported(cell)) { unsupported++; continue; }
                String key = identity(cell); int dbm = cell.getCellSignalStrength().getDbm();
                if (key.isEmpty()) { invalid++; continue; }
                if (!usableSignal(dbm)) { weak++; continue; }
                Observation previous = unique.get(key);
                // Callback ordering is not observation ordering. Duplicate rows must neither
                // replace a newer measurement nor consume capacity intended for another cell.
                if (preferred(cell, previous == null ? null : previous.cell()))
                    unique.put(key, new Observation(key, dbm, at, cell.isRegistered(), cell));
            }
            List<Observation> selected = unique.values().stream()
                .sorted(Comparator.comparingInt((Observation row) -> row.registered() ? 0 : 1)
                    .thenComparing(Comparator.comparingLong(Observation::at).reversed())
                    .thenComparing(Comparator.comparingInt(Observation::dbm).reversed())
                    .thenComparing(Observation::key))
                .limit(16).collect(java.util.stream.Collectors.toList());
            for (Observation row : selected) {
                // Serving and neighbor status changes do not create a new geographic identity.
                String key = "t:" + row.key(), measurement = MEASUREMENT_SESSION + ":cell:" + row.key() + ":" + row.at();
                signals.putInt(key, row.dbm()); times.putLong(key, row.at());
                measurements.putString(key, measurement);
                details.putBundle(key, describe(row.cell(), row.at(), measurement));
                newest = Math.max(newest, row.at());
            }
            int count = selected.size();
            diagnostics.putBundle("signalMeasurements", measurements);
            diagnostics.putBundle("signalDetails", details);
            diagnostics.putInt("cellCount", count);
            diagnostics.putInt("cellReceived", cells == null ? -1 : cells.size());
            diagnostics.putInt("cellStale", stale); diagnostics.putInt("cellInvalid", invalid);
            diagnostics.putInt("cellWeak", weak); diagnostics.putInt("cellUnsupported", unsupported);
            diagnostics.putLong("cellAge", newest < 0 ? -1 : now - newest);
            diagnostics.putString("cellStatus", source + " · 收到 " + (cells == null ? "null" : cells.size()) + " / 有效 " + count
                + " · 过期 " + stale + " / 身份无效 " + invalid + " / 信号无效 " + weak + " / 类型不支持 " + unsupported);
    }
    private static Bundle describe(CellInfo cell, long at, String measurement) {
        Bundle row = RawEnvironmentDetails.create(at, measurement);
        RawEnvironmentDetails.put(row, "type", "Cell");
        RawEnvironmentDetails.put(row, "registered", Boolean.toString(cell.isRegistered()));
        CellIdentity identity = cell.getCellIdentity();
        // The operator labels belong to this CellIdentity, never a later default-SIM lookup.
        CharSequence operator = identity.getOperatorAlphaLong(), shortName = identity.getOperatorAlphaShort();
        RawEnvironmentDetails.put(row, "operator", operator == null ? null : operator.toString());
        RawEnvironmentDetails.put(row, "operatorShort", shortName == null ? null : shortName.toString());
        if (identity instanceof CellIdentityLte value) {
            network(row, "LTE", value.getMccString(), value.getMncString());
            number(row, "cellId", value.getCi()); number(row, "tac", value.getTac());
            number(row, "pci", value.getPci()); number(row, "channel", value.getEarfcn());
            bands(row, value.getBands()); number(row, "bandwidth", value.getBandwidth());
        } else if (identity instanceof CellIdentityNr value) {
            network(row, "NR", value.getMccString(), value.getMncString());
            if (value.getNci() >= 0 && value.getNci() <= RadioIdentity.CellTechnology.NR.maxId)
                RawEnvironmentDetails.put(row, "cellId", Long.toString(value.getNci())); number(row, "tac", value.getTac());
            number(row, "pci", value.getPci()); number(row, "channel", value.getNrarfcn());
            bands(row, value.getBands());
        } else if (identity instanceof CellIdentityWcdma value) {
            network(row, "WCDMA", value.getMccString(), value.getMncString());
            number(row, "cellId", value.getCid()); number(row, "lac", value.getLac());
            number(row, "psc", value.getPsc()); number(row, "channel", value.getUarfcn());
        } else if (identity instanceof CellIdentityGsm value) {
            network(row, "GSM", value.getMccString(), value.getMncString());
            number(row, "cellId", value.getCid()); number(row, "lac", value.getLac());
            number(row, "bsic", value.getBsic()); number(row, "channel", value.getArfcn());
        } else if (identity instanceof CellIdentityTdscdma value) {
            network(row, "TD-SCDMA", value.getMccString(), value.getMncString());
            number(row, "cellId", value.getCid()); number(row, "lac", value.getLac());
            number(row, "cpid", value.getCpid()); number(row, "channel", value.getUarfcn());
        }
        return row;
    }
    private static void network(Bundle row, String type, String mcc, String mnc) {
        RawEnvironmentDetails.put(row, "networkType", type);
        RawEnvironmentDetails.put(row, "mcc", mcc); RawEnvironmentDetails.put(row, "mnc", mnc);
    }
    private static void number(Bundle row, String field, long value) {
        if (value >= 0 && value != Integer.MAX_VALUE && value != Long.MAX_VALUE)
            RawEnvironmentDetails.put(row, field, Long.toString(value));
    }
    private static void bands(Bundle row, int[] values) {
        StringJoiner bands = new StringJoiner(", ");
        if (values != null) for (int value : values)
            if (value > 0 && value != Integer.MAX_VALUE) bands.add(Integer.toString(value));
        RawEnvironmentDetails.put(row, "band", bands.toString());
    }
    private static String identity(CellInfo cell) {
        if (cell instanceof CellInfoLte c) { CellIdentityLte v = c.getCellIdentity(); return key("lte", v.getMccString(), v.getMncString(), v.getTac(), v.getCi()); }
        if (cell instanceof CellInfoNr c) { CellIdentityNr v = (CellIdentityNr)c.getCellIdentity(); return key("nr", v.getMccString(), v.getMncString(), v.getTac(), v.getNci()); }
        if (cell instanceof CellInfoWcdma c) { CellIdentityWcdma v = c.getCellIdentity(); return key("wcdma", v.getMccString(), v.getMncString(), v.getLac(), v.getCid()); }
        if (cell instanceof CellInfoGsm c) { CellIdentityGsm v = c.getCellIdentity(); return key("gsm", v.getMccString(), v.getMncString(), v.getLac(), v.getCid()); }
        if (cell instanceof CellInfoTdscdma c) { CellIdentityTdscdma v = c.getCellIdentity(); return key("td", v.getMccString(), v.getMncString(), v.getLac(), v.getCid()); }
        return "";
    }
    static String key(String rat, String mcc, String mnc, int area, long id) {
        RadioIdentity.CellTechnology technology = RadioIdentity.CellTechnology.named(rat);
        if (technology == null || !RadioIdentity.validPlmn(mcc, mnc)
                || area < 0 || area > technology.maxArea || id < 0 || id > technology.maxId) return "";
        return rat + ":" + mcc + ":" + mnc + ":" + area + ":" + id;
    }
}
