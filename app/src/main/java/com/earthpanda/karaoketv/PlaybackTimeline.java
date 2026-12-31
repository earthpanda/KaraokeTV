package com.earthpanda.karaoketv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.widget.SeekBar;
import java.util.function.LongConsumer;

// This platform-themed view draws its own track and thumb and does not use AppCompat tinting.
@android.annotation.SuppressLint("AppCompatCustomView")
final class PlaybackTimeline extends SeekBar {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final LocalVideoPlayer player;
    private final LongConsumer showTime;
    private final Runnable interact;
    private int direction;
    private long origin, started, preview = -1, pendingUntil;
    private boolean dragging;
    View returnTo;

    PlaybackTimeline(Context context, LocalVideoPlayer player, LongConsumer showTime, Runnable interact) {
        super(context);
        this.player = player;
        this.showTime = showTime;
        this.interact = interact;
        setContentDescription("播放进度，左右快退快进");
        setTag("timeline");
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);
        paint.setStrokeCap(Paint.Cap.ROUND);
        setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {
                cancelPreview();
                dragging = true;
                interact.run();
            }
            public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (!user) return;
                preview = value;
                showTime.accept(value);
                if (!dragging) commit();
            }
            public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                commit();
            }
        });
    }

    @Override protected synchronized void onDraw(Canvas canvas) {
        float unit = getHeight()/66f;
        float left = getPaddingLeft(), right = getWidth()-getPaddingRight(), y = getHeight()/2f;
        float x = left + (right-left)*getProgress()/Math.max(1f,getMax());
        boolean active = isFocused() || dragging;
        paint.setStrokeWidth((active?12:7)*unit);
        paint.setColor(0x66ffffff);
        canvas.drawLine(left,y,right,y,paint);
        paint.setColor(active?0xff81cfff:0xffd7e1ea);
        canvas.drawLine(left,y,x,y,paint);
        canvas.drawCircle(x,y,(active?15:8)*unit,paint);
        if (active) {
            paint.setColor(0xffffffff);
            canvas.drawCircle(x,y,8*unit,paint);
        }
    }
    void sync(long position, long duration) {
        if (dragging || direction != 0 || hasCallbacksQueued) return;
        if (preview >= 0 && SystemClock.uptimeMillis() < pendingUntil && Math.abs(position-preview)>800) return;
        preview = -1;
        setMax((int)Math.min(Integer.MAX_VALUE, Math.max(1,duration)));
        setProgress((int)position);
        showTime.accept(position);
    }

    private boolean hasCallbacksQueued;
    private final Runnable seek = this::commit;
    private void commit() {
        hasCallbacksQueued = false;
        interact.run();
        if (preview < 0) return;
        if (player.seek(preview)) pendingUntil = SystemClock.uptimeMillis()+1800;
        else {
            preview = -1;
            sync(player.positionMs(),player.durationMs());
            android.widget.Toast.makeText(getContext(),"当前视频暂时无法定位",android.widget.Toast.LENGTH_SHORT).show();
        }
    }
    private final Runnable advance = new Runnable() {
        public void run() {
            if (direction == 0) return;
            long duration = player.durationMs();
            long tap = Math.min(10000,Math.max(1000,duration/100));
            double seconds = Math.max(0,SystemClock.uptimeMillis()-started-350)/1000d;
            double ramp = Math.min(4,seconds);
            double fraction = ramp*.02 + ramp*ramp*ramp/300 + (seconds-ramp)*.18;
            long offset = tap + (long)(duration*fraction);
            preview = Math.max(0, Math.min(duration,origin + (direction==KeyEvent.KEYCODE_DPAD_RIGHT ? offset : -offset)));
            setProgress((int)preview);
            showTime.accept(preview);
            postDelayed(this,40);
        }
    };
    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (key==KeyEvent.KEYCODE_DPAD_CENTER || key==KeyEvent.KEYCODE_ENTER) {
            if (event.getRepeatCount()==0) player.toggle();
            return true;
        }
        if (key==KeyEvent.KEYCODE_DPAD_DOWN || key==KeyEvent.KEYCODE_DPAD_UP) {
            if (key==KeyEvent.KEYCODE_DPAD_DOWN && returnTo!=null) returnTo.requestFocus();
            return true;
        }
        if (key!=KeyEvent.KEYCODE_DPAD_LEFT && key!=KeyEvent.KEYCODE_DPAD_RIGHT) return super.onKeyDown(key,event);
        if (event.getRepeatCount()!=0 || direction==key) return true;
        if (!player.canSeek()) {
            android.widget.Toast.makeText(getContext(),"当前视频暂时无法定位",android.widget.Toast.LENGTH_SHORT).show();
            return true;
        }
        removeCallbacks(seek);
        hasCallbacksQueued = false;
        removeCallbacks(advance);
        direction = key;
        started = SystemClock.uptimeMillis();
        origin = preview>=0 ? preview : player.positionMs();
        advance.run();
        return true;
    }
    @Override public boolean onKeyUp(int key, KeyEvent event) {
        if (key!=direction || direction==0) return super.onKeyUp(key,event);
        if (event.isCanceled()) cancelPreview();
        else {
            direction = 0;
            removeCallbacks(advance);
            hasCallbacksQueued = true;
            postDelayed(seek,150);
        }
        return true;
    }
    boolean interacting() { return dragging || direction!=0 || hasCallbacksQueued; }
    void cancelPreview() {
        removeCallbacks(advance);
        removeCallbacks(seek);
        direction = 0;
        dragging = hasCallbacksQueued = false;
        preview = -1;
    }
    @Override protected void onFocusChanged(boolean focused,int d,android.graphics.Rect rect) {
        super.onFocusChanged(focused,d,rect);
        invalidate();
        if (!focused && direction!=0) cancelPreview();
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) cancelPreview();
    }
    @Override protected void onDetachedFromWindow() {
        cancelPreview();
        super.onDetachedFromWindow();
    }
}
