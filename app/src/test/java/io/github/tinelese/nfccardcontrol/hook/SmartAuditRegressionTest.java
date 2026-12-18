package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Regression reproductions from the 0.5.1 review, exercised against the release sources. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class SmartAuditRegressionTest {
    public static class Card extends SimpleSwipeFlowTest.Card { Card(String aid) { super(aid); } }
    public static class Manager {
        public static Manager getInstance(Context c) { return new Manager(); }
        public List<Card> getLocalCards() { return List.of(new Card("AA"), new Card("BB")); }
    }
    private WalletRuntime runtime;
    private SmartCoordinator smart;
    private Context context;
    private ActivationController control;
    private SmartEngine.Frame scene;
    private final CountDownLatch connected = new CountDownLatch(1), release = new CountDownLatch(1), done = new CountDownLatch(1);
    private final AtomicInteger activations = new AtomicInteger();
    private final AtomicReference<String> activatedAid = new AtomicReference<>("");
    private static void set(Object target,String name,Object value) throws Exception { Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);f.set(target,value); }
    private static Object get(Object target,String name) throws Exception { Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(target); }
    private void call(String method, Class<?>[] args, Object... values) throws Exception { Method m=SmartCoordinator.class.getDeclaredMethod(method,args);m.setAccessible(true);m.invoke(smart,values); }
    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        context=RuntimeEnvironment.getApplication();
        PackageInfo info=new PackageInfo();info.packageName=Contract.WALLET;info.versionName=Contract.WALLET_VERSION;info.setLongVersionCode(Contract.WALLET_CODE);
        info.applicationInfo=new ApplicationInfo();info.applicationInfo.packageName=Contract.WALLET;
        shadowOf(context.getPackageManager()).installPackage(info);
        ClassLoader host=new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name)throws ClassNotFoundException {
                if(name.equals("com.miui.tsmclient.entity.CardInfoManager"))return Manager.class;
                return super.loadClass(name);
            }
        };
        runtime=new WalletRuntime(host);smart=runtime.smart;
        set(smart,"context",context);set(smart,"enabled",true);set(smart,"simpleTap",true);
        set(smart,"quickMode",SmartCoordinator.QuickMode.SMART);set(smart,"modeDecisionReady",true);
        set(smart,"worker",new Handler(Looper.getMainLooper()));set(smart,"prefs",context.getSharedPreferences("audit_model",0));
        set(smart,"cardObjects",Map.of("AA",new Card("AA"),"BB",new Card("BB")));set(smart,"accessAids",Set.of("AA","BB"));set(smart,"actual","AA");
        set(smart,"cards",List.of(new SmartEngine.Card("AA","A",true,"same"),new SmartEngine.Card("BB","B",true,"same")));
        scene=new SmartEngine.Frame(Map.of("w:site",-50),Set.of(),SystemClock.elapsedRealtime(),9);
        set(smart,"frame",scene);set(smart,"tapFrame",scene);set(smart,"tapSerial",1L);set(smart,"contactReadySerial",1L);
        set(smart,"decision",new SmartEngine.Decision("BB",true,"matched",List.of(new SmartEngine.Rank("BB",90,"matched"))));
        ((RfSession)get(smart,"rfSession")).begin(SystemClock.elapsedRealtime());
        set(smart,"rfActive",true);
        var prefs=context.getSharedPreferences("audit_controller",0);prefs.edit().clear().commit();
        control=new ActivationController(prefs,runtime.gate,aid->{
            connected.countDown();if(!release.await(5,TimeUnit.SECONDS))throw new TimeoutException("test release");
            return new ActivationController.Session(){
                public boolean activate(){activations.incrementAndGet();activatedAid.set(aid);return false;}
                public Bundle verify(){return new Bundle();}
                public void close(){}
            };
        },"audit");
        set(runtime,"activationController",control);
    }
    private void occupy() throws Exception {
        runtime.activate(context,"pending_1","AA","prepare",()->true,b->done.countDown());
        assertTrue(connected.await(3,TimeUnit.SECONDS));
    }
    private void drainController() throws Exception {
        ((ExecutorService)get(control,"worker")).submit(()->{}).get(5,TimeUnit.SECONDS);
    }
    @After public void cleanup() throws Exception { release.countDown();drainController();runtime.clear(); }
    @Test public void busyRejectionMustNotConsumeThePhysicalAttempt() throws Exception {
        occupy();call("forwardChoice",new Class<?>[]{Object.class},new Object[]{null});
        String blocked=((RfSession)get(smart,"rfSession")).blocked(SystemClock.elapsedRealtime());
        System.out.println("busy rejection: rf="+blocked+", locked="+get(smart,"selectionLocked")+", result="+get(smart,"lastSwitch"));
        assertEquals("Busy controller has not submitted this RF attempt", "", blocked);
    }
    @Test public void manualSelectionDuringActiveFieldMustReleaseAfterThatSwipeEnds() throws Exception {
        long now=SystemClock.elapsedRealtime();set(smart,"rfActive",true);set(smart,"tapStarted",now-2000);
        smart.manual("BB");smart.controlActivated("BB");
        smart.nfcIntent(context,new Intent("com.miui.nfc.action.TRANSACTION"));
        ((BroadcastReceiver)get(smart,"receiver")).onReceive(context,new Intent("com.android.nfc_extras.action.RF_FIELD_OFF_DETECTED"));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400));
        System.out.println("manual inside active field: hold after swipe="+((Long)get(smart,"manualUntil")-now));
        assertEquals("Completed manual attempt must not lock later attempts for 90 seconds",0L,get(smart,"manualUntil"));
    }
    @Test public void rejectedManualCommandMustNotEraseLearningOrInstallNinetySecondHold() throws Exception {
        occupy(); SmartEngine engine=(SmartEngine)get(smart,"engine");
        SmartEngine.Frame measured = new SmartEngine.Frame(scene.signals(), scene.near(), scene.elapsed(), scene.hour(), Map.of("w:site",scene.elapsed()));
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"AA",measured,System.currentTimeMillis(),true);
        assertEquals(1,engine.samples.size());
        Bundle request=new Bundle();request.putInt("protocol",Contract.PROTOCOL);request.putString("id","manual_2");request.putString("aid","BB");
        Bundle result=runtime.dispatch(context,"select",request);assertEquals("BUSY",result.getString("code"));
        shadowOf(Looper.getMainLooper()).idle();
        System.out.println("rejected manual: remaining="+((Long)get(smart,"manualUntil")-SystemClock.elapsedRealtime())+", samples="+engine.samples.size());
        assertEquals("Rejected command must not correct previous samples",1,engine.samples.size());
        assertEquals(0L,get(smart,"manualUntil"));
    }
    @Test public void backgroundPreparationMustRevalidateChangedEnvironmentAfterBinding() throws Exception {
        ((RfSession)get(smart,"rfSession")).finish();set(smart,"rfActive",false);
        SmartEngine engine=(SmartEngine)get(smart,"engine");long wall=System.currentTimeMillis();
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"BB",scene,wall-20000);io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"BB",scene,wall-10000);
        call("evaluate",new Class<?>[]{boolean.class},true);assertTrue(connected.await(3,TimeUnit.SECONDS));
        set(smart,"frame",new SmartEngine.Frame(Map.of("w:elsewhere",-50),Set.of(),SystemClock.elapsedRealtime(),9));
        call("evaluate",new Class<?>[]{boolean.class},false);
        SmartEngine.Decision current=(SmartEngine.Decision)get(smart,"decision");assertFalse(current.change());assertEquals("AA",current.aid());
        release.countDown();drainController();
        System.out.println("stale preparation: current="+current.aid()+", actual submitted="+activatedAid.get()+", calls="+activations.get());
        assertEquals("New scene invalidated the old target",0,activations.get());
    }
    @Test public void explicitCancellationAfterBindingReallyPreventsActivation_controlCase() throws Exception {
        AtomicBoolean permitted=new AtomicBoolean(true);
        runtime.activate(context,"request_1","AA","automatic",permitted::get,b->done.countDown());assertTrue(connected.await(3,TimeUnit.SECONDS));
        permitted.set(false);release.countDown();assertTrue(done.await(3,TimeUnit.SECONDS));drainController();
        assertEquals(0,activations.get());assertEquals("CANCELLED",control.status("request_1").getString("stage"));
    }
    @Test public void legacyReportsWithoutSettledProvenanceCannotDriveConfidentSelection() {
        DailyLearning learning=new DailyLearning();SmartEngine engine=new SmartEngine();long wall=System.currentTimeMillis(),elapsed=SystemClock.elapsedRealtime();
        learning.accept("BB",scene,DailyLearning.Evidence.REPORTED,wall,elapsed);
        var learned=learning.accept("BB",scene,DailyLearning.Evidence.REPORTED,wall+11000,elapsed+11000);
        assertFalse(learned.trusted());for(var observation:learned.samples())io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,observation.aid(),observation.frame(),observation.wall(),true);
        var choice=engine.decide(List.of(new SmartEngine.Card("AA","A",true,"same"),new SmartEngine.Card("BB","B",true,"same")),scene,"AA","",0,Map.of(),wall+11000,elapsed+11000);
        System.out.println("legacy unsettled model: samples="+engine.samples.size()+", decision="+choice);
        assertFalse(choice.change());assertEquals("AA",choice.aid());
    }
    @Test public void demonstrateCoLocatedCardsStallAndCellOnlyFrameIsUnsupported() {
        DailyLearning learning=new DailyLearning();long wall=System.currentTimeMillis(),elapsed=SystemClock.elapsedRealtime();int promoted=0;
        for(int i=0;i<20;i++)promoted+=learning.accept(i%2==0?"AA":"BB",scene,DailyLearning.Evidence.REPORTED,wall+i*11000,elapsed).samples().stream().filter(DailyLearning.Observation::settled).count();
        System.out.println("same-site alternating reports: promoted="+promoted+", pending="+learning.tentative.size());
        assertEquals(0,promoted);assertEquals(20,learning.tentative.size());
        assertFalse(TapExplorer.fresh(new SmartEngine.Frame(Map.of("cell:serving",-85),Set.of(),elapsed,9),elapsed));
    }
}
