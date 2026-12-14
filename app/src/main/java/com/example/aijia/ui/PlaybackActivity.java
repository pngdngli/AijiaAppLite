package com.example.aijia.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.example.aijia.AijiaApp;
import com.example.aijia.R;
import com.example.aijia.api.PlaybackSegment;
import com.example.aijia.auth.SessionManager;
import com.example.aijia.media.NativePlayer;
import com.example.aijia.util.Tasks;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 云回放/历史录像页：选日期 -> 列出当天录像时段 -> 点时段播放 HLS + 全屏 */
public class PlaybackActivity extends Activity {
    private TextView tvDevice, tvHint, tvPlayTitle, tvCurTime, tvTotalTime;
    private SeekBar seekBar;
    private boolean seeking = false;
    private ListView listSegments;
    private View playerContainer, titleBar, tvHintView, playbackControls, bottomNav, playbackRoot;
    /** 进入全屏前的窗口背景，退出全屏时还原（避免浅色 bg_page 从视频 letterbox 两侧露出白边） */
    private Drawable originalWindowBackground;
    private SurfaceView surfaceView;
    private AspectRatioFrameLayout playerFrame;
    private ImageButton btnFullscreen;

    private SessionManager session;
    private String macId, deviceName;
    private String currentRange = "";
    private String pendingUrl = "";
    private final Calendar cal = Calendar.getInstance();
    private final List<PlaybackSegment> segments = new ArrayList<>();
    private SegmentAdapter adapter;
    private final NativePlayer player = new NativePlayer();
    private boolean destroyed = false;
    private boolean surfaceReady = false;
    private boolean fullscreen = false;

