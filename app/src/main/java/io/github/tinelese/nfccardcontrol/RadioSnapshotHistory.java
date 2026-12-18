package io.github.tinelese.nfccardcontrol;

import android.os.Bundle;
import android.os.Parcel;
import android.location.Location;
import io.github.tinelese.nfccardcontrol.core.ContactEvidence;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import io.github.tinelese.nfccardcontrol.core.RadioIdentity;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** Short causal history. Immutable equal subtrees share storage, never acquisition clocks. */
final class RadioSnapshotHistory {
    static final long WINDOW_MS = ContactEvidence.MAX_READ_MS;
    static final int MAX_SNAPSHOTS = 64;
    static final long MAX_BYTES = 2L * 1024 * 1024;
    // Charge the largest case, when this snapshot also owns a distinct ClearTimes.
    private static final long ENTRY_BYTES = 112;
    private record Snapshot(Node packet, long receivedAt, long capturedAt, ClearTimes clears) {}
    private record ClearTimes(long wifiOff, long wifiEmpty, long bluetoothOff, long locationOff) {
        static final ClearTimes NONE = new ClearTimes(-1, -1, -1, -1);

        ClearTimes advance(long wifi, long empty, long bluetooth, long location) {
            if (wifi <= wifiOff && empty <= wifiEmpty && bluetooth <= bluetoothOff && location <= locationOff) return this;
            return new ClearTimes(Math.max(wifiOff, wifi), Math.max(wifiEmpty, empty),
                Math.max(bluetoothOff, bluetooth), Math.max(locationOff, location));
        }

        ClearTimes include(ClearTimes known, long cutoff) {
            return advance(known.wifiOff <= cutoff ? known.wifiOff : -1, known.wifiEmpty <= cutoff ? known.wifiEmpty : -1,
                known.bluetoothOff <= cutoff ? known.bluetoothOff : -1, known.locationOff <= cutoff ? known.locationOff : -1);
        }

        ClearTimes withPacket(Node packet, long at, long cutoff) {
            Map<String,Object> fields = packet.values;
            long empty = fields.get("wifiScanCompletedAt") instanceof Long end && end <= cutoff
                && "empty".equals(fields.get("wifiObservationState")) && Integer.valueOf(0).equals(fields.get("wifiScanUsable")) ? end : -1;
            return advance(at <= cutoff && Boolean.FALSE.equals(fields.get("wifiEnabled")) ? at : -1, empty,
                at <= cutoff && Boolean.FALSE.equals(fields.get("bluetoothEnabled")) ? at : -1,
                at <= cutoff && Boolean.FALSE.equals(fields.get("locationEnabled")) ? at : -1);
        }

        long wifiScan() { return Math.max(wifiOff, wifiEmpty); }

