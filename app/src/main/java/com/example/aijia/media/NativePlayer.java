package com.example.aijia.media;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.TextureView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import android.os.Handler;
import android.os.Looper;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.ExoPlayer;

/**
 * 播放器：官方 ExoPlayer + 本地 HTTPS/HLS 转发。
 * 直播页使用 TextureView，截图可直接 getBitmap，避免 SurfaceView + PixelCopy 在裸 TS 场景超时。
 * 分屏/回放页继续使用 SurfaceView，接口保持兼容。
 */
public final class NativePlayer {
    public interface Listener {
        void onPlaying();
        void onError(String message);
        /** 播放进度回调（毫秒），默认空实现以兼容无需进度的直播页 */
        default void onProgress(long positionMs, long durationMs) {}
        default void onPlaybackEnded() {}
        /** 视频原始宽高，用于全屏按比例居中留黑边 */
        default void onVideoSize(int width, int height) {}
    }

    private ExoPlayer exoPlayer;
    private StreamProxy proxy;
    private SurfaceView surfaceRef;
    private TextureView textureRef;
    private final Handler progressHandler = new Handler(Looper.getMainLooper());
    private Runnable progressTicker;
    private Listener activeListener;

    /** 全屏/退出全屏时 SurfaceView 会重建，把新 surface 重新绑定到播放器，避免黑屏 */
    public void rebindSurface(SurfaceView surfaceView) {
        surfaceRef = surfaceView;
        if (exoPlayer != null && surfaceView != null && surfaceView.getHolder().getSurface().isValid()) {
            exoPlayer.setVideoSurfaceView(surfaceView);
        }
    }

    /** 全屏/退出全屏时 TextureView 会重建，把新 surface 重新绑定到播放器 */
    public void rebindTextureView(TextureView textureView) {
        textureRef = textureView;
        if (exoPlayer != null && textureView != null && textureView.isAvailable()) {
            exoPlayer.setVideoTextureView(textureView);
        }
    }

    public boolean isPlaying() {
        return exoPlayer != null;
    }

    public void play(Context context, SurfaceView surfaceView, String remoteUrl,
                     String referer, Listener listener) throws Exception {
        playInternal(context, surfaceView, null, remoteUrl, referer, listener);
    }

    public void playTexture(Context context, TextureView textureView, String remoteUrl,
                            String referer, Listener listener) throws Exception {
        playInternal(context, null, textureView, remoteUrl, referer, listener);
    }

    private void playInternal(Context context, SurfaceView surfaceView, TextureView textureView,
                              String remoteUrl, String referer, Listener listener) throws Exception {
        release();
        StreamProxy newProxy = new StreamProxy(referer);
        newProxy.start();
        String localUrl = newProxy.entryUrl(remoteUrl);

        ExoPlayer player = new ExoPlayer.Builder(context).build();
        try {
            proxy = newProxy;
            exoPlayer = player;
            surfaceRef = surfaceView;
            textureRef = textureView;
            activeListener = listener;
            if (surfaceView != null) player.setVideoSurfaceView(surfaceView);
            if (textureView != null) player.setVideoTextureView(textureView);
            player.addListener(new Player.Listener() {
                @Override public void onVideoSizeChanged(VideoSize videoSize) {
                    if (listener != null) {
                        listener.onVideoSize(videoSize.width, videoSize.height);
                        listener.onPlaying();
                    }
                }
                @Override public void onPlayerError(PlaybackException error) {
                    if (listener == null) return;
                    String msg = error.getErrorCodeName();
                    if (error.getMessage() != null && !error.getMessage().isEmpty()) {
                        msg = msg + ": " + error.getMessage();
                    }
                    listener.onError(msg);
                }
                @Override public void onPlaybackStateChanged(int state) {
                    if (listener != null && state == Player.STATE_ENDED) listener.onPlaybackEnded();
                }
            });
            // 回放进度：每 300ms 上报一次（直播源 duration 为 C.TIME_UNSET，不回调）
            stopProgressTicker();
            progressTicker = new Runnable() {
                @Override public void run() {
                    ExoPlayer p = exoPlayer;
                    Listener l = activeListener;
                    if (p == null || l == null) return;
                    long duration = p.getDuration();
                    if (duration != C.TIME_UNSET && duration > 0) {
                        l.onProgress(Math.max(0, p.getCurrentPosition()), duration);
                    }
                    progressHandler.postDelayed(this, 300);
                }
            };
            progressHandler.post(progressTicker);
            // 直播裸 TS 明确指定 MIME，走 ProgressiveMediaSource + TsExtractor；
            // 回放 m3u8 交给 HLS MediaSource 自动识别。
            MediaItem.Builder itemBuilder = new MediaItem.Builder().setUri(localUrl);
            if (localUrl.contains(".ts")) itemBuilder.setMimeType(MimeTypes.VIDEO_MP2T);
            player.setMediaItem(itemBuilder.build());
            player.setPlayWhenReady(true);
            player.prepare();
        } catch (Exception e) {
            stopProgressTicker();
            try { player.release(); } catch (Exception ignored) {}
            exoPlayer = null;
            activeListener = null;
            surfaceRef = null;
            textureRef = null;
            if (proxy != null) {
                proxy.stop();
                proxy = null;
            }
            throw e;
        }
    }

