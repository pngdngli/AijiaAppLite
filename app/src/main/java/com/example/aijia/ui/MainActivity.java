package com.example.aijia.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import com.example.aijia.AijiaApp;
import com.example.aijia.auth.SessionManager;
import com.example.aijia.util.Tasks;

/** 启动入口：恢复登录态 -> 已登录进主页，否则跳扫码页 */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final SessionManager session = ((AijiaApp) getApplication()).getSession();
        Tasks.run(
                () -> session.isLoggedIn() && session.ensureValid(),
                new Tasks.Callback<Boolean>() {
                    @Override public void onSuccess(Boolean ok) {
                        Class<?> target = ok ? HomeActivity.class : LoginActivity.class;
                        startActivity(new Intent(MainActivity.this, target));
                        if (!ok && session.isLoggedIn())
                            Toast.makeText(MainActivity.this, "登录态已失效，请重新扫码", Toast.LENGTH_SHORT).show();
                        finish();
                    }
                    @Override public void onError(Exception e) {
                        startActivity(new Intent(MainActivity.this, LoginActivity.class));
                        finish();
                    }
                });
    }
}
