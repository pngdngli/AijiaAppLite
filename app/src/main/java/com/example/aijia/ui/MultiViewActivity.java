package com.example.aijia.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.GridLayout;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import com.example.aijia.AijiaApp;
import com.example.aijia.R;
import com.example.aijia.api.Device;
import com.example.aijia.auth.SessionManager;
import com.example.aijia.media.NativePlayer;
import com.example.aijia.util.Tasks;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** 多窗口预览：最多 4 路直播同屏，每路独立播放器与本地代理 */
public class MultiViewActivity extends Activity {
    private SessionManager session;
    private GridLayout grid;
    private TextView tvHint;
    private final List<Cell> cells = new ArrayList<>();
    private Runnable keepAliveCancel;
    private volatile boolean destroyed = false;

    private static final int MAX = 4;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_multiview);
        session = ((AijiaApp) getApplication()).getSession();
        grid = findViewById(R.id.gridView);
        tvHint = findViewById(R.id.tvHint);

        ArrayList<String> macIds = getIntent().getStringArrayListExtra("macIds");
        ArrayList<String> names = getIntent().getStringArrayListExtra("names");
        String title = getIntent().getStringExtra("title");
        if (title == null || title.isEmpty()) title = "多窗口预览";
        ((TextView) findViewById(R.id.tvTitle)).setText(title);

        if (macIds == null || macIds.isEmpty()) {
            Toast.makeText(this, "没有可预览的设备", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (macIds.size() > MAX) {
            Toast.makeText(this, "最多支持 4 路同屏，仅显示前 4 台", Toast.LENGTH_LONG).show();
        }

        int count = Math.min(macIds.size(), MAX);
        for (int i = 0; i < count; i++) {
            String mac = macIds.get(i);
            String name = (names != null && i < names.size()) ? names.get(i) : mac;
            addCell(mac, name);
        }
        if (count == 1) tvHint.setText("单路预览 · 点击放大进入全屏监控");

        ((ImageButton) findViewById(R.id.btnBack)).setOnClickListener(v -> finish());
        findViewById(R.id.btnRefresh).setOnClickListener(v -> refreshAll());
        startKeepAlive();
    }

    private void addCell(String macId, String name) {
        View v = LayoutInflater.from(this).inflate(R.layout.item_multiview, grid, false);
        final Cell cell = new Cell();
        cell.macId = macId;
        cell.name = name;
        cell.player = new NativePlayer();
        cell.surface = (SurfaceView) v.findViewById(R.id.surfaceView);
        cell.status = (TextView) v.findViewById(R.id.tvCamStatus);
        ((TextView) v.findViewById(R.id.tvCamName)).setText(name);

        GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = 0;
        lp.height = 0;
        lp.columnSpec = GridLayout.spec(cells.size() % 2, 1, 1f);
        lp.rowSpec = GridLayout.spec(cells.size() / 2, 1, 1f);
        lp.setMargins(3, 3, 3, 3);
        v.setLayoutParams(lp);

        cell.surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                cell.surfaceReady = true;
                if (!cell.started) startCell(cell);
                else cell.player.rebindSurface(cell.surface);
            }
            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {
                if (cell.started) cell.player.rebindSurface(cell.surface);
            }
            @Override public void surfaceDestroyed(SurfaceHolder h) {
                cell.surfaceReady = false;
            }
        });

        ((ImageButton) v.findViewById(R.id.btnZoom)).setOnClickListener(x -> {
            Intent intent = new Intent(MultiViewActivity.this, LiveActivity.class);
            intent.putExtra("macId", cell.macId);
            intent.putExtra("name", cell.name);
            startActivity(intent);
        });

        cells.add(cell);
        grid.addView(v);
    }

    private void startCell(final Cell cell) {
        if (destroyed) return;
        cell.started = true;
        cell.status.setText("连接中...");
        cell.status.setVisibility(View.VISIBLE);
        Tasks.run(() -> {
            List<Device> fresh = session.getDevicesSafe();
            Device matched = null;
            for (Device d : fresh) if (d.macId.equals(cell.macId)) { matched = d; break; }
            if (matched == null) throw new Exception("设备凭证未下发");
            JSONObject data = session.api().getLiveData(matched);
            String url = extractLiveUrl(data);
            if (url.isEmpty()) throw new Exception("未获取到直播地址");
            return url;
        }, new Tasks.Callback<String>() {
            @Override public void onSuccess(String url) {
                if (destroyed || !cell.surfaceReady) return;
                String referer = "https://video.komect.com/ydkj/live?deviceId=" + cell.macId + "&isV2Device=1";
                try {
                    cell.player.play(MultiViewActivity.this, cell.surface, url, referer,
                            new NativePlayer.Listener() {
                                @Override public void onPlaying() {
                                    runOnUiThread(() -> cell.status.setVisibility(View.GONE));
                                }
                                @Override public void onError(String message) {
                                    runOnUiThread(() -> {
                                        cell.status.setText("连接中断");
                                        cell.status.setVisibility(View.VISIBLE);
                                    });
                                }
                            });
                } catch (Exception e) {
                    cell.status.setText("播放失败");
                    cell.status.setVisibility(View.VISIBLE);
                }
            }
            @Override public void onError(Exception e) {
                if (destroyed) return;
                cell.status.setText("加载失败");
                cell.status.setVisibility(View.VISIBLE);
            }
        });
    }

    private void refreshAll() {
        for (Cell cell : cells) {
            cell.player.release();
            cell.started = false;
            if (cell.surfaceReady) startCell(cell);
        }
    }

    /** 每 30 秒保活所有设备 */
    private void startKeepAlive() {
        Runnable loop = new Runnable() {
            @Override public void run() {
                if (destroyed) return;
                Tasks.runBackground(() -> {
                    try {
                        for (Device d : session.getDevicesSafe()) {
                            boolean inView = false;
                            for (Cell c : cells) if (c.macId.equals(d.macId)) { inView = true; break; }
                            if (inView) session.api().keepAlive(d);
                        }
                    } catch (Exception ignored) {}
                });
                keepAliveCancel = Tasks.delay(30_000, this);
            }
        };
        keepAliveCancel = Tasks.delay(30_000, loop);
    }

    private static String extractLiveUrl(JSONObject data) {
        String[] keys = {"flv", "liveFlv", "url", "liveUrl", "flvUrl", "playUrl",
                "streamUrl", "hlsUrl", "address", "videoUrl", "liveAddress"};
        for (String k : keys) {
            String s = http(data.opt(k));
            if (s != null) return s;
        }
        Iterator<String> it = data.keys();
        while (it.hasNext()) {
            Object obj = data.opt(it.next());
            if (obj instanceof JSONObject) {
                JSONObject jo = (JSONObject) obj;
                for (String k : keys) {
                    String s = http(jo.opt(k));
                    if (s != null) return s;
                }
            }
        }
        it = data.keys();
        while (it.hasNext()) {
            String s = http(data.opt(it.next()));
            if (s != null) return s;
        }
        return "";
    }

    private static String http(Object v) {
        if (v == null) return null;
        String s = v.toString().trim();
        return (s.startsWith("http://") || s.startsWith("https://")) ? s : null;
    }

    @Override protected void onDestroy() {
        destroyed = true;
        if (keepAliveCancel != null) keepAliveCancel.run();
        for (Cell cell : cells) cell.player.release();
        super.onDestroy();
    }

    private static final class Cell {
        String macId, name;
        NativePlayer player;
        SurfaceView surface;
        TextView status;
        boolean surfaceReady, started;
    }
}
