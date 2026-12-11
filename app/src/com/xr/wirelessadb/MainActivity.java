package com.xr.wirelessadb;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight, zero-dependency spatial/2D status & control dashboard for Pico Space Pro.
 */
public final class MainActivity extends Activity {

    private static final int COLOR_BG = 0xFF0E1117;
    private static final int COLOR_CARD = 0xFF161B22;
    private static final int COLOR_BORDER = 0xFF30363D;
    private static final int COLOR_TEXT = 0xFFF0F6FC;
    private static final int COLOR_MUTED = 0xFF8B949E;
    private static final int COLOR_OK = 0xFF22C55E;
    private static final int COLOR_WARN = 0xFFF59E0B;
    private static final int COLOR_ERR = 0xFFEF4444;
    private static final int COLOR_ACCENT = 0xFF38BDF8;

    private ExecutorService executor;
    private TextView tvHeadline;
    private TextView tvConnectCmd;
    private TextView tvPermStatus;
    private TextView tvAdbStatus;
    private TextView tvTcpStatus;
    private TextView tvWifiPolicyStatus;
    private TextView tvServiceStatus;
    private TextView tvNotes;
    private TextView tvLog;
    private Switch swGuard;
    private Switch swAdbWifi;
    private boolean updatingSwitches = false;

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshAsync();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        executor = Executors.newSingleThreadExecutor();
        buildUi();

        if (AdbRecoveryManager.isGuardEnabled(this)) {
            RecoveryJobService.scheduleAll(this);
            KeepAliveService.startSafe(this, "app_launch");
        }
        refreshAsync();
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(AdbRecoveryManager.ACTION_STATUS_UPDATED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(statusReceiver, filter);
        }
        refreshAsync();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(statusReceiver);
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onDestroy() {
        if (executor != null) {
            executor.shutdownNow();
        }
        super.onDestroy();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(COLOR_BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        // Header
        TextView title = new TextView(this);
        title.setText("XR Wireless ADB");
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText(Build.MANUFACTURER + " " + Build.MODEL + " • Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        subtitle.setTextColor(COLOR_MUTED);
        subtitle.setTextSize(13);
        subtitle.setPadding(0, dp(4), 0, dp(16));
        root.addView(subtitle);

        // Hero connection card
        LinearLayout heroCard = createCard(root);
        tvHeadline = new TextView(this);
        tvHeadline.setText("Checking wireless ADB status...");
        tvHeadline.setTextColor(COLOR_TEXT);
        tvHeadline.setTextSize(16);
        tvHeadline.setTypeface(Typeface.DEFAULT_BOLD);
        heroCard.addView(tvHeadline);

        tvConnectCmd = new TextView(this);
        tvConnectCmd.setText("adb connect ...:5555");
        tvConnectCmd.setTextColor(COLOR_ACCENT);
        tvConnectCmd.setTextSize(16);
        tvConnectCmd.setTypeface(Typeface.MONOSPACE);
        tvConnectCmd.setPadding(0, dp(8), 0, 0);
        tvConnectCmd.setTextIsSelectable(true);
        heroCard.addView(tvConnectCmd);

        // Status details card
        LinearLayout statusCard = createCard(root);
        addSectionTitle(statusCard, "Status");
        tvPermStatus = addStatusRow(statusCard);
        tvAdbStatus = addStatusRow(statusCard);
        tvTcpStatus = addStatusRow(statusCard);
        tvWifiPolicyStatus = addStatusRow(statusCard);
        tvServiceStatus = addStatusRow(statusCard);

        // Controls card
        LinearLayout controlCard = createCard(root);
        addSectionTitle(controlCard, "Controls");

        swGuard = createToggleRow(controlCard, "Auto-recover on boot, wake & Wi-Fi reconnect");
        swGuard.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingSwitches) return;
            AdbRecoveryManager.setGuardEnabled(this, isChecked);
            if (isChecked) {
                RecoveryJobService.scheduleAll(this);
                KeepAliveService.startSafe(this, "guard_enabled");
            } else {
                RecoveryJobService.cancelAll(this);
                KeepAliveService.stop(this);
            }
            refreshAsync();
        });

