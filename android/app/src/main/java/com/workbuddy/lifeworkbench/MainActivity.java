package com.workbuddy.lifeworkbench;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 本地网页壳：把内置的 life-growth-workbench.html 释放到应用私有目录后由 WebView 加载。
 * 使用 file:// 私有目录而非 assets://，保证 localStorage 与文件系统读写稳定。
 */
public class MainActivity extends Activity {
    private static final String ASSET_NAME = "life-growth-workbench.html";
    private WebView web;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());

        File target = new File(getFilesDir(), ASSET_NAME);
        try (InputStream in = getAssets().open(ASSET_NAME)) {
            long assetSize = in.available();
            if (!target.exists() || target.length() != assetSize) {
                try (FileOutputStream out = new FileOutputStream(target)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            }
        } catch (Exception ignored) {
            // 释放失败时回退直接加载 assets
            web.loadUrl("file:///android_asset/" + ASSET_NAME);
            return;
        }
        web.loadUrl("file://" + target.getAbsolutePath());
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
