package com.apkforge.webapp;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Wraps a web app (local assets or a live site) in a WebView.
 * Everything here uses only the Android framework, so the APK builds without Gradle.
 */
public class MainActivity extends Activity {

    private static final String HOST = "appassets.local";
    private static final String BASE = "https://" + HOST + "/";
    private static final int REQ_FILE = 4001;
    private static final int REQ_PERMS = 4002;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest pendingWebRequest;
    private GeolocationPermissions.Callback pendingGeoCallback;
    private String pendingGeoOrigin;
    private WebMessagePort notificationPort;
    private int notificationId;
    private static final int REQ_NOTIFICATION = 4003;
    private String pendingNotification;
    private long lastNotification;
    private boolean notificationDialog;
    private boolean notificationConsent;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        // Paint the site's own background before the page does, so start-up is not a white flash,
        // and match the status bar to it.
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFFF7F1E6));
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(0xFFF7F1E6);
        }
        if (Build.VERSION.SDK_INT >= 23) {
            getWindow().getDecorView().setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(!Config.NATIVE_FEEL);
        s.setBuiltInZoomControls(!Config.NATIVE_FEEL);
        s.setDisplayZoomControls(false);
        if (Config.NATIVE_FEEL) {
            s.setTextZoom(100);
            web.setOnLongClickListener(view -> {
                WebView.HitTestResult hit = web.getHitTestResult();
                return hit == null || hit.getType() != WebView.HitTestResult.EDIT_TEXT_TYPE;
            });
        }
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setGeolocationEnabled(enabled(android.Manifest.permission.ACCESS_COARSE_LOCATION));
        s.setCacheMode(WebSettings.LOAD_DEFAULT);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return intercept(request.getUrl() == null ? "" : request.getUrl().toString());
            }

            @SuppressWarnings("deprecation")
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                return intercept(url == null ? "" : url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.isForMainFrame() && handleUrl(request.getUrl() == null ? "" : request.getUrl().toString());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(url == null ? "" : url);
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                closeNotificationPort();
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                applyNativeFeel(view, url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                applyNativeFeel(view, url);
                startNotificationPort(url);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()) showOfflinePage();
            }

            @SuppressWarnings("deprecation")
            @Override
            public void onReceivedError(WebView view, int code, String description, String failingUrl) {
                if (failingUrl != null && failingUrl.equals(view.getUrl())) showOfflinePage();
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                // A page that answers with an HTTP error still renders its own body, so a dead link
                // would show the host's error page inside the app. Replace it with ours.
                if (request == null || !request.isForMainFrame() || !"url".equals(Config.MODE)) return;
                int code = errorResponse == null ? 0 : errorResponse.getStatusCode();
                if (code < 400) return;
                view.post(() -> showHttpErrorPage(code));
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> grantWebPermission(request));
            }

            @Override
            public void onPermissionRequestCanceled(PermissionRequest request) {
                if (pendingWebRequest == request) pendingWebRequest = null;
            }

            @Override
            public void onGeolocationPermissionsHidePrompt() {
                pendingGeoCallback = null;
                pendingGeoOrigin = null;
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                if (!enabled(android.Manifest.permission.ACCESS_COARSE_LOCATION) || !trusted(origin)) {
                    callback.invoke(origin, false, false);
                } else if (hasPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)) {
                    callback.invoke(origin, true, false);
                } else if (hasPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)) {
                    callback.invoke(origin, true, false);
                } else if (pendingGeoCallback != null || pendingWebRequest != null) {
                    callback.invoke(origin, false, false);
                } else {
                    pendingGeoCallback = callback;
                    pendingGeoOrigin = origin;
                    requestPermissions(new String[]{
                            android.Manifest.permission.ACCESS_FINE_LOCATION,
                            android.Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_PERMS);
                }
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (!Config.FILES || !trusted(view.getUrl()) || fileCallback != null) {
                    callback.onReceiveValue(null);
                    return true;
                }
                fileCallback = callback;
                String type = "*/*";
                if (params != null && params.getAcceptTypes() != null && params.getAcceptTypes().length > 0) {
                    String first = params.getAcceptTypes()[0];
                    if (first != null && first.trim().length() > 0) type = first.trim();
                }
                boolean multiple = params != null && params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType(type);
                if (multiple) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(Intent.createChooser(intent, "اختر ملفًا"), REQ_FILE);
                } catch (Exception e) {
                    fileCallback = null;
                    callback.onReceiveValue(null);
                    return true;
                }
                return true;
            }
        });

        web.setDownloadListener((url, userAgent, contentDisposition, mimeType, length) -> openOutside(url));

        requestNotificationPermissionOnLaunch();
        loadStart();
    }

    private void applyNativeFeel(WebView view, String url) {
        if (!Config.NATIVE_FEEL || url == null || !url.equals(view.getUrl())) return;
        Uri uri = Uri.parse(url);
        if ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) {
            view.evaluateJavascript(Config.NATIVE_FEEL_JS, null);
        }
    }

    private void loadStart() {
        if ("url".equals(Config.MODE)) {
            if (Config.START_URL != null && Config.START_URL.length() > 0) {
                web.loadUrl(Config.START_URL);
            } else {
                showOfflinePage();
            }
        } else {
            web.loadUrl(BASE + "index.html");
        }
    }

    private void showOfflinePage() {
        if (!"url".equals(Config.MODE)) return;
        String url = Config.START_URL == null ? "" : Config.START_URL;
        String html = "<!doctype html><html dir=rtl><head><meta charset=utf-8>"
                + "<meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<style>body{font-family:system-ui,sans-serif;background:#f7f1e6;color:#2e2620;"
                + "display:flex;min-height:100vh;margin:0;align-items:center;justify-content:center;text-align:center}"
                + "div{padding:32px;max-width:420px}h1{font-size:22px;margin:0 0 12px}p{color:#6f6257;line-height:1.7}"
                + "a{display:inline-block;margin-top:20px;background:#a85b38;color:#fffcf6;text-decoration:none;"
                + "padding:14px 28px;border-radius:999px;font-weight:600}</style></head><body><div>"
                + "<h1>تعذّر فتح الصفحة</h1><p>تأكد من اتصالك بالإنترنت ثم حاول مرة أخرى.</p>"
                + "<a href=\"" + android.text.TextUtils.htmlEncode(url) + "\">إعادة المحاولة</a></div></body></html>";
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
    }

    private void showHttpErrorPage(int code) {
        if (!"url".equals(Config.MODE)) return;
        String url = Config.START_URL == null ? "" : Config.START_URL;
        String hint = (code == 404 || code == 410)
                ? "اللينك رجّع صفحة غير موجودة. اتأكد إن العنوان مكتوب صح وإن الصفحة لسه شغالة."
                : "السيرفر رجّع خطأ وقت فتح الصفحة. جرّب تاني بعد شوية.";
        String html = "<!doctype html><html dir=rtl><head><meta charset=utf-8>"
                + "<meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<style>body{font-family:system-ui,sans-serif;background:#f7f1e6;color:#2e2620;"
                + "display:flex;min-height:100vh;margin:0;align-items:center;justify-content:center;text-align:center}"
                + "div{padding:32px;max-width:420px}h1{font-size:22px;margin:0 0 12px}"
                + "p{color:#6f6257;line-height:1.7;margin:0 0 12px}"
                + "code{display:inline-block;background:#F3E7C8;color:#8A6428;border-radius:999px;"
                + "padding:4px 12px;font-size:13px;font-weight:600;margin-bottom:16px;direction:ltr}"
                + "small{display:block;font-size:12px;word-break:break-all;color:#7D6F61;margin-bottom:16px;direction:ltr}"
                + "a{display:inline-block;margin-top:4px;background:#a85b38;color:#fffcf6;text-decoration:none;"
                + "padding:14px 28px;border-radius:999px;font-weight:600}</style></head><body><div>"
                + "<h1>الصفحة مش شغالة</h1>"
                + "<code>خطأ " + code + "</code>"
                + "<p>" + hint + "</p>"
                + "<small>" + android.text.TextUtils.htmlEncode(url) + "</small>"
                + "<a href=\"" + android.text.TextUtils.htmlEncode(url) + "\">إعادة المحاولة</a></div></body></html>";
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
    }

    private boolean handleUrl(String url) {
        if (url == null || url.length() == 0) return false;
        String lower = url.toLowerCase();
        if (lower.startsWith("about:") || lower.startsWith("data:") || lower.startsWith("javascript:")
                || lower.startsWith("blob:")) {
            return false;
        }
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            // The site's own origin stays inside; anything else belongs to the browser.
            if ("local".equals(Config.MODE)) {
                if (lower.startsWith(BASE)) return false;
            } else if (sameHttpsOrigin(url, Config.START_URL)) {
                return false;
            }
            openOutside(url);
            return true;
        }
        // tel:, sms:, mailto:, whatsapp:, intent: — hand the link to the app that owns it.
        openOutside(url);
        return true;
    }

    private void openOutside(String url) {
        try {
            Uri uri = Uri.parse(url);
            if (uri.getScheme() == null) return;
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception ignored) {
        }
    }

    private void requestNotificationPermissionOnLaunch() {
        if (!Config.NOTIF || Build.VERSION.SDK_INT < 33) return;
        if (hasPermission(android.Manifest.permission.POST_NOTIFICATIONS)) return;
        requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATION);
    }

    private WebResourceResponse intercept(String url) {
        if (!"local".equals(Config.MODE)) return null;
        if (url == null || !url.startsWith(BASE)) return null;
        String path = url.substring(BASE.length());
        int cut = path.indexOf('#');
        if (cut >= 0) path = path.substring(0, cut);
        cut = path.indexOf('?');
        if (cut >= 0) path = path.substring(0, cut);
        try {
            path = java.net.URLDecoder.decode(path, "UTF-8");
        } catch (Exception ignored) {
        }
        while (path.startsWith("/")) path = path.substring(1);
        if (path.length() == 0) path = "index.html";
        if (path.endsWith("/")) path = path + "index.html";

        if (path.contains("\\")) return null;
        for (String part : path.split("/")) if ("..".equals(part)) return null;
        InputStream in = openAsset("www/" + path);
        if (in == null) { path = path + "/index.html"; in = openAsset("www/" + path); }
        if (in == null) {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                    java.util.Collections.emptyMap(), new ByteArrayInputStream("Not found".getBytes()));
        }
        return new WebResourceResponse(mimeOf(path), encodingOf(path), in);
    }

    private InputStream openAsset(String path) {
        try {
            return getAssets().open(path);
        } catch (Exception e) {
            return null;
        }
    }

    private static String encodingOf(String path) {
        String p = path.toLowerCase();
        if (p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".jpeg") || p.endsWith(".gif")
                || p.endsWith(".webp") || p.endsWith(".ico") || p.endsWith(".woff")
                || p.endsWith(".woff2") || p.endsWith(".ttf") || p.endsWith(".otf")
                || p.endsWith(".mp3") || p.endsWith(".mp4") || p.endsWith(".wav")
                || p.endsWith(".wasm") || p.endsWith(".zip")) {
            return null;
        }
        return "utf-8";
    }

    private static String mimeOf(String path) {
        String p = path.toLowerCase();
        if (p.endsWith(".html") || p.endsWith(".htm")) return "text/html";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "application/javascript";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".gif")) return "image/gif";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".ico")) return "image/x-icon";
        if (p.endsWith(".woff")) return "font/woff";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".ttf")) return "font/ttf";
        if (p.endsWith(".otf")) return "font/otf";
        if (p.endsWith(".mp3")) return "audio/mpeg";
        if (p.endsWith(".wav")) return "audio/wav";
        if (p.endsWith(".mp4")) return "video/mp4";
        if (p.endsWith(".webm")) return "video/webm";
        if (p.endsWith(".wasm")) return "application/wasm";
        if (p.endsWith(".pdf")) return "application/pdf";
        if (p.endsWith(".xml")) return "text/xml";
        if (p.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    private static boolean enabled(String permission) {
        for (String declared : Config.PERMISSIONS) if (declared.equals(permission)) return true;
        return false;
    }

    private static String permissionFor(String resource) {
        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) return android.Manifest.permission.CAMERA;
        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) return android.Manifest.permission.RECORD_AUDIO;
        return null;
    }

    private static boolean sameHttpsOrigin(String a, String b) {
        if (a == null || b == null) return false;
        Uri x = Uri.parse(a), y = Uri.parse(b);
        return "https".equalsIgnoreCase(x.getScheme()) && "https".equalsIgnoreCase(y.getScheme())
                && x.getHost() != null && x.getHost().equalsIgnoreCase(y.getHost())
                && (x.getPort() == -1 ? 443 : x.getPort()) == (y.getPort() == -1 ? 443 : y.getPort());
    }

    private boolean trusted(String origin) {
        String start = "url".equals(Config.MODE) ? Config.START_URL : BASE;
        return web != null && sameHttpsOrigin(origin, start) && sameHttpsOrigin(web.getUrl(), start);
    }

    private void grantWebPermission(PermissionRequest request) {
        if (!trusted(request.getOrigin().toString()) || pendingGeoCallback != null || pendingWebRequest != null) {
            request.deny();
            return;
        }
        List<String> needed = new ArrayList<>();
        for (String resource : request.getResources()) {
            String permission = permissionFor(resource);
            if (permission != null && enabled(permission) && !hasPermission(permission) && !needed.contains(permission)) {
                needed.add(permission);
            }
        }
        if (needed.isEmpty()) {
            finishMediaRequest(request);
        } else {
            pendingWebRequest = request;
            requestPermissions(needed.toArray(new String[0]), REQ_PERMS);
        }
    }

    private void finishMediaRequest(PermissionRequest request) {
        List<String> allowed = new ArrayList<>();
        if (trusted(request.getOrigin().toString())) {
            for (String resource : request.getResources()) {
                String permission = permissionFor(resource);
                if (permission != null && enabled(permission) && hasPermission(permission)) allowed.add(resource);
            }
        }
        if (allowed.isEmpty()) request.deny();
        else request.grant(allowed.toArray(new String[0]));
    }

    private boolean hasPermission(String permission) {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == REQ_NOTIFICATION) {
            String message = pendingNotification;
            pendingNotification = null;
            if (message != null && notificationPort != null && trusted(web.getUrl())
                    && hasPermission(android.Manifest.permission.POST_NOTIFICATIONS)) postNotification(message);
            return;
        }
        if (code != REQ_PERMS) return;
        if (pendingWebRequest != null) {
            PermissionRequest request = pendingWebRequest;
            pendingWebRequest = null;
            finishMediaRequest(request);
        }
        if (pendingGeoCallback != null) {
            boolean ok = trusted(pendingGeoOrigin) && (hasPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    || hasPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION));
            pendingGeoCallback.invoke(pendingGeoOrigin, ok, false);
            pendingGeoCallback = null;
            pendingGeoOrigin = null;
        }
    }

    private void startNotificationPort(String url) {
        if (!Config.NOTIF || Build.VERSION.SDK_INT < 23 || !trusted(url)) return;
        closeNotificationPort();
        Uri uri = Uri.parse(url);
        Uri origin = new Uri.Builder().scheme("https").encodedAuthority(uri.getEncodedAuthority()).build();
        WebMessagePort[] pair = web.createWebMessageChannel();
        notificationPort = pair[0];
        notificationPort.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
            @Override public void onMessage(WebMessagePort port, WebMessage message) {
                if (port == notificationPort && trusted(web.getUrl())) handleNotification(message.getData());
            }
        });
        web.postWebMessage(new WebMessage("apkforge-notifications", new WebMessagePort[]{pair[1]}), origin);
    }

    private void closeNotificationPort() {
        if (notificationPort != null) {
            try { notificationPort.close(); } catch (IllegalStateException ignored) {}
        }
        notificationPort = null;
        pendingNotification = null;
    }

    private void handleNotification(String text) {
        if (text == null || text.trim().isEmpty() || text.length() > 200 || notificationDialog || pendingNotification != null
                || android.os.SystemClock.elapsedRealtime() - lastNotification < 3000) return;
        if (!notificationConsent) {
            notificationDialog = true;
            WebMessagePort source = notificationPort;
            new AlertDialog.Builder(this).setTitle("السماح بإشعارات التطبيق؟")
                    .setMessage("الصفحة المفتوحة تطلب عرض إشعار أثناء استخدام التطبيق.")
                    .setPositiveButton("سماح", (dialog, which) -> {
                        if (source != notificationPort || !trusted(web.getUrl())) return;
                        notificationConsent = true;
                        requestNotification(text);
                    }).setNegativeButton("رفض", null)
                    .setOnDismissListener(dialog -> notificationDialog = false).show();
            return;
        }
        requestNotification(text);
    }

    private void requestNotification(String message) {
        if (Build.VERSION.SDK_INT >= 33 && !hasPermission(android.Manifest.permission.POST_NOTIFICATIONS)) {
            pendingNotification = message;
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATION);
        } else postNotification(message);
    }

    private void postNotification(String message) {
        lastNotification = android.os.SystemClock.elapsedRealtime();
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(new NotificationChannel("web", "Web app", NotificationManager.IMPORTANCE_DEFAULT));
            builder = new Notification.Builder(this, "web");
        } else builder = new Notification.Builder(this);
        manager.notify(notificationId++ % 8, builder.setContentTitle(getApplicationInfo().loadLabel(getPackageManager()))
                .setContentText(message).setSmallIcon(android.R.drawable.ic_dialog_info).setAutoCancel(true).build());
    }

    @Override
    protected void onActivityResult(int code, int resultCode, Intent data) {
        if (code == REQ_FILE) {
            if (fileCallback == null) return;
            Uri[] out = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    out = new Uri[n];
                    for (int i = 0; i < n; i++) out[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    out = new Uri[]{data.getData()};
                }
            }
            if (!trusted(web.getUrl())) out = null;
            if (out != null) for (Uri uri : out) {
                if (uri == null || !"content".equals(uri.getScheme()) || uri.getAuthority() == null) { out = null; break; }
                android.content.pm.ProviderInfo provider = getPackageManager().resolveContentProvider(uri.getAuthority(), 0);
                if (provider != null && getPackageName().equals(provider.packageName)) { out = null; break; }
            }
            fileCallback.onReceiveValue(out);
            fileCallback = null;
            return;
        }
        super.onActivityResult(code, resultCode, data);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        closeNotificationPort();
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
