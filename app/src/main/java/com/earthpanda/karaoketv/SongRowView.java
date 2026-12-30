package com.earthpanda.karaoketv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

/** One drawing surface per song. Child views retain independent input and accessibility targets. */
class SongRowView extends FrameLayout {
    static final class Icons {
        private static final int[] RES = {
                R.drawable.song_action_top, R.drawable.song_action_top_focused,
                R.drawable.song_action_play, R.drawable.song_action_play_focused,
                R.drawable.song_action_add, R.drawable.song_action_add_focused,
                R.drawable.song_action_remove, R.drawable.song_action_remove_focused,
                R.drawable.song_action_favorite, R.drawable.song_action_favorite_filled,
                R.drawable.player_pause
        };
        private static final int PAUSE = RES.length - 1;
        final Bitmap bitmap;
        final Rect[] cells = new Rect[RES.length];

        Icons(Context context, int size) {
            int pitch = size + 2;
            bitmap = Bitmap.createBitmap(pitch * RES.length, pitch, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            for (int i = 0; i < RES.length; i++) {
                int x = i * pitch + 1;
                cells[i] = new Rect(x, 1, x + size, 1 + size);
                Drawable icon = context.getDrawable(RES[i]).mutate();
                boolean heart = RES[i] == R.drawable.song_action_favorite
                        || RES[i] == R.drawable.song_action_favorite_filled;
                icon.setTint(heart ? 0xffff4054 : 0xffa5bbcc);
                icon.setBounds(cells[i]);
                icon.draw(canvas);
            }
        }
    }

    private final Icons icons;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint singerPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Rect destination = new Rect();
    private final int inset, radius, iconSize, titleLeft, titleWidth, titleWithTopWidth, spacing;
    private final int focusColor;
    private final float titleOffset, singerOffset;
    final View top, play, add, remove, favorite, textBlock;
    final View[] actions;
    final int queueX, buttonSize;
    private String title = "", singer = "";
    private boolean starred, playing;

    SongRowView(Context context, Icons icons, float scale, int width, int focusColor, int titleColor, int subtitleColor) {
        super(context);
        this.icons = icons;
        this.focusColor = focusColor;
        boolean small = width < 800;
        int size = small ? 52 : 60;
        int step = size + (small ? 6 : 9);
        int favoriteX = width - 10 - size;
        queueX = favoriteX - step;
        buttonSize = size;
        inset = Math.round(6 * scale);
        radius = Math.round(10 * scale);
        iconSize = Math.round((small ? 38 : 40) * scale);
        spacing = Math.round(15 * scale);
        titleLeft = Math.round(18 * scale);
        titleWidth = Math.round((queueX - step - 28) * scale);
        titleWithTopWidth = Math.round((queueX - 2 * step - 28) * scale);
        titlePaint.setTextSize((small ? 18 : 22) * scale);
        titlePaint.setColor(titleColor);
        singerPaint.setTextSize((small ? 16 : 18) * scale);
        singerPaint.setColor(subtitleColor);
        titleOffset = -(titlePaint.ascent() + titlePaint.descent()) * .5f;
        singerOffset = -(singerPaint.ascent() + singerPaint.descent()) * .5f;
        setWillNotDraw(false);
        textBlock = new View(context);
        textBlock.setFocusable(false);
        LayoutParams text = new LayoutParams(titleWidth, LayoutParams.MATCH_PARENT);
        text.leftMargin = titleLeft;
        addView(textBlock, text);
        play = action("row-play", queueX - step, size, scale);
        top = action("row-top", queueX - 2 * step, size, scale);
        add = action("row-add", queueX, size, scale);
        remove = action("row-remove", queueX, size, scale);
        favorite = action("row-favorite", favoriteX, size, scale);
        actions = new View[]{top, play, add, remove, favorite};
    }

    private View action(String tag, int x, int size, float scale) {
        View v = new View(getContext()) {
            @Override public CharSequence getAccessibilityClassName() { return "android.widget.Button"; }
        };
        v.setTag(tag);
        v.setFocusableInTouchMode(true);
        v.setDefaultFocusHighlightEnabled(false);
        v.setOnTouchListener((view,event)->{
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) view.requestFocusFromTouch();
            return false;
        });
        int side = Math.round(size * scale);
        LayoutParams params = new LayoutParams(side, side);
        params.leftMargin = Math.round(x * scale);
        params.topMargin = Math.round((108 - size) * .5f * scale);
        addView(v, params);
        return v;
    }

    void bind(String name, String artist, int color, boolean favoriteSong) {
        int available = top.getVisibility() == VISIBLE ? titleWithTopWidth : titleWidth;
        title = TextUtils.ellipsize(name, titlePaint, available, TextUtils.TruncateAt.END).toString();
        singer = TextUtils.ellipsize(artist == null ? "" : artist, singerPaint, available, TextUtils.TruncateAt.END).toString();
        titlePaint.setColor(color);
        starred = favoriteSong;
        invalidate();
    }

    boolean translucent;

    void setPlaying(boolean value) {
        if (playing == value) return;
        playing = value;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        paint.setColor(hasFocus() ? focusColor : translucent ? 0x66283740 : 0xff1b1e20);
        canvas.drawRoundRect(0, inset, getWidth(), getHeight() - inset, radius, radius, paint);
        paint.setAlpha(255);
        float cy = getHeight() * .5f;
        canvas.drawText(title, titleLeft, cy + titleOffset - (singer.isEmpty() ? 0 : spacing), titlePaint);
        if (!singer.isEmpty()) canvas.drawText(singer, titleLeft, cy + spacing + singerOffset, singerPaint);
        for (int i = 0; i < actions.length; i++) {
            View v = actions[i];
            if (v.getVisibility() != VISIBLE) continue;
            boolean focused = v.isFocused();
            boolean alternate = v == favorite ? starred : focused;
            int cell = v == play && playing ? Icons.PAUSE : i * 2 + (alternate ? 1 : 0);
            int side = focused ? Math.round(iconSize * 1.12f) : iconSize;
            int left = v.getLeft() + (v.getWidth() - side) / 2;
            int y = (getHeight() - side) / 2;
            destination.set(left, y, left + side, y + side);
            canvas.drawBitmap(icons.bitmap, icons.cells[cell], destination, paint);
        }
    }
}
