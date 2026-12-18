package io.github.tinelese.nfccardcontrol.core;

import android.os.Parcel;
import android.os.ResultReceiver;

/** Marshal only the framework Parcelable class, never a module-owned anonymous subclass. */
public final class IpcReceivers {
    private IpcReceivers() {}
    public static ResultReceiver transport(ResultReceiver receiver) {
        Parcel parcel = Parcel.obtain();
        try {
            receiver.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            return ResultReceiver.CREATOR.createFromParcel(parcel);
        } finally { parcel.recycle(); }
    }
}
