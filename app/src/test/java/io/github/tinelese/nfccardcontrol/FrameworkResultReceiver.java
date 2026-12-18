package io.github.tinelese.nfccardcontrol;

import android.os.ResultReceiver;
import org.robolectric.annotation.Implements;

/** Use Android's Binder-backed implementation; the default shadow bypasses Parcel transport. */
@Implements(ResultReceiver.class)
public class FrameworkResultReceiver {}
