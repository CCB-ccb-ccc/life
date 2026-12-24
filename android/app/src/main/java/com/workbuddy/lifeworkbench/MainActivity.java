package com.workbuddy.lifeworkbench;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.speech.tts.TextToSpeech;
import android.util.Base64;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.UUID;

/**
 * 我的小窝 App 宿主：内置网页 + 原生能力桥（文件、语音、分享、主题、返回手势）。
 * 使用 file:// 私有目录加载，保证 localStorage 与词典解压稳定。
 */
public class MainActivity extends Activity {
    private static final String ASSET_NAME = "life-growth-workbench.html";
    private static final String APP_VERSION = "1.3";
    private static final int REQ_PICK = 1001;
    private static final int REQ_SAVE = 1002;

    private WebView web;
    private ProgressBar progress;
    private FrameLayout loading;
    private TextView loadingHint;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable slowTick, timeoutTick;
    private File loadedTarget;
    private boolean pageReady = false;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private String pendingSpeakText, pendingSpeakLang;
    private float pendingSpeakRate = 0.88f;

    private String pickCallback;
    private String saveCallback, saveName, saveMime;
    private File saveCache;
    private ValueCallback<Uri[]> fileChooserCb;
    private String pendingExternalJson;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applySystemUi(isSystemDark());

