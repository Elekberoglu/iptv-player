package az.iptv.player;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Doğma (native) pleyer: ExoPlayer. Brauzerdən fərqli olaraq CORS yoxdur,
 *  Referer / User-Agent başlıqlarını göndərə bilir və daha çox formatı açır. */
public class PlayerActivity extends Activity {
    static final String DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";

    private ExoPlayer player;
    private TextView label;
    private Button castBtn;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayList<String> dead = new ArrayList<>();
    private final HashSet<Integer> triedHls = new HashSet<>();
    private final Map<String, Map<String, String>> hostHeaders = new HashMap<>();
    private final List<String> names = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        PlayerView view = new PlayerView(this);
        root.addView(view);
        label = new TextView(this);
        label.setTextColor(Color.WHITE);
        label.setTextSize(18);
        label.setBackgroundColor(0x99000000);
        label.setPadding(28, 14, 28, 14);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        lp.setMargins(32, 32, 32, 32);
        root.addView(label, lp);

        // TV-yə göndər: yayını Chromecast / Smart TV-yə ötürən tətbiqə (Web Video Cast, VLC və s.) verir
        castBtn = new Button(this);
        castBtn.setText("📡 TV-yə göndər");
        castBtn.setAllCaps(false);
        castBtn.setTextColor(Color.WHITE);
        castBtn.setBackgroundColor(0xCC3EA6FF);
        castBtn.setPadding(32, 16, 32, 16);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        cp.setMargins(32, 32, 32, 32);
        root.addView(castBtn, cp);
        castBtn.setOnClickListener(v -> sendToTv());
        view.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) vis -> castBtn.setVisibility(vis));
        setContentView(root);
        hideBars();

        List<MediaItem> items = new ArrayList<>();
        int index = getIntent().getIntExtra("index", 0);
        try {
            JSONArray list = new JSONArray(getIntent().getStringExtra("list"));
            for (int i = 0; i < list.length(); i++) {
                JSONObject c = list.getJSONObject(i);
                String url = c.optString("url");
                names.add(c.optString("name", "Kanal"));
                Map<String, String> h = new HashMap<>();
                h.put("User-Agent", c.optString("ua").isEmpty() ? DEFAULT_UA : c.optString("ua"));
                if (!c.optString("ref").isEmpty()) h.put("Referer", c.optString("ref"));
                String host = Uri.parse(url).getHost();
                if (host != null) hostHeaders.put(host, h);
                MediaItem.Builder b = new MediaItem.Builder().setUri(url).setMediaId(url);
                if (url.toLowerCase().contains(".m3u8")) b.setMimeType(MimeTypes.APPLICATION_M3U8);
                items.add(b.build());
            }
        } catch (Exception e) {
            finish();
            return;
        }

        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(DEFAULT_UA)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(10000)
                .setReadTimeoutMs(15000);
        // Hər kanalın öz Referer/User-Agent başlığını onun serverinə göndər
        ResolvingDataSource.Factory ds = new ResolvingDataSource.Factory(http, spec -> {
            Map<String, String> h = hostHeaders.get(spec.uri.getHost());
            return h == null ? spec : spec.withAdditionalHeaders(h);
        });

        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(ds))
                .build();
        view.setPlayer(player);
        view.setKeepScreenOn(true);

        player.addListener(new Player.Listener() {
            @Override
            public void onMediaItemTransition(MediaItem item, int reason) {
                showLabel(names.get(player.getCurrentMediaItemIndex()));
                if (player.getPlaybackState() == Player.STATE_IDLE) player.prepare();
            }

            @Override
            public void onPlayerError(PlaybackException e) {
                int i = player.getCurrentMediaItemIndex();
                MediaItem cur = player.getCurrentMediaItem();
                // Uzantısı olmayan link: bir dəfə də HLS kimi sına
                if (cur != null && !triedHls.contains(i) && !MimeTypes.APPLICATION_M3U8.equals(
                        cur.localConfiguration == null ? null : cur.localConfiguration.mimeType)) {
                    triedHls.add(i);
                    player.replaceMediaItem(i, cur.buildUpon().setMimeType(MimeTypes.APPLICATION_M3U8).build());
                    player.prepare();
                    return;
                }
                if (cur != null && !dead.contains(cur.mediaId)) dead.add(cur.mediaId);
                showLabel("✕ " + names.get(i) + " açılmadı — növbəti kanala keçin (▶▶)");
            }
        });

        player.setMediaItems(items, index, 0);
        player.prepare();
        player.play();
    }

    private void sendToTv() {
        MediaItem cur = player.getCurrentMediaItem();
        if (cur == null) return;
        Intent v = new Intent(Intent.ACTION_VIEW);
        v.setDataAndType(Uri.parse(cur.mediaId), "video/*");
        v.putExtra("title", names.get(player.getCurrentMediaItemIndex()));
        try {
            player.pause();
            startActivity(Intent.createChooser(v, "TV-yə göndər"));
        } catch (ActivityNotFoundException e) {
            showLabel("Göndərmək üçün tətbiq yoxdur — Play Store-dan \"Web Video Cast\" quraşdırın");
        }
    }

    private void showLabel(String text) {
        label.setText(text);
        label.setVisibility(View.VISIBLE);
        ui.removeCallbacksAndMessages(null);
        ui.postDelayed(() -> label.setVisibility(View.GONE), 4000);
    }

    @SuppressWarnings("deprecation")
    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (player != null && e.getAction() == KeyEvent.ACTION_DOWN) {
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_CHANNEL_UP:
                case KeyEvent.KEYCODE_PAGE_UP:
                    player.seekToPreviousMediaItem(); return true;
                case KeyEvent.KEYCODE_CHANNEL_DOWN:
                case KeyEvent.KEYCODE_PAGE_DOWN:
                    player.seekToNextMediaItem(); return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public void finish() {
        Intent out = new Intent();
        out.putStringArrayListExtra("dead", dead);
        setResult(RESULT_OK, out);
        super.finish();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (player != null) player.release();
        super.onDestroy();
    }
}
