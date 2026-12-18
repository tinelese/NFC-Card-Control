package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Postings contain original rows, including partial acquisitions used only as counterexamples. */
final class RadioHistoryIndex {
    private final Map<String,List<SmartEngine.Sample>> bySignal = new HashMap<>();
    private final Map<String,List<SmartEngine.Sample>> byCard = new HashMap<>();

    RadioHistoryIndex(List<SmartEngine.Sample> rows) {
        for (var row : rows) {
            byCard.computeIfAbsent(row.aid(), k -> new ArrayList<>()).add(row);
            for (String key : row.signals().keySet()) if (key.startsWith("w:") || key.startsWith("b:"))
                bySignal.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
        }
    }

    List<SmartEngine.Sample> retained(String aid) {
        return byCard.getOrDefault(aid,List.of());
    }

    final class Query {
        private final Set<String> allowed = new HashSet<>();
        private final long wall;
        private final Map<String,List<SmartEngine.Sample>> histories = new HashMap<>();

        Query(List<SmartEngine.Card> cards, long wall) {
            for (var card : cards) if (card.eligible()) allowed.add(card.aid());
            this.wall = wall;
        }

        List<SmartEngine.Sample> history(String aid) {
            return histories.computeIfAbsent(aid, key -> {
                List<SmartEngine.Sample> rows = new ArrayList<>();
                if (allowed.contains(key)) for (var row : retained(key))
                    if (MemoryPolicy.usable(row, wall)) rows.add(row);
                return rows;
            });
        }

        List<SmartEngine.Sample> matureHistory(String aid) {
            List<SmartEngine.Sample> rows = new ArrayList<>();
            for (var row : history(aid)) if (LearningMemory.established(row)) rows.add(row);
            return rows;
        }

        Set<SmartEngine.Sample> overlap(Set<String> signals) {
            Set<SmartEngine.Sample> hits = new LinkedHashSet<>();
            for (String key : signals) {
                List<SmartEngine.Sample> rows = bySignal.get(key);
                if (rows != null) hits.addAll(rows);
            }
            if (hits.isEmpty()) return hits;
            hits.removeIf(row -> !allowed.contains(row.aid()) || !MemoryPolicy.usable(row,wall));
            return hits;
        }
    }
}
