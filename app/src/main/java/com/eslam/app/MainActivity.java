package com.eslam.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.webkit.WebViewAssetLoader;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {

    static final String APP_HOST = "appassets.androidplatform.net";
    static final String START_URL = "https://" + APP_HOST + "/assets/index.html";
    static final int REQ_LOCATION = 1001;
    static final int REQ_NOTIFY = 1002;
    // لون خلفية التطبيق الداكن: يُستخدم من أول إطار حتى لا تظهر شاشة فاضية أو أيقونة بداية
    static final int APP_BG = Color.parseColor("#031912");

    private WebView webView;
    private AndroidBridge bridge;
    private AppUpdater updater;
    private FrameLayout rootLayout;
    private android.view.View customView;
    private android.webkit.WebChromeClient.CustomViewCallback customViewCallback;
    private android.webkit.WebChromeClient chromeClient;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(APP_BG));

        // فتح مباشر على واجهة التطبيق: لا صورة بداية ولا مؤشر انتظار فوق الصفحة.
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(APP_BG);
        webView = new WebView(this);
        webView.setBackgroundColor(APP_BG);
        rootLayout.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootLayout);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);     // localStorage: الحفظ يفضل بعد قفل التطبيق
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setGeolocationEnabled(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);   // الموقع من الكود الأصلي مش من المتصفح
        s.setCacheMode(WebSettings.LOAD_DEFAULT);

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                // ملفات الوسائط المحلية (صوت/فيديو) تُخدَم هنا مباشرة مع دعم Range،
                // لأن مشغّل الوسائط في المتصفح يحتاج ردود 206 Partial Content للتشغيل
                // والتقديم والتأخير — وغيابها كان سبب خطأ «تعذر تحميل الملف الصوتي».
                WebResourceResponse local = serveDownloadedReciter(request);
                if (local != null) return local;
                WebResourceResponse media = serveLocalMedia(request);
                if (media != null) return media;
                return loader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (APP_HOST.equals(uri.getHost())) return false;
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
                return true;
            }
        });

        bridge = new AndroidBridge(this, webView);
        webView.addJavascriptInterface(bridge, "AndroidNative");

        chromeClient = new android.webkit.WebChromeClient() {
            // ملء الشاشة لعناصر HTML5 (فيديو القصص): بدون هاتين الدالتين زر التكبير لا يعمل إطلاقًا.
            @Override
            public void onShowCustomView(android.view.View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                webView.setVisibility(android.view.View.GONE);
                rootLayout.addView(customView, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                // وضع غامر: إخفاء شريطي الحالة والتنقل، والسماح بالتدوير للمشاهدة الأفقية
                getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
                getWindow().getDecorView().setSystemUiVisibility(
                        android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                                | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            }

            @Override
            public void onHideCustomView() {
                if (customView == null) return;
                rootLayout.removeView(customView);
                customView = null;
                if (customViewCallback != null) {
                    customViewCallback.onCustomViewHidden();
                    customViewCallback = null;
                }
                webView.setVisibility(android.view.View.VISIBLE);
                getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
                getWindow().getDecorView().setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_VISIBLE);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            }

            @Override
            public boolean onShowFileChooser(WebView view, android.webkit.ValueCallback<android.net.Uri[]> callback,
                                             android.webkit.WebChromeClient.FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), REQ_FILE);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        };
        webView.setWebChromeClient(chromeClient);

        webView.loadUrl(START_URL);

        // فحص تحديث داخل التطبيق (يعمل بهدوء؛ عند عدم وجود إنترنت أو تحديث لا يظهر شيء)
        updater = new AppUpdater(this);
        updater.checkOnLaunch();

        // أول مرة بس بعد التثبيت: نطلب إذن الموقع والإشعارات من أندرويد نفسه
        android.content.SharedPreferences prefs = getSharedPreferences("eslam_setup", MODE_PRIVATE);
        if (!prefs.getBoolean("asked_perms", false)) {
            prefs.edit().putBoolean("asked_perms", true).apply();
            askFirstLaunchPermissions();
        }
    }

    // ---------- خدمة الوسائط المحلية مع دعم HTTP Range (206) ----------
    private WebResourceResponse serveLocalMedia(WebResourceRequest request) {
        Uri uri = request.getUrl();
        if (!APP_HOST.equals(uri.getHost())) return null;
        String path = uri.getPath();
        if (path == null || !path.startsWith("/assets/")) return null;
        String assetPath = path.substring("/assets/".length());
        String mime = mediaMime(assetPath);
        if (mime == null) return null;

        AssetFileDescriptor afd;
        try {
            afd = getAssets().openFd(assetPath);
        } catch (IOException e) {
            return null; // يترك للمسار الافتراضي
        }
        long length = afd.getLength();
        long start = 0;
        long end = length - 1;
        int status = 200;
        String reason = "OK";
        String range = header(request, "Range");
        if (range != null && range.startsWith("bytes=") && length > 0) {
            try {
                String spec = range.substring(6).split(",")[0].trim();
                int dash = spec.indexOf('-');
                long s = dash > 0 ? Long.parseLong(spec.substring(0, dash)) : 0L;
                long e2 = (dash >= 0 && dash < spec.length() - 1)
                        ? Long.parseLong(spec.substring(dash + 1)) : length - 1;
                if (s <= e2 && s < length) {
                    start = s;
                    end = Math.min(e2, length - 1);
                    status = 206;
                    reason = "Partial Content";
                }
            } catch (Exception ignored) { }
        }
        try {
            // createInputStream يبدأ من بداية الأصل داخل الحزمة؛ نتخطى حتى نقطة البداية المطلوبة
            InputStream in = afd.createInputStream();
            long skipped = 0;
            while (skipped < start) {
                long n = in.skip(start - skipped);
                if (n <= 0) break;
                skipped += n;
            }
            long contentLength = end - start + 1;
            Map<String, String> headers = new HashMap<>();
            headers.put("Accept-Ranges", "bytes");
            headers.put("Content-Length", String.valueOf(contentLength));
            if (status == 206) {
                headers.put("Content-Range", "bytes " + start + "-" + end + "/" + length);
            }
            return new WebResourceResponse(mime, null, status, reason, headers,
                    new LimitedInputStream(in, contentLength));
        } catch (IOException e) {
            try { afd.close(); } catch (IOException ignored) { }
            return null;
        }
    }

    // ---------- خدمة تلاوات القراء المنزّلة (مساحة التطبيق الخاصة) مع دعم Range ----------
    // المسار: /local/reciters/<key>/<NNN>.mp3 — الملفات خارج الحزمة فلا يخدمها مسار الأصول.
    private WebResourceResponse serveDownloadedReciter(WebResourceRequest request) {
        Uri uri = request.getUrl();
        if (!APP_HOST.equals(uri.getHost())) return null;
        String path = uri.getPath();
        if (path == null || !path.startsWith("/local/reciters/")) return null;
        String rest = path.substring("/local/reciters/".length());
        String[] parts = rest.split("/");
        if (parts.length != 2) return null;
        String key = ReciterDownloadManager.sanitizeKey(parts[0]);
        String fileName = parts[1];
        if (!fileName.matches("\\d{3}\\.mp3")) return null;
        java.io.File file = new java.io.File(new java.io.File(ReciterDownloadManager.root(this), key), fileName);
        try {
            String rootCanon = ReciterDownloadManager.root(this).getCanonicalPath();
            if (!file.getCanonicalPath().startsWith(rootCanon) || !file.exists()) return null;
        } catch (IOException e) {
            return null;
        }
        long length = file.length();
        long start = 0;
        long end = length - 1;
        int status = 200;
        String reason = "OK";
        String range = header(request, "Range");
        if (range != null && range.startsWith("bytes=") && length > 0) {
            try {
                String spec = range.substring(6).split(",")[0].trim();
                int dash = spec.indexOf('-');
                long s = dash > 0 ? Long.parseLong(spec.substring(0, dash)) : 0L;
                long e2 = (dash >= 0 && dash < spec.length() - 1)
                        ? Long.parseLong(spec.substring(dash + 1)) : length - 1;
                if (s <= e2 && s < length) {
                    start = s;
                    end = Math.min(e2, length - 1);
                    status = 206;
                    reason = "Partial Content";
                }
            } catch (Exception ignored) { }
        }
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(file);
            long skipped = 0;
            while (skipped < start) {
                long n = in.skip(start - skipped);
                if (n <= 0) break;
                skipped += n;
            }
            long contentLength = end - start + 1;
            Map<String, String> headers = new HashMap<>();
            headers.put("Accept-Ranges", "bytes");
            headers.put("Content-Length", String.valueOf(contentLength));
            if (status == 206) {
                headers.put("Content-Range", "bytes " + start + "-" + end + "/" + length);
            }
            return new WebResourceResponse("audio/mpeg", null, status, reason, headers,
                    new LimitedInputStream(in, contentLength));
        } catch (IOException e) {
            return null;
        }
    }

    private static String header(WebResourceRequest request, String name) {
        Map<String, String> h = request.getRequestHeaders();
        if (h == null) return null;
        String v = h.get(name);
        if (v == null) v = h.get(name.toLowerCase(Locale.ROOT));
        return v;
    }

    private static String mediaMime(String assetPath) {
        String p = assetPath.toLowerCase(Locale.ROOT);
        if (p.endsWith(".mp3")) return "audio/mpeg";
        if (p.endsWith(".m4a")) return "audio/mp4";
        if (p.endsWith(".aac")) return "audio/aac";
        if (p.endsWith(".wav")) return "audio/wav";
        if (p.endsWith(".ogg")) return "audio/ogg";
        if (p.endsWith(".mp4")) return "video/mp4";
        if (p.endsWith(".webm")) return "video/webm";
        if (p.endsWith(".3gp")) return "video/3gpp";
        return null;
    }

    /** يقرأ حتى عدد محدد من البايتات ثم يتوقف (لخدمة نطاقات Range بدقة). */
    static class LimitedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;
        LimitedInputStream(InputStream in, long limit) { this.in = in; this.remaining = limit; }
        @Override public int read() throws IOException {
            if (remaining <= 0) return -1;
            int b = in.read();
            if (b != -1) remaining--;
            return b;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) remaining -= n;
            return n;
        }
        @Override public long skip(long n) throws IOException {
            long skipped = in.skip(Math.min(n, remaining));
            remaining -= skipped;
            return skipped;
        }
        @Override public void close() throws IOException { in.close(); }
    }

    // يطلب الإذن من نافذة أندرويد الرسمية (مش من Google ولا Firebase ولا المتصفح)
    private void askFirstLaunchPermissions() {
        java.util.ArrayList<String> needed = new java.util.ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            needed.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
            needed.add(android.Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this,
                android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(android.Manifest.permission.POST_NOTIFICATIONS);
        }
        String[] media = Build.VERSION.SDK_INT >= 33
                ? new String[]{android.Manifest.permission.READ_MEDIA_AUDIO, android.Manifest.permission.READ_MEDIA_IMAGES}
                : new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE};
        for (String mp : media) {
            if (ContextCompat.checkSelfPermission(this, mp) != PackageManager.PERMISSION_GRANTED) needed.add(mp);
        }
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toArray(new String[0]), REQ_LOCATION);
        }
    }

    private android.webkit.ValueCallback<android.net.Uri[]> fileCallback;
    static final int REQ_FILE = 2001;

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE && fileCallback != null) {
            android.net.Uri[] out = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                out = new android.net.Uri[]{data.getData()};
            }
            fileCallback.onReceiveValue(out);
            fileCallback = null;
        }
    }

    // زر الرجوع: الخروج من ملء شاشة الفيديو أولًا، ثم الصفحة تقفل اللي فوق،
    // لو مش هتعمل حاجة الأندرويد يرجع في التاريخ، وفي الآخر يخرج
    @Override
    public void onBackPressed() {
        if (customView != null) {
            if (chromeClient != null) chromeClient.onHideCustomView();
            return;
        }
        webView.evaluateJavascript(
                "(function(){try{return window.islamHandleBack ? window.islamHandleBack() : false;}catch(e){return false;}})()",
                value -> {
                    if ("true".equals(value)) return;
                    if (webView.canGoBack()) webView.goBack();
                    else finish();
                });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_LOCATION && bridge != null && results.length > 0) {
            bridge.onPermissionResult(results);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        webView.onPause();
        if (bridge != null) bridge.pauseCompass();
    }

    @Override
    protected void onResume() {
        super.onResume();
        webView.onResume();
        if (bridge != null) bridge.resumeCompass();
        if (updater != null) updater.onResume();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) webView.destroy();
        super.onDestroy();
    }
}
