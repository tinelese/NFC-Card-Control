package io.github.tinelese.nfccardcontrol.core;

import java.util.ArrayDeque;

/** Pair opposite-source deliveries one-to-one; never collapse two events from the same source. */
public final class ExchangeDeduplicator {
    private record Seen(long contact, String aid, String source, long at) {}
    private final ArrayDeque<Seen> unmatched = new ArrayDeque<>();
    public synchronized boolean accept(long contact, String aid, String source, long at) {
        unmatched.removeIf(e -> at - e.at > 750 || e.contact != contact);
        var iterator = unmatched.iterator();
        while (iterator.hasNext()) {
            Seen e = iterator.next();
            if (!e.source.equals(source) && e.aid.equals(aid) && Math.abs(at - e.at) <= 750) {
                iterator.remove(); return false;
            }
        }
        unmatched.addLast(new Seen(contact, aid, source, at));
        while (unmatched.size() > 32) unmatched.removeFirst();
        return true;
    }
}