        swAdbWifi = createToggleRow(controlCard, "Also request Android TLS Wireless Debugging (adb_wifi_enabled)");
        swAdbWifi.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingSwitches) return;
            AdbRecoveryManager.setTryAdbWifiEnabled(this, isChecked);
            if (isChecked) {
                triggerManualRecover("toggle_adb_wifi");
            } else {
                refreshAsync();
            }
        });

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, dp(12), 0, 0);
        controlCard.addView(btnRow);

        Button btnRecover = createButton("Recover Now", COLOR_ACCENT, 0xFF0B1117);
        btnRecover.setOnClickListener(v -> triggerManualRecover("manual"));
        btnRow.addView(btnRecover, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        View spacer = new View(this);
        btnRow.addView(spacer, new LinearLayout.LayoutParams(dp(10), 1));

        Button btnRefresh = createButton("Refresh", 0xFF21262D, COLOR_TEXT);
        btnRefresh.setOnClickListener(v -> refreshAsync());
        btnRow.addView(btnRefresh, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Notes / provisioning guidance card
        LinearLayout noteCard = createCard(root);
        addSectionTitle(noteCard, "Provisioning & OS Notes");
        tvNotes = new TextView(this);
        tvNotes.setTextColor(COLOR_MUTED);
        tvNotes.setTextSize(12);
        tvNotes.setLineSpacing(dp(3), 1f);
        tvNotes.setTypeface(Typeface.MONOSPACE);
        tvNotes.setTextIsSelectable(true);
        noteCard.addView(tvNotes);

        // Event log card
        LinearLayout logCard = createCard(root);
        LinearLayout logHeader = new LinearLayout(this);
        logHeader.setOrientation(LinearLayout.HORIZONTAL);
        logHeader.setGravity(Gravity.CENTER_VERTICAL);
        logCard.addView(logHeader);

        TextView logTitle = new TextView(this);
        logTitle.setText("Recent Recovery Events");
        logTitle.setTextColor(COLOR_TEXT);
        logTitle.setTextSize(14);
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        logHeader.addView(logTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btnClear = createButton("Clear", 0xFF21262D, COLOR_MUTED);
        btnClear.setTextSize(12);
        btnClear.setPadding(dp(12), dp(6), dp(12), dp(6));
        btnClear.setOnClickListener(v -> {
            AdbRecoveryManager.clearEventLog(this);
            refreshAsync();
        });
        logHeader.addView(btnClear);

        tvLog = new TextView(this);
        tvLog.setTextColor(COLOR_MUTED);
        tvLog.setTextSize(12);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setPadding(0, dp(8), 0, 0);
        tvLog.setLineSpacing(dp(2), 1f);
        tvLog.setTextIsSelectable(true);
        logCard.addView(tvLog);

        setContentView(scroll);
    }

    private void triggerManualRecover(final String trigger) {
        if (executor == null || executor.isShutdown()) return;
        executor.execute(() -> {
            AdbRecoveryManager.enforce(MainActivity.this, trigger);
            if (AdbRecoveryManager.isGuardEnabled(MainActivity.this)) {
                KeepAliveService.startSafe(MainActivity.this, trigger);
            }
            AdbRecoveryManager.StatusSnapshot snap = AdbRecoveryManager.inspect(MainActivity.this, true);
            String logText = AdbRecoveryManager.getEventLog(MainActivity.this);
            runOnUiThread(() -> bindSnapshot(snap, logText));
        });
    }

    private void refreshAsync() {
        if (executor == null || executor.isShutdown()) return;
        executor.execute(() -> {
            AdbRecoveryManager.StatusSnapshot snap = AdbRecoveryManager.inspect(MainActivity.this, true);
            String logText = AdbRecoveryManager.getEventLog(MainActivity.this);
            runOnUiThread(() -> bindSnapshot(snap, logText));
        });
    }

    private void bindSnapshot(AdbRecoveryManager.StatusSnapshot s, String logText) {
        updatingSwitches = true;
        swGuard.setChecked(s.guardEnabled);
        swAdbWifi.setChecked(s.tryAdbWifi);
        updatingSwitches = false;

        int port = s.activeTcpPort();
        String ip = s.wifiIp != null ? s.wifiIp : "<headset-wifi-ip>";

        if (!s.hasWriteSecureSettings) {
            tvHeadline.setText("Provisioning required (missing WRITE_SECURE_SETTINGS)");
            tvHeadline.setTextColor(COLOR_ERR);
            tvConnectCmd.setText("Run ./provision.sh while connected via USB");
        } else if (s.port5555Listening && port > 0) {
            tvHeadline.setText("Wireless ADB Ready (TCP/" + port + " active)");
            tvHeadline.setTextColor(COLOR_OK);
            tvConnectCmd.setText("adb connect " + ip + ":" + port);
        } else if (port > 0) {
            tvHeadline.setText("ADB TCP/" + port + " configured (verifying listener)");
            tvHeadline.setTextColor(COLOR_WARN);
            tvConnectCmd.setText("adb connect " + ip + ":" + port);
        } else {
            tvHeadline.setText("USB Debugging Guarded • TCP/5555 not listening");
            tvHeadline.setTextColor(COLOR_WARN);
            tvConnectCmd.setText("Reconnect USB once after reboot: adb tcpip 5555");
        }

        setLine(tvPermStatus,
                "WRITE_SECURE_SETTINGS: " + (s.hasWriteSecureSettings ? "GRANTED" : "NOT GRANTED"),
                s.hasWriteSecureSettings ? COLOR_OK : COLOR_ERR);

        setLine(tvAdbStatus,
                "USB Debugging (adb_enabled): " + (s.adbEnabled ? "ON" : "OFF")
                        + "  |  Dev Options: " + (s.devSettingsEnabled ? "ON" : "OFF")
                        + "  |  TLS Wi-Fi ADB: " + (s.adbWifiEnabled ? "ON" : "OFF"),
                s.adbEnabled ? COLOR_OK : COLOR_ERR);

        String tcpDesc = (port > 0)
                ? "TCP/IP ADB Port: " + port + (s.port5555Listening ? " (LISTENING)" : " (prop set)")
                : "TCP/IP ADB Port: INACTIVE (service.adb.tcp.port empty)";
        setLine(tvTcpStatus, tcpDesc, s.port5555Listening ? COLOR_OK : COLOR_WARN);

        String authDesc = (s.adbAllowedConnectionTime == 0L) ? "never revoke" : (s.adbAllowedConnectionTime + "ms");
        String sleepDesc = (s.wifiSleepPolicy == 2) ? "never sleep" : String.valueOf(s.wifiSleepPolicy);
        setLine(tvWifiPolicyStatus,
                "Wi-Fi Sleep Policy: " + sleepDesc + "  |  ADB Auth Expiry: " + authDesc,
                (s.wifiSleepPolicy == 2 && s.adbAllowedConnectionTime == 0L) ? COLOR_OK : COLOR_MUTED);

        setLine(tvServiceStatus,
                "Background Guard: " + (KeepAliveService.isRunning() ? "RUNNING" : "IDLE (JobScheduler active)")
                        + "  |  Last trigger: " + s.lastTrigger,
                KeepAliveService.isRunning() ? COLOR_OK : COLOR_WARN);

        tvNotes.setText(
                "One-time USB setup:\n"
                        + "  adb shell pm grant com.xr.wirelessadb android.permission.WRITE_SECURE_SETTINGS\n"
                        + "  adb tcpip 5555\n\n"
                        + "Android " + Build.VERSION.RELEASE + " note: WRITE_SECURE_SETTINGS keeps adb_enabled,\n"
                        + "dev options, Wi-Fi sleep policy, and auth expiry active across wake & Wi-Fi\n"
                        + "reconnects. On non-rooted user builds (ro.debuggable=0), SELinux clears\n"
                        + "service.adb.tcp.port on full reboot; run adb tcpip 5555 once if rebooted.");

        tvLog.setText(logText);
    }

    private void setLine(TextView tv, String text, int color) {
        tv.setText(text);
        tv.setTextColor(color);
    }

    private LinearLayout createCard(LinearLayout parent) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        card.setPadding(p, p, p, p);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_CARD);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), COLOR_BORDER);
        card.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        parent.addView(card, lp);
        return card;
    }

    private void addSectionTitle(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COLOR_TEXT);
        tv.setTextSize(14);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, 0, 0, dp(8));
        parent.addView(tv);
    }

    private TextView addStatusRow(LinearLayout parent) {
        TextView tv = new TextView(this);
        tv.setTextSize(13);
        tv.setTextColor(COLOR_MUTED);
        tv.setPadding(0, dp(3), 0, dp(3));
        parent.addView(tv);
        return tv;
    }

    private Switch createToggleRow(LinearLayout parent, String label) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(COLOR_TEXT);
        sw.setTextSize(13);
        sw.setPadding(0, dp(6), 0, dp(6));
        parent.addView(sw);
        return sw;
    }

    private Button createButton(String text, int bgColor, int textColor) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextColor(textColor);
        btn.setAllCaps(false);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(8));
        btn.setBackground(bg);
        btn.setPadding(dp(14), dp(10), dp(14), dp(10));
        return btn;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
