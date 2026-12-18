package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.ReaderProfileMatcher;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.robolectric.ParameterizedRobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(ParameterizedRobolectricTestRunner.class) @Config(sdk=36)
public class ProtocolStateWorkTest {
    @ParameterizedRobolectricTestRunner.Parameters(name="state={0}, cards={1}")
    public static Collection<Object[]> cases() {
        List<Object[]> cases=new ArrayList<>();
        for (int state=0;state<10;state++) for (int cards=0;cards<5;cards++) cases.add(new Object[]{state,cards});
        return cases;
    }
    private final int state, catalog;
    public ProtocolStateWorkTest(int state,int catalog) { this.state=state; this.catalog=catalog; }
    private static final String A="0102030405";
    private List<SmartEngine.Card> cards() {
        return switch(catalog) {
            case 0 -> null;
            case 1 -> List.of();
            case 2 -> List.of(new SmartEngine.Card(A,"公司",false,""));
            case 3 -> List.of(new SmartEngine.Card(A,"公司",true,""));
            default -> List.of(new SmartEngine.Card("0102030406","小区",true,""),new SmartEngine.Card(A,"公司",true,""));
        };
    }
    @Test public void stateOnlyReadsPreserveDisplayAndValidationContract() {
        Bundle raw=LearningProtocolBrowserTest.raw(); long now=System.currentTimeMillis();
        switch(state) {
            case 1 -> raw.putString("status","withdrawn");
            case 2 -> raw.putString("status","quarantined");
            case 3 -> { raw.putBoolean("settled",false); raw.putBoolean("trialEligible",true); raw.putString("source","EXPLORATION"); }
            case 4 -> { raw.putBoolean("settled",false); raw.putBoolean("trialEligible",true); raw.putString("source","EXPLORATION");
                raw.putLong("wall",now-ReaderProfileMatcher.TRIAL_MAX_AGE_MS-1000); raw.putLong("lastSeen",raw.getLong("wall")); }
            case 5 -> { raw.putLong("wall",now+60000); raw.putLong("lastSeen",now+60000); }
            case 6 -> { raw.putBoolean("settled",false); raw.putString("source","UNATTRIBUTED"); }
            case 7 -> raw.putString("source","MODEL");
            case 8 -> raw.putString("revision","3");
            case 9 -> raw.putString("aid","01020304ＦＦ");
        }
        String expected=switch(state) {
            case 0 -> catalog>=3 ? "active":"pending";
            case 1 -> "revoked"; case 2 -> "conflict";
            case 3 -> catalog>=3 ? "trial":"pending";
            case 4 -> "expired"; case 8,9 -> ""; default -> "pending";
        };
        Bundle display=LearningProtocolBrowser.metadata(raw,cards());
        assertEquals(expected,display.getString("status",""));
        assertEquals(expected,LearningProtocolBrowser.status(raw,cards()));
        assertEquals(!display.isEmpty(),LearningProtocolBrowser.validRow(raw));
        // Every required field still rejects loss or wrong type on the direct path.
        for (String key:List.of("id","aid","contact","source","status","revision","wall","lastSeen","settled","trialEligible","eventCount","eventsTruncated")) {
            Bundle bad=LearningProtocolBrowserTest.raw(); bad.remove(key);
            assertFalse(key,LearningProtocolBrowser.validRow(bad)); assertEquals("",LearningProtocolBrowser.status(bad,cards()));
            bad.putDouble(key,1.5); assertFalse(key,LearningProtocolBrowser.validRow(bad));
            assertEquals("",LearningProtocolBrowser.status(bad,cards()));
        }
    }
}
