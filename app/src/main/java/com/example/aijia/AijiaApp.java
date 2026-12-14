package com.example.aijia;

import android.app.Application;

import com.example.aijia.auth.SessionManager;

/** 全局会话单例，进程内共享 */
public class AijiaApp extends Application {
    private SessionManager session;

    public SessionManager getSession() { return session; }

    @Override
    public void onCreate() {
        super.onCreate();
        session = new SessionManager(this);
    }
}
