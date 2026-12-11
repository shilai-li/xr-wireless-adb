package com.xr.wirelessadb;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.provider.Settings;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Core non-root ADB guard using WRITE_SECURE_SETTINGS.
 *
 * Keeps developer options, USB debugging (adb_enabled), Wi-Fi sleep policy, and
 * ADB authorization timeout enforced across boot, wake, and Wi-Fi reconnects,
 * and reports live TCP/IP port 5555 availability.
 */
public final class AdbRecoveryManager {

    public static final String TAG = "XrWirelessAdb";
    public static final String ACTION_STATUS_UPDATED = "com.xr.wirelessadb.STATUS_UPDATED";
    public static final int DEFAULT_ADB_PORT = 5555;

    private static final String PREFS_NAME = "xr_wireless_adb_prefs";
    private static final String KEY_GUARD_ENABLED = "guard_enabled";
    private static final String KEY_TRY_ADB_WIFI = "try_adb_wifi";
    private static final String KEY_EVENT_LOG = "event_log";
    private static final String KEY_LAST_TRIGGER = "last_trigger";
    private static final String KEY_LAST_RECOVERY_MS = "last_recovery_ms";
    private static final int MAX_LOG_LINES = 25;

    private static final String SETTING_ADB_WIFI_ENABLED = "adb_wifi_enabled";
    private static final String SETTING_ADB_ALLOWED_CONNECTION_TIME = "adb_allowed_connection_time";
    private static final String SETTING_WIFI_SLEEP_POLICY = "wifi_sleep_policy";
    private static final int WIFI_SLEEP_POLICY_NEVER = 2;

    private AdbRecoveryManager() {}

    public static final class StatusSnapshot {
        public final boolean hasWriteSecureSettings;
        public final boolean guardEnabled;
        public final boolean tryAdbWifi;
        public final boolean devSettingsEnabled;
        public final boolean adbEnabled;
        public final boolean adbWifiEnabled;
        public final long adbAllowedConnectionTime;
        public final int wifiSleepPolicy;
        public final String serviceTcpPort;
        public final String persistTcpPort;
        public final boolean port5555Listening;
        public final String wifiIp;
        public final String lastTrigger;
        public final long lastRecoveryMs;

        public StatusSnapshot(
                boolean hasWriteSecureSettings,
                boolean guardEnabled,
                boolean tryAdbWifi,
                boolean devSettingsEnabled,
                boolean adbEnabled,
                boolean adbWifiEnabled,
                long adbAllowedConnectionTime,
                int wifiSleepPolicy,
                String serviceTcpPort,
                String persistTcpPort,
                boolean port5555Listening,
                String wifiIp,
                String lastTrigger,
                long lastRecoveryMs) {
            this.hasWriteSecureSettings = hasWriteSecureSettings;
            this.guardEnabled = guardEnabled;
            this.tryAdbWifi = tryAdbWifi;
            this.devSettingsEnabled = devSettingsEnabled;
            this.adbEnabled = adbEnabled;
            this.adbWifiEnabled = adbWifiEnabled;
            this.adbAllowedConnectionTime = adbAllowedConnectionTime;
            this.wifiSleepPolicy = wifiSleepPolicy;
            this.serviceTcpPort = serviceTcpPort;
            this.persistTcpPort = persistTcpPort;
            this.port5555Listening = port5555Listening;
            this.wifiIp = wifiIp;
            this.lastTrigger = lastTrigger;
            this.lastRecoveryMs = lastRecoveryMs;
        }

        public int activeTcpPort() {
            try {
                if (serviceTcpPort != null && !serviceTcpPort.isEmpty()) {
                    int p = Integer.parseInt(serviceTcpPort.trim());
                    if (p > 0) return p;
                }
            } catch (NumberFormatException ignored) {}
            try {
                if (persistTcpPort != null && !persistTcpPort.isEmpty()) {
                    int p = Integer.parseInt(persistTcpPort.trim());
                    if (p > 0) return p;
                }
            } catch (NumberFormatException ignored) {}
            return port5555Listening ? DEFAULT_ADB_PORT : -1;
        }
    }

