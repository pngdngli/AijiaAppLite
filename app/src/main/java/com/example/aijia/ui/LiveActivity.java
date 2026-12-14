package com.example.aijia.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.PorterDuff;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.example.aijia.AijiaApp;
import com.example.aijia.R;
import com.example.aijia.api.Device;
import com.example.aijia.auth.SessionManager;
import com.example.aijia.media.NativePlayer;
import com.example.aijia.util.Tasks;

import org.json.JSONObject;

import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** 实时监控页：获取直播地址 + ExoPlayer 播放 + 全屏切换 + 30 秒保活 */
public class LiveActivity extends Activity {
    private TextureView textureView;
    private TextView tvTitle;
    private TextView tvLoading;
    private TextView tvRecording;
    private ImageButton btnRecord;
    private AspectRatioFrameLayout playerFrame;
    private ImageButton btnFullscreen;
    private View titleBar, contentBody, ptzSheet, bottomNav, mainContent, quickTools, rootView;
    private Drawable originalWindowBackground;
    private SessionManager session;
    private final NativePlayer player = new NativePlayer();
    private Runnable keepAliveCancel;
    private Device device;
    private boolean surfaceReady = false;
    private boolean destroyed = false;
    private boolean fullscreen = false;

    /** 云台长按：按下立即发一次 start，之后每 450ms 重复；抓包实证 App 没有 stop 指令。 */
    private static final long PTZ_REPEAT_MS = 450L;
    private final Handler ptzHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean ptzInFlight = new AtomicBoolean(false);
    private final AtomicBoolean ptzErrorShown = new AtomicBoolean(false);
    private Runnable ptzRepeater;
    private int activePtzDirection = 0;

    /** 本地录像与画面翻转 */
    private final Handler recordHandler = new Handler(Looper.getMainLooper());
    private Runnable recordTicker;
    private long recordStartMs;
    private boolean flipped;

    /** 画面数字缩放（macCap.zoomcontrol=false，无光学变焦，仅本地画面放大） */
    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;
    private float viewScale = 1.0f;
    /** 放大后单指拖动画面的平移量（仅显示层，不影响录像原流） */
    private float panX = 0f, panY = 0f;

