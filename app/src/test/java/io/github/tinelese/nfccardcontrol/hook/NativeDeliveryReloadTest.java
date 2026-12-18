package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.Bundle;
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam;
import java.lang.reflect.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** The shipped path now holds the module lease across a real service session, not a UI callback. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class NativeDeliveryReloadTest {
    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }
    private boolean reload(NfcModule module) {
        HotReloadingParam param = (HotReloadingParam) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{HotReloadingParam.class}, (p,m,a) -> null);
        return module.onHotReloading(param);
    }
    @Test public void moduleRefusesReloadUntilBinderAndCompletionHaveDrained() throws Exception {
        WalletRuntime runtime = new WalletRuntime(getClass().getClassLoader()); NfcModule module = new NfcModule();
        set(module, "runtime", runtime);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), completed = new CountDownLatch(1);
        AtomicBoolean released = new AtomicBoolean();
        Context c = RuntimeEnvironment.getApplication();
        var prefs = c.getSharedPreferences("reload_control_test", 0); prefs.edit().clear().commit();
        ActivationController control = new ActivationController(prefs, runtime.gate, aid -> new ActivationController.Session() {
            public boolean activate() throws Exception { entered.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS)); return true; }
            public Bundle verify() { Bundle b = new Bundle(); b.putString("chipState", "ACTIVATED"); return b; }
            public void close() { released.set(true); }
        }, "old");
        set(runtime, "activationController", control);
        try {
            runtime.activate(c, "request_1", "A00001", "manual", () -> true, b -> completed.countDown());
            assertTrue(entered.await(5, TimeUnit.SECONDS)); assertFalse(reload(module));
        } finally { release.countDown(); }
        assertTrue(completed.await(5, TimeUnit.SECONDS)); assertTrue(released.get());
        // A completion callback runs before the gate is released; wait on the actual executor barrier.
        Field worker = ActivationController.class.getDeclaredField("worker"); worker.setAccessible(true);
        ((ExecutorService) worker.get(control)).submit(() -> {}).get(5, TimeUnit.SECONDS);
        assertTrue(reload(module));
        assertEquals("RELOADING", control.submit("request_2", "A00002", "manual", () -> true, b -> {}).getString("code"));
    }
}
