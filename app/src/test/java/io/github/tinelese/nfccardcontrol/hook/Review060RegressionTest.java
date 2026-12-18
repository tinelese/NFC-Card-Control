package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Regressions reproduced against 0.6.0 and promoted into the release suite. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Review060RegressionTest {
    static final String A = "0102030405", B = "060708090A";
    public static class Card extends SimpleSwipeFlowTest.Card { Card(String aid) { super(aid); } }
    public static class Manager {
        public static Manager getInstance(Context c) { return new Manager(); }
        public List<Card> getLocalCards() { return List.of(new Card(A), new Card(B)); }
    }
    public static class Prefs {
        public static String j(Context c,String key,String fallback) { return "{}"; }
        public static boolean a(Context c) { return false; }
        public static boolean b(Context c) { return true; }
    }
    public static class SimpleMode { public static boolean a(Context c) { return true; } }
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static List<Bundle> events; static Bundle status; static Bundle candidate;
        @Override public Bundle call(String method,String arg,Bundle extras) {
            if (method.equals("readerCandidateState")) {
                Bundle state = new Bundle();
                if (extras != null && extras.get("candidateSchema") instanceof Integer schema
                        && schema == EnvironmentProvider.CANDIDATE_SCHEMA) {
                    if (candidate != null) state = candidate.deepCopy();
                    state.putInt("candidateSchema", schema);
                }
                return state;
            }
            if (method.equals("readerEvent")) events.add(new Bundle(extras));
            if (method.equals("readerStatus")) status = new Bundle(extras);
            Bundle b = super.call(method,arg,extras);
            b.putStringArrayList("accessAids",new ArrayList<>(List.of(A,B)));
            Bundle signals = new Bundle(); signals.putInt("w:site",-50);
            b.putBundle("signals",signals); b.putLong("at",SystemClock.elapsedRealtime());
            Bundle measuredAt=new Bundle();for(String key:signals.keySet())measuredAt.putLong(key,SystemClock.elapsedRealtime());b.putBundle("signalTimes",measuredAt); b.putBoolean("collectorConnected",true);
            return b;
        }
    }
    Context context; WalletRuntime wallet; SmartCoordinator smart; ReaderRuntime reader;
    static Object get(Object target,String key) throws Exception { Field f=target.getClass().getDeclaredField(key);f.setAccessible(true);return f.get(target); }
    static void set(Object target,String key,Object value) throws Exception { Field f=target.getClass().getDeclaredField(key);f.setAccessible(true);f.set(target,value); }
    @SuppressWarnings("unchecked")
    static ArrayList<String> requestEligible(SmartCoordinator smart, boolean complete) {
        if (!complete) return new ArrayList<>();
        try { return new ArrayList<>((Set<String>)get(smart, "accessAids")); }
        catch (Exception failure) { throw new AssertionError("Cannot snapshot the fixture's current card inventory", failure); }
    }
    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        context=RuntimeEnvironment.getApplication();
        PackageInfo info=new PackageInfo();info.packageName=Contract.WALLET;info.versionName=Contract.WALLET_VERSION;info.setLongVersionCode(Contract.WALLET_CODE);
        info.applicationInfo=new ApplicationInfo();info.applicationInfo.packageName=Contract.WALLET;
        shadowOf(context.getPackageManager()).installPackage(info);
        Broker.enabled=true;Broker.generation=0;Broker.rejected=new ArrayList<>();Broker.events=new ArrayList<>();Broker.status=new Bundle();Broker.candidate=null;Broker.resetSources();
        var broker=Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,broker);
        ClassLoader loader=new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name)throws ClassNotFoundException {
                return switch(name) {
                    case "com.miui.tsmclient.entity.CardInfoManager" -> Manager.class;
                    case "com.miui.tsmclient.entity.CardInfo" -> SimpleSwipeFlowTest.Card.class;
                    case "com.miui.tsmclient.util.w2", "i5.c" -> Prefs.class;
                    case "f5.m" -> SimpleMode.class;
                    default -> super.loadClass(name);
                };
            }
        };
        wallet=new WalletRuntime(loader);smart=wallet.smart;
        set(smart,"context",context);set(smart,"enabled",true);set(smart,"simpleTap",true);
        set(smart,"quickMode",SmartCoordinator.QuickMode.SMART);set(smart,"modeDecisionReady",true);
        var modelPreferences=context.getSharedPreferences("audit060_model",0);
        assertTrue(modelPreferences.edit().clear().putString("salt",android.util.Base64.encodeToString(new byte[32],android.util.Base64.NO_WRAP)).commit());
        set(smart,"worker",new Handler(Looper.getMainLooper()));set(smart,"prefs",modelPreferences);
        set(smart,"salt",new byte[32]);set(smart,"actual",A);
        set(smart,"cards",List.of(new SmartEngine.Card(A,"A",true,"same"),new SmartEngine.Card(B,"B",true,"same")));
        set(smart,"cardObjects",Map.of(A,new Card(A),B,new Card(B)));set(smart,"accessAids",Set.of(A,B));
        long now=SystemClock.elapsedRealtime();var scene=new SmartEngine.Frame(Map.of("w:site",-50),Set.of(),now,9);
        set(smart,"frame",scene);set(smart,"tapFrame",scene);set(smart,"tapFrameAt",now);
        set(smart,"tapStarted",now);set(smart,"tapSerial",1L);set(smart,"handledTap",1L);set(smart,"contactReadySerial",1L);set(smart,"rfActive",true);
        ((Set<String>)get(smart,"tapCandidates")).add(A);((RfSession)get(smart,"rfSession")).begin(now);
        reader=new ReaderRuntime(loader);set(reader,"context",context);set(reader,"initState","初始化完成");
        set(reader,"nativeWorker",new Handler(Looper.getMainLooper()));
    }
    @After public void cleanup() { wallet.clear(); assertTrue(reader.retire()); }
    void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    void waitMs(long ms) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); }
    void settleSmart() { smart.nativeEvent(event("RF_OFF", "")); idle(); waitMs(14000); }
    Bundle event(String type,String value) {
        Bundle b=new Bundle();b.putString("type",type);b.putString("value",value);b.putLong("at",SystemClock.elapsedRealtime());
        if(type.equals("CANDIDATE")) {
            Bundle scores=new Bundle();if(!value.isEmpty())scores.putInt(value,95);b.putBundle("matches",scores);
            b.putString("scene", "");b.putString("measurement", "fixture");b.putString("detail", "fixture");
            b.putBoolean("evidenceReady",false);b.putBoolean("requestComplete",false);b.putLong("revision",0);
            b.putStringArrayList("requestConflicts", new java.util.ArrayList<>()); b.putLong("requestConflictAt", -1);
            b.putStringArrayList("requestEligible", requestEligible(smart, false));
            b.putLong("requestQualifiedAt",-1);b.putLong("requestObservedAt",-1);b.putLong("requestEpoch",-1);
            b.putLong("readerLearningGeneration",Broker.generation);
        }
        return b;
    }
    void vendor(byte[] packet) { reader.nativeVendor(packet.length,packet,SystemClock.elapsedRealtime());idle(); }
    static byte[] maturePacket(long base) {
        int[] kinds={9,8,12,9,24,25}; long[] times={0,1000,4000,6000,11000,15000};
        byte[] data=new byte[6+kinds.length*7];data[3]=49;data[4]=32;
        for(int i=0;i<kinds.length;i++) {
            int offset=6+i*7;data[offset]=(byte)kinds[i];data[offset+1]=5;data[offset+2]=3;
            long at=base+times[i];for(int j=0;j<4;j++)data[offset+3+j]=(byte)(at>>(24-j*8));
        }
        return data;
    }
    List<ReaderProfileMatcher.Profile> profiles() throws Exception { return (List<ReaderProfileMatcher.Profile>)get(reader,"profiles"); }
    void seed(String aid,byte[] packet) throws Exception {
        var events=NativeLx.parse(packet.length,packet).events(); int batch=profiles().size();
        long wall=System.currentTimeMillis()-batch*40000L; String contact="seed:"+aid+":"+batch;
        profiles().add(new ReaderProfileMatcher.Profile(aid,events,true,wall-40000,contact+":one", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE));
        profiles().add(new ReaderProfileMatcher.Profile(aid,events,true,wall-20000,contact+":two", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE));
    }
    @Test public void repeatedIdenticalSceneMustNotFloodDecisionsOrOverwriteTrace() throws Exception {
        for(int i=0;i<24;i++){smart.nativeEvent(event("SCENE","same-reader"));idle();}
        long calls=(Long)get(smart,"choiceAttempts");
        System.out.println("24 identical scene messages: decisions="+calls+", trace="+smart.status().getString("eventTrace"));
        assertTrue("Identical scene/current-card state should be coalesced",calls<=1);
    }
    @Test public void oneExchangeFromTwoSourcesMustCountOnceWithoutDoublingLearning() throws Exception {
        smart.nativeEvent(event("HCI",A));
        smart.nfcIntent(context,new Intent("com.miui.nfc.action.TRANSACTION").putExtra("com.miui.nfc.extras.AID",new byte[]{1,2,3,4,5}));
        idle();settleSmart();
        int pending=((DailyLearning)get(smart,"daily")).tentative.size();long count=(Long)get(smart,"unknownExchanges");
        System.out.println("one HCI plus wallet delivery: exchange count="+count+", pending="+pending);
        assertEquals("Learning already deduplicates this case",1,pending);
        assertEquals("Diagnostic counter must describe physical exchanges",1,count);
    }
    @Test public void oldAutomaticTargetMustNotBlockLearningInUnrelatedLaterAttempt() throws Exception {
        set(smart,"expectedAuto",A);((RfSession)get(smart,"rfSession")).finish();set(smart,"rfActive",false);
        waitMs(120000);
        smart.nfcIntent(context,new Intent("com.miui.nfc.action.RF_ON"));idle();smart.swipe(A);idle();settleSmart();
        int pending=((DailyLearning)get(smart,"daily")).tentative.size();
        System.out.println("120s later, no new activation: predicted="+get(smart,"tapWasPredicted")+", pending="+pending+", reason="+get(smart,"dailyMessage"));
        assertEquals("Previous operation must not classify every later visit as self-prediction",1,pending);
    }
    @Test public void correctingLoadedProtocolPredictionMustRetractTheWrongAssociation() throws Exception {
        byte[] packet=maturePacket(1000);seed(A,packet); var originals = List.copyOf(profiles());
        reader.nativeField(true,SystemClock.elapsedRealtime());idle();vendor(packet);
        assertEquals(A,get(reader,"predictedAid"));assertEquals("",get(reader,"pendingAid"));
        waitMs(1);Bundle rejection=new Bundle();rejection.putString("id",UUID.randomUUID().toString());rejection.putString("aid",A);rejection.putLong("at",SystemClock.elapsedRealtime());Broker.rejected.add(rejection);
        set(reader,"checked",-1L);reader.enabled();
        System.out.println("correction after loaded prediction: remaining wrong profiles="+profiles().size());
        assertTrue("An explicitly corrected prediction must lose executable support", profiles().isEmpty());
        var history = ((ReaderLearningHistory)get(reader, "learningHistory")).rows();
        assertEquals("Keep original records available for review", 2, history.size());
        assertTrue(history.stream().allMatch(row -> row.status().equals("withdrawn")));
        assertEquals(originals, history.stream().map(ReaderLearningHistory.Row::profile).toList());
        assertEquals("",get(reader,"predictedAid"));
    }
    @Test public void laterAmbiguousProtocolMustWithdrawEarlierUniqueCandidate() throws Exception {
        byte[] a=maturePacket(1000),b=maturePacket(80000);
        for(int i=0;i<4;i++)b[6+i*7+2]=1;
        seed(A,a);seed(B,b);reader.nativeField(true,SystemClock.elapsedRealtime());idle();vendor(a);
        ReaderCandidates delivered=new ReaderCandidates();
        for(Bundle e:Broker.events)if(e.getString("type").equals("CANDIDATE"))delivered.offer(Map.of(e.getString("value"),95),false,e.getLong("at"));
        assertEquals(A,delivered.choose(Set.of(A,B),SystemClock.elapsedRealtime()));Broker.events.clear();vendor(b);
        List<ReaderProfileMatcher.Event> observed=(List<ReaderProfileMatcher.Event>)get(reader,"nativeEvents");
        assertEquals("",ReaderProfileMatcher.choose(observed,profiles()));
        for(Bundle e:Broker.events)if(e.getString("type").equals("CANDIDATE")){
            if(e.getString("value").isEmpty())delivered.clear();else delivered.offer(Map.of(e.getString("value"),95),false,e.getLong("at"));
        }
        System.out.println("ambiguous latest protocol: wallet still chooses="+delivered.choose(Set.of(A,B),SystemClock.elapsedRealtime()));
        assertEquals("Ambiguity must revoke an outstanding candidate before activation", "",delivered.choose(Set.of(A,B),SystemClock.elapsedRealtime()));
    }
    @Test public void completedNativeCandidateUpdateMustReplacePreviousCompletedBatch() {
        ReaderCandidates candidates=new ReaderCandidates();
        candidates.replace(Map.of(A,95),"contact",1,1000,false,false,-1,-1,-1,Set.of(),Set.of(),-1);
        candidates.replace(Map.of(B,95),"contact",2,1100,false,false,-1,-1,-1,Set.of(),Set.of(),-1);
        System.out.println("two completed candidate revisions: choice="+candidates.choose(Set.of(A,B),1100));
        assertEquals("New complete native decision is not a fragment of the previous batch",B,candidates.choose(Set.of(A,B),1100));
    }
    @Test public void vendorDataAfterRemovalCannotBorrowAnElevenSecondOldHci() throws Exception {
        reader.nativeField(true,SystemClock.elapsedRealtime());idle();reader.nativeTransaction(new byte[]{1,2,3,4,5},SystemClock.elapsedRealtime());idle();
        reader.nativeField(false,SystemClock.elapsedRealtime());idle();waitMs(11000);
        vendor(FusionAndNativeTest.packet(1000));waitMs(11000);
        System.out.println("HCI without initial features, vendor 11s after removal: profiles="+profiles().size());
        assertTrue("Association must compare against HCI time and physical contact",profiles().isEmpty());
    }
}
