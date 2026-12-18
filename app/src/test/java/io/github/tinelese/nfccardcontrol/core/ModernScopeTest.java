package io.github.tinelese.nfccardcontrol.core;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Regression against LSPosed's documented Modern API system/android separation. */
public class ModernScopeTest {
    @Test public void oldAndroidGrantDoesNotCountAsSystemAuthorization() {
        assertFalse(Contract.hasRequiredScopes(List.of(Contract.WALLET, "android")));
        assertTrue(Contract.hasRequiredScopes(List.of(Contract.WALLET, "system", Contract.NFC)));
        assertTrue(Contract.hasRequiredScopes(List.of(Contract.WALLET, "android", "system", Contract.NFC)));
    }
    @Test public void systemProcessNamesAreRecognizedWithoutMatchingSystemUi() {
        assertTrue(Contract.isSystemTarget(1000, "system"));
        assertTrue(Contract.isSystemTarget(1000, "system_server"));
        assertFalse(Contract.isSystemTarget(1000, "android:ui"));
        assertFalse(Contract.isSystemTarget(1000, "system:ui"));
        assertFalse(Contract.isSystemTarget(10000, "system_server"));
    }
    @Test public void injectionScopeAndBroadcastPackageRemainDistinct() {
        assertEquals(List.of(Contract.WALLET, "system", Contract.NFC), Contract.requiredScopes());
        assertEquals("android", Contract.SYSTEM_CONTEXT_PACKAGE);
        assertNotEquals(Contract.SYSTEM_SCOPE, Contract.SYSTEM_CONTEXT_PACKAGE);
    }
}
