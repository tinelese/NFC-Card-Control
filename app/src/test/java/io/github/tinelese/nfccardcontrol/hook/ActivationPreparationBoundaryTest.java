package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.ReloadGate;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ActivationPreparationBoundaryTest {
    private static class Immediate extends AbstractExecutorService {
        boolean closed;
        public void shutdown(){closed=true;}
        public List<Runnable> shutdownNow(){closed=true;return List.of();}
        public boolean isShutdown(){return closed;}
        public boolean isTerminated(){return closed;}
        public boolean awaitTermination(long time,TimeUnit unit){return closed;}
        public void execute(Runnable work){if(closed)throw new RejectedExecutionException();work.run();}
    }
    private void check(Throwable preparation,boolean backendFailure,String stage,boolean started,int expectedRevoked)throws Exception{
        var stored=RuntimeEnvironment.getApplication().getSharedPreferences("preparation-boundary",0);
        assertTrue(stored.edit().clear().commit());
        ReloadGate gate=new ReloadGate();AtomicInteger hardware=new AtomicInteger(),revoked=new AtomicInteger(),completed=new AtomicInteger();
        AtomicBoolean selected=new AtomicBoolean();
        ActivationController controller=new ActivationController(stored,gate,aid->new ActivationController.Session(){
            public boolean activate()throws Exception{hardware.incrementAndGet();if(backendFailure)throw new IOException("hardware result unknown");return true;}
            public Bundle verify(){throw new AssertionError("No diagnostic chip read");}
            public void close(){}
        },"generation",new Immediate());
        try{
            controller.submit("preparation_request","0102030405","automatic",new ActivationController.Admission(){
                public boolean getAsBoolean(){return true;}
                public String reason(){return "preparation failed";}
                public void executing()throws Exception{
                    selected.set(true);
                    if(preparation instanceof Exception e)throw e;
                    if(preparation instanceof LinkageError e)throw e;
                }
                public void revoked(){revoked.incrementAndGet();selected.set(false);}
            },result->completed.incrementAndGet());
            Bundle result=controller.status("preparation_request");
            assertEquals(stage,result.getString("stage"));assertEquals(started,result.getBoolean("activationStarted"));
            assertEquals(preparation==null?1:0,hardware.get());assertEquals(expectedRevoked,revoked.get());
            assertEquals(preparation==null,selected.get());assertEquals(1,completed.get());
            assertEquals("",controller.snapshot().getString("activeId"));assertTrue(gate.retire());
            var recovered=new ActivationController(stored,new ReloadGate(),aid->{throw new AssertionError("Never replay");},"restart",new Immediate());
            try{assertEquals(started,recovered.status("preparation_request").getBoolean("activationStarted"));}
            finally{recovered.close();}
        }finally{controller.close();}
    }
    @Test public void checkedPreparationFailureRetractsSelectionAndHardwareMarker()throws Exception{
        check(new IOException("source failed"),false,"ERROR",false,1);
    }
    @Test public void runtimePreparationFailureRetractsSelectionAndHardwareMarker()throws Exception{
        check(new IllegalStateException("preparation callback failed"),false,"ERROR",false,1);
    }
    @Test public void linkagePreparationFailureRetractsSelectionAndHardwareMarker()throws Exception{
        check(new NoSuchMethodError("platform API unavailable"),false,"ERROR",false,1);
    }
    @Test public void explicitUnexecutedPreparationStillUsesCancellation()throws Exception{
        check(new ActivationController.NotExecuted(),false,"CANCELLED",false,1);
    }
    @Test public void hardwareExceptionCannotPretendTheCallWasUnexecuted()throws Exception{
        check(null,true,"ERROR",true,0);
    }
    @Test public void acceptedHardwareKeepsItsExecutionAndSelection()throws Exception{
        check(null,false,"SERVICE_ACCEPTED",true,0);
    }
}
