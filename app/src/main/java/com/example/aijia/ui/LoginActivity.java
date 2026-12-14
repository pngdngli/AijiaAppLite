package com.example.aijia.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import com.example.aijia.AijiaApp;
import com.example.aijia.R;
import com.example.aijia.api.LoginResult;
import com.example.aijia.auth.SessionManager;
import com.example.aijia.qr.QrCode;
import com.example.aijia.util.Tasks;

/** 扫码登录页：展示二维码 + 轮询确认 + 自动保存凭据（零依赖二维码） */
public class LoginActivity extends Activity {
    private ImageView imgQr;
    private TextView tvStatus;
    private SessionManager session;
    private Runnable pollCancel;
    private String currentToken = "";
    private boolean destroyed = false;
    /** 添加账号模式：登录成功后只回传结果，保留已登录账号，由调用方刷新列表 */
    private boolean addAccount = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_login);
        addAccount = getIntent().getBooleanExtra("addAccount", false);
        imgQr = findViewById(R.id.imgQr);
        tvStatus = findViewById(R.id.tvStatus);
        Button btnRefresh = findViewById(R.id.btnRefresh);
        session = ((AijiaApp) getApplication()).getSession();
        btnRefresh.setOnClickListener(v -> loadQrcode());
        loadQrcode();
    }

    private void loadQrcode() {
        if (pollCancel != null) pollCancel.run();
        tvStatus.setText("正在获取二维码...");
        imgQr.setImageBitmap(null);
        Tasks.run(session::fetchQrcode, new Tasks.Callback<String[]>() {
            @Override public void onSuccess(String[] pair) {
                if (destroyed) return;
                currentToken = pair[1];
                imgQr.setImageBitmap(generateQr(pair[0]));
                tvStatus.setText((addAccount ? "添加账号：" : "")
                        + "请用「中国移动 / 移动爱家」APP 扫码\n并在手机上确认登录");
                pollOnce(pair[1]);
            }
            @Override public void onError(Exception e) {
                if (destroyed) return;
                tvStatus.setText("获取二维码失败：" + msg(e));
            }
        });
    }

    private void pollOnce(final String token) {
        if (destroyed || !token.equals(currentToken)) return;
        pollCancel = Tasks.delay(2500, () -> {
            if (destroyed || !token.equals(currentToken)) return;
            Tasks.run(() -> session.pollAndFinish(token), new Tasks.Callback<LoginResult>() {
                @Override public void onSuccess(LoginResult r) {
                    if (destroyed) return;
                    if (r.isSuccess()) {
                        if (addAccount) {
                            setResult(RESULT_OK);
                            finish();
                        } else {
                            startActivity(new Intent(LoginActivity.this, HomeActivity.class));
                            finish();
                        }
                    } else if (r.type == LoginResult.Type.EXPIRED) {
                        tvStatus.setText("二维码已过期，请点击刷新二维码");
                    } else if (r.type == LoginResult.Type.ERROR) {
                        tvStatus.setText("登录异常：" + r.message);
                        pollOnce(token);
                    } else {
                        tvStatus.setText(r.message == null || r.message.isEmpty() ? "等待扫码..." : r.message);
                        pollOnce(token);
                    }
                }
                @Override public void onError(Exception e) {
                    if (destroyed) return;
                    tvStatus.setText("轮询异常：" + msg(e));
                    pollOnce(token);
                }
            });
        });
    }

    /** 用自绘 QR 生成器把 URL 画成 Bitmap（带 4 模块静默区） */
    private Bitmap generateQr(String text) {
        try {
            boolean[] modules = QrCode.encode(text);
            int count = (int) Math.sqrt(modules.length);
            int quiet = 4;
            int scale = 6;
            int dim = (count + quiet * 2) * scale;
            Bitmap bmp = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            for (int y = 0; y < count; y++) {
                for (int x = 0; x < count; x++) {
                    if (modules[y * count + x]) {
                        int left = (x + quiet) * scale;
                        int top = (y + quiet) * scale;
                        for (int dy = 0; dy < scale; dy++) {
                            for (int dx = 0; dx < scale; dx++) {
                                bmp.setPixel(left + dx, top + dy, Color.BLACK);
                            }
                        }
                    }
                }
            }
            return bmp;
        } catch (Exception e) {
            tvStatus.setText("二维码生成失败：" + msg(e));
            return null;
        }
    }

    private static String msg(Exception e) {
        String m = e.getMessage();
        return (m == null || m.isEmpty()) ? e.getClass().getSimpleName() : m;
    }

    @Override protected void onDestroy() {
        destroyed = true;
        if (pollCancel != null) pollCancel.run();
        super.onDestroy();
    }
}
