/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy;

import android.app.Application;
import android.content.Context;
import android.os.SystemClock;
import androidx.multidex.MultiDex;

public final class LegacyApplication extends Application {
    @Override protected void attachBaseContext(Context base) {
        long start = SystemClock.uptimeMillis();
        super.attachBaseContext(base);
        ReceiverLog.init(this, start);
        long before = SystemClock.uptimeMillis();
        ReceiverLog.event("startup.multidex.begin");
        MultiDex.install(this);
        ReceiverLog.event("startup.multidex.end durationMs=" + (SystemClock.uptimeMillis() - before));
    }

    @Override public void onCreate() {
        super.onCreate();
        ReceiverLog.event("startup.application.ready");
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        ReceiverLog.event("memory.trim level=" + level);
    }
}
