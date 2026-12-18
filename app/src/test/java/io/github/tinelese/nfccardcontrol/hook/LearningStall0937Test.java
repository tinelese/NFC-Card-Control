package io.github.tinelese.nfccardcontrol.hook;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import java.lang.reflect.Method;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36) @LooperMode(LooperMode.Mode.PAUSED)
public class LearningStall0937Test {
    private Review060RegressionTest f;
    @Before public void setup() throws Exception { f=new Review060RegressionTest(); f.setup(); }
    @After public void close() { if(f!=null)f.cleanup(); }
    private Object call(Object o,String name) throws Exception {
        Method m=o.getClass().getDeclaredMethod(name);m.setAccessible(true);return m.invoke(o);
    }
    @Test public void legacyWirelessTrialIsWithdrawnWithArchiveAndExplicitTargetPreserved() throws Exception {
        SmartEngine engine=(SmartEngine)get(f.smart,"engine");
        ObservationLedger ledger=(ObservationLedger)get(f.smart,"observations");
        long now=SystemClock.elapsedRealtime(),wall=System.currentTimeMillis();
        var frame=new SmartEngine.Frame(Map.of("w:site",-48,"b:beacon",-55),Set.of(),now,9,
            Map.of("w:site",now,"b:beacon",now));
        var weak=new EvidenceIdentity("wrong-contact","visit","measurement","",EvidenceIdentity.Origin.ASSOCIATION,
            Map.of("w:site","scan","b:beacon","ble"));
        var strong=new EvidenceIdentity("explicit","visit2","measurement2","",EvidenceIdentity.Origin.MANUAL,
            Map.of("w:site","scan2","b:beacon","ble2"));
        ledger.record("wrong","0102030405",frame,wall,false,false,weak);
        engine.learn("0102030405",frame,wall,true,false,false,weak);
        engine.learn("060708090A",frame,wall,false,true,true,strong);
        assertEquals(2,engine.samples.size());
        call(f.smart,"quarantineLegacyAssociations");
        assertEquals(1,engine.samples.size());assertEquals(strong,engine.samples.get(0).identity());
        assertFalse(ledger.visits.get(0).isActive());assertEquals(frame,ledger.visits.get(0).frame());
        assertTrue((Boolean)call(f.smart,"save"));
        var prefs=f.context.getSharedPreferences("audit060_model",0);
        var decoded=LearningPersistence.readDetailed(prefs.getString("model",""));
        assertEquals(0,decoded.rejectedRows());assertFalse(decoded.data().visits().get(0).isActive());
        assertEquals(1,prefs.getInt("association_policy",0));
        // New-policy exploratory evidence is not quarantined again on each restart.
        engine.learn("0102030405",frame,wall,true,false,false,weak);
        call(f.smart,"quarantineLegacyAssociations"); assertEquals(2,engine.samples.size());
    }
    @Test public void legacyProtocolTrialsAreDisabledButExplicitProfilesRemain() throws Exception {
        f.reader.nativeField(true,SystemClock.elapsedRealtime()); f.idle();
        @SuppressWarnings("unchecked") var rows=(List<ReaderProfileMatcher.Profile>)get(f.reader,"observedProfiles");
        var events=List.of(new ReaderProfileMatcher.Event(101,25,100,0x26),
            new ReaderProfileMatcher.Event(103,25,5000,0x1602c));
        long wall=System.currentTimeMillis();
        var weak=new ReaderProfileMatcher.Profile("0102030405",events,false,wall,"old-unknown",EvidenceIdentity.Origin.UNATTRIBUTED,true);
        var explicit=new ReaderProfileMatcher.Profile("060708090A",events,false,wall,"explicit",EvidenceIdentity.Origin.MANUAL,true);
        rows.add(weak);rows.add(explicit);call(f.reader,"save");
        var prefs=f.context.getSharedPreferences("nfc_probe_reader_v1",0);
        assertTrue(prefs.edit().remove("association_policy").commit());call(f.reader,"load");
        assertEquals(List.of(explicit),rows);
        ReaderLearningHistory history=(ReaderLearningHistory)get(f.reader,"learningHistory");
        assertTrue(history.rows().stream().anyMatch(row -> row.profile().equals(weak) && !row.active()));
        call(f.reader,"load");assertEquals(List.of(explicit),rows);
    }
}
