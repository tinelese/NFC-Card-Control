package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Explicit synthetic acquisitions for older classifier tests. No production defaults
 * supply these identities. Tests of missing provenance use the real constructors. */
public final class EvidenceFixtures {
    public static EvidenceIdentity measured(EvidenceIdentity id, Map<String,Integer> signals) {
        Map<String,String> acquisitions=new HashMap<>();
        signals.keySet().forEach(key -> acquisitions.put(key,id.measurementId()+":"+key));
        return id.withMeasurements(acquisitions);
    }
    public static EvidenceIdentity source(String contact, Map<String,Integer> signals, EvidenceIdentity.Origin origin) {
        return measured(new EvidenceIdentity(contact,"visit:"+contact,"scan:"+contact,"",origin),signals);
    }
    public static SmartEngine.Sample sample(String aid,Map<String,Integer> signals,int hour,long wall) {
        return sample(aid,signals,hour,wall,false,false,true);
    }
    public static SmartEngine.Sample sample(String aid,Map<String,Integer> signals,int hour,long wall,boolean inferred) {
        return sample(aid,signals,hour,wall,inferred,false,!inferred);
    }
    public static SmartEngine.Sample sample(String aid,Map<String,Integer> signals,int hour,long wall,boolean inferred,boolean directed) {
        return sample(aid,signals,hour,wall,inferred,directed,!inferred);
    }
    public static SmartEngine.Sample sample(String aid,Map<String,Integer> signals,int hour,long wall,boolean inferred,boolean directed,boolean settled) {
        return new SmartEngine.Sample(aid,signals,hour,wall,inferred,directed,settled,
            source(aid+":"+wall+":"+new TreeMap<>(signals),signals,directed?EvidenceIdentity.Origin.MANUAL:EvidenceIdentity.Origin.PASSIVE));
    }
    public static void learn(SmartEngine engine,String aid,SmartEngine.Frame frame,long wall) { learn(engine,aid,frame,wall,false,false,true); }
    public static void learn(SmartEngine engine,String aid,SmartEngine.Frame frame,long wall,boolean inferred) { learn(engine,aid,frame,wall,inferred,false,!inferred); }
    public static void learn(SmartEngine engine,String aid,SmartEngine.Frame frame,long wall,boolean inferred,boolean directed) { learn(engine,aid,frame,wall,inferred,directed,!inferred); }
    public static void learn(SmartEngine engine,String aid,SmartEngine.Frame frame,long wall,boolean inferred,boolean directed,boolean settled) {
        engine.learn(aid,frame,wall,inferred,directed,settled,sample(aid,frame.signals(),frame.hour(),wall,inferred,directed,settled).identity());
    }
    public static void learnMeasured(SmartEngine engine,String aid,SmartEngine.Frame frame,long wall,boolean inferred,boolean directed,boolean settled,EvidenceIdentity identity) {
        engine.learn(aid,frame,wall,inferred,directed,settled,identity.featureMeasurements().isEmpty()?measured(identity,frame.signals()):identity);
    }
    public static DailyLearning.Observation observation(String aid,SmartEngine.Frame frame,long wall,boolean settled) {
        return new DailyLearning.Observation(aid,frame,wall,settled,source(aid+":"+wall,frame.signals(),EvidenceIdentity.Origin.PASSIVE));
    }
    public static void record(ObservationLedger ledger,String contact,String aid,SmartEngine.Frame frame,long wall,boolean predicted,boolean trusted) {
        ledger.record(contact,aid,frame,wall,predicted,trusted,source(contact,frame.signals(),predicted?EvidenceIdentity.Origin.MODEL:EvidenceIdentity.Origin.PASSIVE));
    }
    public static DailyLearning.Result accept(DailyLearning daily,String aid,SmartEngine.Frame frame,DailyLearning.Evidence evidence,long wall,long elapsed) {
        return accept(daily,aid,frame,evidence,wall,elapsed,"contact:"+wall);
    }
    public static DailyLearning.Result accept(DailyLearning daily,String aid,SmartEngine.Frame frame,DailyLearning.Evidence evidence,long wall,long elapsed,String contact) {
        var origin=evidence==DailyLearning.Evidence.DIRECTED_OBSERVATION?EvidenceIdentity.Origin.MANUAL:EvidenceIdentity.Origin.PASSIVE;
        return daily.accept(aid,frame,evidence,wall,elapsed,contact,source(contact,frame==null?Map.of():frame.signals(),origin));
    }
    private static final java.util.concurrent.atomic.AtomicLong tripSerial = new java.util.concurrent.atomic.AtomicLong();
    public static void transition(SmartEngine engine, String from, String to, SmartEngine.Frame frame, long wall, long gap) {
        transition(engine, from, to, frame, wall, gap, false);
    }
    public static void transition(SmartEngine engine, String from, String to, SmartEngine.Frame frame, long wall, long gap, boolean inferred) {
        long serial = tripSerial.incrementAndGet();
        engine.transition(from, to, frame, wall, gap, inferred,
            source("trip-from:" + serial, frame.signals(), EvidenceIdentity.Origin.PASSIVE),
            source("trip-target:" + serial, frame.signals(), EvidenceIdentity.Origin.PASSIVE));
    }
    private EvidenceFixtures() {}
}
