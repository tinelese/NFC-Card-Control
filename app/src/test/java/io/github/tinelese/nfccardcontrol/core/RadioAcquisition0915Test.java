package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Collector diagnostics explain missing acquisitions without becoming learning evidence. */
public class RadioAcquisition0915Test {
    private static final String KEY = RadioAcquisition.RAW_KEY;
    private static SmartEngine.Frame frame() { return new SmartEngine.Frame(Map.of(),Set.of(),1000,9); }
    private static Map<String,String> state() {
        return Map.of("snapshotAt","900","wifiState","denied","bleState","pending",
            "wifiError","permission denied","cellReceived","-1","cellCount","0",
            "wifiRequestState","rejected","wifiRequestError","platform refused request");
    }
    private static void invalid(SmartEngine.Frame frame,Map<?,?> values) {
        assertThrows(IllegalArgumentException.class,() -> RadioAcquisition.validate(frame,values));
    }

    @Test public void anEmptyRadioFrameCanArchiveDiagnosticsWithoutInventingSignalsOrLearning() {
        var frozenFrame = frame(); var identity = EvidenceIdentity.unknown();
        ObservationLedger ledger = new ObservationLedger();
        var visit = ledger.record("contact","A",frozenFrame,2000,false,false,identity,Map.of(KEY,state()));
        assertNotNull(visit); assertTrue(visit.isActive());
        assertEquals(state(),visit.rawDetails().get(KEY));
        assertEquals(frozenFrame,visit.frame()); assertEquals(frozenFrame,visit.learningFrame());
        assertTrue(visit.frame().signals().isEmpty()); assertTrue(visit.frame().observed().isEmpty());
        assertEquals(identity,visit.identity()); assertEquals(identity,visit.learningIdentity());
        assertTrue(visit.identity().featureMeasurements().isEmpty()); assertTrue(visit.samples().isEmpty());
        SmartEngine engine = new SmartEngine();
        engine.learn("A",visit.learningFrame(),visit.learningWall(),false,false,true,visit.learningIdentity());
        assertTrue(engine.samples.isEmpty()); assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
    }

    @Test public void onlyTheWhitelistedDiagnosticScalarsAreAcceptedAndMissingFieldsStayMissing() {
        Map<String,String> fields = new LinkedHashMap<>(); fields.put("snapshotAt","1000");
        fields.put("wifiState","empty"); fields.put("bleState","observed"); fields.put("cellState","pending");
        fields.put("wifiRequestState","accepted");
        for (String key : List.of("wifiScanReceived","wifiScanUsable","bleWindowCount","cellReceived","cellCount",
                "cellStale","cellInvalid","cellWeak","cellUnsupported","wifiExpiredCount","bleExpiredCount")) fields.put(key,"0");
        for (String key : List.of("wifiError","wifiConnectionError","wifiRequestError","bleError","cellStatus","cellListener","collectorSession"))
            fields.put(key,"original diagnostic 原始记录");
        assertEquals(23,fields.size()); assertEquals(24,ObservationLedger.MAX_RAW_FIELDS);
        assertEquals(fields,RadioAcquisition.validate(frame(),fields));
        var partial = Map.of("snapshotAt","0","cellReceived","-1");
        assertEquals(partial,RadioAcquisition.validate(frame(),partial));
        assertFalse(RadioAcquisition.validate(frame(),partial).containsKey("wifiState"));
        assertFalse(RadioAcquisition.validate(frame(),partial).containsKey("cellState"));
        assertFalse(RadioAcquisition.validate(frame(),partial).containsKey("wifiExpiredCount"));
        assertFalse(RadioAcquisition.validate(frame(),partial).containsKey("bleExpiredCount"));
        assertFalse(RadioAcquisition.validate(frame(),partial).containsKey("wifiRequestState"));
        assertFalse(RadioAcquisition.validate(frame(),partial).containsKey("wifiRequestError"));
        var pendingCell = Map.of("snapshotAt","900","cellState","pending");
        assertEquals(pendingCell,RadioAcquisition.validate(frame(),pendingCell));
        invalid(frame(),Map.of("snapshotAt","900"));
        invalid(frame(),Map.of("snapshotAt","900","collectorSession","source"));
        invalid(frame(),Map.of("wifiState","observed","bleState","empty"));
        invalid(frame(),Map.of("snapshotAt","900","signals","w:invented"));
        invalid(frame(),Map.of("snapshotAt",900L,"wifiState","observed"));
        invalid(frame(),Map.of("snapshotAt","900","cellCount",0));
        invalid(frame(),Map.of("snapshotAt","900",9,"observed"));
        invalid(frame(),Map.of("snapshotAt","900","wifiState",List.of("observed")));
    }

