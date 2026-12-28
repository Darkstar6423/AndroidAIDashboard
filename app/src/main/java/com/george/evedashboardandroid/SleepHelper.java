package com.george.evedashboardandroid;

import android.app.admin.DeviceAdminReceiver;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Turns the screen off ("sleep").
 *
 * Android only lets an app do this as a device admin with the "force-lock" policy
 * (res/xml/device_admin.xml). The user approves it once through {@link #requestIntent}; no adb.
 * That is the only admin power the app asks for.
 *
 * Note: an app that is an active device admin cannot be uninstalled until the admin is turned off
 * (Settings → Security → Device admin apps). Reinstalling over it from Android Studio is fine.
 */
public final class SleepHelper {

    private static final String TAG = "SleepHelper";

    /** Receiver Android talks to about the admin; it needs no code of its own. */
    public static class AdminReceiver extends DeviceAdminReceiver {}

    private SleepHelper() {}

    private static ComponentName admin(Context context) {
        return new ComponentName(context, AdminReceiver.class);
    }

    /** True once the user has allowed the app to turn the screen off. */
    public static boolean isAllowed(Context context) {
        DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
        return dpm != null && dpm.isAdminActive(admin(context));
    }

    /** The system prompt that asks the user to allow it. Start with startActivityForResult. */
    public static Intent requestIntent(Context context) {
        return new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin(context))
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        context.getString(R.string.sleep_admin_explanation));
    }

    /** Turns the screen off now. Returns false if the user has not allowed it. */
    public static boolean sleepNow(Context context) {
        if (!isAllowed(context)) {
            Log.w(TAG, "Sleep not allowed yet: approve it in Settings › Permissions");
            return false;
        }
        context.getSystemService(DevicePolicyManager.class).lockNow();
        return true;
    }
}
