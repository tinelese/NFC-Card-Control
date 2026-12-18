package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Retain a discriminating phase of this physical contact instead of only its polling tail.
 * Views are complete contiguous windows; never splice timestamps across controller resets.
 */
public final class ProtocolTrace {
    private final OpaqueWindows raw = new OpaqueWindows();
    private final CommandPhases commands = new CommandPhases();
    private boolean commandsObserved;
    private long lastMicros = -1;
    public void clear() { raw.clear(); commands.clear(); commandsObserved = false; lastMicros = -1; }
    public void add(ReaderProfileMatcher.Event event) {
        boolean reset = lastMicros >= 0 && event.micros() < lastMicros;
        lastMicros = event.micros();
        if (!commandsObserved) {
            if (event.command() == 0) raw.add(event);
            else { commandsObserved = true; raw.clear(); }
        }
        if (event.command() != 0 || event.kind() == 16 || event.kind() == 17) commands.add(event);
        else if (reset) commands.add(new ReaderProfileMatcher.Event(100, 16, event.micros()));
    }
    public List<ReaderProfileMatcher.Event> snapshot() { return commandsObserved ? commands.snapshot() : raw.snapshot(); }
    public boolean retainedPhase() { return commandsObserved ? commands.retainedPhase() : raw.retainedPhase(); }
    public void readerCommandsOnly() {
        raw.clear(); commands.readerCommandsOnly(); lastMicros = -1;
        commandsObserved = commands.retainedPhase();
    }
    /** Command evidence stores whole real phases. A sliding similarity window
     * cannot serve as a historical complete request, even with a synthetic reset.
     * An over-budget active phase is withheld until a real boundary arrives. */
    private static final class CommandPhases {
        private static final int MAX_EVENTS = 60;
        private final ArrayDeque<List<ReaderProfileMatcher.Event>> history = new ArrayDeque<>();
        private final List<ReaderProfileMatcher.Event> phase = new ArrayList<>();
        private long lastMicros = -1;
        private boolean overflow;
        void clear() { history.clear(); phase.clear(); lastMicros = -1; overflow = false; }
        void add(ReaderProfileMatcher.Event event) {
            if (!phase.isEmpty() && phase.get(phase.size() - 1).equals(event)) return;
            boolean boundary = event.kind() == 16 || event.kind() == 17
                || lastMicros >= 0 && (event.micros() <= lastMicros || event.micros() - lastMicros > 1000000);
            if (boundary) {
                archive(); phase.clear(); overflow = false;
                lastMicros = event.micros();
                if (event.kind() == 16 || event.kind() == 17) return;
            }
            lastMicros = event.micros();
            if (event.command() == 0 || overflow) return;
            int size = phase.size();
            // Repeated public polling keeps both real endpoints; accesses are
            // never collapsed, and timing to the next request uses the last poll.
            // Keep real intermediate receives before a compressed gap reaches
            // one second, so reparsing cannot invent an idle phase boundary.
            if (size >= 2 && (event.command() == 0x26 || event.command() == 0x52)
                    && samePoll(phase.get(size - 1), event) && samePoll(phase.get(size - 2), event)
                    && event.micros() - phase.get(size - 2).micros() <= 1000000) {
                phase.set(size - 1, event); return;
            }
            if (size == MAX_EVENTS) { phase.clear(); overflow = true; return; }
            phase.add(event);
        }
        private static boolean samePoll(ReaderProfileMatcher.Event a, ReaderProfileMatcher.Event b) {
            return a.command() == b.command() && technology(a) == technology(b);
        }
        private static int technology(ReaderProfileMatcher.Event e) {
            return e.technology() == 101 || e.technology() == 103 ? 1 : e.technology();
        }
        private void archive() {
            if (!overflow && phase.stream().anyMatch(e -> e.command() != 0x26 && e.command() != 0x52)) {
                history.addLast(List.copyOf(phase));
                while (history.size() > 2) history.removeFirst();
            }
        }
        List<ReaderProfileMatcher.Event> snapshot() {
            if (overflow) return List.of();
            if (history.isEmpty()) return List.copyOf(phase);
            if (phase.isEmpty() && history.size() == 1) return history.getFirst();
            List<List<ReaderProfileMatcher.Event>> phases = new ArrayList<>(history);
            if (!phase.isEmpty()) phases.add(phase);
            int size = phases.stream().mapToInt(List::size).sum() + Math.max(0, phases.size() - 1);
            while (size > MAX_EVENTS && phases.size() > 1) size -= phases.remove(0).size() + 1;
            List<ReaderProfileMatcher.Event> result = new ArrayList<>(size);
            for (var value : phases) {
                if (!result.isEmpty()) result.add(new ReaderProfileMatcher.Event(100, 16, 0));
                result.addAll(value);
            }
            return List.copyOf(result);
        }
        boolean retainedPhase() {
            if (overflow) return false;
            int size = phase.size();
            if (!history.isEmpty() && (size == 0 || history.getLast().size() + 1 + size <= MAX_EVENTS))
                return true;
            if (size < 3 || !samePoll(phase.get(size - 1), phase.get(size - 2))) return false;
            int last = phase.get(size - 1).command();
            if (last != 0x26 && last != 0x52) return false;
            for (int i = 0; i < size - 2; i++) {
                int command = phase.get(i).command();
                if (command != 0x26 && command != 0x52) return true;
            }
            return false;
        }
        void readerCommandsOnly() {
            archive(); phase.clear(); overflow = false; lastMicros = -1;
        }
    }
    /** Before any command is decoded, retain the timing windows of opaque frames. */
    private static final class OpaqueWindows {
        private static final int WINDOW_EVENTS = 18;
        private final List<ReaderProfileMatcher.Event> tail = new ArrayList<>();
        private final ArrayDeque<List<ReaderProfileMatcher.Event>> history = new ArrayDeque<>();
        private long lastMicros = -1;

        void clear() { tail.clear(); history.clear(); lastMicros = -1; }

        void add(ReaderProfileMatcher.Event event) {
            if (event.kind() == 16 || event.kind() == 17 || lastMicros >= 0 && event.micros() < lastMicros) {
                if (usefulTail() && !tail.equals(history.peekLast())) {
                    history.addLast(List.copyOf(tail));
                    if (history.size() > 2) history.removeFirst();
                }
                tail.clear();
            }
            lastMicros = event.micros();
            if (event.kind() == 16 || event.kind() == 17) return;
            if (!tail.isEmpty() && tail.get(tail.size() - 1).equals(event)) return;
            if (tail.size() == WINDOW_EVENTS) tail.remove(0);
            tail.add(event);
        }

        private boolean usefulTail() {
            if (tail.size() < 4) return false;
            int kind = tail.get(0).kind();
            for (var event : tail) if (event.kind() != kind) return true;
            return false;
        }

        boolean retainedPhase() { return !history.isEmpty(); }

        List<ReaderProfileMatcher.Event> snapshot() {
            if (history.isEmpty()) return List.copyOf(tail);
            var result = new ArrayList<ReaderProfileMatcher.Event>();
            for (var window : history) {
                if (!result.isEmpty()) result.add(new ReaderProfileMatcher.Event(100, 16, 0));
                result.addAll(window);
            }
            if (usefulTail() && !tail.equals(history.peekLast())) {
                result.add(new ReaderProfileMatcher.Event(100, 16, 0));
                result.addAll(tail);
            }
            return List.copyOf(result);
        }
    }
}
