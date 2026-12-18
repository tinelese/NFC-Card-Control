package io.github.tinelese.nfccardcontrol.core;

import android.content.*;
import android.net.Uri;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class WalletShortcutTest {
    private Intent wallet(String source) { return new Intent().setClassName(Contract.WALLET, Contract.WALLET + ".ui.quick.DoubleClickActivity").putExtra("event_source", source); }
    @Test public void explicitPowerEntryAndUnrelatedSourcesRemainDistinct() {
        assertTrue(WalletShortcut.matches(wallet("double_click_power")));
        assertFalse(WalletShortcut.matches(wallet("key_rf_on")));
        assertFalse(WalletShortcut.matches(wallet("shortcut_of_trans_card")));
        assertFalse(WalletShortcut.matches(wallet(null)));
        assertFalse(WalletShortcut.matches(wallet("double_click_power").setComponent(null)));
        assertFalse(WalletShortcut.matches(wallet("double_click_power").setClassName("foreign", "foreign.Activity")));
    }
    @Test public void implicitManifestActionWorksBeforeComponentResolution() {
        Intent intent = new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET);
        assertNull(intent.getComponent()); assertTrue(WalletShortcut.matches(intent));
        assertTrue(WalletShortcut.matches(new Intent(WalletShortcut.DOUBLE_CLICK)));
        assertTrue(WalletShortcut.matches(intent.putExtra("event_source", "double_click_power")));
        assertFalse(WalletShortcut.matches(intent.putExtra("event_source", "double_click_home")));
        assertFalse(WalletShortcut.matches(intent.putExtra("event_source", "key_rf_on")));
    }
    @Test public void powerWebLinkDoesNotNeedComponentAndItsSourceOverridesExtras() {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://tsmclient.mi.com/swiping?event_source=double_click_power"));
        assertTrue(WalletShortcut.matches(intent));
        intent.putExtra("event_source", "key_rf_on"); assertTrue(WalletShortcut.matches(intent));
        intent.setData(Uri.parse("https://tsmclient.mi.com/swiping?event_source=key_rf_on"));
        intent.putExtra("event_source", "double_click_power"); assertFalse(WalletShortcut.matches(intent));
        intent.setData(Uri.parse("https://tsmclient.mi.com/swiping")); intent.removeExtra("event_source");
        assertFalse(WalletShortcut.matches(intent));
    }
    @Test public void registeredSchemeLinksRequirePowerSource() {
        assertTrue(WalletShortcut.matches(new Intent(Intent.ACTION_VIEW, Uri.parse("tsmclient://swiping?event_source=double_click_power"))));
        assertTrue(WalletShortcut.matches(new Intent(Intent.ACTION_VIEW, Uri.parse("tsmclient://swiping.mi.com/?event_source=double_click_power"))));
        assertFalse(WalletShortcut.matches(new Intent(Intent.ACTION_VIEW, Uri.parse("tsmclient://swiping?event_source=key_rf_on"))));
    }
    @Test public void foreignTargetsSelectorsAndLookalikeLinksStayUntouched() {
        assertFalse(WalletShortcut.matches(new Intent(WalletShortcut.DOUBLE_CLICK).setPackage("foreign.app")));
        assertFalse(WalletShortcut.matches(new Intent(WalletShortcut.DOUBLE_CLICK).setClassName(Contract.WALLET, Contract.WALLET + ".ui.MainActivity")));
        Intent selected = new Intent(WalletShortcut.DOUBLE_CLICK); selected.setSelector(new Intent().setPackage("foreign.app"));
        assertFalse(WalletShortcut.matches(selected));
        for (String address : new String[]{"https://tsmclient.mi.com.evil/swiping", "https://evil@tsmclient.mi.com/swiping", "https://tsmclient.mi.com/swiping/other", "http://tsmclient.mi.com/swiping"})
            assertFalse(WalletShortcut.matches(new Intent(Intent.ACTION_VIEW, Uri.parse(address + "?event_source=double_click_power"))));
        assertFalse(WalletShortcut.matches(new Intent(Intent.ACTION_VIEW, Uri.parse("https://tsmclient.mi.com/swiping?event_source=double_click_power&event_source=key_rf_on"))));
    }
    @Test public void diagnosticMetadataDistinguishesUnmatchedWalletRequestWithoutCardData() {
        Intent intent = wallet("key_rf_on").setData(Uri.parse("https://tsmclient.mi.com/swiping?event_source=key_rf_on&aid=SECRET123"));
        intent.putExtra("card_info", "PRIVATE_CARD");
        assertTrue(WalletShortcut.related(intent)); assertFalse(WalletShortcut.matches(intent));
        assertTrue(WalletShortcut.describe(intent).contains("key_rf_on"));
        assertFalse(WalletShortcut.describe(intent).contains("SECRET123"));
        assertFalse(WalletShortcut.describe(intent).contains("PRIVATE_CARD"));
    }
    @Test public void redirectDoesNotCarryCardCommandsOrUriGrants() {
        Intent original = wallet("double_click_power").setData(Uri.parse("content://private/data"))
            .putExtra("aid", "A00001").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        original.setClipData(ClipData.newPlainText("private", "value"));
        Intent redirected = WalletShortcut.redirect(original);
        assertEquals(WalletShortcut.ACTIVITY, redirected.getComponent().getClassName());
        assertNull(redirected.getExtras()); assertNull(redirected.getData()); assertNull(redirected.getClipData());
        assertEquals(0, redirected.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION);
        assertTrue(WalletShortcut.matches(original)); assertEquals("A00001", original.getStringExtra("aid"));
    }
}
