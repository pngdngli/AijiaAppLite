package com.example.aijia.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.FrameLayout;

/**
 * 视频容器：默认固定 16:9（内嵌窗口）。
 * 全屏时：若已通过 setVideoAspect 设置视频原始比例，则按该比例在可用区域内等比居中，
 * 四周留黑边（对齐官方效果，画面不拉伸铺满）；未设置比例时维持原行为——铺满可用区域。
 */
public class AspectRatioFrameLayout extends FrameLayout {
    private static final float RATIO = 16f / 9f;
    private boolean fullscreen = false;
    private float videoAspect = 0f; // 视频宽/高，0 表示未知

    public AspectRatioFrameLayout(Context context) { super(context); }
    public AspectRatioFrameLayout(Context context, AttributeSet attrs) { super(context, attrs); }
    public AspectRatioFrameLayout(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
    }

    public void setFullscreen(boolean fullscreen) {
        if (this.fullscreen == fullscreen) return;
        this.fullscreen = fullscreen;
        requestLayout();
    }

    public boolean isFullscreen() { return fullscreen; }

    /** 由播放器回调设置视频原始宽高比；仅回放页调用，直播页不调用以保持铺满行为 */
    public void setVideoAspect(int width, int height) {
        if (width <= 0 || height <= 0) return;
        float a = (float) width / height;
        if (Math.abs(a - videoAspect) < 0.001f) return;
        videoAspect = a;
        requestLayout();
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (!fullscreen) {
            int width = MeasureSpec.getSize(widthMeasureSpec);
            int height = Math.round(width / RATIO);
            setMeasuredDimension(width, resolveSizeAndState(height, heightMeasureSpec, 0));
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(getMeasuredHeight(), MeasureSpec.EXACTLY));
            return;
        }
        // 全屏 + 已知视频比例：等比缩放到可用区域内，四边留黑，不拉伸
        if (videoAspect > 0f) {
            int availW = MeasureSpec.getSize(widthMeasureSpec);
            int availH = MeasureSpec.getSize(heightMeasureSpec);
            int w = availW;
            int h = Math.round(w / videoAspect);
            if (h > availH) { h = availH; w = Math.round(h * videoAspect); }
            setMeasuredDimension(w, h);
            super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            return;
        }
        // 未知比例：维持原行为，铺满可用区域
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }
}