        loading = new FrameLayout(this);
        boolean darkStart = isSystemDark();
        loading.setBackgroundColor(Color.parseColor(darkStart ? "#1E211C" : "#FCFBF6"));
        TextView hint = new TextView(this);
        hint.setText("我的小窝 · 正在载入…\n首次载入需要几秒，请稍候");
        hint.setTextSize(15);
        hint.setTextColor(Color.parseColor(darkStart ? "#E8E3D8" : "#4B463F"));
        hint.setGravity(android.view.Gravity.CENTER);
        loading.addView(hint, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        loadingHint = hint;

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, 6);
        pp.topMargin = statusBarHeightPx();
        progress.setLayoutParams(pp);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#3B7A57")));
        loading.addView(progress);
        setContentView(loading);
        scheduleLoadWatchdog();

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setUserAgentString(s.getUserAgentString() + " LifeWorkbenchApp/" + APP_VERSION);
        web.addJavascriptInterface(new Bridge(), "LifeNative");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (u != null && ("http".equals(u.getScheme()) || "https".equals(u.getScheme()))) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) {}
                    return true;
                }
                return false;
            }
            @Override
            public void onPageFinished(WebView v, String url) {
                pageReady = true;
                progress.setProgress(100);
                hideLoading();
                callJs("window.__lifeSystemTheme && window.__lifeSystemTheme(" + (isSystemDark() ? "true" : "false") + ")");
                callJs("window.__lifeSystemMetrics && window.__lifeSystemMetrics(" + statusBarHeightPx() + ")");
                if (pendingExternalJson != null) {
                    String json = pendingExternalJson;
                    pendingExternalJson = null;
                    callJs("window.__lifeExternalFile && window.__lifeExternalFile(" + json + ")");
                }
            }
            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req != null && req.isForMainFrame() && !pageReady) showLoadError();
            }
            @Override
            public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail detail) {
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    pageReady = false;
                    Toast.makeText(MainActivity.this, "页面重新载入中…", Toast.LENGTH_SHORT).show();
                    recreate();
                    return true;
                }
                return false;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int p) {
                progress.setProgress(p);
            }
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileChooserCb != null) fileChooserCb.onReceiveValue(null);
                fileChooserCb = cb;
                openPicker(params.getAcceptTypes(), "filechooser", null);
                return true;
            }
            @Override
            public boolean onJsAlert(WebView v, String url, String msg, final android.webkit.JsResult result) {
                runOnUiThread(() -> new android.app.AlertDialog.Builder(MainActivity.this)
                        .setTitle("我的小窝").setMessage(msg)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .setOnCancelListener(d -> result.cancel())
                        .show());
                return true;
            }
            @Override
            public boolean onJsConfirm(WebView v, String url, String msg, final android.webkit.JsResult result) {
                runOnUiThread(() -> new android.app.AlertDialog.Builder(MainActivity.this)
                        .setTitle("确认").setMessage(msg)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .show());
                return true;
            }
        });
        web.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) ->
                Toast.makeText(this, "请使用页面内的导出按钮保存文件", Toast.LENGTH_SHORT).show());

        // 目标文件带版本号，升级后必定重新释放内置 HTML；释放放后台线程，避免阻塞主线程
        final File target = new File(getFilesDir(), ASSET_NAME + ".v" + APP_VERSION);
        loadedTarget = target;
        new Thread(() -> {
            try {
                byte[] bytes = readAsset(ASSET_NAME);
                if (!target.exists() || target.length() != bytes.length) {
                    try (FileOutputStream out = new FileOutputStream(target)) { out.write(bytes); }
                }
                runOnUiThread(() -> {
                    if (progress != null) progress.setProgress(40);
                    if (web != null) web.loadUrl("file://" + target.getAbsolutePath());
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (web != null) web.loadUrl("file:///android_asset/" + ASSET_NAME);
                });
            }
        }, "life-asset-release").start();

        readExternalIntent(getIntent());
    }

    /** 载入看门狗：避免大文件解析或渲染进程异常时永久停在载入界面 */
    private void scheduleLoadWatchdog() {
        slowTick = () -> {
            if (!pageReady && loading != null && loading.getVisibility() == View.VISIBLE) {
                loadingHint.setText("正在载入词典与词书数据…\n首次启动稍慢，请再等几秒");
                if (progress != null) progress.setProgress(85);
            }
        };
        timeoutTick = () -> {
            if (!pageReady && loading != null && loading.getVisibility() == View.VISIBLE) {
                hideLoading();
                Toast.makeText(this, "载入较慢，如页面空白请重启应用", Toast.LENGTH_LONG).show();
            }
        };
        mainHandler.postDelayed(slowTick, 6000);
        mainHandler.postDelayed(timeoutTick, 18000);
    }

    private void hideLoading() {
        mainHandler.removeCallbacks(slowTick);
        mainHandler.removeCallbacks(timeoutTick);
        if (loading != null) loading.setVisibility(View.GONE);
    }

    private void showLoadError() {
        mainHandler.removeCallbacks(slowTick);
        mainHandler.removeCallbacks(timeoutTick);
        loading.setVisibility(View.VISIBLE);
        loadingHint.setText("载入失败，点击重试");
        loading.setOnClickListener(v -> {
            loading.setVisibility(View.VISIBLE);
            loadingHint.setText("我的小窝 · 正在载入…");
            pageReady = false;
            scheduleLoadWatchdog();
            if (loadedTarget != null) loadedTarget.delete();
            recreate();
        });
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream in = getAssets().open(name);
             java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    private boolean isSystemDark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** 状态栏物理高度（px），供网页在 env(safe-area-inset-top) 不可用时兜底 */
    private int statusBarHeightPx() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    /** 沉浸式透明状态栏：网页延伸到状态栏，由 CSS 安全区精确避让状态栏与挖孔；保留系统导航栏使边缘手势返回正常 */
    private void applySystemUi(boolean dark) {
        Window w = getWindow();
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.parseColor(dark ? "#1E211C" : "#FCFBF6"));
        View decor = w.getDecorView();
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        if (!dark) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility(flags);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean dark = isSystemDark();
        applySystemUi(dark);
        callJs("window.__lifeSystemTheme && window.__lifeSystemTheme(" + (dark ? "true" : "false") + ")");
        callJs("window.__lifeSystemMetrics && window.__lifeSystemMetrics(" + statusBarHeightPx() + ")");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readExternalIntent(intent);
    }

    private void readExternalIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri uri = intent.getData();
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) return;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            String name = "导入文件";
            try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0 && c.getString(idx) != null) name = c.getString(idx);
                }
            } catch (Exception ignored) {}
            pendingExternalJson = "{\"name\":" + jsStr(name) + ",\"base64\":\""
                    + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP) + "\"}";
            if (web != null) {
                String json = pendingExternalJson;
                pendingExternalJson = null;
                callJs("window.__lifeExternalFile && window.__lifeExternalFile(" + json + ")");
            }
        } catch (Exception ignored) {}
    }

    private void callJs(String script) {
        if (web != null) web.post(() -> web.evaluateJavascript(script, null));
    }

    private static String jsStr(String s) {
        if (s == null) return "\"\"";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }

    private void callback(String id, String json) {
        if (id == null || id.isEmpty()) return;
        callJs("window.__lifeNativeCallback && window.__lifeNativeCallback(" + jsStr(id) + "," + json + ")");
    }

    private void openPicker(String[] accept, String mode, String callbackId) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        if (accept != null && accept.length > 0) {
            String[] mimes = new String[accept.length];
            boolean allOk = true;
            for (int i = 0; i < accept.length; i++) {
                String a = accept[i].trim();
                if (a.startsWith(".")) a = extToMime(a);
                if (a == null) { allOk = false; break; }
                mimes[i] = a;
            }
            if (allOk) {
                intent.setType(mimes.length == 1 ? mimes[0] : "*/*");
                if (mimes.length > 1) intent.putExtra(Intent.EXTRA_MIME_TYPES, mimes);
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            pickCallback = callbackId;
            startActivityForResult(Intent.createChooser(intent, "选择文件"), REQ_PICK);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
            if (fileChooserCb != null) { fileChooserCb.onReceiveValue(null); fileChooserCb = null; }
        }
    }

    private static String extToMime(String ext) {
        switch (ext.toLowerCase(Locale.ROOT)) {
            case ".json": return "application/json";
            case ".csv": return "text/csv";
            case ".xls": return "application/vnd.ms-excel";
            case ".txt": return "text/plain";
            default: return null;
        }
    }

    private byte[] readUri(Uri uri) throws IOException {
        try (InputStream in = getContentResolver().openInputStream(uri);
             java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
            if (in == null) throw new IOException("无法读取文件");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK) {
            Uri uri = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
            if (uri == null) {
                if (fileChooserCb != null) { fileChooserCb.onReceiveValue(null); fileChooserCb = null; }
                callback(pickCallback, "{\"ok\":false,\"reason\":\"cancel\"}");
                pickCallback = null;
                return;
            }
            try {
                byte[] bytes = readUri(uri);
                String name = "导入文件";
                try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        if (idx >= 0 && c.getString(idx) != null) name = c.getString(idx);
                    }
                } catch (Exception ignored) {}
                String b64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
                if (fileChooserCb != null) {
                    fileChooserCb.onReceiveValue(new Uri[]{uri});
                    fileChooserCb = null;
                }
                callback(pickCallback, "{\"ok\":true,\"name\":" + jsStr(name)
                        + ",\"base64\":\"" + b64 + "\"}");
            } catch (Exception e) {
                callback(pickCallback, "{\"ok\":false,\"reason\":" + jsStr(e.getMessage()) + "}");
            }
            pickCallback = null;
        } else if (requestCode == REQ_SAVE) {
            Uri uri = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
            if (uri == null || saveCache == null) {
                callback(saveCallback, "{\"ok\":false,\"reason\":\"cancel\"}");
            } else {
                try (InputStream in = new FileInputStream(saveCache);
                     OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new IOException("无法写入目标文件");
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    callback(saveCallback, "{\"ok\":true,\"name\":" + jsStr(saveName) + "}");
                } catch (Exception e) {
                    callback(saveCallback, "{\"ok\":false,\"reason\":" + jsStr(e.getMessage()) + "}");
                }
            }
            if (saveCache != null) saveCache.delete();
            saveCache = null; saveCallback = null; saveName = null; saveMime = null;
        }
    }

    @Override
    public void onBackPressed() {
        // Android 侧边/系统手势返回 → 交给网页逐级处理；网页无需处理时正常退出
        web.evaluateJavascript("window.__lifeHandleBack ? window.__lifeHandleBack() : 'false'", value -> {
            if (!"true".equals(value)) runOnUiThread(this::finish);
        });
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(slowTick);
        mainHandler.removeCallbacks(timeoutTick);
        if (tts != null) { tts.stop(); tts.shutdown(); tts = null; }
        if (web != null) web.destroy();
        super.onDestroy();
    }

    private void ensureTts(final Runnable ready) {
        if (tts == null) {
            tts = new TextToSpeech(this, status -> {
                ttsReady = status == TextToSpeech.SUCCESS;
                if (ttsReady && pendingSpeakText != null) {
                    String t = pendingSpeakText, l = pendingSpeakLang;
                    float r = pendingSpeakRate;
                    pendingSpeakText = null;
                    doSpeak(t, l, r);
                } else if (ready != null) ready.run();
            });
        } else if (ready != null) ready.run();
    }

    private void doSpeak(String text, String lang, float rate) {
        if (tts == null || !ttsReady) return;
        Locale loc = Locale.UK;
        String lg = lang == null ? "" : lang.toLowerCase(Locale.ROOT);
        if (lg.contains("us")) loc = Locale.US;
        else if (lg.contains("zh") || lg.contains("cmn")) loc = Locale.CHINA;
        if (tts.isLanguageAvailable(loc) == TextToSpeech.LANG_MISSING_DATA
                || tts.isLanguageAvailable(loc) == TextToSpeech.LANG_NOT_SUPPORTED) {
            loc = lg.contains("zh") ? Locale.CHINA : Locale.ENGLISH;
        }
        tts.setLanguage(loc);
        tts.setSpeechRate(Math.max(0.5f, Math.min(1.5f, rate)));
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "life_utt");
    }

    private File decodeToCache(String base64, String prefix) throws IOException {
        byte[] bytes = Base64.decode(base64, Base64.NO_WRAP);
        File f = new File(getCacheDir(), prefix + "_" + UUID.randomUUID().toString().substring(0, 8));
        try (FileOutputStream out = new FileOutputStream(f)) { out.write(bytes); }
        return f;
    }

    /** 供 ACTION_SEND 分享的零依赖 ContentProvider */
    public static class LifeFileProvider extends android.content.ContentProvider {
        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
            File f = fileFor(uri);
            if (f == null || !f.exists()) return null;
            MatrixCursor c = new MatrixCursor(new String[]{"_display_name", "_size"});
            c.addRow(new Object[]{f.getName(), f.length()});
            return c;
        }
        @Override public String getType(Uri uri) { return "application/octet-stream"; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
            File f = fileFor(uri);
            if (f == null || !f.exists()) throw new FileNotFoundException(uri.toString());
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        private File fileFor(Uri uri) {
            String name = uri.getLastPathSegment();
            if (name == null || name.contains("..") || name.contains("/")) return null;
            return new File(getContext().getCacheDir(), name);
        }
    }

    /** 网页 JS 调用入口 */
    private class Bridge {
        @JavascriptInterface public boolean isNative() { return true; }
        @JavascriptInterface public String appVersion() { return APP_VERSION; }
        @JavascriptInterface public boolean isSystemDark() { return MainActivity.this.isSystemDark(); }
        @JavascriptInterface public int statusBarHeight() { return MainActivity.this.statusBarHeightPx(); }

        @JavascriptInterface
        public void speak(String text, String lang, double rate) {
            runOnUiThread(() -> {
                if (tts == null || !ttsReady) {
                    pendingSpeakText = text;
                    pendingSpeakLang = lang;
                    pendingSpeakRate = (float) rate;
                    ensureTts(null);
                } else {
                    doSpeak(text, lang, (float) rate);
                }
            });
        }
        @JavascriptInterface
        public void stopSpeak() {
            runOnUiThread(() -> { if (tts != null) tts.stop(); pendingSpeakText = null; });
        }

        @JavascriptInterface
        public void pickFile(String accept, String callbackId) {
            runOnUiThread(() -> openPicker(accept == null ? null : accept.split(","), "pick", callbackId));
        }

        @JavascriptInterface
        public void saveFile(String base64, String name, String mime, String callbackId) {
            runOnUiThread(() -> {
                try {
                    saveCache = decodeToCache(base64, "export");
                    saveCallback = callbackId;
                    saveName = name;
                    saveMime = (mime == null || mime.isEmpty()) ? "application/octet-stream" : mime;
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.setType(saveMime);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.putExtra(Intent.EXTRA_TITLE, name);
                    startActivityForResult(intent, REQ_SAVE);
                } catch (Exception e) {
                    callback(callbackId, "{\"ok\":false,\"reason\":" + jsStr(e.getMessage()) + "}");
                }
            });
        }

        @JavascriptInterface
        public void shareFile(String base64, String name, String mime) {
            runOnUiThread(() -> {
                try {
                    File f = decodeToCache(base64, "share");
                    Uri uri = Uri.parse("content://com.workbuddy.lifeworkbench.fileprovider/" + f.getName());
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType((mime == null || mime.isEmpty()) ? "application/octet-stream" : mime);
                    send.putExtra(Intent.EXTRA_STREAM, uri);
                    send.putExtra(Intent.EXTRA_SUBJECT, name);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "分享 " + name));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "分享失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }
    }
}
