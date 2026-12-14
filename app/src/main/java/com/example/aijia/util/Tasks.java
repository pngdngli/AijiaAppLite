package com.example.aijia.util;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 纯 Java 异步工具：后台线程执行 + 主线程回调，替代 Kotlin 协程。
 */
public final class Tasks {
    private static final ExecutorService POOL = Executors.newCachedThreadPool();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Work<T> { T run() throws Exception; }
    public interface Callback<T> {
        void onSuccess(T result);
        void onError(Exception e);
    }

    private Tasks() {}

    public static <T> void run(final Work<T> work, final Callback<T> cb) {
        POOL.execute(() -> {
            try {
                final T r = work.run();
                MAIN.post(() -> cb.onSuccess(r));
            } catch (Exception e) {
                MAIN.post(() -> cb.onError(e));
            }
        });
    }

    /** 只关心后台执行、不需结果回调 */
    public static void runBackground(final Runnable r) {
        POOL.execute(r);
    }

    public static void runOnMain(Runnable r) {
        MAIN.post(r);
    }

    /** 主线程延时执行，返回取消句柄（用于轮询/保活） */
    public static Runnable delay(long millis, Runnable r) {
        MAIN.postDelayed(r, millis);
        return () -> MAIN.removeCallbacks(r);
    }
}
