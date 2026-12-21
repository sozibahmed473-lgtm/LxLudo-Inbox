package com.lxludo.inboxnotifier;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity {

    public static final String INBOX_URL = "https://inbox.ubaily.com/store/lx-ludo";
    private static final String PREFS_NAME = "InboxWatcherPrefs";

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;

    private final ActivityResultLauncher<Intent> fileChooserLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (filePathCallback == null) return;
                Uri[] results = null;
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    String dataString = result.getData().getDataString();
                    if (dataString != null) {
                        results = new Uri[]{Uri.parse(dataString)};
                    }
                }
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            });

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        requestNotificationPermission();

        webView = findViewById(R.id.webView);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        webView.addJavascriptInterface(new ForegroundBridge(), "AndroidFgBridge");

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                Intent intent = params.createIntent();
                try {
                    fileChooserLauncher.launch(intent);
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.contains("ubaily.com")) {
                    return false;
                }
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                startActivity(intent);
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                cookieManager.flush();
                if (url != null && !url.contains("login")) {
                    injectLiveWatcher();
                    startWatcherService();
                }
            }
        });

        webView.loadUrl(INBOX_URL);
    }

    private void injectLiveWatcher() {
        String js =
            "(function() {" +
            "   if (window.fgWatcherStarted) return;" +
            "   window.fgWatcherStarted = true;" +
            "   function scanInbox() {" +
            "       let items = document.querySelectorAll('div, li, a');" +
            "       for (let el of items) {" +
            "           let t = (el.innerText || '').trim();" +
            "           if (t.includes('ID:') && t.length > 15 && t.length < 300) {" +
            "               let lines = t.split('\\n').map(s => s.trim()).filter(s => s.length > 0);" +
            "               let clean = lines.filter(l => " +
            "                   !l.startsWith('ID:') && " +
            "                   l !== 'AI Off' && " +
            "                   l !== 'AI On' && " +
            "                   !/^\\d{1,2}:\\d{2}(\\s?[AP]M)?$/i.test(l) && " +
            "                   !/^[●•]?\\s*\\d+[smhd](\\s+\\d+[smhd])?$/i.test(l) && " +
            "                   l !== '●' && l !== '•'" +
            "               );" +
            "               if (clean.length >= 2) {" +
            "                   AndroidFgBridge.onCheckResult(clean[0], clean[1]);" +
            "                   return;" +
            "               }" +
            "           }" +
            "       }" +
            "   }" +
            "   setInterval(scanInbox, 1000);" +
            "})();";
        webView.evaluateJavascript(js, null);
    }

    public class ForegroundBridge {
        @JavascriptInterface
        public void onCheckResult(String sender, String message) {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            String lastSig = prefs.getString("last_sig", "");
            String currentSig = sender + "|" + message;

            if (lastSig.isEmpty()) {
                prefs.edit().putString("last_sig", currentSig).apply();
                return;
            }

            if (!currentSig.equals(lastSig)) {
                prefs.edit().putString("last_sig", currentSig).apply();
                if (!message.startsWith("You:")) {
                    runOnUiThread(() -> playNotificationSound());
                }
            }
        }
    }

    // পপ-আপ ব্যানার ছাড়াই শুধু ফোনের ডিফল্ট নোটিফিকেশন সাউন্ড বাজাবে
    private void playNotificationSound() {
        try {
            Uri notificationUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            Ringtone ringtone = RingtoneManager.getRingtone(getApplicationContext(), notificationUri);
            if (ringtone != null) {
                ringtone.play();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
        startWatcherService();
    }

    private void startWatcherService() {
        Intent serviceIntent = new Intent(this, InboxWatcherService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