    /** 播放窗口内滑动云台：手指一旦滑动超过阈值就按方向发一次 start。 */
    private float slideStartX, slideStartY;
    private static final int SLIDE_THRESHOLD = 32;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_live);
        rootView = findViewById(R.id.rootView);
        Drawable winBg = getWindow().getDecorView().getBackground();
        originalWindowBackground = winBg != null ? winBg
                : new ColorDrawable(getResources().getColor(R.color.bg_page));
        textureView = findViewById(R.id.surfaceView);
        tvTitle = findViewById(R.id.tvTitle);
        tvLoading = findViewById(R.id.tvLoading);
        tvRecording = findViewById(R.id.tvRecording);
        btnRecord = findViewById(R.id.btnRecord);
        playerFrame = findViewById(R.id.playerFrame);
        btnFullscreen = findViewById(R.id.btnFullscreen);
        titleBar = findViewById(R.id.titleBar);
        contentBody = findViewById(R.id.contentBody);
        ptzSheet = findViewById(R.id.ptzSheet);
        quickTools = findViewById(R.id.quickTools);
        mainContent = findViewById(R.id.mainContent);
        bottomNav = findViewById(R.id.bottomNav);
        session = ((AijiaApp) getApplication()).getSession();

        String macId = getIntent().getStringExtra("macId");
        String name = getIntent().getStringExtra("name");
        if (macId == null) macId = "";
        if (name == null) name = "";
        tvTitle.setText(name.isEmpty() ? "实时监控" : name + " · 连接中");
        device = new Device(macId, name, 1, "", "");

        ((ImageButton) findViewById(R.id.btnBack)).setOnClickListener(v -> {
            if (fullscreen) toggleFullscreen(); else finish();
        });
        findViewById(R.id.btnRefresh).setOnClickListener(v -> startLive());
        btnFullscreen.setOnClickListener(v -> toggleFullscreen());
        // 官方同款控制面板：播放器上的蓝色圆点按钮展开/收起（贴着四功能按钮下方）
        findViewById(R.id.btnPtzToggle).setOnClickListener(v -> {
            if (ptzSheet.getVisibility() == View.VISIBLE) ptzSheet.setVisibility(View.GONE);
            else openPtzSheet();
        });
        findViewById(R.id.btnPtzClose).setOnClickListener(v -> ptzSheet.setVisibility(View.GONE));
        findViewById(R.id.btnPtzCenter).setOnClickListener(v -> ptzSheet.setVisibility(View.GONE));
        bindPtz(R.id.btnPtzUp, 1);
        bindPtz(R.id.btnPtzDown, 2);
        bindPtz(R.id.btnPtzLeft, 3);
        bindPtz(R.id.btnPtzRight, 4);
        // 面板四功能：录像 / 截图 / 语音 / 云台（云台即面板本身）
        btnRecord.setOnClickListener(v -> toggleRecord());
        findViewById(R.id.btnSnapshot).setOnClickListener(v -> snapshot());
        findViewById(R.id.btnVoiceTalk).setOnClickListener(v -> voiceTalk());
        findViewById(R.id.btnFlip).setOnClickListener(v -> toggleFlip());
        bindBottomNav();

        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int w, int h) {
                surfaceReady = true;
                applyTransform();
                if (player.isPlaying()) player.rebindTextureView(textureView);
                else startLive();
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int w, int h) {
                applyTransform();
                if (player.isPlaying()) player.rebindTextureView(textureView);
            }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                surfaceReady = false;
                // 全屏切换导致的 surface 重建不释放播放器，只解绑画面
                player.rebindTextureView(null);
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
        });
        bindPlayerGestures();
    }

    /**
     * 播放窗口手势：
     * - 未放大(1x)：单指滑动控制云台（抓包 direction 1上/2下/3左/4右，action=start）；
     * - 已放大(>1x)：单指拖动平移放大的画面查看细节，不再误触云台；
     * - 双指捏合与双击做画面数字缩放。抓包 macCap.zoomcontrol=false，无光学变焦。
     */
    private void bindPlayerGestures() {
        scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                viewScale = Math.max(1.0f, Math.min(4.0f, viewScale * detector.getScaleFactor()));
                if (viewScale <= 1.01f) { panX = panY = 0f; }
                else { clampPan(); }
                applyTransform();
                return true;
            }
        });
        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDoubleTap(MotionEvent e) {
                // 双击在 1x 与 2x 间切换；复位到 1x 时清除平移
                viewScale = viewScale > 1.05f ? 1.0f : 2.0f;
                if (viewScale <= 1.01f) { panX = panY = 0f; }
                applyTransform();
                return true;
            }
        });
        textureView.setOnTouchListener((v, event) -> {
            if (scaleDetector != null) scaleDetector.onTouchEvent(event);
            if (gestureDetector != null) gestureDetector.onTouchEvent(event);
            int action = event.getActionMasked();
            int pointerCount = event.getPointerCount();
            // 双指缩放期间不做云台/平移
            if ((scaleDetector != null && scaleDetector.isInProgress()) || pointerCount > 1) {
                slideStartX = slideStartY = -1f;
                return true;
            }
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    slideStartX = event.getX();
                    slideStartY = event.getY();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (slideStartX < 0) {
                        slideStartX = event.getX();
                        slideStartY = event.getY();
                        break;
                    }
                    float dx = event.getX() - slideStartX;
                    float dy = event.getY() - slideStartY;
                    if (viewScale > 1.01f) {
                        // 放大状态：拖动平移画面，跟随手指实时移动（不按阈值）
                        panX += dx;
                        panY += dy;
                        clampPan();
                        applyTransform();
                    } else {
                        // 未放大：滑动控制云台，超阈值发一次 start
                        if (Math.abs(dx) >= SLIDE_THRESHOLD || Math.abs(dy) >= SLIDE_THRESHOLD) {
                            int dir;
                            if (Math.abs(dx) > Math.abs(dy)) dir = dx > 0 ? 4 : 3; // 右:4 左:3
                            else dir = dy > 0 ? 2 : 1;                              // 下:2 上:1
                            sendPtz(dir, false);
                        }
                    }
                    // 重置起点，实现连续平移/连续云台指令
                    slideStartX = event.getX();
                    slideStartY = event.getY();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    slideStartX = slideStartY = -1f;
                    break;
                default:
                    break;
            }
            return true;
        });
    }

    private void bindBottomNav() {
        findViewById(R.id.tabDevices).setOnClickListener(v -> openTab(0));
        findViewById(R.id.tabPlayback).setOnClickListener(v -> openTab(1));
        findViewById(R.id.tabMe).setOnClickListener(v -> openTab(2));
        selectTabVisual(0);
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
        bottomNav.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        quickTools.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        ptzSheet.setVisibility(View.GONE);
        FrameLayout.LayoutParams mainLp = (FrameLayout.LayoutParams) mainContent.getLayoutParams();
        mainLp.bottomMargin = fullscreen ? 0
                : (int) (60 * getResources().getDisplayMetrics().density);
        mainContent.setLayoutParams(mainLp);
        btnFullscreen.setImageResource(fullscreen
                ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);
        playerFrame.setFullscreen(fullscreen);

        // 全屏对齐回放：窗口/根布局/内容区/播放器一律纯黑底，视频按原始比例等比居中，
        // 四周留黑边，不拉伸铺满。contentBody 父容器是 ScrollView（继承 FrameLayout），
        // 其 LayoutParams 是 FrameLayout.LayoutParams（强转 LinearLayout.LayoutParams 会 ClassCastException）。
        FrameLayout.LayoutParams bodyLp = (FrameLayout.LayoutParams) contentBody.getLayoutParams();
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) playerFrame.getLayoutParams();
        if (fullscreen) {
            getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
            rootView.setBackgroundColor(Color.BLACK);
            contentBody.setBackgroundColor(Color.BLACK);
            playerFrame.setBackgroundColor(Color.BLACK);
            contentBody.setPadding(0, 0, 0, 0);
            bodyLp.height = FrameLayout.LayoutParams.MATCH_PARENT;
            // 宽高用 wrap_content，交由 AspectRatioFrameLayout 按视频比例等比测量居中
            lp.width = LinearLayout.LayoutParams.WRAP_CONTENT;
            lp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.CENTER;
        } else {
            getWindow().setBackgroundDrawable(originalWindowBackground);
            rootView.setBackgroundResource(R.color.bg_page);
            contentBody.setBackgroundColor(Color.TRANSPARENT);
            playerFrame.setBackgroundResource(R.drawable.bg_player);
            int pad = (int) (16 * getResources().getDisplayMetrics().density);
            contentBody.setPadding(pad, pad, pad, pad);
            bodyLp.height = FrameLayout.LayoutParams.WRAP_CONTENT;
            lp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            lp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.NO_GRAVITY;
        }
        contentBody.setLayoutParams(bodyLp);
        playerFrame.setLayoutParams(lp);

        if (fullscreen) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            hideSystemBars();
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }
        applyTransform();
    }

    /** 云台面板贴着四功能按钮下方展开，而不是沉到屏幕底部 */
    private void openPtzSheet() {
        int[] toolLoc = new int[2];
        int[] rootLoc = new int[2];
        quickTools.getLocationOnScreen(toolLoc);
        rootView.getLocationOnScreen(rootLoc);
        // 面板顶边 = 按钮底边（转换到 rootView 坐标系）+ 8dp 间距
        int top = (toolLoc[1] - rootLoc[1]) + quickTools.getHeight()
                + (int) (8 * getResources().getDisplayMetrics().density);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) ptzSheet.getLayoutParams();
        lp.gravity = Gravity.TOP;          // 从顶边定位，不再 gravity=bottom 沉底
        lp.topMargin = Math.max(0, top);
        lp.bottomMargin = 0;
        ptzSheet.setLayoutParams(lp);
        ptzSheet.setVisibility(View.VISIBLE);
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

    private void startLive() {
        if (!surfaceReady) return;
        runOnUiThread(() -> {
            tvTitle.setText(device.name.isEmpty() ? "实时监控" : device.name + " · 连接中");
            tvLoading.setText("正在连接监控...");
            tvLoading.setVisibility(TextView.VISIBLE);
        });
        Tasks.run(() -> {
            List<Device> fresh = session.getDevicesSafe();
            Device matched = null;
            for (Device d : fresh) if (d.macId.equals(device.macId)) { matched = d; break; }
            if (matched == null) throw new Exception("设备不存在或直播凭证未下发，请稍后重试");
            device = matched;
            JSONObject data = session.api().getLiveData(device);
            String url = extractLiveUrl(data);
            if (url.isEmpty()) throw new Exception("未解析到直播地址（返回：" +
                    data.toString().substring(0, Math.min(300, data.toString().length())) + "）");
            final String finalUrl = url;
            runOnUiThread(() -> {
                play(finalUrl);
                startKeepAlive();
            });
            return url;
        }, new Tasks.Callback<String>() {
            @Override public void onSuccess(String url) {}
            @Override public void onError(Exception e) {
                if (destroyed) return;
                runOnUiThread(() -> {
                    tvTitle.setText(device.name);
                    tvLoading.setText("连接失败，请点击刷新");
                    tvLoading.setVisibility(TextView.VISIBLE);
                });
                Toast.makeText(LiveActivity.this, "打开监控失败：" + msg(e), Toast.LENGTH_LONG).show();
            }
        });
    }

    /** 抓包实证：getLiveAddress 返回 data.flv / data.liveFlv（.ts 分片，走 9443 端口） */
    private String extractLiveUrl(JSONObject data) {
        String[] topKeys = {"flv", "liveFlv", "url", "liveUrl", "flvUrl", "playUrl",
                "streamUrl", "rtmpUrl", "hlsUrl", "address", "videoUrl", "playbackUrl", "liveAddress"};
        String[] nestedKeys = {"url", "flv", "liveFlv", "hls", "address", "playUrl", "streamUrl"};
        for (String k : topKeys) {
            String s = http(data.opt(k));
            if (s != null) return s;
        }
        Iterator<String> keys = data.keys();
        while (keys.hasNext()) {
            Object obj = data.opt(keys.next());
            if (obj instanceof JSONObject) {
                JSONObject jo = (JSONObject) obj;
                for (String nk : nestedKeys) {
                    String s = http(jo.opt(nk));
                    if (s != null) return s;
                }
            }
        }
        Iterator<String> keys2 = data.keys();
        while (keys2.hasNext()) {
            String s = http(data.opt(keys2.next()));
            if (s != null) return s;
        }
        return "";
    }

    private static String http(Object v) {
        if (v == null) return null;
        String s = v.toString().trim();
        return (s.startsWith("http://") || s.startsWith("https://")) ? s : null;
    }

    /** 播放：本地代理透明转发 TS，ExoPlayer 只用 localhost */
    private void play(String url) {
        String referer = "https://video.komect.com/ydkj/live?deviceId=" + device.macId + "&isV2Device=1";
        try {
            player.playTexture(this, textureView, url, referer, new NativePlayer.Listener() {
                @Override public void onVideoSize(int width, int height) {
                    runOnUiThread(() -> playerFrame.setVideoAspect(width, height));
                }
                @Override public void onPlaying() {
                    runOnUiThread(() -> {
                        tvLoading.setVisibility(TextView.GONE);
                        tvTitle.setText(device.name + " · 直播中");
                    });
                }
                @Override public void onError(String message) {
                    runOnUiThread(() -> {
                        tvLoading.setText("画面连接中断，请点击刷新");
                        tvLoading.setVisibility(TextView.VISIBLE);
                        tvTitle.setText(device.name);
                        Toast.makeText(LiveActivity.this,
                                "播放错误：" + message + "，请点击刷新",
                                Toast.LENGTH_LONG).show();
                    });
                }
            });
        } catch (Exception e) {
            tvLoading.setText("播放启动失败，请点击刷新");
            tvLoading.setVisibility(TextView.VISIBLE);
            Toast.makeText(this, "设置播放源失败：" + msg(e), Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 云台方向键（direction 1上 2下 3左 4右）：
     * App 抓包实证只有 action=start、没有 stop，每次指令走固定小步。
     * 因此按下立即发第一条，长按每 450ms 重复 start，松手停止发送，实现连续移动。
     */
    private void bindPtz(int btnId, final int direction) {
        View btn = findViewById(btnId);
        btn.setOnTouchListener((v, event) -> {
            if (device == null || !device.supportPtz) {
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    Toast.makeText(LiveActivity.this, "当前设备不支持云台控制", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    activePtzDirection = direction;
                    ptzErrorShown.set(false);
                    v.setPressed(true);
                    sendPtz(direction, true);
                    schedulePtzRepeat();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    stopPtz();
                    v.setPressed(false);
                    return true;
                default:
                    return true;
            }
        });
    }

    private void schedulePtzRepeat() {
        ptzHandler.removeCallbacks(ptzRepeater);
        ptzRepeater = new Runnable() {
            @Override public void run() {
                int dir = activePtzDirection;
                if (dir == 0 || destroyed) return;
                sendPtz(dir, false);
                ptzHandler.postDelayed(this, PTZ_REPEAT_MS);
            }
        };
        ptzHandler.postDelayed(ptzRepeater, PTZ_REPEAT_MS);
    }

    private void stopPtz() {
        activePtzDirection = 0;
        if (ptzRepeater != null) ptzHandler.removeCallbacks(ptzRepeater);
        ptzRepeater = null;
    }

    private void sendPtz(final int direction, final boolean reportFirstError) {
        // 上一条还没回来就跳过本次，避免长按造成请求堆积、越转越慢。
        if (!ptzInFlight.compareAndSet(false, true)) return;
        final Device d = device;
        final String sd = session.credentials().getSdToken();
        final String phone = session.credentials().getPhone();
        Tasks.runBackground(() -> {
            try {
                // 对齐 app 抓包：补齐 sdToken + app header，参数不带 speed。
                session.api().ptzControl(d, "start", direction, 0, sd, phone);
            } catch (Exception e) {
                if (reportFirstError && !ptzErrorShown.getAndSet(true)) {
                    runOnUiThread(() -> Toast.makeText(LiveActivity.this,
                            "云台控制失败：" + msg(e), Toast.LENGTH_SHORT).show());
                }
            } finally {
                ptzInFlight.set(false);
            }
        });
    }

    /**
     * 录像：222(1).har 埋点显示首个图标为 live_video_save。
     * 官方未暴露 HTTP 开始/停止指令，这里按同样语义保存当前直播 TS 到手机，不重新编码。
     */
    private void toggleRecord() {
        if (!player.isPlaying()) {
            Toast.makeText(this, "请先等待画面连接成功", Toast.LENGTH_SHORT).show();
            return;
        }
        if (player.isRecording()) stopRecord(); else startRecord();
    }

    private void startRecord() {
        try {
            player.startRecording(this, device.name);
            recordStartMs = System.currentTimeMillis();
            tvRecording.setVisibility(View.VISIBLE);
            btnRecord.setColorFilter(0xFFDC2626, PorterDuff.Mode.SRC_IN);
            startRecordTicker();
            Toast.makeText(this, "开始录像，结束后保存到手机", Toast.LENGTH_SHORT).show();
            // 对齐抓包：点击录像后会查询一次设备 TF 卡状态
            final Device d = device;
            final String sd = session.credentials().getSdToken();
            final String phone = session.credentials().getPhone();
            Tasks.runBackground(() -> {
                try { session.api().getTfCardStatusV2(d, sd, phone); } catch (Exception ignored) {}
            });
        } catch (Exception e) {
            Toast.makeText(this, "启动录像失败：" + msg(e), Toast.LENGTH_SHORT).show();
        }
    }

    private void stopRecord() {
        String path = player.stopRecording(this);
        stopRecordTicker();
        tvRecording.setVisibility(View.GONE);
        btnRecord.setColorFilter(0xFF546E9C, PorterDuff.Mode.SRC_IN);
        if (path != null) Toast.makeText(this, "录像已保存：" + path, Toast.LENGTH_LONG).show();
    }

    private void startRecordTicker() {
        stopRecordTicker();
        recordTicker = new Runnable() {
            @Override public void run() {
                long sec = (System.currentTimeMillis() - recordStartMs) / 1000L;
                tvRecording.setText(String.format(Locale.getDefault(), "● %02d:%02d", sec / 60, sec % 60));
                recordHandler.postDelayed(this, 1000L);
            }
        };
        recordTicker.run();
    }

    private void stopRecordTicker() {
        if (recordTicker != null) recordHandler.removeCallbacks(recordTicker);
        recordTicker = null;
    }

    /** 官方面板右下角图标：水平翻转画面，只改变显示，不影响录像原流。 */
    private void toggleFlip() {
        flipped = !flipped;
        applyTransform();
        Toast.makeText(this, flipped ? "画面已翻转" : "画面已还原", Toast.LENGTH_SHORT).show();
    }

    /** 同时应用画面数字缩放、平移与水平翻转（只改变显示，不影响录像原流）。 */
    private void applyTransform() {
        if (textureView == null || textureView.getWidth() <= 0 || textureView.getHeight() <= 0) return;
        Matrix matrix = new Matrix();
        float cx = textureView.getWidth() / 2f;
        float cy = textureView.getHeight() / 2f;
        float sx = flipped ? -viewScale : viewScale;
        matrix.setScale(sx, viewScale, cx, cy);
        matrix.postTranslate(panX, panY);
        textureView.setTransform(matrix);
    }

    /** 限制平移范围，放大后拖动也不会把画面拖出可视区域露出黑边。 */
    private void clampPan() {
        if (textureView == null || textureView.getWidth() <= 0 || textureView.getHeight() <= 0) {
            panX = panY = 0f;
            return;
        }
        float maxX = textureView.getWidth() * (viewScale - 1f) / 2f;
        float maxY = textureView.getHeight() * (viewScale - 1f) / 2f;
        if (maxX <= 0f) panX = 0f; else panX = Math.max(-maxX, Math.min(maxX, panX));
        if (maxY <= 0f) panY = 0f; else panY = Math.max(-maxY, Math.min(maxY, panY));
    }

    /** 截图：把当前播放画面帧保存为 PNG 到相册 */
    private void snapshot() {
        if (!player.isPlaying()) {
            Toast.makeText(this, "请先等待画面连接成功", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            String path = player.captureFrame(this, device.name);
            Toast.makeText(this, "截图已保存：" + path, Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "截图失败：" + msg(e), Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 语音对讲：app 抓包实证走 CCRT C 私有实时音视频协议(talk_protocol=ccrtc)
     * + aicall.komect.com 加密隧道 + assignRelayIp P2P 中继，音频负载不经 HTTP，
     * HAR 无法还原媒体协议，源码亦无实现。这里先查询设备能力并如实告知用户。
     */
    private void voiceTalk() {
        final Device d = device;
        final String sd = session.credentials().getSdToken();
        final String phone = session.credentials().getPhone();
        Toast.makeText(this, "正在检测设备语音对讲能力...", Toast.LENGTH_SHORT).show();
        Tasks.runBackground(() -> {
            try {
                final JSONObject cap = session.api().getMacCap(d, sd, phone);
                final String protocol = cap.optString("talk_protocol", "");
                final boolean voiceOut = cap.optBoolean("voice_out", false);
                runOnUiThread(() -> {
                    String info = "语音对讲能力：talk_protocol=" + (protocol.isEmpty() ? "未知" : protocol)
                            + "，voice_out=" + voiceOut + "\n\n"
                            + "该协议为运营商私有实时音视频(CCRT C)+加密隧道，"
                            + "纯原生应用无法还原其音频传输，暂不能实现双向对讲。";
                    new android.app.AlertDialog.Builder(LiveActivity.this)
                            .setTitle("语音对讲")
                            .setMessage(info)
                            .setPositiveButton("知道了", null)
                            .show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(LiveActivity.this,
                        "能力检测失败：" + msg(e), Toast.LENGTH_LONG).show());
            }
        });
    }

    /** 每 30 秒保活一次，防止 CDN 断流 */
    private void startKeepAlive() {
        if (keepAliveCancel != null) keepAliveCancel.run();
        Runnable loop = new Runnable() {
            @Override public void run() {
                if (destroyed) return;
                Tasks.runBackground(() -> {
                    try { session.api().keepAlive(device); } catch (Exception ignored) {}
                });
                keepAliveCancel = Tasks.delay(30_000, this);
            }
        };
        keepAliveCancel = Tasks.delay(30_000, loop);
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
        stopPtz();
        ptzHandler.removeCallbacksAndMessages(null);
        if (player.isRecording()) player.stopRecording(this);
        stopRecordTicker();
        recordHandler.removeCallbacksAndMessages(null);
        if (keepAliveCancel != null) keepAliveCancel.run();
        releasePlayer();
        super.onDestroy();
    }
}