    private final SimpleDateFormat dayFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault());
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_playback);
        macId = getIntent().getStringExtra("macId");
        deviceName = getIntent().getStringExtra("name");
        if (macId == null) macId = "";
        if (deviceName == null || deviceName.isEmpty()) deviceName = "摄像头";
        session = ((AijiaApp) getApplication()).getSession();

        tvDevice = findViewById(R.id.tvDevice);
        tvHint = findViewById(R.id.tvHint);
        tvHintView = findViewById(R.id.tvHint);
        listSegments = findViewById(R.id.listSegments);
        playerContainer = findViewById(R.id.playerContainer);
        playbackRoot = findViewById(R.id.playbackRoot);
        originalWindowBackground = getWindow().getDecorView().getBackground();
        if (originalWindowBackground == null) {
            originalWindowBackground = new ColorDrawable(getResources().getColor(R.color.bg_page));
        }
        surfaceView = findViewById(R.id.surfaceView);
        tvPlayTitle = findViewById(R.id.tvPlayTitle);
        tvCurTime = findViewById(R.id.tvCurTime);
        tvTotalTime = findViewById(R.id.tvTotalTime);
        seekBar = findViewById(R.id.seekBar);
        bindSeekBar();
        playerFrame = findViewById(R.id.playerFrame);
        btnFullscreen = findViewById(R.id.btnFullscreen);
        titleBar = findViewById(R.id.titleBar);
        playbackControls = findViewById(R.id.playbackControls);
        bottomNav = findViewById(R.id.bottomNav);

        tvDevice.setText(deviceName + " · 云回放");
        adapter = new SegmentAdapter();
        listSegments.setAdapter(adapter);

        findViewById(R.id.btnBack).setOnClickListener(v -> {
            if (fullscreen) toggleFullscreen(); else finish();
        });
        findViewById(R.id.btnClosePlayer).setOnClickListener(v -> closePlayer());
        btnFullscreen.setOnClickListener(v -> toggleFullscreen());
        bindBottomNav();

        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                surfaceReady = true;
                if (player.isPlaying()) player.rebindSurface(surfaceView);
                else if (!pendingUrl.isEmpty()) { play(pendingUrl); pendingUrl = ""; }
            }
            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {
                if (player.isPlaying()) player.rebindSurface(surfaceView);
            }
            @Override public void surfaceDestroyed(SurfaceHolder h) {
                surfaceReady = false;
                player.rebindSurface(null);
            }
        });

        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        loadSegments();

        if (getIntent().getBooleanExtra("autoPlay", false)) {
            long s = getIntent().getLongExtra("startSec", 0);
            long e = getIntent().getLongExtra("endSec", 0);
            if (e > s) playSegment(new PlaybackSegment(s, e));
        }
    }

    /** 进度条：拖动时 seek，拖动过程中不被进度回调覆盖 */
    private void bindSeekBar() {
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) tvCurTime.setText(fmtTime(progress));
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { seeking = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                seeking = false;
                player.seekTo(sb.getProgress());
            }
        });
    }

    private void updateProgress(long positionMs, long durationMs) {
        if (destroyed || seeking) return;
        int dur = (int) Math.max(0, durationMs);
        int pos = (int) Math.max(0, Math.min(positionMs, dur));
        if (seekBar.getMax() != dur) seekBar.setMax(dur);
        seekBar.setProgress(pos);
        tvCurTime.setText(fmtTime(pos));
        tvTotalTime.setText(fmtTime(dur));
    }

    private static String fmtTime(long ms) {
        long total = Math.max(0, ms) / 1000;
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        return h > 0 ? String.format(Locale.getDefault(), "%d:%02d:%02d", h, m, s)
                : String.format(Locale.getDefault(), "%02d:%02d", m, s);
    }

    private void bindBottomNav() {
        findViewById(R.id.tabDevices).setOnClickListener(v -> openTab(0));
        findViewById(R.id.tabPlayback).setOnClickListener(v -> openTab(1));
        findViewById(R.id.tabMe).setOnClickListener(v -> openTab(2));
        selectTabVisual(1);
    }

    private void openTab(int tab) {
        Intent intent = new Intent(this, HomeActivity.class);
        intent.putExtra("tab", tab);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }

    private void selectTabVisual(int active) {
        int on = getResources().getColor(R.color.colorPrimary);
        int off = getResources().getColor(R.color.nav_unselected);
        ((ImageView) findViewById(R.id.ivTabDevices)).setColorFilter(active == 0 ? on : off);
        ((TextView) findViewById(R.id.tvTabDevices)).setTextColor(active == 0 ? on : off);
        ((ImageView) findViewById(R.id.ivTabPlayback)).setColorFilter(active == 1 ? on : off);
        ((TextView) findViewById(R.id.tvTabPlayback)).setTextColor(active == 1 ? on : off);
        ((ImageView) findViewById(R.id.ivTabMe)).setColorFilter(active == 2 ? on : off);
        ((TextView) findViewById(R.id.tvTabMe)).setTextColor(active == 2 ? on : off);
    }

    /** 全屏 <-> 内嵌窗口切换 */
    private void toggleFullscreen() {
        fullscreen = !fullscreen;
        setRequestedOrientation(fullscreen
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        titleBar.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        tvHintView.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        // 进度条/全屏按钮叠在画面内部 overlay，内嵌与全屏都保留；只隐藏播放框外部的标题行
        playbackControls.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        listSegments.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        bottomNav.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        btnFullscreen.setImageResource(fullscreen
                ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);
        playerFrame.setFullscreen(fullscreen);

        // 全屏时让播放器容器去掉卡片边距并撑满剩余空间
        LinearLayout.LayoutParams cLp = (LinearLayout.LayoutParams) playerContainer.getLayoutParams();
        LinearLayout.LayoutParams fLp = (LinearLayout.LayoutParams) playerFrame.getLayoutParams();
        int margin = (int) (16 * getResources().getDisplayMetrics().density);
        if (fullscreen) {
            // 全屏：窗口/根布局/容器/播放器一律纯黑底，视频按原始比例居中，
            // letterbox 两侧留出黑边（对齐官方效果），不会露出浅色 bg_page 白边。
            getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
            playbackRoot.setBackgroundColor(Color.BLACK);
            playerContainer.setBackgroundColor(Color.BLACK);
            playerFrame.setBackgroundColor(Color.BLACK);
            cLp.setMargins(0, 0, 0, 0);
            cLp.height = 0;
            cLp.weight = 1;
            cLp.gravity = Gravity.CENTER; // 视频区域在黑底容器中居中
            // 宽高用 wrap_content，交由 AspectRatioFrameLayout 按视频比例等比测量，
            // 画面不铺满、四周留黑边（未拿到比例前回退为铺满）
            fLp.width = LinearLayout.LayoutParams.WRAP_CONTENT;
            fLp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
            fLp.gravity = Gravity.CENTER;
        } else {
            if (originalWindowBackground != null) getWindow().setBackgroundDrawable(originalWindowBackground);
            playbackRoot.setBackgroundResource(R.color.bg_page);
            playerContainer.setBackgroundResource(R.drawable.bg_card);
            playerFrame.setBackgroundResource(R.drawable.bg_player);
            cLp.setMargins(margin, 0, margin, (int) (10 * getResources().getDisplayMetrics().density));
            cLp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
            cLp.weight = 0;
            cLp.gravity = Gravity.NO_GRAVITY;
            fLp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            fLp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
            fLp.gravity = Gravity.NO_GRAVITY;
        }
        playerContainer.setLayoutParams(cLp);
        playerFrame.setLayoutParams(fLp);

        if (fullscreen) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            hideSystemBars();
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
    }

    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    @Override public void onBackPressed() {
        if (fullscreen) toggleFullscreen(); else super.onBackPressed();
    }

    private void loadSegments() {
        tvHint.setText("加载中...");
        Tasks.run(() -> {
            long startSec = cal.getTimeInMillis() / 1000;
            long endSec = startSec + 86400;
            return session.api().getPlaybackChannels(macId, startSec, endSec, session.credentials().getVssToken());
        }, new Tasks.Callback<List<PlaybackSegment>>() {
            @Override public void onSuccess(List<PlaybackSegment> list) {
                if (destroyed) return;
                segments.clear();
                segments.addAll(list);
                adapter.notifyDataSetChanged();
                tvHint.setText(list.isEmpty() ? "当天暂无云录像" : "共 " + list.size() + " 段录像 · 点击播放");
            }
            @Override public void onError(Exception e) {
                if (destroyed) return;
                Toast.makeText(PlaybackActivity.this, "获取回放列表失败：" + msg(e), Toast.LENGTH_LONG).show();
                tvHint.setText("获取失败，请重试");
            }
        });
    }

    private void playSegment(PlaybackSegment seg) {
        final String range = deviceName + " " + timeFmt.format(new Date(seg.startSec * 1000))
                + "-" + timeFmt.format(new Date(seg.endSec * 1000));
        currentRange = range;
        tvPlayTitle.setText(range + " · 加载中");
        playerContainer.setVisibility(View.VISIBLE);
        Tasks.run(() -> {
            long startMs = Math.max(0, seg.startSec - 2) * 1000;
            long endMs = (seg.endSec + 2) * 1000;
            return session.api().createPlayback(macId, startMs, endMs, session.credentials().getVssToken());
        }, new Tasks.Callback<String>() {
            @Override public void onSuccess(String url) {
                if (destroyed) return;
                if (surfaceReady) { play(url); pendingUrl = ""; }
                else pendingUrl = url;
                tvPlayTitle.setText(range);
            }
            @Override public void onError(Exception e) {
                if (destroyed) return;
                tvPlayTitle.setText("回放加载失败");
                Toast.makeText(PlaybackActivity.this, "播放失败：" + msg(e), Toast.LENGTH_LONG).show();
            }
        });
    }

    private void play(String url) {
        try {
            seeking = false;
            seekBar.setMax(0);
            seekBar.setProgress(0);
            tvCurTime.setText("00:00");
            tvTotalTime.setText("00:00");
            player.play(this, surfaceView, url,
                    "https://video.komect.com/ydkj/backPlay", new NativePlayer.Listener() {
                        @Override public void onPlaying() {
                            runOnUiThread(() -> tvPlayTitle.setText(currentRange + " · 播放中"));
                        }
                        @Override public void onError(String message) {
                            runOnUiThread(() -> {
                                tvPlayTitle.setText("回放错误");
                                Toast.makeText(PlaybackActivity.this,
                                        "回放错误：" + message,
                                        Toast.LENGTH_LONG).show();
                            });
                        }
                        @Override public void onVideoSize(int width, int height) {
                            runOnUiThread(() -> playerFrame.setVideoAspect(width, height));
                        }
                        @Override public void onProgress(long positionMs, long durationMs) {
                            runOnUiThread(() -> updateProgress(positionMs, durationMs));
                        }
                        @Override public void onPlaybackEnded() {
                            runOnUiThread(() -> {
                                seekBar.setProgress(seekBar.getMax());
                                tvCurTime.setText(tvTotalTime.getText());
                                tvPlayTitle.setText(currentRange + " · 已播完");
                            });
                        }
                    });
        } catch (Exception e) {
            Toast.makeText(this, "设置播放源失败：" + msg(e), Toast.LENGTH_LONG).show();
        }
    }

    private void closePlayer() {
        if (fullscreen) toggleFullscreen();
        releasePlayer();
        pendingUrl = "";
        playerContainer.setVisibility(View.GONE);
    }

    private void releasePlayer() {
        player.release();
    }

    private static String msg(Exception e) {
        String m = e.getMessage();
        return (m == null || m.isEmpty()) ? e.getClass().getSimpleName() : m;
    }

    @Override protected void onDestroy() {
        destroyed = true;
        releasePlayer();
        super.onDestroy();
    }

    private class SegmentAdapter extends BaseAdapter {
        @Override public int getCount() { return segments.size(); }
        @Override public Object getItem(int i) { return segments.get(i); }
        @Override public long getItemId(int i) { return i; }

        static class VH { TextView label, range; }

        @Override public View getView(int i, View convertView, ViewGroup parent) {
            View v = convertView;
            VH h;
            if (v == null) {
                v = LayoutInflater.from(PlaybackActivity.this).inflate(R.layout.item_segment, parent, false);
                h = new VH();
                h.label = v.findViewById(R.id.tvSegLabel);
                h.range = v.findViewById(R.id.tvSegRange);
                v.setTag(h);
            } else h = (VH) v.getTag();
            PlaybackSegment s = segments.get(i);
            SimpleDateFormat f = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
            long dur = Math.max(1L, s.endSec - s.startSec);
            String duration = dur < 60L ? (dur + " 秒") : ((dur / 60L) + " 分钟");
            h.label.setText(f.format(new Date(s.startSec * 1000)) + " - " + f.format(new Date(s.endSec * 1000)));
            h.range.setText("时长约 " + duration + " · 点击回放");
            v.setOnClickListener(x -> playSegment(s));
            return v;
        }
    }
}
