package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.widget.ScrollView;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.DailyLearning;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.ObservationLedger;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.hook.LearningBrowserModel;
import io.github.tinelese.nfccardcontrol.hook.LearningProtocolBrowser;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;

/** Uses the real coordinator attachment, real protocol projection and controller read/action lanes. */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningReaderAttachment097Test {
    private static final String AID = "A000000001", PROTOCOL = "protocol:attached097", CONTACT = "attached-contact097";
    private static final String RAW = "0:FIELD_ON;18:SELECT:A000000001;29:TRANSCEIVE:00A4040005A000000001";
    private static final List<SmartEngine.Card> CARDS = List.of(new SmartEngine.Card(AID, "北门", true, ""));

    private static Object get(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }
    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); field.set(object, value);
    }
    private static void frames() {
        for (int i = 0; i < 20; i++) Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
    }

    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> work = new ArrayDeque<>();
        @Override public void execute(Runnable command) { work.addLast(command); }
        void one() throws Exception {
            assertFalse(work.isEmpty());
            var thread = Executors.newSingleThreadExecutor();
            try { thread.submit(work.removeFirst()).get(5, TimeUnit.SECONDS); }
            finally { thread.shutdownNow(); assertTrue(thread.awaitTermination(5, TimeUnit.SECONDS)); }
            frames();
        }
        void drain() throws Exception {
            int budget = 8;
            while (!work.isEmpty()) { assertTrue("No automatic detail retry loop", budget-- > 0); one(); }
        }
    }

    private static final class Archive extends ContentProvider {
        Bundle source, protocol;
        final String sourceId;
        final ArrayList<String> requested = new ArrayList<>();
        String actionId = "";
        boolean failProtocol;
        Archive() throws Exception {
            long now = System.currentTimeMillis();
            Bundle raw = new Bundle();
            raw.putString("id", PROTOCOL); raw.putString("aid", AID); raw.putString("contact", CONTACT);
            raw.putString("source", "MANUAL"); raw.putString("status", "active"); raw.putLong("revision", 5);
            raw.putLong("wall", now - 1000); raw.putLong("lastSeen", now - 100);
            raw.putBoolean("settled", true); raw.putBoolean("trialEligible", true);
            raw.putInt("eventCount", 23); raw.putBoolean("eventsTruncated", false); raw.putString("protocolEvents", RAW);
            protocol = LearningProtocolBrowser.record(raw, CARDS);
            assertFalse(protocol.isEmpty());
            Constructor<?> constructor = Class.forName("io.github.tinelese.nfccardcontrol.hook.WalletRuntime")
                    .getDeclaredConstructor(ClassLoader.class);
            constructor.setAccessible(true);
            Object wallet = constructor.newInstance(getClass().getClassLoader()), smart = get(wallet, "smart");
            set(smart, "cards", CARDS);
            ObservationLedger ledger = (ObservationLedger) get(smart, "observations");
            EvidenceIdentity identity = new EvidenceIdentity(CONTACT, "visit097", "measurement097", "selection097",
                    EvidenceIdentity.Origin.MANUAL, Map.of("w:access-point", "wifi-measurement097"));
            SmartEngine.Frame frame = new SmartEngine.Frame(Map.of("w:access-point", -54), Set.of(), 1000, 16,
                    Map.of("w:access-point", 1000L));
            ObservationLedger.Visit visit = ledger.record("source097", AID, frame, now - 1000, false, true,
                    identity, Map.of("w:access-point", Map.of("ssid", "NorthGate-WiFi", "bssid", "32:84:6A:91:0F:C2")));
            assertNotNull(visit); sourceId = LearningBrowserModel.observationId(visit);
            source = LearningBrowserModel.record(new LearningBrowserModel.State(ledger, new SmartEngine(),
                    new DailyLearning(), CARDS, now), sourceId);
            Bundle status = (Bundle) get(smart, "status");
            status.putLong("readerLearningGeneration", 1); status.putLong("readerLearningRevision", 5);
            status.putParcelableArrayList("readerLearningRows", new ArrayList<>(List.of(raw)));
            Method attach = smart.getClass().getDeclaredMethod("attachProtocol", Bundle.class, boolean.class);
            attach.setAccessible(true); source = (Bundle) attach.invoke(smart, source, true);
            Bundle reader = UiState.rows(source, "clues").stream()
                    .filter(clue -> "reader".equals(clue.getString("kind"))).findFirst().orElseThrow();
            assertEquals(PROTOCOL, reader.getString("recordId"));
            assertEquals(23, reader.getInt("eventCount"));
            assertFalse("Production attachment intentionally has no embedded entries", reader.containsKey("entries"));
        }
        @Override public Bundle call(String method, String operation, Bundle input) {
            assertEquals(Contract.RPC, method);
            assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            Bundle response = new Bundle(); response.putInt("protocol", Contract.PROTOCOL);
            response.putString("code", "OK"); response.putLong("learningGeneration", 1);
            String id = input.getString("id");
            if ("learningAction".equals(operation)) {
                actionId = id;
                assertEquals(sourceId, id);
                source = new Bundle(source); source.putLong("revision", source.getLong("revision") + 1);
                source.putString("status", "revoked"); source.putBoolean("canRevoke", false); source.putBoolean("canRestore", true);
                response.putBundle("row", new Bundle(source));
            } else {
                assertEquals("learningRead", operation); requested.add(id);
                assertTrue(id.equals(sourceId) || id.equals(PROTOCOL));
                if (id.equals(PROTOCOL) && failProtocol) {
                    response.putString("code", "UNAVAILABLE"); response.putString("message", "关联读卡器暂不可用");
                } else response.putBundle("row", new Bundle(id.equals(sourceId) ? source : protocol));
            }
            return response;
        }
        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        @Override public String getType(Uri u) { return null; }
        @Override public Uri insert(Uri u, ContentValues values) { return null; }
        @Override public int delete(Uri u, String s, String[] a) { return 0; }
        @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
    }

    private static final class Fixture implements AutoCloseable {
        final ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        final ProbeController previous = app.controller();
        final Archive archive = new Archive();
        final Queue reads = new Queue(), mutations = new Queue();
        final ActivityController<MainActivity> life;
        final MainActivity activity;
        final LearningBrowserUi browser;
        Fixture() throws Exception {
            ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, archive);
            Executor parked = command -> {};
            ProbeController controller = new ProbeController(app, parked, parked, parked, parked, parked,
                    parked, parked, parked, parked, reads, mutations);
            set(app, "controller", controller);
            life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible();
            activity = life.get(); browser = (LearningBrowserUi) get(activity, "learningBrowser");
            activity.navigate(LearningBrowserUi.recordRoute(archive.sourceId), false); reads.one();
        }
        View root() { return activity.getWindow().getDecorView(); }
        View tag(String tag) { View view = root().findViewWithTag(tag); assertNotNull(tag, view); return view; }
        void readRaw() {
            View toggle = tag("learning-clue-entry-toggle:reader:entry:position:1");
            if (!toggle.isSelected()) {
                assertTrue(toggle.performClick());
                frames();
            }
            assertTrue(((ExpansionLayout) tag("learning-clue-entry-fields:reader:entry:position:1")).expanded);
            assertNotNull(UiRedesignTest.findText(root(), RAW));
        }
        @Override public void close() throws Exception { life.close(); set(app, "controller", previous); }
    }

    @Test public void realAttachmentLoadsInlineWithoutReplacingSourceOrRedirectingItsRevoke() throws Exception {
        try (Fixture f = new Fixture()) {
            String id = f.archive.sourceId;
            assertEquals(List.of(id), f.archive.requested);
            View banner = f.tag("learning-record-banner:" + id), revoke = f.tag("learning-revoke:" + id);
            ScrollView scroll = (ScrollView) get(f.activity, "scroll");
            Object original = ((Map<?, ?>) get(f.browser, "records")).get(id);
            View reader = f.tag("learning-clue-tab:reader"); assertTrue(reader.isClickable()); reader.performClick();
            assertNotNull(UiRedesignTest.findText(f.root(), "正在读取读卡器资料"));
            assertTrue(f.tag("learning-protocol-management:" + PROTOCOL).isClickable());
            assertEquals(1, f.reads.work.size()); f.reads.drain();
            assertEquals(List.of(id, PROTOCOL), f.archive.requested);
            f.readRaw();
            assertEquals(LearningBrowserUi.recordRoute(id), get(f.activity, "page"));
            assertSame(original, ((Map<?, ?>) get(f.browser, "records")).get(id));
            assertSame(banner, f.tag("learning-record-banner:" + id));
            assertSame(revoke, f.tag("learning-revoke:" + id)); assertSame(scroll, get(f.activity, "scroll"));
            f.browser.selectClue(id, "wifi"); f.browser.selectClue(id, "reader");
            assertTrue("Returning to a loaded reader does not issue another RPC", f.reads.work.isEmpty());
            revoke.performClick(); f.mutations.drain();
            assertEquals(id, f.archive.actionId);
            assertEquals("active", ((Bundle) ((Map<?, ?>) get(f.browser, "records")).get(PROTOCOL)).getString("status"));
        }
    }

    @Test public void failedLinkedReadRetriesOnlyOnItsInlineButtonAndLeavesOtherTypesUsable() throws Exception {
        try (Fixture f = new Fixture()) {
            String id = f.archive.sourceId; f.archive.failProtocol = true;
            f.browser.selectClue(id, "reader"); f.reads.drain();
            assertNotNull(UiRedesignTest.findText(f.root(), "关联读卡器暂不可用"));
            assertNotNull(f.tag("learning-revoke:" + id));
            f.browser.selectClue(id, "wifi"); frames();
            assertNotNull(UiRedesignTest.findText(f.root(), "32:84:6A:91:0F:C2"));
            f.browser.selectClue(id, "reader"); frames();
            assertTrue(f.reads.work.isEmpty());
            f.archive.failProtocol = false;
            f.tag("learning-reader-retry:" + id).performClick(); f.reads.drain();
            assertEquals(List.of(id, PROTOCOL, PROTOCOL), f.archive.requested);
            assertNull(f.root().findViewWithTag("learning-reader-retry:" + id));
            f.readRaw();
        }
    }

    @Test public void leavingRecordCancelsUndeliveredProtocolReadAndReturningLoadsItsSavedSelection() throws Exception {
        try (Fixture f = new Fixture()) {
            String id = f.archive.sourceId;
            f.browser.selectClue(id, "reader"); assertEquals(1, f.reads.work.size());
            f.activity.navigate("learning", false); f.reads.drain();
            assertEquals("Unsent cancelled work must not enter Binder", List.of(id), f.archive.requested);
            f.activity.navigate(LearningBrowserUi.recordRoute(id), false); f.reads.drain();
            assertTrue(f.tag("learning-clue-tab:reader").isSelected());
            assertEquals(List.of(id, id, PROTOCOL), f.archive.requested);
            f.readRaw();
        }
    }

    @Test public void newerAttachedRevisionHidesOldProtocolFieldsUntilTheMatchingReadCompletes() throws Exception {
        try (Fixture f = new Fixture()) {
            String id = f.archive.sourceId;
            f.browser.selectClue(id, "reader"); f.reads.drain();
            f.readRaw();
            f.archive.source = new Bundle(f.archive.source); f.archive.source.putLong("protocolRefRevision", 6);
            f.archive.protocol = new Bundle(f.archive.protocol); f.archive.protocol.putLong("revision", 6);
            Bundle metadata = new Bundle(f.archive.source); metadata.remove("clues");
            Bundle snapshot = new Bundle(); snapshot.putLong("learningGeneration", 1);
            snapshot.putParcelableArrayList("learningRows", new ArrayList<>(List.of(metadata)));
            f.browser.observeSnapshot(snapshot, LearningBrowserUi.recordRoute(id)); frames();
            assertNull("A changed reference cannot label old fields as its current detail", UiRedesignTest.findText(f.root(), RAW));
            f.reads.one();
            assertEquals(1, f.reads.work.size());
            assertNotNull(UiRedesignTest.findText(f.root(), "正在读取读卡器资料"));
            f.reads.drain();
            assertEquals(List.of(id, PROTOCOL, id, PROTOCOL), f.archive.requested);
            f.readRaw();
            assertEquals(LearningBrowserUi.recordRoute(id), get(f.activity, "page"));
        }
    }
}
