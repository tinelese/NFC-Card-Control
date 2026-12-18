package io.github.tinelese.nfccardcontrol;

import android.os.*;
import io.github.tinelese.nfccardcontrol.core.IpcReceivers;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
public class ReceiverParcelTest {
    /** Equivalent to a remote Binder Bundle resolving only framework classes. */
    private final ClassLoader frameworkOnly = new ClassLoader(getClass().getClassLoader()) {
        @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
            if (name.startsWith("io.github.tinelese.nfccardcontrol")) throw new ClassNotFoundException(name);
            return super.loadClass(name);
        }
    };
    private Bundle remote(Bundle b) {
        Parcel p = Parcel.obtain();
        try { p.writeBundle(b); p.setDataPosition(0); return p.readBundle(frameworkOnly); }
        finally { p.recycle(); }
    }
    @Test public void anonymousCallbackIsNotReadableByRemoteFrameworkLoader() {
        Bundle b = new Bundle(); b.putParcelable("reply", new ResultReceiver(null) {});
        assertThrows(BadParcelableException.class, () -> remote(b).getParcelable("reply", ResultReceiver.class));
    }
    @Test public void normalizedCallbackSurvivesNestedBundleAndDeliversReply() {
        Bundle got = new Bundle();
        ResultReceiver callback = new ResultReceiver(null) {
            protected void onReceiveResult(int code, Bundle data) { got.putAll(data); }
        };
        Bundle b = new Bundle(); b.putParcelable("reply", IpcReceivers.transport(callback));
        ResultReceiver r = remote(b).getParcelable("reply", ResultReceiver.class);
        assertEquals(ResultReceiver.class, r.getClass());
        Bundle grant = new Bundle(); grant.putBoolean("allowed", true); r.send(0, grant);
        assertTrue(got.getBoolean("allowed"));
    }
}
