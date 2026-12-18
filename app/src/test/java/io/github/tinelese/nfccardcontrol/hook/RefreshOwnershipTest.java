package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;

/** Exercise explicit teaching through its real delayed refresh path, without a UI. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class RefreshOwnershipTest {
    private static final String A="0102030405",B="060708090A";
    public static class Prefs {
        static boolean enabled=true, defaults;
        public static boolean a(Context c){return defaults;}
        public static boolean b(Context c){return enabled;}
        public static String j(Context c,String key,String fallback){return "{}";}
    }
    public static class Island {
        static int calls;
        public static void e(Context c,SimpleSwipeFlowTest.Card card,SimpleSwipeNotifierTest.Hci event){calls++;}
    }
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static int requests;static Bundle environment;
        private long clearGeneration;
        static volatile CountDownLatch peekEntered,peekRelease;
        @Override public Bundle call(String method,String arg,Bundle extras) {
            if(method.equals("peek") && peekEntered!=null) {
                CountDownLatch entered=peekEntered;peekEntered=null;entered.countDown();
                try {if(!peekRelease.await(5,TimeUnit.SECONDS))throw new IllegalStateException("Missing test release");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            }
            if(method.equals("request")) {
                requests++;long now=SystemClock.elapsedRealtime();environment=new Bundle();
                environment.putLong("at",now);environment.putLong("capturedAt",now);environment.putBoolean("collectorConnected",true);
                Bundle signals=new Bundle(),times=new Bundle(),measurements=new Bundle();
                signals.putInt("w:02:12:34:56:78:90",-48);times.putLong("w:02:12:34:56:78:90",now);
                measurements.putString("w:02:12:34:56:78:90","scan:"+requests);
                environment.putBundle("signals",signals);environment.putBundle("signalTimes",times);
                environment.putBundle("signalMeasurements",measurements);
            }
            if (method.equals("readerClear")) {
                assertNotNull(extras); assertTrue(extras.get("generation") instanceof Long);
                long target = extras.getLong("generation"); assertTrue(target >= clearGeneration);
                clearGeneration = target;
            }
            Bundle reply = new Bundle(environment);
            if (method.equals("readerClear")) reply.putString("code", "OK");
            reply.putLong("readerGeneration", clearGeneration); reply.putLong("readerLearningGeneration", clearGeneration);
            reply.putLong("readerClearGeneration", clearGeneration); reply.putBoolean("readerClearPending", false);
            reply.putString("readerClearCode", "OK"); return reply;
        }
    }
    private SmartCoordinator smart;private SmartEngine engine;
    @Before public void setup() throws Exception {
        Context context=RuntimeEnvironment.getApplication();Prefs.enabled=true;Prefs.defaults=false;Broker.requests=0;Broker.environment=new Bundle();
        Broker.peekEntered=null;Broker.peekRelease=null;
        Island.calls=0;SimpleSwipeNotifierTest.Charging.value=0;
        var provider=Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,provider);
        PackageInfo info=new PackageInfo();info.packageName=Contract.WALLET;info.versionName=Contract.WALLET_VERSION;
        info.setLongVersionCode(Contract.WALLET_CODE);info.applicationInfo=new ApplicationInfo();info.applicationInfo.packageName=Contract.WALLET;
        shadowOf(context.getPackageManager()).installPackage(info);
        ClassLoader loader=new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name)throws ClassNotFoundException {
                return switch(name) {
                    case "com.miui.tsmclient.entity.CardInfoManager" -> Review060RegressionTest.Manager.class;
                    case "com.miui.tsmclient.util.w2","i5.c" -> Prefs.class;
                    case "f5.m" -> Review060RegressionTest.SimpleMode.class;
                    case "com.miui.tsmclient.util.n" -> SimpleSwipeNotifierTest.Charging.class;
                    case "com.miui.tsmclient.util.l3" -> Island.class;
                    case "com.miui.tsmclient.entity.CardInfo" -> SimpleSwipeFlowTest.Card.class;
                    case "com.miui.tsmclient.hcievent.HciEventInfo" -> SimpleSwipeNotifierTest.Hci.class;
                    default -> super.loadClass(name);
                };
            }
        };
        smart=new WalletRuntime(loader).smart;set(smart,"context",context);set(smart,"worker",new Handler(Looper.getMainLooper()));
        set(smart,"enabled",true);set(smart,"actual",A);set(smart,"salt",new byte[32]);
        set(smart,"quickMode",SmartCoordinator.QuickMode.SMART);set(smart,"modeDecisionReady",true);
        var prefs=context.getSharedPreferences("refresh-ownership",0);
        prefs.edit().clear().putString("salt",android.util.Base64.encodeToString(new byte[32],2)).commit();set(smart,"prefs",prefs);
        engine=(SmartEngine)get(smart,"engine");
    }
    @After public void cleanup(){smart.close();}
    private void idle(){shadowOf(Looper.getMainLooper()).idle();}
    private void finish(){shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(4500));}
    @Test public void clearCancelsOldTeachingButKeepsRequestIssuedImmediatelyAfterClear() {
        smart.refresh(true,A);idle();assertEquals(1,Broker.requests);
        assertEquals("OK", smart.clearLearningResult().getString("code"));smart.refresh(true,B);idle();finish();
        assertEquals(2,Broker.requests);assertEquals(1,engine.samples.size());assertEquals(B,engine.samples.get(0).aid());
    }
    @Test public void notYetStartedRefreshIsRemovedWithoutCancellingLaterWork() {
        smart.refresh(true,A);assertEquals("OK", smart.clearLearningResult().getString("code"));idle();finish();
        assertEquals(0,Broker.requests);assertTrue(engine.samples.isEmpty());
        smart.refresh(true,B);idle();finish();
        assertEquals(1,Broker.requests);assertEquals(1,engine.samples.size());assertEquals(B,engine.samples.get(0).aid());
    }
    @Test public void rapidOffOnCannotReviveTeachingFromBeforeDisable() {
        smart.refresh(true,A);idle();
        Prefs.enabled=false;smart.toggle(RuntimeEnvironment.getApplication());
        Prefs.enabled=true;smart.toggle(RuntimeEnvironment.getApplication());idle();finish();
        assertTrue(engine.samples.isEmpty());
        smart.refresh(true,B);idle();finish();assertEquals(1,engine.samples.size());assertEquals(B,engine.samples.get(0).aid());
    }
    @Test public void alreadyExecutingEnvironmentReadCannotCommitAcrossRapidOffOn() throws Exception {
        smart.refresh(true,A);idle();
        long epoch=((AtomicLong)get(smart,"learningEpoch")).get();long requestedAt=SystemClock.elapsedRealtime();
        var callback=SmartCoordinator.class.getDeclaredMethod("finishRefresh",long.class,String.class,boolean.class,long.class);
        callback.setAccessible(true);
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        Broker.peekEntered=entered;Broker.peekRelease=release;
        ExecutorService background=Executors.newSingleThreadExecutor();
        try {
            Future<?> task=background.submit(()->{try{callback.invoke(smart,requestedAt,A,false,epoch);}
                catch(ReflectiveOperationException e){throw new IllegalStateException(e);}});
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            Prefs.enabled=false;smart.toggle(RuntimeEnvironment.getApplication());
            Prefs.enabled=true;smart.toggle(RuntimeEnvironment.getApplication());
            release.countDown();task.get(5,TimeUnit.SECONDS);assertTrue(engine.samples.isEmpty());
            idle();finish();assertTrue(engine.samples.isEmpty());
            smart.refresh(true,B);idle();finish();assertEquals(1,engine.samples.size());assertEquals(B,engine.samples.get(0).aid());
        } finally {release.countDown();background.shutdown();assertTrue(background.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @Test public void modeChangeDuringProviderReadRejectsOldExplicitTeachingButAllowsNewTeaching() throws Exception {
        smart.refresh(true,A);idle();
        long epoch=((AtomicLong)get(smart,"learningEpoch")).get(), mode=(Long)get(smart,"modeRevision");
        long requestedAt=SystemClock.elapsedRealtime();
        var callback=SmartCoordinator.class.getDeclaredMethod("finishRefresh",long.class,String.class,boolean.class,long.class,long.class);
        callback.setAccessible(true);
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        Broker.peekEntered=entered;Broker.peekRelease=release;
        ExecutorService background=Executors.newSingleThreadExecutor();
        try {
            Future<?> task=background.submit(()->{try{callback.invoke(smart,requestedAt,A,false,epoch,mode);}
                catch(ReflectiveOperationException failure){throw new IllegalStateException(failure);}});
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            Prefs.defaults=true;smart.toggle(RuntimeEnvironment.getApplication());
            assertEquals("An enabled mode change does not cancel unrelated pending learning",epoch,
                ((AtomicLong)get(smart,"learningEpoch")).get());
            release.countDown();task.get(5,TimeUnit.SECONDS);
            assertTrue(engine.samples.isEmpty());
            assertTrue(((ObservationLedger)get(smart,"observations")).visits.isEmpty());
            idle();finish();assertTrue(engine.samples.isEmpty());
            assertEquals(SmartCoordinator.QuickMode.DEFAULT,get(smart,"quickMode"));
            smart.refresh(true,B);idle();finish();
            assertEquals(1,engine.samples.size());assertEquals(B,engine.samples.get(0).aid());
        } finally {release.countDown();background.shutdown();assertTrue(background.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @Test public void rapidOffOnCancelsOldNotificationButAllowsNewExchange() throws Exception {
        smart.refresh(false,"");idle();
        set(smart,"tapSerial",1L);set(smart,"tapStarted",SystemClock.elapsedRealtime());
        smart.notices.exchange(A,SystemClock.elapsedRealtime());
        Prefs.enabled=false;smart.toggle(RuntimeEnvironment.getApplication());
        Prefs.enabled=true;smart.toggle(RuntimeEnvironment.getApplication());idle();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800));assertEquals(0,Island.calls);
        smart.notices.exchange(A,SystemClock.elapsedRealtime());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800));assertEquals(1,Island.calls);
    }
}
