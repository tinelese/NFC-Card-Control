package io.github.tinelese.nfccardcontrol.hook;

import android.content.SharedPreferences;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import org.json.JSONException;
import java.util.List;

/** Synchronous source checkpoint, independent of the cancellable model-save worker queue.
 * State feature keys must already be HMACed by the caller; this store does not collect radio data.
 */
public final class SelectionSourceStore {
    public static final String KEY = "selection_source_v1";
    public enum Status { ABSENT, VALID, CORRUPT }
    public record LoadResult(VisitTracker.State state, Status status) {}

    private SelectionSourceStore() {}

    /** A false result must prevent the caller from starting hardware execution.
     * commit(false) can already have changed SharedPreferences' in-process cache, so restore the
     * previous value as well. Persistent I/O failure can also defeat that restoration; false never
     * claims that either write is durable. All writers of this key must use this store.
     */
    public static synchronized boolean save(SharedPreferences preferences, VisitTracker.State state) {
        if (preferences == null || state == null) return false;
        final String encoded;
        try {
            encoded = LearningPersistence.write(new LearningPersistence.Data(
                List.of(), List.of(), List.of(), List.of(), 0, 0, state, null));
        } catch (JSONException | RuntimeException invalid) { return false; }

        final boolean existed;
        final String previous;
        try {
            existed = preferences.contains(KEY);
            previous = preferences.getString(KEY, null);
            if (existed && previous == null) return false;
        } catch (RuntimeException unreadable) { return false; }

        try {
            if (preferences.edit().putString(KEY, encoded).commit()) return true;
        } catch (RuntimeException failed) { /* The editor may already have changed memory. */ }
        try {
            SharedPreferences.Editor restore = preferences.edit();
            if (existed) restore.putString(KEY, previous); else restore.remove(KEY);
            restore.commit();
        } catch (RuntimeException failed) { /* The caller still receives failure and must cancel. */ }
        return false;
    }

    /** CORRUPT is not a missing record and must never be treated as a clean PASSIVE source.
     * The caller reconciles VALID with the model using paired clocks and selection provenance;
     * decoding alone establishes neither which state is newer nor same-boot RF continuity.
     */
    public static synchronized LoadResult load(SharedPreferences preferences) {
        if (preferences == null) return new LoadResult(null, Status.CORRUPT);
        try {
            if (!preferences.contains(KEY)) return new LoadResult(null, Status.ABSENT);
            LearningPersistence.ReadResult result = LearningPersistence.readDetailed(preferences.getString(KEY, null));
            LearningPersistence.Data data = result.data();
            // Only an intact source header can authorize restoration. Auxiliary tracker facts
            // may be cleared without discarding origin/episode; unrelated model damage cannot.
            if (result.rejectedRows() != result.trackerRejections() || result.overflowRows() != 0 || data.tracker() == null
                    || !data.samples().isEmpty() || !data.trips().isEmpty() || !data.pending().isEmpty()
                    || !data.visits().isEmpty() || data.automatic() != 0 || data.inferred() != 0
                    || !data.scenes().entries().isEmpty() || data.scenes().evictions() != 0)
                return new LoadResult(null, Status.CORRUPT);
            return new LoadResult(data.tracker(), Status.VALID);
        } catch (JSONException | RuntimeException invalid) {
            return new LoadResult(null, Status.CORRUPT);
        }
    }
}
