package io.github.tinelese.nfccardcontrol.core;

import java.util.List;

/** Evidence of re-selection without request progress after an actual exchange.
 * Neither a timeout, TX metadata nor one buffered poll batch can qualify it. */
public final class PostHciPolling {
    public static final long SPAN_MS = 800;
    private long hci = -1, clock = -1, firstAt = -1, firstMicros = -1, pollAt = -1, pollMicros = -1;
    private int receipts;
    private boolean twoCards;
    public void clear() { hci = clock = -1; reset(); }
    private void reset() { firstAt = firstMicros = pollAt = pollMicros = -1; receipts = 0; }
    public void arm(long at, long controllerMicros, boolean observedRequest) {
        arm(at, controllerMicros, observedRequest, false);
    }
    public void arm(long at, long controllerMicros, boolean observedRequest, boolean twoCards) {
        clear();
        this.twoCards = twoCards;
        if (observedRequest && at >= 0 && controllerMicros >= 0) { hci = at; clock = controllerMicros; }
    }
    public boolean observe(List<ReaderProfileMatcher.Event> events, long at) {
        if (hci < 0 || at <= hci || events.isEmpty()) return false;
        boolean poll = false;
        for (var event : events) {
            if (event.micros() < clock) { clear(); return false; }
            long previous = clock; clock = event.micros();
            if (event.kind() == 16 || event.kind() == 17 || event.kind() == 8 || event.kind() == 24) continue;
            if (NativeLx.hasKnownReceivedTechnology(event)
                    && (event.command() == 0x26 || event.command() == 0x52)) {
                if (clock <= previous) continue;
                if (firstAt < 0) { firstAt = at; firstMicros = clock; }
                pollMicros = clock; poll = true;
            } else { reset(); poll = false; }
        }
        if (poll && at > pollAt) { pollAt = at; receipts++; }
        return poll && ready(at);
    }
    public boolean ready(long at) {
        long span = twoCards && receipts >= 6 ? 500 : SPAN_MS;
        return hci >= 0 && receipts >= 3 && firstAt > hci && pollAt-firstAt >= span
            && pollMicros-firstMicros >= span * 1000 && at >= pollAt && at-pollAt <= 1500;
    }
}
