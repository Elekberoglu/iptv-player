package az.iptv.player;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.nio.file.Files;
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
        // Cast cihazlarını (Chromecast / TV) əvvəlcədən axtarmağa başla
        try { com.google.android.gms.cast.framework.CastContext.getSharedInstance(this); } catch (Throwable ignored) { }

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0f1115"));
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        showLastCrash();

        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true);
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

    /** Əvvəlki çökmənin mətnini göstərir ki, istifadəçi onu kopyalayıb göndərə bilsin. */
    private void showLastCrash() {
        try {
            File f = new File(getFilesDir(), App.CRASH_FILE);
            if (!f.exists()) return;
            String text = new String(Files.readAllBytes(f.toPath()), "UTF-8");
            f.delete();
            TextView tv = new TextView(this);
            tv.setText(text);
            tv.setTextIsSelectable(true);
            tv.setTextSize(11);
            tv.setPadding(40, 20, 40, 20);
            ScrollView sv = new ScrollView(this);
            sv.addView(tv);
            new AlertDialog.Builder(this)
                    .setTitle("Tətbiq əvvəlki dəfə çökdü")
                    .setMessage("Bu mətni kopyalayıb Claude-a göndərin:")
                    .setView(sv)
                    .setPositiveButton("Kopyala", (d, w) -> {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("IPTV xəta", text));
                    })
                    .setNegativeButton("Bağla", null)
                    .show();
        } catch (Throwable ignored) { }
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
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            JSONArray list = new JSONArray(listJson);
            for (int i = 0; i < list.length(); i++) {
                JSONObject c = list.getJSONObject(i);
                pool.submit(() -> {
                    String url = c.optString("url");
                    boolean ok;
                    try {
                        // zəif internetdə səhvən "işləmir" çıxmasın deyə ikinci cəhd
                        ok = probe(url, c.optString("ref"), c.optString("ua"), 0)
                          || probe(url, c.optString("ref"), c.optString("ua"), 0);
                    }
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

    /** Sorğunun nəticəsi: son ünvan (yönləndirmədən sonra), oxunan baytlar. */
    private static class Resp { String url; byte[] data; int n; }

    private Resp fetch(String url, String ref, String ua, int limit) {
        try {
            for (int hop = 0; hop < 5; hop++) {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent", ua.isEmpty() ? PlayerActivity.DEFAULT_UA : ua);
                if (!ref.isEmpty()) c.setRequestProperty("Referer", ref);
                try {
                    int code = c.getResponseCode();
                    String loc = c.getHeaderField("Location");
                    if (code >= 300 && code < 400 && loc != null) { url = new URL(new URL(url), loc).toString(); continue; }
                    if (code >= 400) return null;
                    InputStream in = c.getInputStream();
                    byte[] buf = new byte[limit];
                    int n = 0, r;
                    while (n < limit && (r = in.read(buf, n, limit - n)) > 0) n += r;
                    if (n == 0) return null;
                    Resp out = new Resp(); out.url = url; out.data = buf; out.n = n;
                    return out;
                } finally { c.disconnect(); }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** Kanalı "konkret" yoxlayır: pleylist → keyfiyyət pleylisti → ilk video parçası.
     *  Yalnız video parçası həqiqətən yüklənəndə kanal "işləyir" sayılır. */
    private boolean probe(String url, String ref, String ua, int depth) throws Exception {
        if (depth > 3) return false;
        boolean hlsUrl = url.toLowerCase().contains(".m3u8");
        Resp r = fetch(url, ref, ua, hlsUrl ? 65536 : 4096);
        if (r == null) return false;
        String text = new String(r.data, 0, Math.min(r.n, 65536), "UTF-8").trim();
        if (!text.startsWith("#EXTM3U")) return !hlsUrl;   // adi video axını: bayt gəlirsə işləyir
        String next = null;
        for (String line : text.split("\\r?\\n")) {
            line = line.trim();
            if (!line.isEmpty() && !line.startsWith("#")) { next = line; break; }
        }
        if (next == null) return false;
        String abs = new URL(new URL(r.url), next).toString();
        if (text.contains("#EXT-X-STREAM-INF")) return probe(abs, ref, ua, depth + 1);  // keyfiyyət seçimi
        if (next.toLowerCase().contains(".m3u8")) return probe(abs, ref, ua, depth + 1);
        return fetch(abs, ref, ua, 2048) != null;   // ilk video parçası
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