    private void stopProgressTicker() {
        if (progressTicker != null) progressHandler.removeCallbacks(progressTicker);
        progressTicker = null;
    }

    /** 跳转到指定进度（毫秒）。回放可用；直播源不可 seek。 */
    public void seekTo(long positionMs) {
        if (exoPlayer != null) exoPlayer.seekTo(Math.max(0, positionMs));
    }

    public long getDuration() {
        return exoPlayer != null ? exoPlayer.getDuration() : 0L;
    }

    public long getCurrentPosition() {
        return exoPlayer != null ? exoPlayer.getCurrentPosition() : 0L;
    }

    /** 最近一次写入的公共目录文件（低版本媒体扫描用）。 */
    private File lastOutputFile;

    /** 打开系统公共 Download/aijia 下的输出流。API29+ 用 MediaStore，低版本直写公共目录。 */
    private OutputStream openDownloadOutput(Context context, String fileName, String mimeType) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
            values.put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + File.separator + "aijia");
            Uri uri = context.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("无法在 Download/aijia 创建文件");
            return context.getContentResolver().openOutputStream(uri);
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "aijia");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建 Download/aijia 目录");
        File out = new File(dir, fileName);
        lastOutputFile = out;
        return new FileOutputStream(out);
    }

    /** 开始本地录像：保存当前直播 TS 原始字节到系统 Download/aijia，不重新编码。 */
    public String startRecording(Context context, String name) throws Exception {
        if (proxy == null) throw new Exception("播放器尚未连接");
        String safe = (name == null ? "record" : name).replaceAll("[\\\\/:*?\"<>|]", "_");
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new java.util.Date());
        String fileName = safe + "_" + ts + ".ts";
        String displayPath = "Download/aijia/" + fileName;
        OutputStream out = openDownloadOutput(context, fileName, "video/mp2t");
        proxy.startRecording(out, displayPath);
        return displayPath;
    }

    /** 停止本地录像；低版本通知媒体扫描，API29+ 由 MediaStore 自动索引。 */
    public String stopRecording(Context context) {
        if (proxy == null) return null;
        String path = proxy.stopRecording();
        if (path != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && lastOutputFile != null && lastOutputFile.exists()) {
            context.sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE,
                    Uri.fromFile(lastOutputFile)));
        }
        return path;
    }

    public boolean isRecording() {
        return proxy != null && proxy.isRecording();
    }

    /**
     * 截图：直播页 TextureView 直接取当前帧，零依赖且不会触发 PixelCopy 超时。
     * 其他仍用 SurfaceView 的页面保留 PixelCopy 兜底。
     */
    public String captureFrame(Context context, String name) throws Exception {
        Bitmap bitmap;
        TextureView tv = textureRef;
        if (tv != null && tv.isAvailable()) {
            bitmap = tv.getBitmap();
            if (bitmap == null || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
                throw new Exception("画面帧尚未就绪");
            }
        } else {
            SurfaceView sv = surfaceRef;
            if (sv == null || !sv.getHolder().getSurface().isValid())
                throw new Exception("画面尚未就绪");
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O)
                throw new Exception("截图需要 Android 8.0 及以上");
            int w = sv.getWidth(), h = sv.getHeight();
            if (w <= 0 || h <= 0) throw new Exception("画面尺寸无效");
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            final int[] result = {PixelCopy.ERROR_UNKNOWN};
            final CountDownLatch latch = new CountDownLatch(1);
            PixelCopy.request(sv, bitmap, copyResult -> {
                result[0] = copyResult;
                latch.countDown();
            }, new android.os.Handler(android.os.Looper.getMainLooper()));
            if (!latch.await(3, TimeUnit.SECONDS)) {
                bitmap.recycle();
                throw new Exception("截图超时");
            }
            if (result[0] != PixelCopy.SUCCESS) {
                bitmap.recycle();
                throw new Exception("截图失败(code=" + result[0] + ")");
            }
        }
        return saveBitmap(context, name, bitmap);
    }

    private String saveBitmap(Context context, String name, Bitmap bitmap) throws Exception {
        try {
            String safe = (name == null ? "capture" : name).replaceAll("[\\\\/:*?\"<>|]", "_");
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new java.util.Date());
            String fileName = safe + "_" + ts + ".png";
            OutputStream out = openDownloadOutput(context, fileName, "image/png");
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            out.flush();
            out.close();
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && lastOutputFile != null && lastOutputFile.exists()) {
                context.sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE,
                        Uri.fromFile(lastOutputFile)));
            }
            return "Download/aijia/" + fileName;
        } finally {
            bitmap.recycle();
        }
    }

    public void release() {
        stopProgressTicker();
        if (exoPlayer != null) {
            try { exoPlayer.release(); } catch (Exception ignored) {}
            exoPlayer = null;
        }
        activeListener = null;
        if (proxy != null) {
            proxy.stop();
            proxy = null;
        }
        surfaceRef = null;
        textureRef = null;
    }
}
