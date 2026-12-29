package com.earthpanda.karaoketv;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

/** Non-interactive loading card. Only its small inner ring rotates. */
final class LoadingView extends FrameLayout {
    static final int SIZE = 80;
    private final ObjectAnimator rotation;

    LoadingView(Context context, float scale) {
        super(context);
        setContentDescription("加载中");
        setFocusable(false);
        setClickable(false);
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(0xcc20232b);
        surface.setCornerRadius(16 * scale);
        setBackground(surface);
        setElevation(16 * scale);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xff3283f5);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(8 * scale / 3);
        paint.setStrokeCap(Paint.Cap.ROUND);
        View ring = new View(context) {
            @Override protected void onDraw(Canvas canvas) {
                float inset = paint.getStrokeWidth();
                canvas.drawArc(inset, inset, getWidth()-inset, getHeight()-inset, 0, 304, false, paint);
            }
        };
        ring.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        int side = Math.round(32 * scale);
        addView(ring, new LayoutParams(side, side, android.view.Gravity.CENTER));
        rotation = ObjectAnimator.ofFloat(ring, ROTATION, 0f, 360f);
        rotation.setDuration(800);
        rotation.setRepeatCount(ValueAnimator.INFINITE);
        rotation.setInterpolator(new LinearInterpolator());
        setVisibility(GONE);
    }

    void setLoading(boolean loading) {
        setVisibility(loading ? VISIBLE : GONE);
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible && !rotation.isStarted()) rotation.start();
        else if (!visible) rotation.cancel();
    }

    @Override protected void onDetachedFromWindow() {
        rotation.cancel();
        super.onDetachedFromWindow();
    }
}
