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
    private static final String MSG_CHANNEL_ID = "new_message_channel";
    private static final int SERVICE_NOTIF_ID = 1001;

    private WebView bgWebView;
    private Handler handler;
    private Runnable checkRunnable;
    private PowerManager.WakeLock wakeLock;
    private boolean isPageLoaded = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannels();

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LxLudoInbox::WatcherLock");
            wakeLock.acquire();
        }

        bgWebView = new WebView(getApplicationContext());
        WebSettings settings = bgWebView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(bgWebView, true);

        bgWebView.addJavascriptInterface(new BgBridge(), "AndroidBgBridge");
        bgWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                isPageLoaded = true;
            }
        });

        bgWebView.loadUrl(MainActivity.INBOX_URL);

        handler = new Handler(Looper.getMainLooper());
        checkRunnable = new Runnable() {
            @Override
            public void run() {
                if (isPageLoaded && bgWebView != null) {
                    bgWebView.onResume();
                    bgWebView.resumeTimers();
                    injectCheckScript();
                }
                handler.postDelayed(this, 5000);
            }
        };
        handler.postDelayed(checkRunnable, 5000);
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
        String js =
            "(function() {" +
            "   window.lastTopSig = window.lastTopSig || '';" +
            "   let items = document.querySelectorAll('div, li, a');" +
            "   for (let el of items) {" +
            "       let text = el.innerText || '';" +
            "       if (text.includes('ID:') && text.length < 250) {" +
            "           let lines = text.split('\\n').map(s => s.trim()).filter(Boolean);" +
            "           if (lines.length >= 3) {" +
            "               let sender = lines[0];" +
            "               let preview = lines[2];" +
            "               let sig = sender + '|' + preview;" +
            "               if (window.lastTopSig !== '' && window.lastTopSig !== sig && !preview.startsWith('You:')) {" +
            "                   AndroidBgBridge.onNewMessage(sender, preview);" +
            "               }" +
            "               window.lastTopSig = sig;" +
            "               break;" +
            "           }" +
            "       }" +
            "   }" +
            "})();";
        bgWebView.evaluateJavascript(js, null);
    }

    public class BgBridge {
        @JavascriptInterface
        public void onNewMessage(String sender, String message) {
            handler.post(() -> showNewMessageNotification(sender, message));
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
                this, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder builder = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, MSG_CHANNEL_ID)
                : new Notification.Builder(this);

        builder.setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle(sender)
                .setContentText(message)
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
            manager.createNotificationChannel(msgChannel);
        }
    }

    @Override
    public void onDestroy() {
        if (handler != null && checkRunnable != null) {
            handler.removeCallbacks(checkRunnable);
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
