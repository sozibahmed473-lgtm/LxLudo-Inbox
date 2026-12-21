package com.lxludo.inboxnotifier;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.RingtoneManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

public class InboxWatcherService extends Service {

    private static final String SERVICE_CHANNEL_ID = "inbox_service_channel";
    private static final String MSG_CHANNEL_ID = "new_message_channel_v2";
    private static final int SERVICE_NOTIF_ID = 1001;

    private WebView bgWebView;
    private Handler handler;
    private Runnable refreshRunnable;
    private PowerManager.WakeLock wakeLock;
    private boolean loginAlertSent = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannels();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            WebView.enableSlowWholeDocumentDraw();
        }

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LxLudoInbox::WatcherLock");
            wakeLock.acquire();
        }

        bgWebView = new WebView(getApplicationContext());
        bgWebView.layout(0, 0, 1080, 1920);

        WebSettings settings = bgWebView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(bgWebView, true);

        bgWebView.addJavascriptInterface(new BgBridge(), "AndroidBgBridge");
        bgWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (MainActivity.isAppInForeground) return;

                if (url != null && url.contains("login")) {
                    if (!loginAlertSent) {
                        loginAlertSent = true;
                        showNewMessageNotification("লগইন প্রয়োজন", "নোটিফিকেশন পেতে অ্যাপ ওপেন করে Ubaily-তে লগইন করুন।");
                    }
                    return;
                }
                loginAlertSent = false;
                handler.postDelayed(() -> injectCheckScript(), 4000);
            }
        });

        handler = new Handler(Looper.getMainLooper());
        if (!MainActivity.isAppInForeground) {
            bgWebView.loadUrl(MainActivity.INBOX_URL);
        }

        refreshRunnable = new Runnable() {
            @Override
            public void run() {
                // আপনি অ্যাপের ভেতরে থাকলে ব্যাকগ্রাউন্ড সার্ভিস রিলোড করবে না
                if (!MainActivity.isAppInForeground && bgWebView != null) {
                    bgWebView.onResume();
                    bgWebView.resumeTimers();
                    bgWebView.loadUrl(MainActivity.INBOX_URL);
                }
                handler.postDelayed(this, 15000);
            }
        };
        handler.postDelayed(refreshRunnable, 15000);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification notification = buildServiceNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(SERVICE_NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
        } else {
            startForeground(SERVICE_NOTIF_ID, notification);
        }
        return START_STICKY;
    }

    private void injectCheckScript() {
        if (MainActivity.isAppInForeground) return;

        String js =
            "(function() {" +
            "   let items = document.querySelectorAll('div, li, a');" +
            "   let batch = [];" +
            "   let seenInLoop = new Set();" +
            "   for (let el of items) {" +
            "       let t = (el.innerText || '').trim();" +
            "       if (t.includes('ID:') && (t.includes('AI Off') || t.includes('AI On')) && t.length > 15 && t.length < 300) {" +
            "           let lines = t.split('\\n').map(s => s.trim()).filter(s => s.length > 0);" +
            "           let clean = lines.filter(l => " +
            "               !l.startsWith('ID:') && " +
            "               l !== 'AI Off' && " +
            "               l !== 'AI On' && " +
            "               !/^\\d{1,2}:\\d{2}(\\s?[AP]M)?$/i.test(l) && " +
            "               !/^[●•]?\\s*\\d+[smhd](\\s+\\d+[smhd])?$/i.test(l) && " +
            "               l !== '●' && l !== '•'" +
            "           );" +
            "           if (clean.length >= 2) {" +
            "               let pair = clean[0] + '|||' + clean[1];" +
            "               if (!seenInLoop.has(pair)) {" +
            "                   seenInLoop.add(pair);" +
            "                   batch.push(pair);" +
            "                   if (batch.length >= 10) break;" +
            "               }" +
            "           }" +
            "       }" +
            "   }" +
            "   if (batch.length > 0) {" +
            "       AndroidBgBridge.onInboxScanned(batch.join('@@@'));" +
            "   }" +
            "})();";
        bgWebView.evaluateJavascript(js, null);
    }

    public class BgBridge {
        @JavascriptInterface
        public void onInboxScanned(String rawBatch) {
            if (MainActivity.isAppInForeground) return;

            String[] newMsg = MainActivity.checkNewMessageBatch(InboxWatcherService.this, rawBatch);
            if (newMsg != null) {
                handler.post(() -> showNewMessageNotification(newMsg[0], newMsg[1]));
            }
        }
    }

    private Notification buildServiceNotification() {
        Intent intent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this, 0, intent, PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder builder = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, SERVICE_CHANNEL_ID)
                : new Notification.Builder(this);

        return builder.setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Lx Ludo Inbox Active")
                .setContentText("নতুন মেসেজের জন্য ব্যাকগ্রাউন্ডে চেক চলছে...")
                .setOngoing(true)
                .setContentIntent(pendingIntent)
                .build();
    }

    private void showNewMessageNotification(String sender, String message) {
        Intent intent = new Intent(this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this, (int) System.currentTimeMillis(), intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder builder = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, MSG_CHANNEL_ID)
                : new Notification.Builder(this);

        builder.setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle(sender)
                .setContentText(message)
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
                .setVibrate(new long[]{0, 300, 200, 300})
                .setAutoCancel(true)
                .setContentIntent(pendingIntent);

        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify((int) System.currentTimeMillis(), builder.build());
        }
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager == null) return;

            NotificationChannel serviceChannel = new NotificationChannel(
                    SERVICE_CHANNEL_ID,
                    "Background Monitor",
                    NotificationManager.IMPORTANCE_LOW
            );
            manager.createNotificationChannel(serviceChannel);

            NotificationChannel msgChannel = new NotificationChannel(
                    MSG_CHANNEL_ID,
                    "New Inbox Messages",
                    NotificationManager.IMPORTANCE_HIGH
            );
            msgChannel.enableVibration(true);
            manager.createNotificationChannel(msgChannel);
        }
    }

    @Override
    public void onDestroy() {
        if (handler != null && refreshRunnable != null) {
            handler.removeCallbacks(refreshRunnable);
        }
        if (bgWebView != null) {
            bgWebView.destroy();
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
