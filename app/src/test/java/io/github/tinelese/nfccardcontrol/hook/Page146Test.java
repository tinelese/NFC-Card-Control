package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.os.*;
import android.provider.Settings;
import android.view.View;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Page146Test {
    final Review060RegressionTest f=new Review060RegressionTest();
    static final String C="1112131415", D="2122232425";
    static class Mode { public static boolean a(Context c){return false;} }
    static class Item {
        final Card card;
        Item(Card card){this.card=card;}
        public Card a(){return card;}
    }
    static class Adapter {
        int reads;
        List<Card> list=new ArrayList<>();
        public int getCount(){return list.size();}
        public Item getItem(int i){reads++;return new Item(list.get(i));}
    }
    static class Stack extends View {
        Adapter adapter=new Adapter();
        int selected=-1, moves, settled;
        private void y(){assertFalse(waiting);settled++;}
        boolean waiting=true, live=true, focus=true, visible=true;
        Stack(Context c){super(c);}
        public boolean isAttachedToWindow(){return live;}
        public boolean isShown(){return live && visible;}
        public boolean hasWindowFocus(){return live && focus;}
        public boolean I(){return waiting;}
        public int getSelectedCardPosition(){return selected;}
        public void M(int position){moves++; selected=position;}
        public void N(SimpleSwipeFlowTest.Card target){fail("Must not submit another native activation");}
    }
    static class Presenter {
        String last=""; int writes;
        public void changeLastUsedCard(SimpleSwipeFlowTest.Card card){last=card.getAid();writes++;}
    }
    static class Fragment {
        final Presenter presenter=new Presenter();
        final Stack stack;
        String displayed=""; int binds;
        Fragment(Context c){stack=new Stack(c);}
        public void M6(boolean waiting){stack.waiting=waiting;}
        public void b9(){displayed=stack.adapter.getItem(stack.selected).a().getAid();binds++;}
        public void W6(boolean active){} public void Y6(boolean active){} public void X6(boolean active){}
        public void t8(){} public void n8(boolean active){}
    }
    Fragment page; SmartCoordinator smart;
    @Before public void setup() throws Exception {
        f.setup();smart=f.smart;page=new Fragment(f.context);
        Settings.Secure.putInt(f.context.getContentResolver(),"key_simple_card_swipe_switch",0);
        ClassLoader parent=(ClassLoader)get(smart,"loader");
        set(smart,"loader",new ClassLoader(parent){
            @Override public Class<?> loadClass(String name)throws ClassNotFoundException {
                return switch(name){
                    case "f5.m" -> Mode.class;
                    case "com.miui.tsmclient.presenter.m0" -> Presenter.class;
                    case "com.miui.tsmclient.hcievent.HciEventInfo" -> AutomaticPopupFlow096Test.Hci.class;
                    case "com.miui.tsmclient.hcievent.HciEventInfo$b" -> AutomaticPopupFlow096Test.HciKind.class;
                    case WalletRuntime.STACK -> Stack.class;
                    case WalletRuntime.ADAPTER -> Adapter.class;
                    default -> parent.loadClass(name);
                };
            }
        });
        set(smart,"simpleTap",false);set(smart,"tapInitialAid",A);
        page.stack.adapter.list.addAll(List.of(new Card(A),new Card(B)));
        f.wallet.capture(page.stack);
    }
    @After public void cleanup(){f.cleanup();}
    private Intent rf(){return new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET)
        .putExtra("event_source","key_rf_on").putExtra("event_source_type","com.miui.nfc.action.RF_ON");}
    private void enter(Intent intent)throws Exception {
        assertFalse(smart.suppressRfPopup("RF_ON",intent));
        try { SmartCoordinator.class.getDeclaredMethod("pageIntent",Object.class,Intent.class).invoke(smart,page,intent); }
        catch(NoSuchMethodException legacy) { /* v145 only captured the stack. */ }
        f.idle();
    }
    private void listed()throws Exception {
        try { SmartCoordinator.class.getDeclaredMethod("pageListed",Object.class).invoke(smart,page); }
        catch(NoSuchMethodException legacy) { }
        f.idle();
    }
    private void activated(String aid)throws Exception {
        set(smart,"tapSubmittedAid",aid);set(smart,"tapSelectedAid",aid);
        smart.activation(aid,0,"ENABLE_PAY"); f.idle();
    }
    private void appSelect(boolean touch)throws Exception {
        smart.manualPending(B,"app-148-choice");if(touch)smart.touched();
        assertTrue(smart.controlActivated(B));Bundle result=new Bundle();result.putString("stage","VERIFIED");
        result.putString("aid",B);result.putString("id","app-148-choice");smart.manualCompleted(result);f.idle();
    }
    @Test public void appSelectionMovesOpenPageOutsideField()throws Exception {
        set(smart,"rfActive",false);enter(rf());appSelect(false);assertEquals(B,page.displayed);assertEquals(1,page.stack.moves);
    }
    @Test public void powerPageOnlyFollowsExplicitConfirmedAppSelection()throws Exception {
        Intent power=rf().putExtra("event_source","double_click_power");power.removeExtra("event_source_type");
        enter(power);activated(A);assertEquals(0,page.binds);appSelect(false);assertEquals(B,page.displayed);
        smart.activation(A,0,"ENABLE_PAY");listed();assertEquals(A,smart.cardState().aid());assertEquals(1,page.binds);
    }
    @Test public void newerWalletTouchPreventsAppOverride()throws Exception {
        enter(rf());appSelect(true);assertEquals(0,page.binds);
    }
    @Test public void authPageNeverFollowsAppSelection()throws Exception {
        enter(rf().putExtra("need_auth",true));appSelect(false);assertEquals(0,page.binds);
    }
    @Test public void pageFirstThenConfirmedChoice()throws Exception {
        enter(rf()); activated(B); assertEquals(B,page.displayed);assertFalse(page.stack.waiting);
        assertEquals(1,page.stack.moves);assertEquals(B,smart.cardState().aid());
    }
    @Test public void cardFirstThenPageAndLateList()throws Exception {
        activated(B);page.stack.adapter.list.clear();enter(rf());assertTrue(page.stack.waiting);
        page.stack.adapter.list.addAll(List.of(new Card(A),new Card(B)));listed();
        assertEquals(B,page.displayed);listed();assertEquals(1,page.binds);
    }
    @Test public void sameSelectionDoesNotReissueActivation()throws Exception {
        page.stack.selected=1; activated(B);enter(rf());assertEquals(B,page.displayed);
        assertEquals(0,page.stack.moves);assertEquals(1,page.binds);
    }
    @Test public void waitingAtTargetFinishesAnimationWithoutSelectingAgain()throws Exception {
        page.stack.selected=1;enter(rf());activated(B);listed();activated(B);
        assertEquals(1,page.stack.settled);assertEquals(0,page.stack.moves);assertFalse(page.stack.waiting);
    }
    @Test public void windowFocusArrivingLastDeliversOnlyOnce()throws Exception {
        page.stack.focus=false;activated(B);enter(rf());listed();assertEquals(0,page.binds);
        page.stack.focus=true;
        var observer=page.stack.getViewTreeObserver();
        var dispatch=observer.getClass().getDeclaredMethod("dispatchOnWindowFocusChange",boolean.class);
        dispatch.setAccessible(true);dispatch.invoke(observer,true);f.idle();dispatch.invoke(observer,true);f.idle();
        assertEquals(B,page.displayed);assertEquals(1,page.binds);
    }
    @Test public void disabledSmartAndSimpleOnAndFailedTargetDoNotClaimPage()throws Exception {
        set(smart,"enabled",false);enter(rf());assertEquals(0,page.binds);
        set(smart,"enabled",true);Settings.Secure.putInt(f.context.getContentResolver(),"key_simple_card_swipe_switch",1);
        set(smart,"simpleTap",true);activated(B);enter(rf().putExtra("need_auth",true));listed();assertEquals(0,page.binds);
        set(smart,"simpleTap",false);Settings.Secure.putInt(f.context.getContentResolver(),"key_simple_card_swipe_switch",0);
        set(smart,"tapSubmittedAid",A);set(smart,"tapSelectedAid",A);
        smart.activation(A,1,"ENABLE_PAY");enter(rf());assertEquals(0,page.binds);
    }
    @Test public void pageIgnoresAmbiguousMembershipAndLateCatalogChange()throws Exception {
        activated(B);page.stack.adapter.list.add(new Card(B));enter(rf());assertEquals(0,page.binds);
        page.stack.adapter.list.remove(2);set(smart,"cardObjects",Map.of(A,new Card(A)));listed();assertEquals(0,page.binds);
    }
    @Test public void transitCanScoreButBankAndProtectedCardsCannotBeActivated()throws Exception {
        Card transit=new Card(C){public boolean isTransCard(){return true;}public boolean isMiFareCard(){return false;}};
        Card bank=new Card(D){public boolean isMiFareCard(){return false;} public boolean isBankCard(){return true;}};
        assertTrue(XiaomiCardBackend.eligible(transit));assertFalse(XiaomiCardBackend.eligible(bank));
        assertFalse(XiaomiCardBackend.eligible(new Card(B){public boolean isKeepActivated(){return true;}}));
        var result=new SmartEngine().evaluate(List.of(new SmartEngine.Card(C,C,XiaomiCardBackend.eligible(transit),""),
            new SmartEngine.Card(D,D,XiaomiCardBackend.eligible(bank),"")),new SmartEngine.Frame(Map.of(),Set.of(),1000,7),
            A,"",0,Map.of(),10000,1000);
        assertEquals(1,result.candidates().size());assertEquals(C,result.candidates().get(0).aid());
    }
    @Test public void manualPowerAuthUnknownAndTransactionsKeepOwnership()throws Exception {
        activated(B);
        for(Intent intent:List.of(rf().putExtra("event_source","double_click_power"),rf().putExtra("need_auth",true),
            rf().putExtra("aid",A),rf().putExtra("event_source_type","com.miui.nfc.action.TRANSACTION"),
            rf().putExtra("selected_card",new Card(A)),new Intent())){
            enter(intent); listed(); assertEquals(0,page.binds);
        }
    }
    @Test public void neverSubstituteFirstCardOrProtectedCard()throws Exception {
        page.stack.adapter.list.remove(1);activated(B);enter(rf());assertEquals(-1,page.stack.selected);
        page.stack.adapter.list.add(new Card(B){public boolean isSecure(){return true;}});listed();
        assertEquals(-1,page.stack.selected);assertEquals(0,page.binds);
    }
    @Test public void leavingFieldCancelsLatePageWork()throws Exception {
        enter(rf());smart.nativeEvent(f.event("RF_OFF",""));activated(B);listed();
        assertEquals(0,page.binds);
    }
    @Test public void shortFieldGapDefersAndRestoresTheSameChoiceOnce()throws Exception {
        set(smart,"nativeSessionKey","tap:146"); set(smart,"selectionLocked",true);
        enter(rf());smart.nativeEvent(f.event("RF_OFF",""));activated(B);
        assertEquals(0,page.binds);
        f.waitMs(90);Bundle on=f.event("RF_ON","");on.putString("session","tap:146");smart.nativeEvent(on);f.idle();
        assertEquals(B,page.displayed);assertEquals(1,page.binds);assertEquals(1L,get(smart,"tapSerial"));
        assertTrue((Boolean)get(smart,"selectionLocked"));
    }
    @Test public void newPageRequestCancelsQueuedWorkOnOldWindow()throws Exception {
        page.stack.focus=false;enter(rf());activated(B);
        var old=page;page=new Fragment(f.context);page.stack.adapter.list.addAll(old.stack.adapter.list);
        enter(rf());old.stack.focus=true;
        var observer=old.stack.getViewTreeObserver();
        var dispatch=observer.getClass().getDeclaredMethod("dispatchOnWindowFocusChange",boolean.class);
        dispatch.setAccessible(true);dispatch.invoke(observer,true);f.idle();
        assertEquals(0,old.binds);assertEquals(B,page.displayed);assertEquals(1,page.binds);
    }
    @Test public void sameContactTouchAndExplicitSelectionWin()throws Exception {
        enter(rf());smart.touched();smart.manual(A);activated(B);listed();assertEquals(0,page.binds);
    }
    @Test public void physicalRetapActivatesOnceAndUpdatesWaitingPage()throws Exception {
        List<String> calls=new ArrayList<>();
        ActivationController controller=new ActivationController(f.context.getSharedPreferences("test146",0),f.wallet.gate,aid->new ActivationController.Session(){
            public boolean activate(){calls.add(aid);smart.activation(aid,0,"ENABLE_PAY");return true;}
            public Bundle verify(){return new Bundle();} public void close(){}
        },"test");set(f.wallet,"activationController",controller);
        long now=SystemClock.elapsedRealtime();TapExplorer explorer=(TapExplorer)get(smart,"explorer");
        explorer.begin(now,A,(SmartEngine.Frame)get(smart,"frame"),false);explorer.transaction();explorer.off(now);
        ((RfSession)get(smart,"rfSession")).finish();set(smart,"rfActive",false);f.waitMs(500);
        smart.nfcIntent(f.context,new Intent("com.miui.nfc.action.RF_ON"));f.idle();enter(rf());f.waitMs(350);
        ((ExecutorService)get(controller,"worker")).submit(()->{}).get(5,TimeUnit.SECONDS);f.idle();
        assertEquals(List.of(B),calls);assertEquals(B,smart.cardState().aid());assertEquals(B,page.displayed);
        assertFalse(page.stack.waiting);assertEquals(1,page.binds);
    }
    private Intent hci(String aid,boolean auth){
        Bundle extras=new Bundle();extras.putBoolean("need_auth",auth);
        return rf().putExtra("event_source_type","com.miui.nfc.action.TRANSACTION")
            .putExtra("extra_hci_event_info",new AutomaticPopupFlow096Test.Hci(aid,
                AutomaticPopupFlow096Test.HciKind.NonTransaction,extras));
    }
    @Test public void oldCardEventThenRepeatedContactsKeepTheSameAutomaticPage()throws Exception {
        enter(rf());activated(B);assertEquals(B,page.displayed);
        smart.pageIntent(page,hci(B,false));
        for(String next:List.of(A,B,A,B,A)) {
            smart.nativeEvent(f.event("RF_OFF",""));f.waitMs(510);
            long serial=(Long)get(smart,"tapSerial");Bundle on=f.event("RF_ON","");on.putString("session","page:"+serial);smart.nativeEvent(on);f.idle();assertEquals(serial+1,get(smart,"tapSerial"));
            smart.pageIntent(page,hci(smart.cardState().aid(),false));
            activated(next);smart.pageIntent(page,hci(next,false));f.idle();
            assertEquals(next,page.displayed);assertFalse(page.stack.waiting);
        }
        assertEquals(6,page.stack.moves);assertEquals(6,page.binds);
    }
    @Test public void lastUsedTracksConfirmedTargetOnlyOnceEvenIfAlreadySelected()throws Exception {
        page.stack.selected=1;enter(rf());set(smart,"tapSubmittedAid",B);set(smart,"tapSelectedAid",B);
        smart.activation(A,0,"ENABLE_PAY");f.idle();assertEquals(0,page.presenter.writes);
        activated(B);listed();activated(B);assertEquals(B,page.presenter.last);assertEquals(1,page.presenter.writes);
        assertEquals(0,page.stack.moves);
    }
    @Test public void ordinaryTransactionWhileAwaitingFocusDoesNotLosePage()throws Exception {
        page.stack.focus=false;enter(rf());activated(B);smart.pageIntent(page,hci(A,false));
        page.stack.focus=true;listed();assertEquals(B,page.displayed);
    }
    @Test public void sameOwnerProtectedManualOrUnknownEntryEndsAutomaticDisplay()throws Exception {
        for(Intent other:List.of(hci(A,true),hci(C,false),hci(A,false).putExtra("selected_card",new Card(B)),
            hci(A,false).putExtra("aid",A),rf().putExtra("event_source","double_click_power"),new Intent())) {
            set(smart,"tapSubmittedAid","");set(smart,"tapSelectedAid","");enter(rf());
            smart.pageIntent(page,other);activated(B);listed();assertEquals(0,page.binds);
        }
    }
    @Test public void stalePageCannotClaimAnUnrelatedTransaction()throws Exception {
        smart.pageIntent(page,hci(A,false));activated(B);assertEquals(0,page.binds);
        enter(rf().putExtra("need_auth",true));listed();assertEquals(0,page.binds);
    }
    @Test public void duplicateActivationBurstDoesNotRescanAnUnchangedStack()throws Exception {
        enter(rf());activated(B);int before=page.stack.adapter.reads;
        for(int i=0;i<100;i++) activated(B);
        assertEquals(before,page.stack.adapter.reads);assertEquals(1,page.binds);
    }
    private List<String> trialCollision(boolean withdrawn)throws Exception {return trialCollision(withdrawn,"");}
    private List<String> trialCollision(boolean withdrawn,String gap)throws Exception {
        Repair066FlowTest.learningFixture(f);
        set(smart,"nativeSessionKey","page:trial");
        Bundle candidate=f.event("CANDIDATE",B);
        candidate.putString("session","page:trial");candidate.putLong("revision",1);
        candidate.putBoolean("requestComplete",true);
        candidate.putStringArrayList("requestEligible",requestEligible(smart,true));
        candidate.putLong("requestQualifiedAt",candidate.getLong("at"));
        candidate.putLong("requestObservedAt",candidate.getLong("at"));candidate.putLong("requestEpoch",0);
        Broker.candidate=candidate;
        List<String> calls=new ArrayList<>();
        CountDownLatch started=new CountDownLatch(1),finish=new CountDownLatch(1);
        ActivationController controller=new ActivationController(f.context.getSharedPreferences("trial147",0),f.wallet.gate,aid->new ActivationController.Session(){
            public boolean activate()throws Exception {
                calls.add(aid);
                if(calls.size()==1){started.countDown();assertTrue(finish.await(5,TimeUnit.SECONDS));return false;}
                smart.activation(aid,0,"ENABLE_PAY");return true;
            }
            public Bundle verify(){throw new AssertionError();}public void close(){}
        },"test");set(f.wallet,"activationController",controller);
        smart.nativeEvent(candidate);f.idle();
        try {
            assertTrue(started.await(5,TimeUnit.SECONDS));enter(rf());
            Bundle old=f.event("HCI",A);old.putString("session","page:trial");smart.nativeEvent(old);
            smart.pageIntent(page,hci(A,false));smart.activation(A,0,"ENABLE_PAY");
            smart.activation(A,0,"DISABLE_PAY");f.waitMs(240);
            if(!gap.isEmpty())smart.nativeEvent(f.event("RF_OFF",""));
            if(withdrawn)Broker.candidate=null;
        } finally {finish.countDown();}
        ((ExecutorService)get(controller,"worker")).submit(()->{}).get(5,TimeUnit.SECONDS);f.idle();
        if(!gap.isEmpty()) {
            assertEquals(List.of(B),calls);f.waitMs(90);
            Bundle on=f.event("RF_ON","");on.putString("session","page:trial");smart.nativeEvent(on);f.idle();
            if(gap.equals("touch"))smart.touched();
            if(gap.equals("auth"))smart.pageIntent(page,rf().putExtra("need_auth",true));
            f.waitMs(1670);assertEquals(List.of(B),calls);
            for(int i=0;i<2;i++){
                Bundle fresh=new Bundle(candidate);fresh.putLong("at",SystemClock.elapsedRealtime());
                if(!gap.equals("old"))fresh.putLong("requestObservedAt",fresh.getLong("at"));
                if(gap.equals("changed"))fresh.putLong("requestEpoch",1);
                Broker.candidate=withdrawn?null:fresh;smart.nativeEvent(fresh);f.idle();
                ((ExecutorService)get(controller,"worker")).submit(()->{}).get(5,TimeUnit.SECONDS);f.idle();f.waitMs(75);
            }
        }
        assertTrue(((SmartEngine)get(smart,"engine")).samples.isEmpty());
        return calls;
    }
    @Test public void freshSameRequestAfterInterruptedRejectionReevaluatesOnce()throws Exception {
        assertEquals(List.of(B,B),trialCollision(false,"fresh"));assertEquals(B,page.displayed);assertEquals(1,page.stack.moves);
    }
    @Test public void noReplayOfStaleRequestAfterGap()throws Exception {assertEquals(List.of(B),trialCollision(false,"old"));}
    @Test public void noReplayOfWithdrawnRequestAfterGap()throws Exception {assertEquals(List.of(B),trialCollision(true,"fresh"));}
    @Test public void noReplayAfterTouchDuringGap()throws Exception {assertEquals(List.of(B),trialCollision(false,"touch"));}
    @Test public void noReplayAfterAuthDuringGap()throws Exception {assertEquals(List.of(B),trialCollision(false,"auth"));}
    @Test public void noReplayAfterEpochChangeDuringGap()throws Exception {assertEquals(List.of(B),trialCollision(false,"changed"));}
    @Test public void visibleAfterFocusDoesNotNeedAnotherTap()throws Exception {
        page.stack.visible=false;enter(rf());activated(B);assertEquals(0,page.binds);
        page.stack.visible=true;page.stack.getViewTreeObserver().dispatchOnGlobalLayout();f.idle();
        assertEquals(B,page.displayed);assertEquals(1,page.stack.moves);
    }
    @Test public void exchangeRestoresHostResetPositionWithoutAnotherActivation()throws Exception {
        enter(rf());activated(B);page.stack.selected=0;page.displayed=A;f.waitMs(12);
        smart.nativeEvent(f.event("HCI",B));f.idle();assertEquals(B,page.displayed);
        assertEquals(1,page.presenter.writes);
    }
    @Test public void exchangeAloneCannotMovePage()throws Exception {
        enter(rf());set(smart,"tapSubmittedAid",B);smart.nativeEvent(f.event("HCI",B));f.idle();assertEquals(0,page.binds);
    }
    @Test public void sameStackReattachedBeforeSecondContactRemainsUsable()throws Exception {
        enter(rf()); SwipePage p=(SwipePage)get(smart,"swipePage");
        page.stack.live=false;p.onViewDetachedFromWindow(page.stack);activated(B);assertEquals(0,page.binds);
        page.stack.live=true;p.onViewAttachedToWindow(page.stack);f.idle();assertEquals(B,page.displayed);
    }
    @Test public void completeTrialOldHciAndRejectedFirstCallRecoverWithinSameContact()throws Exception {
        assertEquals(List.of(B,B),trialCollision(false));assertEquals(B,page.displayed);assertEquals(B,page.presenter.last);
    }
    @Test public void withdrawnCompleteTrialCannotRetryAfterOldHci()throws Exception {
        assertEquals(List.of(B),trialCollision(true));assertEquals(0,page.presenter.writes);
    }
    private List<String> collision(String mode)throws Exception {
        List<String> calls=new ArrayList<>();
        ActivationController controller=new ActivationController(f.context.getSharedPreferences("test147",0),f.wallet.gate,aid->new ActivationController.Session(){
            public boolean activate()throws Exception {
                calls.add(aid);
                if(calls.size()==1){
                    if(!mode.equals("plain"))smart.activation(A,0,"ENABLE_PAY");
                    if(mode.equals("touch"))smart.touched();
                    if(mode.equals("off"))smart.nativeEvent(f.event("RF_OFF",""));
                    if(mode.equals("error"))throw new IllegalStateException();
                    if(mode.equals("target"))smart.activation(B,0,"ENABLE_PAY");
                    return false;
                }
                if(mode.equals("twice"))return false;
                smart.activation(aid,0,"ENABLE_PAY");return true;
            }
            public Bundle verify(){throw new AssertionError();} public void close(){}
        },"test");set(f.wallet,"activationController",controller);
        long now=SystemClock.elapsedRealtime();TapExplorer explorer=(TapExplorer)get(smart,"explorer");
        explorer.begin(now,A,(SmartEngine.Frame)get(smart,"frame"),false);explorer.transaction();explorer.off(now);
        ((RfSession)get(smart,"rfSession")).finish();set(smart,"rfActive",false);f.waitMs(500);
        smart.nfcIntent(f.context,new Intent("com.miui.nfc.action.RF_ON"));f.idle();if(!mode.equals("noPage"))enter(rf());f.waitMs(350);
        ((ExecutorService)get(controller,"worker")).submit(()->{}).get(5,TimeUnit.SECONDS);f.idle();return calls;
    }
    @Test public void oldCardReactivationDuringRejectedDeliveryCanRecoverOnce()throws Exception {
        assertEquals(List.of(B,B),collision("recover"));assertEquals(B,page.displayed);assertEquals(1,page.stack.moves);
        assertEquals(1L,get(smart,"attemptRevision"));
    }
    @Test public void secondRejectionStopsWithoutMovingThePage()throws Exception {
        assertEquals(List.of(B,B),collision("twice"));assertEquals(0,page.binds);assertEquals(0,page.presenter.writes);
    }
    @Test public void ordinaryRejectionIsTerminal()throws Exception {assertEquals(List.of(B),collision("plain"));}
    @Test public void noPageNoRecovery()throws Exception {assertEquals(List.of(B),collision("noPage"));}
    @Test public void touchStopsRecovery()throws Exception {assertEquals(List.of(B),collision("touch"));}
    @Test public void fieldOffStopsRecovery()throws Exception {assertEquals(List.of(B),collision("off"));}
    @Test public void unknownOutcomeStopsRecovery()throws Exception {assertEquals(List.of(B),collision("error"));}
    @Test public void targetAlreadyActiveStopsRecovery()throws Exception {assertEquals(List.of(B),collision("target"));}
    @Test public void fourAccessCardsAreTriedOnDistinctPhysicalContacts() {
        TapExplorer e=new TapExplorer();List<String> aids=List.of(A,B,C,D);String current=A;
        for(int i=0;i<=4;i++) {
            long now=10000+1000*i;var frame=new SmartEngine.Frame(Map.of(),Set.of(),now,12);
            e.begin(now,current,frame,false);String next=e.next(now+350,current,aids,frame,false,false);
            assertEquals(i==0?"":aids.get(i%4),next);
            if(!next.isEmpty()){e.attempted(next);current=next;}
            assertEquals("",e.next(now+400,current,aids,frame,false,false));e.off(now+450);
        }
        assertEquals(1,e.recoveryRounds());
    }
}
