package com.george.evedashboardandroid;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Helpers for waking the device.
 *
 * The activity itself turns the screen on whenever it comes to the front (turnScreenOn in the
 * manifest). This class covers the case where something in the background (a timer, a voice
 * trigger, a network event...) needs to wake the screen and bring the dashboard up.
 */
public final class WakeHelper {

    private static final String TAG = "EVEDashboard:wake";

    private WakeHelper() {}

    /** Turns the screen on now and brings the dashboard to the front. */
    @SuppressWarnings("deprecation") // SCREEN_BRIGHT_WAKE_LOCK is still the way to force the screen on
    public static void wakeNow(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock screenLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                TAG + ":screen");
        screenLock.acquire(5_000L);

        Intent intent = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        context.startActivity(intent);
    }

    /**
     * Wakes the device after a delay. Holds a partial wake lock in the meantime so the CPU does not
     * sleep before the timer fires. Handy for testing: press the button, lock the phone, wait.
     */
    public static void wakeAfter(Context context, long delayMs) {
        Context app = context.getApplicationContext();
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock cpuLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG + ":cpu");
        cpuLock.acquire(delayMs + 5_000L);

        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            wakeNow(app);
            if (cpuLock.isHeld()) cpuLock.release();
        }, delayMs);
    }
}
