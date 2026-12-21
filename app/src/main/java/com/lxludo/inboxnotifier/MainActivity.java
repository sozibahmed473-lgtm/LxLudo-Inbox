package com.lxludo.inboxnotifier;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;

public class MainActivity extends AppCompatActivity {

    public static final String INBOX_URL = "https://inbox.ubaily.com/store/lx-ludo";
    public static final String PREFS_NAME = "InboxWatcherPrefs_v3";
    public static boolean isAppInForeground = false;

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

        Button btnBlockManager = findViewById(R.id.btnBlockManager);
        btnBlockManager.setOnClickListener(v -> showBlockManagerDialog());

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
                    injectCustomScript();
                    syncBlockedListToWeb();
                    startWatcherService();
                }
            }
        });

        webView.loadUrl(INBOX_URL);
    }

    // ব্লক করা নাম বা ID-র তালিকা পড়া
    public static List<String> getBlockedList(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = prefs.getString("blocked_users", "");
        List<String> list = new ArrayList<>();
        if (!raw.isEmpty()) {
            for (String item : raw.split(";;;")) {
                if (!item.trim().isEmpty()) {
                    list.add(item.trim());
                }
            }
        }
        return list;
    }

    public static String getBlockedJsonArray(Context context) {
        JSONArray arr = new JSONArray();
        for (String item : getBlockedList(context)) {
            arr.put(item.toLowerCase());
        }
        return arr.toString();
    }

    private void saveBlockedList(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(";;;");
            sb.append(list.get(i));
        }
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString("blocked_users", sb.toString())
                .apply();
        syncBlockedListToWeb();
    }

    private void syncBlockedListToWeb() {
        if (webView != null) {
            String json = getBlockedJsonArray(this);
            webView.evaluateJavascript("window.appBlockedList = " + json + "; if (window.applyBlockFilter) window.applyBlockFilter();", null);
        }
    }

    // ব্লক ও আনব্লক করার পপ-আপ ডায়ালগ
    private void showBlockManagerDialog() {
        List<String> blockedList = getBlockedList(this);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(48, 32, 48, 16);

        TextView hint = new TextView(this);
        hint.setText("যাকে ব্লক করতে চান তার নাম অথবা ID নাম্বার লিখুন (যেমন: 8801354969666):");
        hint.setTextSize(13f);
        layout.addView(hint);

        final EditText input = new EditText(this);
        input.setHint("নাম বা ID লিখুন...");
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        layout.addView(input);

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle("কাস্টম ব্লক লিস্ট (" + blockedList.size() + ")");
        builder.setView(layout);

        if (!blockedList.isEmpty()) {
            String[] items = new String[blockedList.size()];
            for (int i = 0; i < blockedList.size(); i++) {
                items[i] = "❌  " + blockedList.get(i) + "  (Unblock করতে ট্যাপ করুন)";
            }
            builder.setItems(items, (dialog, which) -> {
                String removed = blockedList.remove(which);
                saveBlockedList(blockedList);
                Toast.makeText(this, removed + " আনব্লক করা হয়েছে", Toast.LENGTH_SHORT).show();
            });
        }

        builder.setPositiveButton("Block করুন", (dialog, which) -> {
            String target = input.getText().toString().trim();
            if (!target.isEmpty()) {
                if (!blockedList.contains(target)) {
                    blockedList.add(0, target);
                    saveBlockedList(blockedList);
                    Toast.makeText(this, target + " ব্লক করা হয়েছে", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "এটি আগেই ব্লক লিস্টে আছে", Toast.LENGTH_SHORT).show();
                }
            }
        });

        builder.setNegativeButton("বন্ধ করুন", null);
        builder.show();
    }

    private void injectCustomScript() {
        String initialBlockedJson = getBlockedJsonArray(this);
        String js =
            "(function() {" +
            "   window.appBlockedList = " + initialBlockedJson + ";" +
            "   function hideTopBars() {" +
            "       let allEls = document.querySelectorAll('div, nav, header, section');" +
            "       for (let el of allEls) {" +
            "           if (el.dataset.hiddenByApp) continue;" +
            "           let txt = (el.innerText || '').trim();" +
            "           let rect = el.getBoundingClientRect();" +
            "           if (rect.height > 25 && rect.height < 85 && rect.width > 250) {" +
            "               let isFirstBar = txt.includes('All messages') && txt.includes('Ubaily AI') && !txt.includes('Unread');" +
            "               let isSecondBar = txt.includes('Broadcast') && txt.includes('Audience') && !txt.includes('Unread');" +
            "               if (isFirstBar || isSecondBar) {" +
            "                   el.style.setProperty('display', 'none', 'important');" +
            "                   el.dataset.hiddenByApp = 'true';" +
            "               }" +
            "           }" +
            "       }" +
            "   }" +
            "   window.applyBlockFilter = function() {" +
            "       let bList = window.appBlockedList || [];" +
            "       let items = document.querySelectorAll('div, li, a');" +
            "       for (let el of items) {" +
            "           let t = (el.innerText || '').trim();" +
            "           if (t.includes('ID:') && (t.includes('AI Off') || t.includes('AI On')) && t.length > 15 && t.length < 300) {" +
            "               let lower = t.toLowerCase();" +
            "               let isBlocked = bList.some(b => b && lower.includes(b));" +
            "               if (isBlocked) {" +
            "                   el.style.setProperty('display', 'none', 'important');" +
            "                   el.dataset.blockedChat = 'true';" +
            "               } else if (el.dataset.blockedChat === 'true') {" +
            "                   el.style.removeProperty('display');" +
            "                   delete el.dataset.blockedChat;" +
            "               }" +
            "           }" +
            "       }" +
            "   };" +
            "   hideTopBars();" +
            "   window.applyBlockFilter();" +
            "   if (!window.barObserver) {" +
            "       window.barObserver = new MutationObserver(function() { hideTopBars(); window.applyBlockFilter(); });" +
            "       window.barObserver.observe(document.body, { childList: true, subtree: true });" +
            "   }" +
            "   if (window.fgWatcherStarted) return;" +
            "   window.fgWatcherStarted = true;" +
            "   function scanInbox() {" +
            "       hideTopBars();" +
            "       window.applyBlockFilter();" +
            "       let bList = window.appBlockedList || [];" +
            "       let bodyTxt = document.body.innerText || '';" +
            "       let allMatch = bodyTxt.match(/All\\s*(\\d+)/i);" +
            "       let unreadMatch = bodyTxt.match(/Unread\\s*(\\d+)/i);" +
            "       let awaitingMatch = bodyTxt.match(/Awaiting\\s*(\\d+)/i);" +
            "       let counts = (allMatch ? allMatch[1] : '-') + ':' + (unreadMatch ? unreadMatch[1] : '-') + ':' + (awaitingMatch ? awaitingMatch[1] : '-');" +
            "       let items = document.querySelectorAll('div, li, a');" +
            "       let batch = [];" +
            "       let seenInLoop = new Set();" +
            "       let hasBlockedTop = false;" +
            "       let cardIndex = 0;" +
            "       for (let el of items) {" +
            "           let t = (el.innerText || '').trim();" +
            "           if (t.includes('ID:') && (t.includes('AI Off') || t.includes('AI On')) && t.length > 15 && t.length < 300) {" +
            "               let lower = t.toLowerCase();" +
            "               let isBlocked = bList.some(b => b && lower.includes(b));" +
            "               if (isBlocked) {" +
            "                   if (cardIndex === 0) hasBlockedTop = true;" +
            "                   cardIndex++;" +
            "                   continue;" +
            "               }" +
            "               cardIndex++;" +
            "               let lines = t.split('\\n').map(s => s.trim()).filter(s => s.length > 0);" +
            "               let isFresh = lines.some(l => /^(Just now|[●•]?\\s*0m|[●•]?\\s*1m)$/i.test(l));" +
            "               let clean = lines.filter(l => " +
            "                   !l.startsWith('ID:') && " +
            "                   l !== 'AI Off' && " +
            "                   l !== 'AI On' && " +
            "                   !/^\\d{1,2}:\\d{2}(\\s?[AP]M)?$/i.test(l) && " +
            "                   !/^[●•]?\\s*\\d+[smhd](\\s+\\d+[smhd])?$/i.test(l) && " +
            "                   !/^(Just now|Yesterday)$/i.test(l) && " +
            "                   l !== '●' && l !== '•'" +
            "               );" +
            "               if (clean.length >= 2) {" +
            "                   let pair = clean[0] + '|||' + clean[1] + '|||' + (isFresh ? 'NEW' : 'OLD');" +
            "                   if (!seenInLoop.has(pair)) {" +
            "                       seenInLoop.add(pair);" +
            "                       batch.push(pair);" +
            "                       if (batch.length >= 10) break;" +
            "                   }" +
            "               }" +
            "           }" +
            "       }" +
            "       AndroidFgBridge.onInboxScanned(counts, batch.join('@@@'), hasBlockedTop);" +
            "   }" +
            "   setInterval(scanInbox, 1500);" +
            "})();";
        webView.evaluateJavascript(js, null);
    }

    public static synchronized String[] checkNewMessageBatch(Context context, String counts, String rawBatch, boolean hasBlockedTop) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean wasInitialized = prefs.getBoolean("history_initialized", false);
        String historyStr = prefs.getString("seen_history", "");
        String lastCounts = prefs.getString("last_counts", "");
        List<String> blockedList = getBlockedList(context);

        List<String> history = new ArrayList<>();
        if (!historyStr.isEmpty()) {
            history.addAll(Arrays.asList(historyStr.split(";;;")));
        }

        String[] newMsgResult = null;
        boolean changed = false;

        if (rawBatch != null && !rawBatch.isEmpty()) {
            String[] pairs = rawBatch.split("@@@");
            for (String pair : pairs) {
                String[] parts = pair.split("\\|\\|\\|", 3);
                if (parts.length < 2) continue;

                String sender = parts[0].trim();
                String message = parts[1].trim();
                String freshness = parts.length == 3 ? parts[2].trim() : "OLD";
                if (sender.isEmpty() || message.isEmpty()) continue;

                // ব্লক লিস্টে থাকলে মেসেজটি উপেক্ষা করবে
                boolean isSenderBlocked = false;
                for (String b : blockedList) {
                    if (sender.toLowerCase().contains(b.toLowerCase())) {
                        isSenderBlocked = true;
                        break;
                    }
                }
                if (isSenderBlocked) continue;

                String sig = sender + "|" + message;
                if (!history.contains(sig)) {
                    history.add(0, sig);
                    changed = true;
                    if (wasInitialized && newMsgResult == null && !message.startsWith("You:")) {
                        newMsgResult = new String[]{sender, message};
                    }
                } else if (wasInitialized && freshness.equals("NEW") && !message.startsWith("You:")) {
                    long lastFreshTime = prefs.getLong("fresh_" + sig.hashCode(), 0);
                    if (System.currentTimeMillis() - lastFreshTime > 75000) {
                        prefs.edit().putLong("fresh_" + sig.hashCode(), System.currentTimeMillis()).apply();
                        if (newMsgResult == null) {
                            newMsgResult = new String[]{sender, message};
                        }
                    }
                }
            }
        }

        if (counts != null && !counts.isEmpty() && !counts.equals("-:-:-")) {
            if (!hasBlockedTop && !lastCounts.isEmpty() && !lastCounts.equals(counts) && wasInitialized) {
                String[] oldC = lastCounts.split(":");
                String[] newC = counts.split(":");
                if (oldC.length == 3 && newC.length == 3) {
                    int oldAll = parseSafeInt(oldC[0]);
                    int newAll = parseSafeInt(newC[0]);
                    int oldUnread = parseSafeInt(oldC[1]);
                    int newUnread = parseSafeInt(newC[1]);
                    if ((newAll > oldAll || newUnread > oldUnread) && newMsgResult == null) {
                        newMsgResult = new String[]{"Lx Ludo Inbox", "নতুন মেসেজ এসেছে"};
                    }
                }
            }
            prefs.edit().putString("last_counts", counts).apply();
        }

        if (changed || (!wasInitialized && rawBatch != null && !rawBatch.isEmpty())) {
            if (history.size() > 80) {
                history = new ArrayList<>(history.subList(0, 80));
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < history.size(); i++) {
                if (i > 0) sb.append(";;;");
                sb.append(history.get(i));
            }
            prefs.edit()
                 .putString("seen_history", sb.toString())
                 .putBoolean("history_initialized", true)
                 .apply();
        }

        return newMsgResult;
    }

    private static int parseSafeInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return -1;
        }
    }

    public class ForegroundBridge {
        @JavascriptInterface
        public void onInboxScanned(String counts, String rawBatch, boolean hasBlockedTop) {
            String[] newMsg = checkNewMessageBatch(MainActivity.this, counts, rawBatch, hasBlockedTop);
            if (newMsg != null) {
                runOnUiThread(() -> playNotificationSound());
            }
        }
    }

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
    protected void onResume() {
        super.onResume();
        isAppInForeground = true;
        syncBlockedListToWeb();
    }

    @Override
    protected void onPause() {
        super.onPause();
        isAppInForeground = false;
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
