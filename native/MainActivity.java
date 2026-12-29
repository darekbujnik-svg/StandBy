package pl.twojanazwa.standby;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.View;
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
    private final Map<String, String> panelRects = new HashMap<>();
    private View customView;
    private WebChromeClient.CustomViewCallback customCb;
    private FrameLayout customHolder;
    private WebView customOwner;
    private SensorManager sensorManager;
    private SensorEventListener lightListener;
    private long lastLuxSent = 0;
    private float lastLux = -1;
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
        st.setSupportMultipleWindows(true);
        st.setJavaScriptCanOpenWindowsAutomatically(true);
        st.setBuiltInZoomControls(true);
        st.setDisplayZoomControls(false);
        String ua = st.getUserAgentString();
        if (ua != null) {
            ua = ua.replace("; wv", "").replaceAll("Version/[0-9.]+ ", "");
            st.setUserAgentString(ua);
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                return handlePanelUrl(view, request.getUrl().toString());
            }
            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handlePanelUrl(view, url);
            }
        });
        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(new Runnable() { public void run() { request.grant(request.getResources()); } });
            }
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                                          android.os.Message resultMsg) {
                // Linki _blank otwieramy w tym samym panelu, nie na zewnątrz.
                WebView temp = new WebView(MainActivity.this);
                temp.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, android.webkit.WebResourceRequest request) {
                        String url = request.getUrl().toString();
                        if (!handlePanelUrl(view, url)) view.loadUrl(url);
                        return true;
                    }
                });
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(temp);
                resultMsg.sendToTarget();
                return true;
            }
            @Override
            public void onShowCustomView(View view, CustomViewCallback cb) {
                // Pełny ekran wideo tylko w obrębie panelu (nie na całym ekranie / w osobnym oknie).
                if (customView != null) { cb.onCustomViewHidden(); return; }
                FrameLayout decor = (FrameLayout) getWindow().getDecorView();
                FrameLayout holder = new FrameLayout(MainActivity.this);
                holder.setBackgroundColor(0xFF000000);
                holder.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                ViewGroup.LayoutParams lp = wv.getLayoutParams();
                FrameLayout.LayoutParams hlp = (lp instanceof FrameLayout.LayoutParams)
                        ? new FrameLayout.LayoutParams((FrameLayout.LayoutParams) lp)
                        : new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                decor.addView(holder, hlp);
                holder.bringToFront();
                customView = view; customCb = cb; customHolder = holder; customOwner = wv;
            }
            @Override
            public void onHideCustomView() { hideCustom(); }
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

    /** intent:// i market:// nie mogą cicho umierać: fallback ładujemy w panelu. */
    private boolean handlePanelUrl(WebView view, String url) {
        if (url == null) return false;
        if (url.startsWith("intent://")) {
            try {
                Intent intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                String fallback = intent.getStringExtra("browser_fallback_url");
                if (fallback != null && !fallback.isEmpty()) {
                    view.loadUrl(fallback);
                }
            } catch (Exception ignored) {}
            return true;
        }
        if (url.startsWith("market://details?id=")) {
            view.loadUrl("https://play.google.com/store/apps/details?id="
                    + url.substring("market://details?id=".length()));
            return true;
        }
        if (url.startsWith("market://") || url.startsWith("tel:") || url.startsWith("mailto:")
                || url.startsWith("sms:") || url.startsWith("geo:")) {
            return true;
        }
        return false;
    }

    private void hideCustom() {
        if (customHolder != null) {
            try { ((ViewGroup) customHolder.getParent()).removeView(customHolder); } catch (Exception ignored) {}
        }
        if (customCb != null) { try { customCb.onCustomViewHidden(); } catch (Exception ignored) {} }
        customView = null; customCb = null; customHolder = null; customOwner = null;
    }

    private void js(final String code) {
        runOnUiThread(new Runnable() { public void run() {
            try { getBridge().getWebView().evaluateJavascript(code, null); } catch (Exception ignored) {}
        } });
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
                String rect = Math.round(x * d) + "," + Math.round(y * d) + "," + Math.round(w * d) + "," + Math.round(h * d);
                boolean visible = wv.getVisibility() == android.view.View.VISIBLE;
                // Nie ruszamy panelu, jeśli nic się nie zmieniło – bringToFront/setLayoutParams co 400 ms
                // odtwarzało powierzchnię wideo i zatrzymywało YouTube po ~1 s.
                if (!(visible && rect.equals(panelRects.get(id)))) {
                    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                            Math.max(1, Math.round(w * d)), Math.max(1, Math.round(h * d)));
                    lp.leftMargin = Math.round(x * d);
                    lp.topMargin = Math.round(y * d);
                    wv.setLayoutParams(lp);
                    if (customOwner == wv && customHolder != null) customHolder.setLayoutParams(new FrameLayout.LayoutParams(lp));
                    panelRects.put(id, rect);
                    if (!visible) {
                        wv.setVisibility(android.view.View.VISIBLE);
                        wv.bringToFront();
                    }
                }
                if (!url.equals(panelUrls.get(id))) {
                    panelUrls.put(id, url);
                    wv.loadUrl(url);
                }
            } });
        }


        @JavascriptInterface
        public boolean hasLightSensor() {
            try {
                SensorManager sm = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
                return sm != null && sm.getDefaultSensor(Sensor.TYPE_LIGHT) != null;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public void startLight() {
            runOnUiThread(new Runnable() { public void run() {
                try {
                    if (lightListener != null) return;
                    sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
                    Sensor ls = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT);
                    if (ls == null) { js("window.onLux && onLux(-1)"); return; }
                    lightListener = new SensorEventListener() {
                        public void onSensorChanged(SensorEvent ev) {
                            float lux = ev.values[0];
                            long now = System.currentTimeMillis();
                            boolean big = lastLux < 0 || Math.abs(lux - lastLux) > Math.max(5f, lastLux * 0.25f);
                            if (now - lastLuxSent > 2000 || (big && now - lastLuxSent > 400)) {
                                lastLuxSent = now; lastLux = lux;
                                js("window.onLux && onLux(" + lux + ")");
                            }
                        }
                        public void onAccuracyChanged(Sensor sensor, int accuracy) {}
                    };
                    sensorManager.registerListener(lightListener, ls, SensorManager.SENSOR_DELAY_NORMAL);
                } catch (Exception e) { js("window.onLux && onLux(-1)"); }
            } });
        }

        @JavascriptInterface
        public void stopLight() {
            runOnUiThread(new Runnable() { public void run() {
                try {
                    if (lightListener != null && sensorManager != null) sensorManager.unregisterListener(lightListener);
                } catch (Exception ignored) {}
                lightListener = null; lastLux = -1;
            } });
        }

        /** Jasność prawdziwego podświetlenia ekranu (0.01–1.0); wartość < 0 = jasność systemowa. */
        @JavascriptInterface
        public void setScreenBrightness(final float v) {
            runOnUiThread(new Runnable() { public void run() {
                try {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = v < 0 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : Math.max(0.01f, Math.min(1f, v));
                    getWindow().setAttributes(lp);
                } catch (Exception ignored) {}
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
                        if (customOwner == e.getValue()) hideCustom();
                    }
                }
            } });
        }


        @JavascriptInterface
        public void installUpdate(final String url) {
            new Thread(new Runnable() { public void run() {
                try {
                    if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                        runOnUiThread(new Runnable() { public void run() {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception ignored) {}
                        } });
                        js("window.onUpdateState && onUpdateState('perm','')");
                        return;
                    }
                    File dir = new File(getCacheDir(), "update");
                    dir.mkdirs();
                    File f = new File(dir, "StandBy.apk");
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setInstanceFollowRedirects(true);
                    c.setConnectTimeout(20000);
                    c.setReadTimeout(30000);
                    int total = c.getContentLength();
                    InputStream in = c.getInputStream();
                    FileOutputStream out = new FileOutputStream(f);
                    byte[] buf = new byte[32768];
                    long done = 0;
                    int last = -1, n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        done += n;
                        if (total > 0) {
                            int pct = (int) (done * 100 / total);
                            if (pct != last) { last = pct; js("window.onUpdateProgress && onUpdateProgress(" + pct + ")"); }
                        }
                    }
                    out.close();
                    in.close();
                    Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", f);
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(uri, "application/vnd.android.package-archive");
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    js("window.onUpdateState && onUpdateState('installing','')");
                } catch (Exception e) {
                    String m = String.valueOf(e.getMessage()).replace("'", " ").replace("\n", " ");
                    js("window.onUpdateState && onUpdateState('error','" + m + "')");
                }
            } }).start();
        }


        @JavascriptInterface
        public void openApp(final String pkg, final String uri) {
            runOnUiThread(new Runnable() { public void run() {
                try {
                    Intent i;
                    if (uri != null && !uri.isEmpty()) {
                        i = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
                        i.setPackage(pkg);
                    } else {
                        i = getPackageManager().getLaunchIntentForPackage(pkg);
                    }
                    if (i == null) throw new Exception("brak aplikacji");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception e) {
                    try {
                        Intent l = getPackageManager().getLaunchIntentForPackage(pkg);
                        if (l == null) throw new Exception("brak");
                        l.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(l);
                    } catch (Exception e2) {
                        js("showToast('Nie znaleziono zainstalowanej aplikacji')");
                    }
                }
            } });
        }

        @JavascriptInterface
        public void httpPost(final String url, final String body, final String id) {
            new Thread(new Runnable() { public void run() {
                int code = -1; String resp = "";
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(4000); c.setReadTimeout(5000);
                    c.setRequestMethod("POST"); c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/json");
                    byte[] b = body.getBytes("UTF-8");
                    java.io.OutputStream os = c.getOutputStream(); os.write(b); os.close();
                    code = c.getResponseCode();
                    InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                    StringBuilder sb = new StringBuilder();
                    if (in != null) { java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(in, "UTF-8")); String line; while ((line = br.readLine()) != null) sb.append(line); br.close(); }
                    resp = sb.toString();
                    c.disconnect();
                } catch (Exception e) { code = -1; resp = String.valueOf(e); }
                js("window.onNativeHttp&&window.onNativeHttp(" + org.json.JSONObject.quote(id) + "," + code + "," + org.json.JSONObject.quote(resp) + ")");
            } }).start();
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