    @Test public void requestOutcomesStaySeparateFromScanResultsAndCannotCreateLearningEvidence() {
        for (String outcome : List.of("accepted","rejected","denied","failed","unavailable","disabled")) {
            var request = Map.of("snapshotAt","900","wifiRequestState",outcome);
            assertEquals(request,RadioAcquisition.validate(frame(),request));
        }
        for (String outcome : List.of("pending","observed","empty","timeout","unknown","ACCEPTED","accepted ",""))
            invalid(frame(),Map.of("snapshotAt","900","wifiRequestState",outcome));
        invalid(frame(),Map.of("snapshotAt","900","wifiState","accepted"));
        invalid(frame(),Map.of("snapshotAt","900","wifiRequestState",true));
        invalid(frame(),Map.of("snapshotAt","900","wifiRequestError",1));
        String boundary = "e".repeat(RadioAcquisition.MAX_TEXT_CHARS);
        assertEquals(boundary,RadioAcquisition.validate(frame(),
            Map.of("snapshotAt","900","wifiRequestError",boundary)).get("wifiRequestError"));
        for (String reason : List.of(""," ","e".repeat(257),"bad\nreason","\ud800"))
            invalid(frame(),Map.of("snapshotAt","900","wifiRequestError",reason));
        invalid(frame(),Map.of("snapshotAt","1001","wifiRequestState","accepted"));

        var accepted = Map.of("snapshotAt","900","wifiRequestState","accepted");
        var ledger = new ObservationLedger();
        var visit = ledger.record("request-only","A",frame(),2000,false,false,EvidenceIdentity.unknown(),Map.of(KEY,accepted));
        assertEquals(accepted,visit.rawDetails().get(KEY));
        assertFalse(visit.rawDetails().get(KEY).containsKey("wifiState"));
        assertFalse(visit.rawDetails().get(KEY).containsKey("wifiScanReceived"));
        assertFalse(visit.rawDetails().get(KEY).containsKey("wifiRequestError"));
        assertTrue(visit.learningFrame().signals().isEmpty()); assertTrue(visit.learningFrame().observed().isEmpty());
        assertTrue(visit.learningIdentity().featureMeasurements().isEmpty()); assertTrue(visit.samples().isEmpty());
        SmartEngine engine = new SmartEngine();
        engine.learn("A",visit.learningFrame(),visit.learningWall(),false,false,true,visit.learningIdentity());
        assertTrue(engine.samples.isEmpty()); assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
    }

    @Test public void receiptTimeCannotDescribeAFutureOrEarlierFrozenFrame() {
        assertEquals("1000",RadioAcquisition.validate(frame(),Map.of("snapshotAt","1000","bleState","pending")).get("snapshotAt"));
        invalid(frame(),Map.of("snapshotAt","1001","wifiState","observed"));
        invalid(frame(),Map.of("snapshotAt","-1","wifiState","observed"));
        invalid(new SmartEngine.Frame(Map.of(),Set.of(),-1,9),state());
        for (String at : List.of("+900","0900"," 900","900 ","9e2","900.0","9223372036854775808"))
            invalid(frame(),Map.of("snapshotAt",at,"wifiState","observed"));
        var hci = new SmartEngine.Frame(Map.of(),Set.of(),950,9);
        var contact = new SmartEngine.Frame(Map.of(),Set.of(),1100,9);
        var later = Map.of("snapshotAt","1000","wifiState","empty");
        invalid(hci,later); assertEquals(later,RadioAcquisition.validate(contact,later));
    }

    @Test public void statesCountsAndReasonTextHaveStrictLimitsWithoutNormalizingOriginalFacts() {
        for (String status : List.of("idle","pending","observed","empty","unavailable","denied","failed","timeout","disabled","unknown"))
            assertEquals(status,RadioAcquisition.validate(frame(),Map.of("snapshotAt","900","wifiState",status)).get("wifiState"));
        for (String status : List.of("","OBSERVED","off","0","observed "))
            invalid(frame(),Map.of("snapshotAt","900","bleState",status));
        for (String field : List.of("cellCount","wifiExpiredCount","bleExpiredCount")) {
            for (String count : List.of("-2","1000001","+1","01"," 1","1.0","NaN"))
                invalid(frame(),Map.of("snapshotAt","900",field,count));
            for (String count : List.of("-1","0","1000000"))
                assertEquals(count,RadioAcquisition.validate(frame(),Map.of("snapshotAt","900",field,count)).get(field));
            invalid(frame(),Map.of("snapshotAt","900",field,1));
        }
        String boundary = "x".repeat(RadioAcquisition.MAX_TEXT_CHARS);
        assertEquals(boundary,RadioAcquisition.validate(frame(),Map.of("snapshotAt","900","cellStatus",boundary)).get("cellStatus"));
        for (String text : List.of(""," ","x".repeat(257),"bad\nstate","bad\u0000state","\ud800"))
            invalid(frame(),Map.of("snapshotAt","900","cellStatus",text));
        Map<String,Object> nullValue = new HashMap<>(); nullValue.put("snapshotAt","900"); nullValue.put("wifiError",null);
        invalid(frame(),nullValue);
    }

