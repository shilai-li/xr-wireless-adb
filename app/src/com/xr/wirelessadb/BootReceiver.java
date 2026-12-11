package com.xr.wirelessadb;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Runs immediately on boot (including Direct Boot) and app update to restore
 * ADB debugging settings, schedule persisted recovery jobs, and launch the
 * lightweight background guard service.
 */
public final class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = (intent != null && intent.getAction() != null) ? intent.getAction() : "unknown";
        String trigger;
        if (Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            trigger = "locked_boot";
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            trigger = "boot_completed";
        } else if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            trigger = "package_replaced";
        } else {
            trigger = action;
        }

        Log.i(AdbRecoveryManager.TAG, "BootReceiver triggered: " + trigger);
        AdbRecoveryManager.enforce(context, trigger);

        if (AdbRecoveryManager.isGuardEnabled(context)) {
            RecoveryJobService.scheduleAll(context);
            KeepAliveService.startSafe(context, trigger);
        }
    }
}
