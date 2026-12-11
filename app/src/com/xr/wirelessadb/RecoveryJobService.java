package com.xr.wirelessadb;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;

/**
 * Persisted JobScheduler backup so ADB recovery still executes after reboot
 * and Wi-Fi reconnection even if the OS restricts or evicts the foreground service.
 */
public final class RecoveryJobService extends JobService {

    private static final int JOB_ID_PERIODIC = 1001;
    private static final int JOB_ID_WIFI = 1002;
    private static final long PERIODIC_INTERVAL_MS = 15 * 60 * 1000L;

    public static void scheduleAll(Context context) {
        try {
            JobScheduler scheduler = context.getSystemService(JobScheduler.class);
            if (scheduler == null) return;

            ComponentName component = new ComponentName(context, RecoveryJobService.class);

            if (scheduler.getPendingJob(JOB_ID_PERIODIC) == null) {
                JobInfo periodic = new JobInfo.Builder(JOB_ID_PERIODIC, component)
                        .setPersisted(true)
                        .setPeriodic(PERIODIC_INTERVAL_MS)
                        .build();
                scheduler.schedule(periodic);
            }

            if (scheduler.getPendingJob(JOB_ID_WIFI) == null) {
                JobInfo onWifi = new JobInfo.Builder(JOB_ID_WIFI, component)
                        .setPersisted(true)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                        .build();
                scheduler.schedule(onWifi);
            }
        } catch (Throwable t) {
            Log.w(AdbRecoveryManager.TAG, "Failed scheduling recovery jobs", t);
        }
    }

    public static void cancelAll(Context context) {
        try {
            JobScheduler scheduler = context.getSystemService(JobScheduler.class);
            if (scheduler != null) {
                scheduler.cancel(JOB_ID_PERIODIC);
                scheduler.cancel(JOB_ID_WIFI);
            }
        } catch (Throwable t) {
            Log.w(AdbRecoveryManager.TAG, "Failed canceling recovery jobs", t);
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        String trigger = (params != null && params.getJobId() == JOB_ID_WIFI)
                ? "job_wifi"
                : "job_periodic";
        AdbRecoveryManager.enforce(this, trigger);
        if (AdbRecoveryManager.isGuardEnabled(this) && !KeepAliveService.isRunning()) {
            KeepAliveService.startSafe(this, trigger);
        }
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
