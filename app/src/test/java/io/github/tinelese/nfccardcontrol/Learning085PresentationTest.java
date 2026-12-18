package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.os.Bundle;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Learning085PresentationTest {
    @Test public void successfulPassiveSnapshotClearsInitialEnablePromptButKeepsRealActionFeedback() throws Exception {
        ProbeController controller=new ProbeController((ProbeApp)RuntimeEnvironment.getApplication(),
            Runnable::run,Runnable::run,Runnable::run,Runnable::run,Runnable::run,Runnable::run,Runnable::run,Runnable::run,Runnable::run);
        var accept=ProbeController.class.getDeclaredMethod("acceptSnapshot",Bundle.class); accept.setAccessible(true);
        Bundle snapshot=new Bundle(); snapshot.putString("code","OK"); accept.invoke(controller,snapshot);
        assertTrue(controller.connected); assertFalse(controller.message.contains("请在 LSPosed"));
        controller.message="刷新环境未完成"; accept.invoke(controller,snapshot); assertEquals("刷新环境未完成",controller.message);
    }
}