    public static SharedPreferences getPrefs(Context context) {
        Context storageContext = context.createDeviceProtectedStorageContext();
        return storageContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isGuardEnabled(Context context) {
        return getPrefs(context).getBoolean(KEY_GUARD_ENABLED, true);
    }

    public static void setGuardEnabled(Context context, boolean enabled) {
        getPrefs(context).edit().putBoolean(KEY_GUARD_ENABLED, enabled).apply();
    }

    public static boolean isTryAdbWifiEnabled(Context context) {
        return getPrefs(context).getBoolean(KEY_TRY_ADB_WIFI, false);
    }

    public static void setTryAdbWifiEnabled(Context context, boolean enabled) {
        getPrefs(context).edit().putBoolean(KEY_TRY_ADB_WIFI, enabled).apply();
    }

    public static boolean hasWriteSecureSettings(Context context) {
        return context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Applies all WRITE_SECURE_SETTINGS recovery policies synchronously.
     * Safe to call from BroadcastReceivers, Services, JobService, or UI.
     */
    public static synchronized boolean enforce(Context context, String trigger) {
        Context appCtx = context.getApplicationContext();
        if (!isGuardEnabled(appCtx) && !"manual".equals(trigger)) {
            appendLog(appCtx, trigger + ": skipped (guard disabled)");
            return false;
        }

        if (!hasWriteSecureSettings(appCtx)) {
            appendLog(appCtx, trigger + ": missing WRITE_SECURE_SETTINGS");
            notifyStatusUpdated(appCtx);
            return false;
        }

        ContentResolver cr = appCtx.getContentResolver();
        List<String> changed = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        // 1. Developer Options
        enforceGlobalInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1, "dev_opts", changed, errors);

        // 2. USB Debugging (adb_enabled)
        enforceGlobalInt(cr, Settings.Global.ADB_ENABLED, 1, "adb_enabled", changed, errors);

        // 3. Disable 7-day ADB authorization auto-revocation
        enforceGlobalLong(cr, SETTING_ADB_ALLOWED_CONNECTION_TIME, 0L, "adb_auth_never_expire", changed, errors);

        // 4. Keep Wi-Fi awake during sleep
        enforceGlobalInt(cr, SETTING_WIFI_SLEEP_POLICY, WIFI_SLEEP_POLICY_NEVER, "wifi_never_sleep", changed, errors);

        // 5. Optional Android 11+ Wireless Debugging toggle (TLS)
        if (isTryAdbWifiEnabled(appCtx)) {
            enforceGlobalInt(cr, SETTING_ADB_WIFI_ENABLED, 1, "adb_wifi", changed, errors);
        }

        String tcpPort = readSystemProperty("service.adb.tcp.port");
        String portNote = (tcpPort != null && !tcpPort.isEmpty() && !"-1".equals(tcpPort))
                ? "tcp:" + tcpPort
                : "tcp:inactive";

        StringBuilder summary = new StringBuilder();
        summary.append(trigger).append(" -> ");
        if (!changed.isEmpty()) {
            summary.append("restored[").append(join(changed, ",")).append("]");
        } else {
            summary.append("ok");
        }
        summary.append(" (").append(portNote).append(")");
        if (!errors.isEmpty()) {
            summary.append(" err[").append(join(errors, ",")).append("]");
        }

        getPrefs(appCtx).edit()
                .putString(KEY_LAST_TRIGGER, trigger)
                .putLong(KEY_LAST_RECOVERY_MS, System.currentTimeMillis())
                .apply();

        appendLog(appCtx, summary.toString());
        Log.i(TAG, summary.toString());
        notifyStatusUpdated(appCtx);
        return errors.isEmpty();
    }

    private static void enforceGlobalInt(
            ContentResolver cr,
            String key,
            int desired,
            String label,
            List<String> changed,
            List<String> errors) {
        try {
            int current = Settings.Global.getInt(cr, key, Integer.MIN_VALUE);
            if (current != desired) {
                boolean ok = Settings.Global.putInt(cr, key, desired);
                if (ok) {
                    changed.add(label);
                } else {
                    errors.add(label + "=false");
                }
            }
        } catch (Throwable t) {
            errors.add(label + ":" + t.getClass().getSimpleName());
            Log.w(TAG, "Failed setting " + key, t);
        }
    }

    private static void enforceGlobalLong(
            ContentResolver cr,
            String key,
            long desired,
            String label,
            List<String> changed,
            List<String> errors) {
        try {
            long current = Settings.Global.getLong(cr, key, Long.MIN_VALUE);
            if (current != desired) {
                boolean ok = Settings.Global.putLong(cr, key, desired);
                if (ok) {
                    changed.add(label);
                } else {
                    errors.add(label + "=false");
                }
            }
        } catch (Throwable t) {
            errors.add(label + ":" + t.getClass().getSimpleName());
            Log.w(TAG, "Failed setting " + key, t);
        }
    }

    /**
     * Collects a full status snapshot. Call from a background thread when
     * probeSocket=true so loopback socket checks never block the UI thread.
     */
    public static StatusSnapshot inspect(Context context, boolean probeSocket) {
        Context appCtx = context.getApplicationContext();
        ContentResolver cr = appCtx.getContentResolver();
        SharedPreferences prefs = getPrefs(appCtx);

        boolean hasPerm = hasWriteSecureSettings(appCtx);
        boolean guardEnabled = prefs.getBoolean(KEY_GUARD_ENABLED, true);
        boolean tryAdbWifi = prefs.getBoolean(KEY_TRY_ADB_WIFI, false);
        boolean devSettings = Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
        boolean adbEnabled = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1;
        boolean adbWifi = Settings.Global.getInt(cr, SETTING_ADB_WIFI_ENABLED, 0) == 1;
        long authTime = Settings.Global.getLong(cr, SETTING_ADB_ALLOWED_CONNECTION_TIME, -1L);
        int wifiSleep = Settings.Global.getInt(cr, SETTING_WIFI_SLEEP_POLICY, -1);

        String servicePort = readSystemProperty("service.adb.tcp.port");
        String persistPort = readSystemProperty("persist.adb.tcp.port");
        int portToProbe = DEFAULT_ADB_PORT;
        try {
            if (servicePort != null && !servicePort.isEmpty()) {
                int p = Integer.parseInt(servicePort.trim());
                if (p > 0) portToProbe = p;
            }
        } catch (NumberFormatException ignored) {}

        boolean listening = probeSocket && isTcpPortListening(portToProbe);
        String wifiIp = getWifiIpv4Address(appCtx);
        String lastTrigger = prefs.getString(KEY_LAST_TRIGGER, "none");
        long lastRecoveryMs = prefs.getLong(KEY_LAST_RECOVERY_MS, 0L);

        return new StatusSnapshot(
                hasPerm,
                guardEnabled,
                tryAdbWifi,
                devSettings,
                adbEnabled,
                adbWifi,
                authTime,
                wifiSleep,
                servicePort,
                persistPort,
                listening,
                wifiIp,
                lastTrigger,
                lastRecoveryMs);
    }

    public static String readSystemProperty(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object val = get.invoke(null, key, "");
            if (val != null) {
                String s = val.toString().trim();
                if (!s.isEmpty()) return s;
            }
        } catch (Throwable ignored) {
            // Fall back to getprop binary below.
        }
        Process p = null;
        try {
            p = new ProcessBuilder("getprop", key).redirectErrorStream(true).start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line = br.readLine();
                return line != null ? line.trim() : "";
            }
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (p != null) p.destroy();
        }
    }

    public static boolean isTcpPortListening(int port) {
        if (port <= 0) return false;
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 250);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getWifiIpv4Address(Context context) {
        try {
            ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
            if (cm != null) {
                Network active = cm.getActiveNetwork();
                if (active != null) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        LinkProperties lp = cm.getLinkProperties(active);
                        if (lp != null) {
                            for (LinkAddress la : lp.getLinkAddresses()) {
                                InetAddress addr = la.getAddress();
                                if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                                    return addr.getHostAddress();
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName();
                if (name == null || (!name.startsWith("wlan") && !name.startsWith("eth"))) continue;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static synchronized void appendLog(Context context, String message) {
        SharedPreferences prefs = getPrefs(context);
        String existing = prefs.getString(KEY_EVENT_LOG, "");
        String timestamp = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String newLine = "[" + timestamp + "] " + message;

        List<String> lines = new ArrayList<>();
        lines.add(newLine);
        if (existing != null && !existing.isEmpty()) {
            String[] old = existing.split("\n");
            for (int i = 0; i < old.length && lines.size() < MAX_LOG_LINES; i++) {
                if (!old[i].isEmpty()) {
                    lines.add(old[i]);
                }
            }
        }
        prefs.edit().putString(KEY_EVENT_LOG, join(lines, "\n")).apply();
    }

    public static String getEventLog(Context context) {
        String log = getPrefs(context).getString(KEY_EVENT_LOG, "");
        return (log == null || log.isEmpty()) ? "No recovery events recorded yet." : log;
    }

    public static void clearEventLog(Context context) {
        getPrefs(context).edit().remove(KEY_EVENT_LOG).apply();
        notifyStatusUpdated(context);
    }

    private static void notifyStatusUpdated(Context context) {
        Intent i = new Intent(ACTION_STATUS_UPDATED);
        i.setPackage(context.getPackageName());
        context.sendBroadcast(i);
    }

    private static String join(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(items.get(i));
        }
        return sb.toString();
    }
}
