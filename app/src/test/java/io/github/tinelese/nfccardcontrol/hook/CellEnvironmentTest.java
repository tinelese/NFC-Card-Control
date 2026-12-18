package io.github.tinelese.nfccardcontrol.hook;

import org.junit.Test;
import static org.junit.Assert.*;

public class CellEnvironmentTest {
    @Test public void unavailableCellIdentityCannotBecomeACommonLocationFingerprint() {
        assertEquals("", CellEnvironment.key("nr", "460", "00", 3, Long.MAX_VALUE));
        assertEquals("", CellEnvironment.key("lte", "460", "00", Integer.MAX_VALUE, 123));
        assertEquals("", CellEnvironment.key("lte", null, "00", 3, 123));
        assertNotEquals(CellEnvironment.key("lte", "460", "00", 3, 123), CellEnvironment.key("nr", "460", "00", 3, 123));
    }
}
