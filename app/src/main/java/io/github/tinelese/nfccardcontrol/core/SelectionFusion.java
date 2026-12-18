package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Joins independent radio-place evidence with settled protocol candidates. No arbitrary tie breaking. */
public final class SelectionFusion {
    public record Choice(SmartEngine.Decision decision, String readerAid, boolean fused, boolean conflict,
                         ReaderCandidates.CompleteRequestLease completeRequest) {
        public Choice(SmartEngine.Decision decision, String readerAid, boolean fused, boolean conflict) {
            this(decision, readerAid, fused, conflict, null);
        }
    }
    /** Without explicit protocol readiness, a score cannot grant immediate authority. */
    public static Choice choose(String current,String unique,Map<String,Integer> candidates,
                                 SmartEngine.Decision radio,SmartEngine.Decision fallback) {
        return choose(current,unique,candidates,false,radio,fallback);
    }
    /** Candidates and the unique AID must already exclude withdrawn or explicitly corrected evidence.
     * protocolReady belongs to that unique AID and its current revision; it is not a probability.
     * Readiness here qualifies a choice. The RF session and activation lease still control delivery.
     */
    public static Choice choose(String current, String unique, Map<String,Integer> candidates,
                                 boolean protocolReady, SmartEngine.Decision radio, SmartEngine.Decision fallback) {
        return choose(current, unique, candidates, protocolReady, null, radio, fallback);
    }
    /** A complete request is a revocable permission for this contact's unconfirmed attempt.
     * It never changes mature readiness, confidence scores or learning provenance. The caller
     * must obtain it from ReaderCandidates and validate it again at hardware admission. */
    public static Choice choose(String current, String unique, Map<String,Integer> candidates,
                                 boolean protocolReady, ReaderCandidates.CompleteRequestLease completeRequest,
                                 SmartEngine.Decision radio, SmartEngine.Decision fallback) {
        return choose(current, unique, candidates, protocolReady, completeRequest, Set.of(), -1, null, 0, radio, fallback);
    }
    /** Known protocol competition persists as a constraint after its request expires.
     * Only a separately issued, current radio proof excluding every known competitor
     * can combine with actual protocol support to authorize this contact's choice. */
    public static Choice choose(String current, String unique, Map<String,Integer> candidates,
                                 boolean protocolReady, ReaderCandidates.CompleteRequestLease completeRequest,
                                 Set<String> requestConflicts, long conflictAt, SmartEngine.RadioDisambiguation radioProof,
                                 long now, SmartEngine.Decision radio, SmartEngine.Decision fallback) {
        if (!requestConflicts.isEmpty()) {
            int actualSupport = candidates.getOrDefault(radio.aid(), 0);
            if (conflictAt >= 0 && now >= conflictAt && now - conflictAt <= 1500 && confident(radio)
                    && actualSupport >= 80 && actualSupport <= 100 && radioProof != null
                    && radioProof.matches(radio, requestConflicts, now)) {
                String reason = "本次实际协议支持与独立实测无线共同消歧；已排除全部已知竞争场景";
                return new Choice(new SmartEngine.Decision(radio.aid(), !radio.aid().equals(current), reason,
                    radio.ranks(), SmartEngine.Readiness.FUSED), radio.aid(), true, false);
            }
            return hold(current, "已知协议关系冲突，尚无当前独立无线反证排除全部竞争目标", radio.ranks());
        }
        boolean independentScene = independentScene(radio);
        if (!unique.isEmpty()) {
            int strength = candidates.getOrDefault(unique, 0);
            if (strength < 95 || strength > 100 || candidates.entrySet().stream()
                    .anyMatch(entry -> !entry.getKey().equals(unique) && entry.getValue() > strength - 15))
                return hold(current, "协议目标不在当前有效候选快照中", radio.ranks());
            boolean complete = completeRequest != null && unique.equals(completeRequest.aid())
                && candidates.size() == 1;
            if (confident(radio) && !unique.equals(radio.aid())) {
                if (independentScene && complete)
                    return protocol(current, unique, strength, "本次请求在已知关系中唯一，优先于共享环境；仅试用，未确认", completeRequest);
                if (radio.readiness()==SmartEngine.Readiness.TRIAL) {
                    if (!complete && !protocolReady)
                        return hold(current,"协议与已学习现场指向不同卡，等待本次请求确认",radio.ranks());
                    return protocol(current,unique,strength,"本次具体协议支持与无线试用冲突，按协议选择",complete ? completeRequest : null);
                }
                // A coarse scene may cover several readers. Only explicit, independently supported
                // access phases can resolve that conflict; a numeric 100 alone grants nothing.
                if (!independentScene || !protocolReady || strength < 98)
                    return hold(current, "协议与其他已成立证据冲突，等待区分片段或明确纠正", radio.ranks());
                return protocol(current, unique, strength, "独立区分协议已就绪，优先于共享环境场景");
            }
            return protocol(current, unique, strength, complete ? "本次请求在已知关系中唯一；仅试用，未确认" : "读卡器协议候选",
                complete ? completeRequest : null);
        }
        if (!candidates.isEmpty()) {
            int sceneCandidateStrength = candidates.getOrDefault(radio.aid(), 0);
            if (confident(radio) && radio.readiness() == SmartEngine.Readiness.TRIAL
                    && candidates.size() == 1 && sceneCandidateStrength >= 80 && sceneCandidateStrength < 95) {
                String reason = "现场学习关联与本次部分协议指向同一卡，仅限试用";
                return new Choice(new SmartEngine.Decision(radio.aid(),!radio.aid().equals(current),reason,
                    radio.ranks(),SmartEngine.Readiness.TRIAL),radio.aid(),true,false);
            }
            if (independentScene && sceneCandidateStrength >= 80 && sceneCandidateStrength <= 100) {
                String why = "协议候选集合与独立环境场景共同支持";
                return new Choice(new SmartEngine.Decision(radio.aid(), !radio.aid().equals(current), why,
                    radio.ranks(), SmartEngine.Readiness.FUSED), radio.aid(), true, false);
            }
            // Partial overlap does not rule out unrepresented cards. Do not manufacture a veto
            // from a public discovery prefix, or a second source from a protocol-derived decision.
            if (independentScene && candidates.values().stream().allMatch(score -> score >= 80 && score < 95))
                return new Choice(radio, "", false, false);
            return hold(current, candidates.size() == 1
                ? "协议仅有部分支持，独立现场尚不能消歧" : "协议多卡重叠，独立现场尚不能消歧", radio.ranks());
        }
        if (confident(radio)) return new Choice(radio,"",false,false);
        if (fallback.readiness() == SmartEngine.Readiness.PROTOCOL || fallback.readiness() == SmartEngine.Readiness.FUSED
                || fallback.readiness() == SmartEngine.Readiness.TRIAL)
            return hold(current,"当前协议或无线试用依据已撤回",radio.ranks());
        if (fallback.change() && !confident(fallback))
            return hold(current, "回退决策尚未取得执行资格", fallback.ranks());
        return new Choice(fallback, "", false, false);
    }
    private static Choice protocol(String current, String aid, int strength, String reason) {
        return protocol(current, aid, strength, reason, null);
    }
    private static Choice protocol(String current, String aid, int strength, String reason,
                                   ReaderCandidates.CompleteRequestLease completeRequest) {
        return new Choice(new SmartEngine.Decision(aid, !aid.equals(current), reason,
            List.of(new SmartEngine.Rank(aid, strength, reason)), SmartEngine.Readiness.PROTOCOL), aid, false, false, completeRequest);
    }
    private static Choice hold(String current, String reason, List<SmartEngine.Rank> ranks) {
        return new Choice(new SmartEngine.Decision(current, false, reason, ranks,
            SmartEngine.Readiness.NONE), "", false, true);
    }
    private static boolean independentScene(SmartEngine.Decision decision) {
        return confident(decision) && (decision.readiness() == SmartEngine.Readiness.SCENE
            || decision.readiness() == SmartEngine.Readiness.LABELLED
            || decision.readiness() == SmartEngine.Readiness.GEO);
    }
    public static boolean confident(SmartEngine.Decision d) {
        if (d.aid().isEmpty() || d.ranks().isEmpty() || d.readiness() == null) return false;
        boolean present = false;
        for (SmartEngine.Rank rank : d.ranks()) {
            // An invalid competing rank also invalidates the decision. Do not
            // return early just because the selected card has been encountered.
            if (!Double.isFinite(rank.score())) return false;
            if (d.aid().equals(rank.aid())) present = true;
        }
        if (!present) return false;
        return switch (d.readiness()) {
            case NONE, WEAK -> false;
            case SCENE, LABELLED, PROTOCOL, GEO, FUSED, TRIAL -> true;
        };
    }
    /** Wording or a score refinement preserves an action, while a changed evidence source is revalidated. */
    public static boolean sameAction(SmartEngine.Decision a, SmartEngine.Decision b) {
        return a.aid().equals(b.aid()) && a.change() == b.change() && a.readiness() == b.readiness()
            && confident(a) == confident(b);
    }
    private SelectionFusion() {}
}