        boolean invalidSignal(String key, long observed, boolean sampled) {
            if (key.startsWith("w:")) return observed <= (sampled ? wifiScan() : wifiOff);
            return (key.startsWith("b:") || key.startsWith("c:")) && observed <= bluetoothOff;
        }
    }
    private record Missing(long capturedAt, long receivedAt) {}
    private static final class Shared {
        final Node node;
        int references;
        Shared(Node node) { this.node = node; }
    }
    private static final class Text {
        final String value;
        int references;
        Text(String value) { this.value = value; }
    }
    private static final class Staged {
        final Map<Node,Node> nodes = new HashMap<>();
        final Map<String,String> texts = new HashMap<>();
    }
    private static final class Node {
        final Map<String,Object> values;
        final int hash;
        final long bytes;
        Node(Map<String,Object> values) {
            // freeze() constructs a private map for this node and transfers ownership.
            this.values = Collections.unmodifiableMap(values);
            hash = values.hashCode();
            long charge = 256;
            for (var entry : values.entrySet())
                charge += 96 + valueBytes(entry.getValue());
            bytes = charge;
        }
        @Override public int hashCode() { return hash; }
        Map<String,Object> fields(String key) {
            Node child = child(key);
            return child == null ? Collections.emptyMap() : child.values;
        }
        Node child(String key) { return values.get(key) instanceof Node child ? child : null; }
        @Override public boolean equals(Object other) {
            return this == other || other instanceof Node node && hash == node.hash && values.equals(node.values);
        }
    }
    /** Rare non-scalar fields (for example Location) remain complete and privately owned. */
    private static final class Encoded {
        final byte[] bytes;
        final int hash;
        final LocationIdentity fix;
        private Encoded(byte[] bytes, String key, Object value) {
            this.bytes = bytes;
            hash = Arrays.hashCode(bytes);
            // Keep only immutable matching fields next to the parcel. The final
            // result still gets an independent decode, including nested extras.
            fix = "location".equals(key) && value instanceof Location location ? LocationIdentity.of(location) : null;
        }
        static Encoded freezeField(Bundle source, String key, Object value, Object prior) {
            Bundle single;
            if (value instanceof android.os.Parcelable parcelable) {
                single = new Bundle(1);
                single.putParcelable(key, parcelable);
            } else {
                single = new Bundle(source);
                single.keySet().removeIf(name -> !key.equals(name));
            }
            Parcel parcel = Parcel.obtain();
            byte[] bytes;
            try { parcel.writeBundle(single); bytes = parcel.marshall(); }
            finally { parcel.recycle(); }
            if (prior instanceof Encoded previous && Arrays.equals(previous.bytes, bytes)) return previous;
            return new Encoded(bytes, key, value);
        }
        void copyTo(Bundle target) {
            Parcel parcel = Parcel.obtain();
            try {
                parcel.unmarshall(bytes, 0, bytes.length); parcel.setDataPosition(0);
                Bundle decoded = parcel.readBundle(RadioSnapshotHistory.class.getClassLoader());
                if (decoded != null) target.putAll(decoded);
            } finally { parcel.recycle(); }
        }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return this == other || other instanceof Encoded encoded && hash == encoded.hash
                && Arrays.equals(bytes, encoded.bytes);
        }
    }

    private final ArrayDeque<Snapshot> snapshots = new ArrayDeque<>();
    private final ArrayDeque<Missing> evictions = new ArrayDeque<>();
    private long forgottenThrough = -1;
    private final Map<Node,Shared> shared = new HashMap<>();
    private final Map<String,Text> texts = new HashMap<>();
    private final long maxBytes;
    private final int maxSnapshots;
    private long nodeBytes, stringBytes, invalidatedAt = -1;
    private boolean capacityTruncated;
    private long lastReorderedReceipt = -1;
    // In receipt order, preserve a known invalidation even after its original envelope is pruned.
    private ClearTimes latestClears = ClearTimes.NONE;
    private long clearsReceivedAt = -1;

    RadioSnapshotHistory() { this(MAX_BYTES, MAX_SNAPSHOTS); }
    RadioSnapshotHistory(long maxBytes, int maxSnapshots) {
        if (maxBytes <= 0 || maxSnapshots <= 0) throw new IllegalArgumentException("Invalid history budget");
        this.maxBytes = maxBytes; this.maxSnapshots = maxSnapshots;
    }

    void add(Bundle packet, long receivedAt) {
        if (packet == null || !(packet.get("at") instanceof Long at) || at < 0 || at > receivedAt) return;
        // Staging owns no retained storage. Duplicate construction leaves no pool entries.
        Snapshot previous = snapshots.peekLast();
        Node node = freeze(packet, true, new Staged(), previous == null ? null : previous.packet());
        if (previous == null || !previous.packet().equals(node)) {
            if (previous != null && at < previous.capturedAt()) lastReorderedReceipt = receivedAt;
            ClearTimes next = latestClears.withPacket(node, at, receivedAt);
            if (next != latestClears) { latestClears = next; clearsReceivedAt = receivedAt; }
            retain(node); snapshots.addLast(new Snapshot(node, receivedAt, at, latestClears));
        }
        // A repeated packet keeps its FIRST receipt, not an observation at its latest resend.
        prune(receivedAt);
        while (snapshots.size() > maxSnapshots || retainedBytes() > maxBytes) {
            capacityTruncated = true;
            Snapshot oldest = snapshots.getFirst();
            if (mayBeReordered() && retainedBytes() <= maxBytes) {
                for (Snapshot item : snapshots)
                    if (item.capturedAt() < oldest.capturedAt()) oldest = item;
            }
            if (evictions.size() == MAX_SNAPSHOTS)
                forgottenThrough = Math.max(forgottenThrough, evictions.removeFirst().capturedAt());
            evictions.addLast(new Missing(oldest.capturedAt(), oldest.receivedAt()));
            if (oldest == snapshots.getFirst()) removeFirst();
            else { snapshots.removeFirstOccurrence(oldest); release(oldest.packet()); }
        }
    }

    Bundle before(long cutoff, long now) {
        if (cutoff < 0 || cutoff > now) return new Bundle();
        prune(now);
        Snapshot best = null;
        for (Iterator<Snapshot> it = snapshots.descendingIterator(); it.hasNext();) {
            Snapshot snapshot = it.next();
            if (snapshot.receivedAt() > cutoff || cutoff - snapshot.capturedAt() > 90000) continue;
            if (best == null || best.capturedAt() < snapshot.capturedAt()) best = snapshot;
            if (!mayBeReordered()) break;
        }
        if (best == null || missingAfter(best, cutoff, cutoff)) return new Bundle();
        Bundle result = materialize(best.packet());
        ClearTimes clears = clearsAt(cutoff, cutoff);
        if (clears != ClearTimes.NONE) removeInvalidated(result, clears);
        restoreWifiScanWitness(result, cutoff, -1, clears.wifiScan());
        result.putLong("receivedAt", best.receivedAt());
        return result;
    }

    private ClearTimes clearsAt(long cutoff, long receivedThrough) {
        if (latestClears == ClearTimes.NONE) return ClearTimes.NONE;
        // Every accepted clear time is at or before its delivery.
        if (clearsReceivedAt <= receivedThrough && clearsReceivedAt <= cutoff) return latestClears;
        ClearTimes result = ClearTimes.NONE;
        if (clearsReceivedAt <= receivedThrough) result = result.include(latestClears, cutoff);
        if (latestClears.equals(result)) return result;
        for (Snapshot snapshot : snapshots)
            if (snapshot.receivedAt() <= receivedThrough) {
                result = result.include(snapshot.clears(), cutoff);
                result = result.withPacket(snapshot.packet(), snapshot.capturedAt(), Math.min(cutoff, snapshot.receivedAt()));
            }
        return result;
    }

    /** Work on the detached immediate snapshot. Keep per-feature metadata with its observation. */
    private static void removeInvalidated(Bundle packet, ClearTimes clears) {
        Bundle times = packet.getBundle("signalTimes"), sampled = packet.getBundle("sampledSignals");
        if (times != null) for (Iterator<String> keys = times.keySet().iterator(); keys.hasNext();) {
            String key = keys.next();
            if (!(times.get(key) instanceof Long at) || !clears.invalidSignal(key, at, sampled != null && sampled.getBoolean(key))) continue;
            keys.remove();
            for (String field : SIGNAL_METADATA) {
                Bundle values = packet.getBundle(field);
                if (values != null) values.remove(key);
            }
            Bundle aliases = packet.getBundle("bleAliases");
            if (aliases != null && key.startsWith("b:")) aliases.keySet().removeIf(from -> key.equals(aliases.getString(from)));
        }
        Bundle coverage = packet.getBundle("completeScans");
        if (coverage != null) {
            if (coverage.getLong("w:", -1) <= clears.wifiOff()) coverage.remove("w:");
            if (coverage.getLong("b:", -1) <= clears.bluetoothOff()) coverage.remove("b:");
        }
        Location fix = packet.getParcelable("location", Location.class);
        if (fix != null && fix.getElapsedRealtimeNanos() / 1000000 <= clears.locationOff()) {
            packet.remove("location"); packet.remove("locationReceivedAt");
        }
        Bundle witness = packet.getBundle("wifiScanWitness");
        if (witness != null && witness.getLong("observedAt", -1) <= clears.wifiScan()) packet.remove("wifiScanWitness");
    }

    private static final String[] SIGNAL_METADATA = {"signals", "sampledSignals", "signalMeasurements",
            "signalReceivedTimes", "signalDetails", "wifiAliases"};

    // Byte pressure may leave an older, late-delivered full snapshot as the only
    // recoverable baseline. It is valid up to the next missing full snapshot.
    private boolean missingAfter(Snapshot baseline, long cutoff, long deliveredBy) {
        if (baseline.capturedAt() <= forgottenThrough) return true;
        for (Missing gap : evictions) {
            if (gap.capturedAt() > cutoff || gap.receivedAt() > deliveredBy) continue;
            if (gap.capturedAt() > baseline.capturedAt()
                    || gap.capturedAt() == baseline.capturedAt() && gap.receivedAt() > baseline.receivedAt()) return true;
        }
        return false;
    }

    private record CausalSignal(int level, long at, String measurement, boolean sampled,
            Node detail, String wifiAlias, Map<String,String> bleAliases, long receivedAt) {}
    private record LocationIdentity(String provider, long elapsedNanos, double latitude, double longitude,
            boolean hasAccuracy, float accuracy, boolean mock) {
        static LocationIdentity of(Location value) {
            return new LocationIdentity(value.getProvider(), value.getElapsedRealtimeNanos(), value.getLatitude(),
                value.getLongitude(), value.hasAccuracy(), value.getAccuracy(), value.isMock());
        }
    }

    /** Learning-only projection. Delivery may be late; every acquisition clock must precede HCI. */
    Bundle causalBefore(long cutoff, long now) {
        if (cutoff <= invalidatedAt || cutoff < 0 || cutoff > now || now - cutoff > WINDOW_MS) return new Bundle();
        prune(now);
        return causalBefore(cutoff, now, cutoff + ContactEvidence.MAX_DELIVERY_MS, -1, acquisitionOrder());
    }
    private Iterable<Snapshot> acquisitionOrder() {
        if (!mayBeReordered()) return snapshots;
        var sorted = new java.util.ArrayList<>(snapshots);
        sorted.sort(java.util.Comparator.comparingLong(Snapshot::capturedAt));
        return sorted;
    }
    private boolean mayBeReordered() {
        // Receipt order is monotonic. Once the last inversion leaves the retained
        // prefix, every adjacent pair in the remaining suffix is already ordered.
        return snapshots.size() > 1 && snapshots.getFirst().receivedAt() <= lastReorderedReceipt;
    }
    private Bundle causalBefore(long cutoff, long now, long deliveryThrough,
            long outputAfter, Iterable<Snapshot> ordered) {
        Map<String,CausalSignal> rows = new HashMap<>();
        Map<String,Long> barriers = new HashMap<>();
        Map<String,java.util.Set<String>> scanMembers = new HashMap<>();
        ClearTimes clears = clearsAt(cutoff, Math.min(now, deliveryThrough));
        Node lastPacket = null;
        Encoded location = null;
        Map<LocationIdentity,Long> locationReceipts = null;
        long locationReceivedAt = -1;
        long received = -1;
        Snapshot baseline = null;
        for (Snapshot snapshot : ordered) {
            if (snapshot.receivedAt() > now || snapshot.receivedAt() > deliveryThrough) continue;
            long at = snapshot.capturedAt();
            if (cutoff - at > 90000) continue;
            Node frozen = snapshot.packet();
            // Each packet already owns immutable fields. Read them in place, keeping
            // a genuine empty baseline distinct from a missing or malformed one.
            Node levels = frozen.child("signals"), clocks = frozen.child("signalTimes"), ids = frozen.child("signalMeasurements");
            if (levels == null || clocks == null || ids == null) continue;
            Map<String,Object> signals = levels.values, times = clocks.values, measurements = ids.values;
            Map<String,Object> sampled = frozen.fields("sampledSignals");
            Node frozenDetails = frozen.child("signalDetails");
            Map<String,CausalSignal> previous;
            // An actual full packet acquired before the boundary owns its membership. This
            // includes radio-off, empty scans and subscription removals, even if IPC was late.
            if (at <= cutoff) {
                baseline = snapshot;
                previous = rows;
                rows = new HashMap<>(); location = null; locationReceivedAt = -1;
            } else previous = rows;
            // A scan witness overrides just one connection row. Leave the shared
            // snapshot untouched for the other side of the same HCI boundary.
            Node scan = frozen.child("wifiScanWitness");
            Bundle witness = scan == null ? null : materialize(scan);
            String witnessKey = witnessKey(witness, cutoff, outputAfter, clears.wifiScan());
            if (witnessKey != null && (frozen.child("sampledSignals") == null || !signals.containsKey(witnessKey)
                    || Boolean.TRUE.equals(sampled.get(witnessKey)) || !(times.get(witnessKey) instanceof Long live)
                    || live <= witness.getLong("observedAt"))) witnessKey = null;
            Node complete = frozen.child("completeScans");
            if (complete != null) for (String prefix : SCAN_PREFIXES) {
                if (!(complete.values.get(prefix) instanceof Long ended)) continue;
                if (ended >= 0 && ended <= cutoff && ended <= snapshot.receivedAt() && ended > barriers.getOrDefault(prefix, -1L)) {
                    barriers.put(prefix, ended);
                    java.util.Set<String> members = new java.util.HashSet<>();
                    for (String key : signals.keySet()) if (key.startsWith(prefix)) {
                        if (key.equals(witnessKey)) {
                            if (witness.getLong("observedAt") <= ended) members.add(key);
                        } else if (times.get(key) instanceof Long seen && seen <= ended
                                && measurements.get(key) instanceof String id && !id.isBlank()) members.add(key);
                    }
                    scanMembers.put(prefix, members);
                    rows.entrySet().removeIf(entry -> entry.getKey().startsWith(prefix)
                        && entry.getValue().at() <= ended && !members.contains(entry.getKey()));
                }
            }
            Map<String,Object> wifiAliases = frozen.fields("wifiAliases"), bleAliases = frozen.fields("bleAliases");
            Map<String,Map<String,String>> aliasesByDevice = bleAliases.isEmpty() ? Map.of() : new HashMap<>();
            for (var alias : bleAliases.entrySet()) {
                if (alias.getValue() instanceof String target && target.startsWith("b:") && signals.containsKey(target))
                    aliasesByDevice.computeIfAbsent(target, ignored -> new HashMap<>()).put(alias.getKey(), target);
            }
            for (String key : signals.keySet()) {
                boolean cell = key.startsWith("t:");
                if (!(cell || key.startsWith("w:") || key.startsWith("b:") || key.startsWith("c:"))) continue;
                boolean witnessed = key.equals(witnessKey);
                Object clock = witnessed ? witness.get("observedAt") : times.get(key);
                Object identity = witnessed ? witness.get("measurement") : measurements.get(key);
                Object level = witnessed ? witness.get("level") : signals.get(key);
                if (!(clock instanceof Long observed) || !(identity instanceof String measurement) || measurement.isBlank()
                        || !(level instanceof Integer strength) || observed <= 0 || observed > cutoff || observed > snapshot.receivedAt()
                        || cutoff - observed > (cell ? 120000 : 90000)) continue;
                String prefix = key.startsWith("w:") ? "w:" : key.startsWith("b:") ? "b:" : null;
                boolean sampledSignal = witnessed || Boolean.TRUE.equals(sampled.get(key));
                if (clears.invalidSignal(key, observed, sampledSignal) || prefix != null && observed <= barriers.getOrDefault(prefix, -1L)
                        && !scanMembers.getOrDefault(prefix, java.util.Set.of()).contains(key)) continue;
                CausalSignal old = rows.get(key);
                if (old != null && old.at() > observed) continue;
                long receipt = snapshot.receivedAt();
                // A late packet updates each key once. A scan barrier can only have
                // removed an older absent key; that acquisition cannot qualify here.
                CausalSignal prior = at <= cutoff ? previous.get(key) : old;
                if (prior != null && prior.at() == observed && prior.measurement().equals(measurement))
                    receipt = Math.min(receipt, prior.receivedAt());
                Node detail = witnessed ? scan.child("details") : frozenDetails == null ? null : frozenDetails.child(key);
                String alias = wifiAliases.get(key) instanceof String text ? text : null;
                if (witnessed) {
                    alias = RadioIdentity.ssidValue(witness.getString("ssid"));
                    if (alias.isEmpty()) alias = null;
                }
                rows.put(key, new CausalSignal(strength, observed, measurement, sampledSignal, detail,
                    alias, aliasesByDevice.getOrDefault(key, Map.of()), receipt));
            }
            if (outputAfter < 0 && frozen.values.get("location") instanceof Encoded candidate && candidate.fix != null) {
                long located = candidate.fix.elapsedNanos() / 1000000;
                if (located > 0 && located > clears.locationOff() && located <= cutoff
                        && located <= snapshot.receivedAt() && cutoff - located <= 90000) {
                    if (locationReceipts == null) locationReceipts = new HashMap<>();
                    long earliest = locationReceipts.merge(candidate.fix, snapshot.receivedAt(), Math::min);
                    if (location == null || candidate.fix.elapsedNanos() >= location.fix.elapsedNanos()) {
                        location = candidate; locationReceivedAt = earliest;
                    }
                }
            }
            lastPacket = frozen;
            received = snapshot.receivedAt();
        }
        // Once storage has discarded an earlier packet, later envelopes alone
        // cannot establish the complete membership at an earlier HCI boundary.
        // A retained full baseline (including a genuine empty one) restores it.
        if (lastPacket == null || capacityTruncated
                && (baseline == null || missingAfter(baseline, cutoff, Math.min(now, deliveryThrough)))) return new Bundle();
        Bundle signals = new Bundle(), times = new Bundle(), measurements = new Bundle(), sampled = new Bundle();
        Bundle details = new Bundle(), wifiAliases = new Bundle(), bleAliases = new Bundle(), receipts = new Bundle();
        // Keep the collector's capacity bounds when several late packets contribute distinct rows.
        var sorted = new ArrayList<>(rows.entrySet());
        sorted.sort(ROW_ORDER);
        int wifi = 0, ble = 0, classic = 0, cell = 0;
        Map<String,Long> aliasTimes = null;
        for (var entry : sorted) {
            String key = entry.getKey(); CausalSignal row = entry.getValue();
            // The time ordering makes all remaining rows ineligible too.
            if (row.at() <= outputAfter) break;
            boolean full = switch (key.charAt(0)) {
                case 't' -> cell++ >= 16;
                case 'w' -> wifi++ >= 32;
                case 'b' -> ble++ >= 32;
                default -> classic++ >= 32;
            };
            if (full) continue;
            signals.putInt(key, row.level()); times.putLong(key, row.at()); measurements.putString(key, row.measurement());
            receipts.putLong(key, row.receivedAt());
            if (row.sampled()) sampled.putBoolean(key, true);
            if (row.detail() != null) {
                Bundle detail = materialize(row.detail());
                if (RawEnvironmentDetails.matches(detail, row.at(), row.measurement())) details.putBundle(key, detail);
            }
            if (row.wifiAlias() != null) wifiAliases.putString(key, row.wifiAlias());
            if (!row.bleAliases().isEmpty()) {
                // Rows are newest first. Keep a tie unresolved even if an older
                // packet also reported the same temporary address.
                if (aliasTimes == null) aliasTimes = new HashMap<>();
                for (String address : row.bleAliases().keySet()) {
                    Long seen = aliasTimes.putIfAbsent(address, row.at());
                    if (seen == null) bleAliases.putString(address, key);
                    else if (seen == row.at()) bleAliases.remove(address);
                }
            }
        }
        // During contact, only the compact contact contract leaves this method.
        // Keep the full pre-HCI projection and all time/scan barriers unchanged.
        Bundle envelope;
        if (outputAfter >= 0) {
            envelope = contactFields(lastPacket.values);
        } else {
            Bundle completed = new Bundle();
            for (var barrier : barriers.entrySet()) {
                long offAt = barrier.getKey().equals("w:") ? clears.wifiOff() : clears.bluetoothOff();
                if (barrier.getValue() > offAt) completed.putLong(barrier.getKey(), barrier.getValue());
            }
            // The newest complete eligible envelope supplies diagnostics only. All
            // per-observation fields below come from the winning acquisitions.
            envelope = new Bundle(lastPacket.values.size() + 4);
            for (var entry : lastPacket.values.entrySet()) {
                String key = entry.getKey();
                if (!REBUILT_FIELDS.contains(key)) copyField(envelope, key, entry.getValue());
            }
            envelope.putBundle("completeScans", completed);
        }
        envelope.putBundle("signals", signals); envelope.putBundle("signalTimes", times);
        envelope.putBundle("signalMeasurements", measurements); envelope.putBundle("sampledSignals", sampled);
        envelope.putBundle("signalDetails", details); envelope.putBundle("wifiAliases", wifiAliases);
        envelope.putBundle("bleAliases", bleAliases);
        envelope.putBundle("signalReceivedTimes", receipts);
        envelope.putLong("receivedAt", received);
        if (outputAfter >= 0) return envelope;
        if (location != null) {
            location.copyTo(envelope);
            envelope.putLong("locationReceivedAt", locationReceivedAt);
        }
        envelope.putLong("causalCutoff", cutoff);
        envelope.putLong("causalReadAt", now); envelope.putBoolean("causalProjection", true);
        return envelope;
    }

    /** Learning keeps an actual scan acquisition even when a newer connection heartbeat
     * owns the live row. Neither its RSSI, identity nor acquisition clock is borrowed. */
    private static String witnessKey(Bundle witness, long cutoff, long outputAfter, long invalidThrough) {
        if (witness == null || witness.size() != 6 || !(witness.get("key") instanceof String key)
                || !key.startsWith("w:") || !RadioIdentity.wifiKey(key.substring(2)).equals(key)
                || !(witness.get("level") instanceof Integer level) || level < -95 || level >= 0
                || !(witness.get("observedAt") instanceof Long at) || at <= 0 || at <= invalidThrough || at <= outputAfter || at > cutoff || cutoff - at > 90000
                || !(witness.get("measurement") instanceof String measurement) || measurement.isBlank() || measurement.length() > 256
                || !(witness.get("details") instanceof Bundle detail) || !(witness.get("ssid") instanceof String))
            return null;
        return RawEnvironmentDetails.matches(detail, at, measurement) && "scan".equals(detail.getString("source")) ? key : null;
    }

    private static void restoreWifiScanWitness(Bundle packet, long cutoff, long outputAfter, long invalidThrough) {
        Bundle witness = packet.getBundle("wifiScanWitness");
        String key = witnessKey(witness, cutoff, outputAfter, invalidThrough);
        if (key == null) return;
        long at = witness.getLong("observedAt");
        Bundle signals = packet.getBundle("signals"), times = packet.getBundle("signalTimes");
        Bundle ids = packet.getBundle("signalMeasurements"), sampled = packet.getBundle("sampledSignals");
        if (signals == null || times == null || ids == null || sampled == null || !signals.containsKey(key)
                || sampled.getBoolean(key) || !(times.get(key) instanceof Long liveAt) || liveAt <= at) return;
        signals.putInt(key, witness.getInt("level")); times.putLong(key, at);
        ids.putString(key, witness.getString("measurement")); sampled.putBoolean(key, true);
        Bundle details = packet.getBundle("signalDetails"), aliases = packet.getBundle("wifiAliases");
        if (details == null) { details = new Bundle(); packet.putBundle("signalDetails", details); }
        if (aliases == null) { aliases = new Bundle(); packet.putBundle("wifiAliases", aliases); }
        details.putBundle(key, witness.getBundle("details").deepCopy()); aliases.remove(key);
        String ssid = RadioIdentity.ssidValue(witness.getString("ssid"));
        if (!ssid.isEmpty()) aliases.putString(key, ssid);
    }

    /** Bounded delivery read; the transaction and later in-contact acquisition remain separate. */
    Bundle contactWindow(long from, long hci, long through, long now) {
        if (from <= invalidatedAt || from < 0 || from > hci || hci >= through || through > now
                || through - hci > ContactEvidence.MAX_AFTER_HCI_MS || now < hci || now - hci > WINDOW_MS) return new Bundle();
        long deliveryThrough = hci + ContactEvidence.MAX_DELIVERY_MS;
        prune(now);
        Iterable<Snapshot> ordered = acquisitionOrder();
        Bundle before = causalBefore(hci, now, deliveryThrough, -1, ordered);
        if (before.isEmpty()) return new Bundle();
        Bundle during = causalBefore(through, now, deliveryThrough, hci, ordered);
        String session = during.getString("collectorSession", "");
        if (during.isEmpty() || session.isBlank()
                || !session.equals(before.getString("collectorSession", ""))) return new Bundle();
        during.putBundle("preHci", before);
        during.putBoolean("contactProjection", true);
        during.putLong("contactFrom", from); during.putLong("contactHci", hci);
        during.putLong("contactThrough", through); during.putLong("contactReadAt", now);
        return during;
    }

    private static final String[] CONTACT_NAMES = {"source", "collectorSession"};
    private static final String[] CONTACT_TIMES = {"at", "collectorStartedAt", "activeRequestedAt",
                "wifiRequestedAt", "bleStartedAt", "bleFirstResultAt", "cellRequestedAt", "wifiBroadcastAt", "wifiReadAt",
                "wifiNativeNewestAt", "wifiPrewarmAt", "wifiPrewarms"};
    private static final String[] CONTACT_FLAGS = {"wifiResultsUpdated", "wifiPrewarmAllowed"};
    private static final String[] CONTACT_STATUS = {"wifiRequestReason", "wifiScheduling", "wifiRequestState", "wifiObservationState",
                "wifiRequestError", "wifiError", "wifiConnectionError"};
    private static final String[] CONTACT_COUNTS = {"wifiScanReceived", "wifiScanUsable", "wifiScanEligible", "wifiScanOmitted",
                "wifiFilteredStale", "wifiFilteredInvalid", "wifiFilteredWeak"};

    private static Bundle contactFields(Map<String,Object> fields) {
        Bundle result = new Bundle(32);
        for (String key : io.github.tinelese.nfccardcontrol.core.RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.keySet()) {
            Object value = fields.get(key);
            if (value instanceof String text && text.length() <= 256) result.putString(key, text);
            else if (value instanceof Long number) result.putLong(key, number);
            else if (value instanceof Integer number) result.putInt(key, number);
        }
        for (String key : CONTACT_NAMES) result.putString(key, fields.get(key) instanceof String text ? text : "");
        result.putBoolean("collectorConnected", Boolean.TRUE.equals(fields.get("collectorConnected")));
        for (String key : CONTACT_TIMES)
            if (fields.get(key) instanceof Long value) result.putLong(key, value);
        for (String key : CONTACT_FLAGS)
            if (fields.get(key) instanceof Boolean value) result.putBoolean(key, value);
        // Freeze the same collector diagnostics as the clocks above. A contact with
        // no usable APs must distinguish an empty list, collector filtering and an
        // unsuccessful request; absence of a field remains unknown.
        // These facts describe the delivered snapshot and never become model rows.
        for (String key : CONTACT_STATUS)
            if (fields.get(key) instanceof String value) result.putString(key, value);
        for (String key : CONTACT_COUNTS)
            if (fields.get(key) instanceof Integer value) result.putInt(key, value);
        if (fields.get("bleLegacyOnly") instanceof Boolean value) result.putBoolean("bleLegacyOnly", value);
        return result;
    }

    private void prune(long now) {
        long boundary = now - WINDOW_MS;
        // Retain the last snapshot preceding the window: quiet radios may not publish at entry.
        while (snapshots.size() > 1) {
            Iterator<Snapshot> it = snapshots.iterator();
            Snapshot first = it.next(), second = it.next();
            if (second.receivedAt() > boundary) break;
            if (first.capturedAt() > second.capturedAt()) {
                it.remove(); release(second.packet());
            } else removeFirst();
        }
    }
    void clear() {
        snapshots.clear(); evictions.clear(); forgottenThrough = -1;
        latestClears = ClearTimes.NONE; clearsReceivedAt = -1;
        shared.clear(); texts.clear(); nodeBytes = stringBytes = 0; capacityTruncated = false; lastReorderedReceipt = -1;
    }
    void clear(long boundary) { clear(); invalidatedAt = Math.max(invalidatedAt, boundary); }
    int size() { return snapshots.size(); }
    long retainedBytes() { return nodeBytes + stringBytes + ENTRY_BYTES * snapshots.size(); }

    private Node freeze(Bundle source, boolean root, Staged staged, Node previous) {
        int fields = 0;
        Map<String,Object> values = previous == null ? new HashMap<>() : null;
        for (String key : source.keySet()) {
            if (key == null || root && key.equals("receivedAt")) continue;
            fields++;
            Object prior = previous == null ? null : previous.values.get(key);
            Object value = source.get(key);
            if (value instanceof Bundle nested) value = freeze(nested, false, staged, prior instanceof Node node ? node : null);
            else if (value != null && !(value instanceof String || value instanceof Integer || value instanceof Long
                    || value instanceof Boolean || value instanceof Float || value instanceof Double
                    || value instanceof Short || value instanceof Byte || value instanceof Character))
                value = Encoded.freezeField(source, key, value, prior);
            if (previous != null && java.util.Objects.equals(prior, value)
                    && (value != null || previous.values.containsKey(key))) continue;
            if (values == null) values = new HashMap<>(previous.values);
            values.put(text(key, staged), value instanceof String valueText ? text(valueText, staged) : value);
        }
        if (values == null) {
            if (previous.values.size() == fields) return previous;
            values = new HashMap<>(previous.values);
        }
        // A renamed field can leave the count unchanged. Drop the old key from the private copy.
        if (values.size() > fields) values.keySet().retainAll(source.keySet());
        Node candidate = new Node(values);
        Shared existing = shared.get(candidate);
        if (existing != null) return existing.node;
        Node earlier = staged.nodes.putIfAbsent(candidate, candidate);
        return earlier == null ? candidate : earlier;
    }
    private String text(String value, Staged staged) {
        Text existing = texts.get(value);
        if (existing != null) return existing.value;
        String earlier = staged.texts.putIfAbsent(value, value);
        return earlier == null ? value : earlier;
    }
    private void retain(Node node) {
        Shared entry = shared.get(node);
        if (entry == null) {
            entry = new Shared(node); shared.put(node, entry); nodeBytes += node.bytes;
            for (var field : node.values.entrySet()) {
                retainText(field.getKey());
                if (field.getValue() instanceof Node nested) retain(nested);
                else if (field.getValue() instanceof String value) retainText(value);
            }
        }
        entry.references++;
    }
    private void release(Node node) {
        Shared entry = shared.get(node);
        if (--entry.references != 0) return;
        shared.remove(node); nodeBytes -= node.bytes;
        for (var field : node.values.entrySet()) {
            releaseText(field.getKey());
            if (field.getValue() instanceof Node nested) release(nested);
            else if (field.getValue() instanceof String value) releaseText(value);
        }
    }
    private void retainText(String value) {
        Text text = texts.get(value);
        if (text == null) { text = new Text(value); texts.put(value, text); stringBytes += textBytes(value); }
        text.references++;
    }
    private void releaseText(String value) {
        Text text = texts.get(value);
        if (--text.references == 0) { texts.remove(value); stringBytes -= textBytes(value); }
    }
    private void removeFirst() { release(snapshots.removeFirst().packet()); }
    private static long textBytes(String value) { return 144 + aligned(2L * value.length()); }
    private static long aligned(long bytes) { return (bytes + 7) & ~7L; }
    private static long valueBytes(Object value) {
        // Pool/refcount/map ownership, entries and headers are charged conservatively.
        // Shared descendants are charged once by retain/release, with their whole field contents.
        if (value instanceof Node) return 0;
        if (value instanceof String) return 0;
        if (value instanceof Encoded encoded) {
            long bytes = 64 + aligned(encoded.bytes.length);
            if (encoded.fix != null) {
                bytes += 64;
                if (encoded.fix.provider() != null) bytes += textBytes(encoded.fix.provider());
            }
            return bytes;
        }
        return value == null ? 0 : 24;
    }
    private static final String[] SCAN_PREFIXES = {"w:", "b:"};
    private static final Comparator<Map.Entry<String,CausalSignal>> ROW_ORDER =
        Comparator.<Map.Entry<String,CausalSignal>>comparingLong(entry -> entry.getValue().at()).reversed()
            .thenComparing(Comparator.comparingInt((Map.Entry<String,CausalSignal> entry) -> entry.getValue().level()).reversed())
            .thenComparing(Map.Entry::getKey);
    private static final java.util.Set<String> REBUILT_FIELDS = java.util.Set.of(
            "signals", "signalTimes", "signalMeasurements", "sampledSignals", "completeScans",
            "wifiAliases", "bleAliases", "wifiScanWitness", "location", "signalDetails", "signalReceivedTimes", "locationReceivedAt");

    private static Bundle materialize(Node node) {
        Bundle out = new Bundle(node.values.size());
        for (var entry : node.values.entrySet()) copyField(out, entry.getKey(), entry.getValue());
        return out;
    }

    private static void copyField(Bundle out, String key, Object value) {
        if (value instanceof Node nested) out.putBundle(key, materialize(nested));
        else if (value instanceof Encoded encoded) encoded.copyTo(out);
        else if (value == null || value instanceof String) out.putString(key, (String)value);
        else if (value instanceof Integer number) out.putInt(key, number);
        else if (value instanceof Long number) out.putLong(key, number);
        else if (value instanceof Boolean flag) out.putBoolean(key, flag);
        else if (value instanceof Float number) out.putFloat(key, number);
        else if (value instanceof Double number) out.putDouble(key, number);
        else if (value instanceof Short number) out.putShort(key, number);
        else if (value instanceof Byte number) out.putByte(key, number);
        else if (value instanceof Character character) out.putChar(key, character);
    }
}
