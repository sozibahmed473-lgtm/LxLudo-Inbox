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
import android.view.MotionEvent;
import android.view.View;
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
    public static final String PREFS_NAME = "InboxWatcherPrefs_v5";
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

    @SuppressLint({"SetJavaScriptEnabled", "ClickableViewAccessibility"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        requestNotificationPermission();

        Button btnBlockManager = findViewById(R.id.btnBlockManager);
        setupDraggableBlockButton(btnBlockManager);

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

    @SuppressLint("ClickableViewAccessibility")
    private void setupDraggableBlockButton(Button btn) {
        btn.setOnTouchListener(new View.OnTouchListener() {
            private float dX, dY;
            private float startRawX, startRawY;
            private boolean isDragging = false;

            @Override
            public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        dX = view.getX() - event.getRawX();
                        dY = view.getY() - event.getRawY();
                        startRawX = event.getRawX();
                        startRawY = event.getRawY();
                        isDragging = false;
                        return true;

                    case MotionEvent.ACTION_MOVE:
                        float moveX = Math.abs(event.getRawX() - startRawX);
                        float moveY = Math.abs(event.getRawY() - startRawY);
                        if (moveX > 12 || moveY > 12) {
                            isDragging = true;
                        }
                        if (isDragging) {
                            View parent = (View) view.getParent();
                            float newX = event.getRawX() + dX;
                            float newY = event.getRawY() + dY;
                            newX = Math.max(0, Math.min(newX, parent.getWidth() - view.getWidth()));
                            newY = Math.max(0, Math.min(newY, parent.getHeight() - view.getHeight()));
                            view.setX(newX);
                            view.setY(newY);
                        }
                        return true;

                    case MotionEvent.ACTION_UP:
                        if (!isDragging) {
                            showBlockManagerDialog();
                        }
                        return true;

                    default:
                        return false;
                }
            }
        });
    }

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

    private void showBlockManagerDialog() {
        List<String> blockedList = getBlockedList(this);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(48, 32, 48, 16);

        TextView hint = new TextView(this);
        hint.setText("যাকে ব্লক করতে চান তার নাম অথবা ID নাম্বার লিখুন (যেমন: 8801606357227):");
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
            "   function getFullChatRow(el) {" +
            "       let curr = el;" +
            "       let best = el;" +
            "       for (let i = 0; i < 4; i++) {" +
            "           let p = curr.parentElement;" +
            "           if (!p || p === document.body) break;" +
            "           let pt = (p.innerText || '').trim();" +
            "           let ph = p.offsetHeight;" +
            "           let pw = p.offsetWidth;" +
            "           if (ph > 0 && ph <= 155 && pw >= 260 && pt.split('ID:').length === 2 && " +
            "               !pt.includes('Unread') && !pt.includes('Newest first') && !pt.includes('Name, number') && !p.querySelector('input')) {" +
            "               best = p;" +
            "               curr = p;" +
            "           } else {" +
            "               break;" +
            "           }" +
            "       }" +
            "       return best;" +
            "   }" +
            "   function adjustUnreadCounters(hiddenUnreadChats) {" +
            "       let leaves = document.querySelectorAll('span, div, p, button, a');" +
            "       for (let el of leaves) {" +
            "           if (el.children.length > 0) continue;" +
            "           let raw = (el.textContent || '').trim();" +
            "           if (!raw) continue;" +
            "           if (raw !== el.dataset.appSet) {" +
            "               if (/^Unread\\s+\\d+$/i.test(raw) || /^\\d+\\s+chats?$/i.test(raw)) {" +
            "                   el.dataset.siteOrig = raw;" +
            "               }" +
            "           }" +
            "           let orig = el.dataset.siteOrig;" +
            "           if (!orig) continue;" +
            "           let mUnread = orig.match(/^Unread\\s+(\\d+)$/i);" +
            "           if (mUnread) {" +
            "               let rem = Math.max(0, parseInt(mUnread[1], 10) - hiddenUnreadChats);" +
            "               let next = rem > 0 ? ('Unread ' + rem) : 'Unread';" +
            "               if (raw !== next) {" +
            "                   el.dataset.appSet = next;" +
            "                   el.textContent = next;" +
            "               }" +
            "               continue;" +
            "           }" +
            "           let mChat = orig.match(/^(\\d+)\\s+chats?$/i);" +
            "           if (mChat) {" +
            "               let rem = Math.max(0, parseInt(mChat[1], 10) - hiddenUnreadChats);" +
            "               let next = rem === 1 ? '1 chat' : (rem + ' chats');" +
            "               if (raw !== next) {" +
            "                   el.dataset.appSet = next;" +
            "                   el.textContent = next;" +
            "               }" +
            "           }" +
            "       }" +
            "   }" +
            "   window.applyBlockFilter = function() {" +
            "       let bList = window.appBlockedList || [];" +
            "       let items = document.querySelectorAll('div, li, a');" +
            "       let processedRows = new Set();" +
            "       let hiddenUnreadChats = 0;" +
            "       for (let el of items) {" +
            "           if (el.querySelector('input')) continue;" +
            "           let t = (el.innerText || '').trim();" +
            "           if (t.includes('Unread') || t.includes('Awaiting') || t.includes('Newest first') || t.includes('Name, number')) continue;" +
            "           if (t.includes('ID:') && t.split('ID:').length === 2 && t.length > 12 && t.length < 260) {" +
            "               let row = getFullChatRow(el);" +
            "               if (processedRows.has(row)) continue;" +
            "               processedRows.add(row);" +
            "               if (row.offsetHeight > 155) continue;" +
            "               let rowText = (row.innerText || t).trim();" +
            "               let lower = rowText.toLowerCase();" +
            "               let isBlocked = bList.some(b => b && lower.includes(b));" +
            "               if (isBlocked) {" +
            "                   let lines = rowText.split('\\n').map(s => s.trim()).filter(s => s.length > 0);" +
            "                   let hasBadge = lines.some(l => /^\\d{1,3}$/.test(l) && parseInt(l, 10) > 0);" +
            "                   if (hasBadge) hiddenUnreadChats++;" +
            "                   row.style.setProperty('display', 'none', 'important');" +
            "                   row.dataset.blockedChat = 'true';" +
            "               } else if (row.dataset.blockedChat === 'true') {" +
            "                   row.style.removeProperty('display');" +
            "                   delete row.dataset.blockedChat;" +
            "               }" +
            "           }" +
            "       }" +
            "       adjustUnreadCounters(hiddenUnreadChats);" +
            "   };" +
            "   hideTopBars();" +
            "   window.applyBlockFilter();" +
            "   if (!window.barObserver) {" +
            "       window.barObserver = new MutationObserver(function() { hideTopBars(); window.applyBlockFilter(); });" +
            "       window.barObserver.observe(document.body, { childList: true, subtree: true, characterData: true });" +
            "   }" +
            "   if (window.fgWatcherStarted) return;" +
            "   window.fgWatcherStarted = true;" +
            "   function scanUnreadOnly() {" +
            "       hideTopBars();" +
            "       window.applyBlockFilter();" +
            "       let bList = window.appBlockedList || [];" +
            "       let items = document.querySelectorAll('div, li, a');" +
            "       let batch = [];" +
            "       let seenInLoop = new Set();" +
            "       for (let el of items) {" +
            "           if (el.querySelector('input')) continue;" +
            "           let t = (el.innerText || '').trim();" +
            "           if (t.includes('Unread') || t.includes('Awaiting') || t.includes('Newest first') || t.includes('Name, number')) continue;" +
            "           if (t.includes('ID:') && t.split('ID:').length === 2 && t.length > 12 && t.length < 300) {" +
            "               let lower = t.toLowerCase();" +
            "               if (bList.some(b => b && lower.includes(b))) continue;" +
            "               let lines = t.split('\\n').map(s => s.trim()).filter(s => s.length > 0);" +
            "               let badgeLine = lines.find(l => /^\\d{1,3}$/.test(l) && parseInt(l, 10) > 0);" +
            "               if (!badgeLine) continue;" +
            "               let clean = lines.filter(l => " +
            "                   !l.startsWith('ID:') && " +
            "                   l !== 'AI Off' && " +
            "                   l !== 'AI On' && " +
            "                   !/^\\d{1,3}$/.test(l) && " +
            "                   !/^\\d{1,2}:\\d{2}(\\s?[AP]M)?$/i.test(l) && " +
            "                   !/^[●•]?\\s*\\d+[smhd](\\s+\\d+[smhd])?$/i.test(l) && " +
            "                   !/^(Just now|Yesterday)$/i.test(l) && " +
            "                   l !== '●' && l !== '•'" +
            "               );" +
            "               if (clean.length >= 2) {" +
            "                   let pair = clean[0] + '|||' + clean[1] + '|||' + badgeLine;" +
            "                   if (!seenInLoop.has(pair)) {" +
            "                       seenInLoop.add(pair);" +
            "                       batch.push(pair);" +
            "                       if (batch.length >= 15) break;" +
            "                   }" +
            "               }" +
            "           }" +
            "       }" +
            "       AndroidFgBridge.onUnreadScanned(batch.join('@@@'));" +
            "   }" +
            "   setInterval(scanUnreadOnly, 1500);" +
            "})();";
        webView.evaluateJavascript(js, null);
    }

    public static synchronized String[] checkUnreadBatch(Context context, String rawBatch) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean wasInitialized = prefs.getBoolean("unread_initialized", false);
        String historyStr = prefs.getString("notified_unread_sigs", "");
        List<String> blockedList = getBlockedList(context);

        List<String> history = new ArrayList<>();
        if (!historyStr.isEmpty()) {
            history.addAll(Arrays.asList(historyStr.split(";;;")));
        }

        String[] newUnreadResult = null;
        boolean changed = false;

        if (rawBatch != null && !rawBatch.isEmpty()) {
            String[] pairs = rawBatch.split("@@@");
            for (String pair : pairs) {
                String[] parts = pair.split("\\|\\|\\|", 3);
                if (parts.length < 3) continue;

                String sender = parts[0].trim();
                String message = parts[1].trim();
                String badgeCount = parts[2].trim();
                if (sender.isEmpty() || message.isEmpty() || badgeCount.isEmpty()) continue;

                boolean isSenderBlocked = false;
                for (String b : blockedList) {
                    if (sender.toLowerCase().contains(b.toLowerCase())) {
                        isSenderBlocked = true;
                        break;
                    }
                }
                if (isSenderBlocked) continue;

                String sig = sender + "|" + message + "|" + badgeCount;
                if (!history.contains(sig)) {
                    history.add(0, sig);
                    changed = true;
                    if (wasInitialized && newUnreadResult == null && !message.startsWith("You:")) {
                        newUnreadResult = new String[]{sender, message};
                    }
                }
            }
        }

        if (changed || !wasInitialized) {
            if (history.size() > 150) {
                history = new ArrayList<>(history.subList(0, 150));
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < history.size(); i++) {
                if (i > 0) sb.append(";;;");
                sb.append(history.get(i));
            }
            prefs.edit()
                 .putString("notified_unread_sigs", sb.toString())
                 .putBoolean("unread_initialized", true)
                 .apply();
        }

        return newUnreadResult;
    }

    public class ForegroundBridge {
        @JavascriptInterface
        public void onUnreadScanned(String rawBatch) {
            String[] newMsg = checkUnreadBatch(MainActivity.this, rawBatch);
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
