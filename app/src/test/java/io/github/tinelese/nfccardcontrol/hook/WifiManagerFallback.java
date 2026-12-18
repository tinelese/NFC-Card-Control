package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.SystemClock;
import android.os.WorkSource;

/** Drive the public scan fallback in tests whose WifiManager shadow owns request results. */
public final class WifiManagerFallback {
    private WifiManagerFallback() {}

    public static SystemEnvironment collector(Context context) {
        return new SystemEnvironment(context, WifiRequestProbe.disabled(), handler ->
            new WifiSingleScan(handler, SystemClock::elapsedRealtime, () -> null, WorkSource::new));
    }
}
