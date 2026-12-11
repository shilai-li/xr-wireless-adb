package com.xr.wirelessadb;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight background guard service that listens for:
 *  - Wi-Fi connection / reconnection / IP link updates
 *  - Screen wake / user unlock (waking headset from sleep)
 *  - USB cable disconnect (power disconnected)
 */
public final class KeepAliveService extends Service {

    private static final String CHANNEL_ID = "xr_wireless_adb_guard";
    private static final int NOTIFICATION_ID = 5555;
    private static final String EXTRA_TRIGGER = "trigger";

    private static volatile boolean running = false;

    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback wifiCallback;
    private BroadcastReceiver deviceEventReceiver;
    private ExecutorService executor;
    private Handler mainHandler;

    public static boolean isRunning() {
        return running;
    }

    public static void startSafe(Context context, String trigger) {
        if (!AdbRecoveryManager.isGuardEnabled(context)) return;
        Intent intent = new Intent(context, KeepAliveService.class);
        intent.putExtra(EXTRA_TRIGGER, trigger);
        try {
            context.startForegroundService(intent);
        } catch (Throwable t) {
            Log.w(AdbRecoveryManager.TAG, "startForegroundService deferred (" + trigger + "): " + t.getMessage());
            AdbRecoveryManager.appendLog(context, "service_deferred(" + trigger + "): " + t.getClass().getSimpleName());
        }
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, KeepAliveService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        executor = Executors.newSingleThreadExecutor();
        mainHandler = new Handler(Looper.getMainLooper());
        ensureNotificationChannel();
        enterForeground("Starting wireless ADB guard...");
        registerWifiCallback();
        registerDeviceEvents();
        RecoveryJobService.scheduleAll(this);
        Log.i(AdbRecoveryManager.TAG, "KeepAliveService created");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!AdbRecoveryManager.isGuardEnabled(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String trigger = (intent != null && intent.getStringExtra(EXTRA_TRIGGER) != null)
                ? intent.getStringExtra(EXTRA_TRIGGER)
                : "service_start";

        runRecoveryAndRefreshNotification(trigger);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        unregisterWifiCallback();
        unregisterDeviceEvents();
        if (executor != null) {
            executor.shutdownNow();
        }
        Log.i(AdbRecoveryManager.TAG, "KeepAliveService destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void runRecoveryAndRefreshNotification(final String trigger) {
        if (executor == null || executor.isShutdown()) return;
        executor.execute(() -> {
            AdbRecoveryManager.enforce(KeepAliveService.this, trigger);
            AdbRecoveryManager.StatusSnapshot snap = AdbRecoveryManager.inspect(KeepAliveService.this, true);
            String summary = formatNotificationText(snap);
            mainHandler.post(() -> updateNotification(summary));
        });
    }

    private String formatNotificationText(AdbRecoveryManager.StatusSnapshot snap) {
        if (!snap.hasWriteSecureSettings) {
            return "Needs WRITE_SECURE_SETTINGS (run provision.sh)";
        }
        int port = snap.activeTcpPort();
        String ip = snap.wifiIp != null ? snap.wifiIp : "no-wifi";
        if (snap.port5555Listening && port > 0) {
            return "Ready: adb connect " + ip + ":" + port;
        }
        if (port > 0) {
            return "USB debug ON • " + ip + ":" + port;
        }
        return "USB debug ON • port 5555 inactive (run provision.sh)";
    }

    private void registerWifiCallback() {
        try {
            connectivityManager = getSystemService(ConnectivityManager.class);
            if (connectivityManager == null) return;

            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build();

            wifiCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    runRecoveryAndRefreshNotification("wifi_reconnect");
                }

                @Override
                public void onLinkPropertiesChanged(Network network, LinkProperties linkProperties) {
                    runRecoveryAndRefreshNotification("wifi_ip_update");
                }

                @Override
                public void onLost(Network network) {
                    AdbRecoveryManager.appendLog(KeepAliveService.this, "wifi_lost");
                    mainHandler.post(() -> updateNotification("Wi-Fi disconnected — waiting to reconnect"));
                }
            };
            connectivityManager.registerNetworkCallback(request, wifiCallback);
        } catch (Throwable t) {
            Log.w(AdbRecoveryManager.TAG, "Failed registering Wi-Fi callback", t);
        }
    }

    private void unregisterWifiCallback() {
        if (connectivityManager != null && wifiCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(wifiCallback);
            } catch (Throwable ignored) {}
            wifiCallback = null;
        }
    }

    private void registerDeviceEvents() {
        deviceEventReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) return;
                String action = intent.getAction();
                if (Intent.ACTION_SCREEN_ON.equals(action)) {
                    runRecoveryAndRefreshNotification("screen_wake");
                } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                    runRecoveryAndRefreshNotification("user_present");
                } else if (Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
                    runRecoveryAndRefreshNotification("usb_unplugged");
                }
            }
        };

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(deviceEventReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(deviceEventReceiver, filter);
        }
    }

    private void unregisterDeviceEvents() {
        if (deviceEventReceiver != null) {
            try {
                unregisterReceiver(deviceEventReceiver);
            } catch (Throwable ignored) {}
            deviceEventReceiver = null;
        }
    }

    private void ensureNotificationChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_MIN);
        ch.setDescription(getString(R.string.channel_desc));
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private void enterForeground(String text) {
        Notification notification = buildNotification(text);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, buildNotification(text));
            }
        } catch (Throwable ignored) {}
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(
                this,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_status_adb)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .build();
    }
}
