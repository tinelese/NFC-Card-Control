package io.github.tinelese.nfccardcontrol;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

public final class ProbeApp extends Application implements XposedServiceHelper.OnServiceListener {
    private ProbeController controller;
    volatile XposedService framework;

    @Override
    public void onCreate() {
        super.onCreate();
        controller = new ProbeController(this);
        XposedServiceHelper.registerListener(this);
    }

    public ProbeController controller() {
        return controller;
    }

    @Override
    public void onServiceBind(XposedService service) {
        framework = service;
        new Handler(Looper.getMainLooper())
                .post(controller::frameworkConnectionChanged);
    }

    @Override
    public void onServiceDied(XposedService service) {
        if (framework == service) framework = null;
        new Handler(Looper.getMainLooper())
                .post(controller::frameworkConnectionChanged);
    }
}
