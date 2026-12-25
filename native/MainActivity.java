package pl.twojanazwa.standby;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import com.getcapacitor.BridgeActivity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * StandBy + natywne panele WebView.
 * Strona w panelu ładuje się jako główna strona (top-level), a nie w iframe,
 * więc zakaz osadzania w ramce (X-Frame-Options / frame-ancestors) jej nie dotyczy.
 * JS zgłasza prostokąt panelu, natywny WebView leży dokładnie nad nim.
 */
public class MainActivity extends BridgeActivity {
    private final Map<String, WebView> panels = new HashMap<>();
    private final Map<String, String> panelUrls = new HashMap<>();
    private ValueCallback<Uri[]> fileCallback;
    private static final int FILE_CHOOSER = 4711;

    @Override
    public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        CookieManager.getInstance().setAcceptCookie(true);
        try {
            getBridge().getWebView().addJavascriptInterface(new PanelBridge(), "StandByNative");
        } catch (Exception ignored) {}
    }

    private WebView makePanel() {
        WebView wv = new WebView(this);
        WebSettings st = wv.getSettings();
        st.setJavaScriptEnabled(true);
        st.setDomStorageEnabled(true);
        st.setDatabaseEnabled(true);
        st.setMediaPlaybackRequiresUserGesture(false);
        st.setAllowFileAccess(true);
        st.setAllowContentAccess(true);
        st.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        st.setLoadWithOverviewMode(true);
        st.setUseWideViewPort(true);
        st.setSupportZoom(true);
        st.setBuiltInZoomControls(true);
        st.setDisplayZoomControls(false);
        String ua = st.getUserAgentString();
        if (ua != null) {
            ua = ua.replace("; wv", "").replaceAll("Version/[0-9.]+ ", "");
            st.setUserAgentString(ua);
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
        wv.setWebViewClient(new WebViewClient());
        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(new Runnable() { public void run() { request.grant(request.getResources()); } });
            }
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent intent = params.createIntent();
                try {
                    startActivityForResult(intent, FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
            }
        });
        return wv;
    }

    public class PanelBridge {
        @JavascriptInterface
        public void showPanel(final String id, final String url,
                              final float x, final float y, final float w, final float h) {
            runOnUiThread(new Runnable() { public void run() {
                WebView wv = panels.get(id);
                if (wv == null) {
                    wv = makePanel();
                    panels.put(id, wv);
                    FrameLayout decor = (FrameLayout) getWindow().getDecorView();
                    decor.addView(wv, new FrameLayout.LayoutParams(10, 10));
                }
                float d = getResources().getDisplayMetrics().density;
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        Math.max(1, Math.round(w * d)), Math.max(1, Math.round(h * d)));
                lp.leftMargin = Math.round(x * d);
                lp.topMargin = Math.round(y * d);
                wv.setLayoutParams(lp);
                wv.setVisibility(android.view.View.VISIBLE);
                wv.bringToFront();
                if (!url.equals(panelUrls.get(id))) {
                    panelUrls.put(id, url);
                    wv.loadUrl(url);
                }
            } });
        }

        @JavascriptInterface
        public void keepPanels(final String csv) {
            runOnUiThread(new Runnable() { public void run() {
                Set<String> keep = new HashSet<>();
                if (csv != null && !csv.isEmpty()) {
                    for (String id : csv.split(",")) keep.add(id.trim());
                }
                for (Map.Entry<String, WebView> e : panels.entrySet()) {
                    if (!keep.contains(e.getKey())) {
                        e.getValue().setVisibility(android.view.View.GONE);
                    }
                }
            } });
        }

        @JavascriptInterface
        public void reloadPanel(final String id) {
            runOnUiThread(new Runnable() { public void run() {
                WebView wv = panels.get(id);
                if (wv != null) wv.reload();
            } });
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER && fileCallback != null) {
            Uri[] result = null;
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                result = new Uri[]{data.getData()};
            }
            fileCallback.onReceiveValue(result);
            fileCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        for (WebView wv : panels.values()) {
            if (wv.getVisibility() == android.view.View.VISIBLE && wv.canGoBack()) {
                wv.goBack();
                return;
            }
        }
        super.onBackPressed();
    }
}