    @Test public void diagnosticPrivilegesDoNotExtendToArbitraryRowsOrSignalKeys() {
        invalid(new SmartEngine.Frame(Map.of(KEY,-50),Set.of(),1000,9),state());
        invalid(new SmartEngine.Frame(Map.of(),Set.of(),1000,9,Map.of(KEY,900L)),state());
        assertThrows(IllegalArgumentException.class,() -> ObservationLedger.freezeRawDetails(frame(),Map.of("collection:other",state())));
        var fit = ObservationLedger.fitRawDetailsDetailed(frame(),Map.of(KEY,state(),"collection:other",state()));
        assertEquals(Map.of(KEY,state()),fit.details()); assertEquals(1,fit.invalidRows()); assertEquals(0,fit.omittedRows());
        assertEquals(fit.jsonBytes(),ObservationLedger.rawDetailsJsonBytes(frame(),fit.details()));
    }

    @Test public void malformedDiagnosticsDoNotDiscardLegalRadioDetailsOrAnOtherwiseValidVisit() {
        var measured = new SmartEngine.Frame(Map.of("w:site",-50),Set.of(),1000,9);
        var raw = Map.of(KEY,Map.of("snapshotAt","1001","wifiState","observed"),"w:site",Map.of("ssid","original"));
        var fitted = ObservationLedger.fitRawDetailsDetailed(measured,raw);
        assertEquals(1,fitted.invalidRows()); assertEquals(Map.of("w:site",Map.of("ssid","original")),fitted.details());
        var ledger = new ObservationLedger();
        assertNotNull(ledger.record("valid","A",measured,2000,false,false,EvidenceIdentity.unknown(),fitted.details()));
        assertThrows(IllegalArgumentException.class,() -> ledger.record("invalid","A",measured,2001,false,false,EvidenceIdentity.unknown(),raw));
        assertEquals(1,ledger.visits.size());
        var emptyFit = ObservationLedger.fitRawDetailsDetailed(frame(),Map.of(KEY,raw.get(KEY)));
        assertEquals(1,emptyFit.invalidRows()); assertTrue(emptyFit.details().isEmpty());
        assertNotNull(ledger.record("empty","A",frame(),2002,false,false,EvidenceIdentity.unknown(),emptyFit.details()));
    }

    @Test public void archivedDiagnosticCopiesCannotBeMutatedOrBackfilledByDuplicateDelivery() {
        Map<String,String> fields = new HashMap<>(state()); Map<String,Map<String,String>> rows = new HashMap<>(); rows.put(KEY,fields);
        var ledger = new ObservationLedger(); var visit = ledger.record("original","A",frame(),2000,false,false,EvidenceIdentity.unknown(),rows);
        fields.put("wifiState","observed"); rows.clear();
        assertEquals("denied",visit.rawDetails().get(KEY).get("wifiState"));
        assertThrows(UnsupportedOperationException.class,() -> visit.rawDetails().get(KEY).put("wifiState","observed"));
        var old = ledger.record("old","A",frame(),2001,false,false,EvidenceIdentity.unknown());
        var repeated = ledger.record("old","A",frame(),2002,false,false,EvidenceIdentity.unknown(),Map.of(KEY,state()));
        assertSame(old,repeated); assertTrue(repeated.rawDetails().isEmpty());
        assertEquals(frame(),repeated.frame()); assertTrue(repeated.samples().isEmpty());
    }

    @Test public void diagnosticRowsShareExistingPerRecordAndHistoryBudgets() {
        Map<String,Integer> signals = new LinkedHashMap<>(); Map<String,Map<String,String>> raw = new LinkedHashMap<>();
        for (int i=0;i<128;i++) {
            String key = String.format(Locale.ROOT,"w:%03d",i); signals.put(key,-50);
            raw.put(key,Map.of("display","x".repeat(1024)));
        }
        raw.put(KEY,state()); var measured = new SmartEngine.Frame(signals,Set.of(),1000,9);
        var fitted = ObservationLedger.fitRawDetailsDetailed(measured,raw);
        assertEquals(state(),fitted.details().get(KEY)); assertEquals(0,fitted.invalidRows()); assertTrue(fitted.omittedRows()>0);
        assertTrue(fitted.details().size()<=ObservationLedger.MAX_RAW_FEATURES);
        assertTrue(fitted.jsonBytes()<=ObservationLedger.MAX_RAW_JSON_BYTES);
        assertEquals(fitted.details(),ObservationLedger.freezeRawDetails(measured,fitted.details()));
        var ledger = new ObservationLedger(); ObservationLedger.Visit latest = null;
        for (int i=0;i<40;i++) latest=ledger.record("budget:"+i,"A",measured,2000+i,false,false,EvidenceIdentity.unknown(),fitted.details());
        assertNotNull(latest); assertEquals(40,ledger.visits.size());
        assertTrue(ledger.rawHistoryBudget().usedBytes()<=ObservationLedger.MAX_RAW_HISTORY_JSON_BYTES);
        assertTrue(ledger.rawHistoryBudget().omittedRecords()>0); assertTrue(latest.rawDetails().isEmpty());
        assertTrue(latest.rawHistoryOmitted()>0); assertEquals(measured,latest.frame()); assertTrue(latest.isActive());
    }
}
