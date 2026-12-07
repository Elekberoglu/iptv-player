package az.iptv.player;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.media3.cast.CastPlayer;
import androidx.media3.cast.SessionAvailabilityListener;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import androidx.mediarouter.app.MediaRouteButton;

import com.google.android.gms.cast.framework.CastButtonFactory;
import com.google.android.gms.cast.framework.CastContext;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Doğma (native) pleyer: telefonda ExoPlayer, televizorda Google Cast (Chromecast). */
public class PlayerActivity extends Activity {
    static final String DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";

    private ExoPlayer player;          // telefonda oynadan
    private CastPlayer castPlayer;     // televizorda oynadan (Cast qoşulanda)
    private Player current;            // hazırda aktiv olan
    private PlayerView view;
    private TextView label;
    private LinearLayout topRight;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayList<String> dead = new ArrayList<>();
    private final HashSet<Integer> triedHls = new HashSet<>();
    private final Map<String, Map<String, String>> hostHeaders = new HashMap<>();
    private final List<String> names = new ArrayList<>();
    private final List<MediaItem> items = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        view = new PlayerView(this);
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

        // Yuxarı sağ: Cast düyməsi + "digər tətbiq" düyməsi
        topRight = new LinearLayout(this);
        topRight.setOrientation(LinearLayout.HORIZONTAL);
        topRight.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        tp.setMargins(24, 24, 24, 24);
        root.addView(topRight, tp);

        try {
            ContextThemeWrapper dark = new ContextThemeWrapper(this,
                    androidx.appcompat.R.style.Theme_AppCompat_NoActionBar);
            MediaRouteButton castBtn = new MediaRouteButton(dark);
            CastButtonFactory.setUpMediaRouteButton(getApplicationContext(), castBtn);
            int size = (int) (56 * getResources().getDisplayMetrics().density);
            topRight.addView(castBtn, new LinearLayout.LayoutParams(size, size));
        } catch (Throwable t) {
            // Google Play xidmətləri olmayan cihaz: Cast düyməsi olmur
        }

        Button other = new Button(this);
        other.setText("Digər tətbiq");
        other.setAllCaps(false);
        other.setTextColor(Color.WHITE);
        other.setBackgroundColor(0x66000000);
        other.setOnClickListener(v -> openInOtherApp());
        topRight.addView(other);

        view.setControllerVisibilityListener(
                (PlayerView.ControllerVisibilityListener) vis -> topRight.setVisibility(vis));
        setContentView(root);
        hideBars();

        int index = getIntent().getIntExtra("index", 0);
        try {
            JSONArray list = new JSONArray(getIntent().getStringExtra("list"));
            for (int i = 0; i < list.length(); i++) {
                JSONObject c = list.getJSONObject(i);
                String url = c.optString("url");
                String name = c.optString("name", "Kanal");
                names.add(name);
                Map<String, String> h = new HashMap<>();
                h.put("User-Agent", c.optString("ua").isEmpty() ? DEFAULT_UA : c.optString("ua"));
                if (!c.optString("ref").isEmpty()) h.put("Referer", c.optString("ref"));
                String host = Uri.parse(url).getHost();
                if (host != null) hostHeaders.put(host, h);
                MediaItem.Builder b = new MediaItem.Builder().setUri(url).setMediaId(url)
                        .setMediaMetadata(new MediaMetadata.Builder().setTitle(name).build());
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

        // Google Cast: televizor seçiləndə yayın ora keçir, ayrılanda telefona qayıdır
        try {
            castPlayer = new CastPlayer(CastContext.getSharedInstance(this));
            castPlayer.setSessionAvailabilityListener(new SessionAvailabilityListener() {
                @Override public void onCastSessionAvailable() { switchTo(castPlayer); }
                @Override public void onCastSessionUnavailable() { switchTo(player); }
            });
            castPlayer.addListener(new Player.Listener() {
                @Override
                public void onPlayerError(PlaybackException e) {
                    showLabel("TV bu kanalı aça bilmədi — başqa kanal seçin və ya \"Digər tətbiq\"");
                }
            });
        } catch (Throwable t) {
            castPlayer = null;
        }

        if (castPlayer != null && castPlayer.isCastSessionAvailable()) {
            current = player;
            switchTo(castPlayer);
        } else {
            current = player;
            view.setPlayer(player);
            player.prepare();
            player.play();
        }
    }

    /** Oynatmanı telefon ↔ televizor arasında keçirir, eyni kanaldan davam edir. */
    private void switchTo(Player target) {
        if (target == null || target == current && view.getPlayer() == target) return;
        int index = current != null ? current.getCurrentMediaItemIndex() : 0;
        if (current != null && current != target) current.stop();
        current = target;
        view.setPlayer(target);
        if (target == castPlayer) {
            // Televizora mime tipi lazımdır; naməlumsa HLS hesab edirik
            List<MediaItem> castItems = new ArrayList<>();
            for (MediaItem m : items) {
                String mt = m.localConfiguration != null ? m.localConfiguration.mimeType : null;
                if (mt == null) {
                    String u = m.mediaId.toLowerCase();
                    mt = u.contains(".mp4") ? MimeTypes.VIDEO_MP4 : MimeTypes.APPLICATION_M3U8;
                }
                castItems.add(m.buildUpon().setMimeType(mt).build());
            }
            castPlayer.setMediaItems(castItems, index, C.TIME_UNSET);
            castPlayer.prepare();
            castPlayer.play();
            showLabel("📺 TV-də oynayır: " + names.get(index));
        } else {
            player.seekTo(index, C.TIME_UNSET);
            player.prepare();
            player.play();
            showLabel("📱 Telefonda: " + names.get(index));
        }
    }

    /** Chromecast-i olmayan Smart TV-lər üçün: yayını başqa tətbiqə ver (Web Video Cast, VLC). */
    private void openInOtherApp() {
        MediaItem cur = current != null ? current.getCurrentMediaItem() : null;
        if (cur == null) return;
        Intent v = new Intent(Intent.ACTION_VIEW);
        v.setDataAndType(Uri.parse(cur.mediaId), "video/*");
        v.putExtra("title", names.get(current.getCurrentMediaItemIndex()));
        try {
            current.pause();
            startActivity(Intent.createChooser(v, "Hansı tətbiqlə açılsın?"));
        } catch (ActivityNotFoundException e) {
            showLabel("Uyğun tətbiq yoxdur — Play Store-dan \"Web Video Cast\" quraşdırın");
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
        if (current != null && e.getAction() == KeyEvent.ACTION_DOWN) {
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_CHANNEL_UP:
                case KeyEvent.KEYCODE_PAGE_UP:
                    current.seekToPreviousMediaItem(); return true;
                case KeyEvent.KEYCODE_CHANNEL_DOWN:
                case KeyEvent.KEYCODE_PAGE_DOWN:
                    current.seekToNextMediaItem(); return true;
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
        if (castPlayer != null) {
            castPlayer.setSessionAvailabilityListener(null);
            castPlayer.release();   // TV-dəki yayın davam edir
        }
        if (player != null) player.release();
        super.onDestroy();
    }
}
