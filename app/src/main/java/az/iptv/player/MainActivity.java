package az.iptv.player;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private WebView web;
    private FrameLayout root;
    private View fullView;
    private WebChromeClient.CustomViewCallback fullCallback;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0f1115"));
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);                       // sevimlilər üçün localStorage
        s.setMediaPlaybackRequiresUserGesture(false);       // kanal avtomatik başlasın
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW); // http:// kanallar da açılsın
        s.setAllowFileAccess(true);
        s.setAllowUniversalAccessFromFileURLs(true);        // pleylistləri istənilən saytdan yükləmək üçün

        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback cb) {
                // video tam ekran
                if (fullView != null) { cb.onCustomViewHidden(); return; }
                fullView = view;
                fullCallback = cb;
                root.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                web.setVisibility(View.GONE);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                hideBars(true);
            }

            @Override
            public void onHideCustomView() {
                if (fullView == null) return;
                root.removeView(fullView);
                fullView = null;
                web.setVisibility(View.VISIBLE);
                if (fullCallback != null) fullCallback.onCustomViewHidden();
                fullCallback = null;
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                hideBars(false);
            }
        });

        if (state != null) web.restoreState(state);
        else web.loadUrl("file:///android_asset/index.html");
    }

    @SuppressWarnings("deprecation")
    private void hideBars(boolean hide) {
        getWindow().getDecorView().setSystemUiVisibility(hide
                ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                  | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                : View.SYSTEM_UI_FLAG_VISIBLE);
    }

    /** JavaScript-dən çağırılan funksiyalar: window.Android.play(...), window.Android.check(...) */
    class Bridge {
        @JavascriptInterface
        public void play(String listJson, int index) {
            runOnUiThread(() -> {
                Intent i = new Intent(MainActivity.this, PlayerActivity.class);
                i.putExtra("list", listJson);
                i.putExtra("index", index);
                startActivityForResult(i, 1);
            });
        }

        @JavascriptInterface
        public void check(String listJson) {
            new Thread(() -> runCheck(listJson)).start();
        }
    }

    /** Hər kanala qısa sorğu göndərir; cavab verməyənləri "işləmir" sayır. 12 kanal paralel. */
    private void runCheck(String listJson) {
        ExecutorService pool = Executors.newFixedThreadPool(12);
        try {
            JSONArray list = new JSONArray(listJson);
            for (int i = 0; i < list.length(); i++) {
                JSONObject c = list.getJSONObject(i);
                pool.submit(() -> {
                    String url = c.optString("url");
                    boolean ok;
                    try { ok = probe(url, c.optString("ref"), c.optString("ua"), 0); }
                    catch (Throwable t) { ok = false; }
                    final String js = "onCheck(" + JSONObject.quote(url) + "," + ok + ")";
                    runOnUiThread(() -> web.evaluateJavascript(js, null));
                });
            }
        } catch (Exception ignored) {
        } finally {
            pool.shutdown();
        }
    }

    private boolean probe(String url, String ref, String ua, int hops) throws Exception {
        if (hops > 4) return false;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(7000);
        c.setReadTimeout(7000);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent", ua.isEmpty() ? PlayerActivity.DEFAULT_UA : ua);
        if (!ref.isEmpty()) c.setRequestProperty("Referer", ref);
        try {
            int code = c.getResponseCode();
            if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                return probe(new URL(new URL(url), c.getHeaderField("Location")).toString(), ref, ua, hops + 1);
            }
            if (code >= 400) return false;
            byte[] buf = new byte[512];
            InputStream in = c.getInputStream();
            int n = in.read(buf);
            if (n <= 0) return false;
            String head = new String(buf, 0, n, "UTF-8").trim();
            boolean looksHls = url.toLowerCase().contains(".m3u8") || head.startsWith("#EXTM3U");
            return !looksHls || head.startsWith("#EXTM3U");
        } finally {
            c.disconnect();
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (data == null) return;
        ArrayList<String> dead = data.getStringArrayListExtra("dead");
        if (dead == null) return;
        for (String u : dead) web.evaluateJavascript("markDead(" + JSONObject.quote(u) + ")", null);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (fullView != null) { web.getWebChromeClient().onHideCustomView(); return; }
        super.onBackPressed();
    }

    @Override protected void onPause() { super.onPause(); web.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); }
    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }
}
