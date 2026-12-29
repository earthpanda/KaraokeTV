package com.earthpanda.karaoketv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.function.Consumer;

/** A fixed four-mic panel shared by the home page and the enlarged pairing window. */
final class MicPanel extends FrameLayout {
    private static final int TEXT = 0xfff0f4fa, SUB = 0xffacb9c5, BLUE = 0xffa3d6fa;
    private static final int IDLE = 0xff252c33, GREEN = 0xff74e4bd, GOLD = 0xffffd392;
    private final float scale;
    private final boolean large;
    private final Consumer<MicRoster.Seat> remove;
    private final TextView count, hint, caption, placeholder;
    private final ImageView qr;
    private final LoadingView qrLoading;
    final FrameLayout qrTarget;
    private final Tile[] tiles = new Tile[MicRoster.CAPACITY];
    private Bitmap displayed;
    private FrameLayout guide, details;
    private TextView origin, shaFirst, shaLast, legacy;

    MicPanel(Context context, float scale, boolean large, Runnable open, Consumer<MicRoster.Seat> remove) {
        super(context);
        this.scale = scale;
        this.large = large;
        this.remove = remove;
        setBackground(surface(0xff1a2026, 20, false));
        int x = large ? 430 : 278;
        int space = large ? 756 : 598;
        int edge = large ? 354 : 228;
        int pad = large ? 26 : 18;
        int height = large ? 436 : 300;
        qrTarget = new FrameLayout(context);
        qrTarget.setTag(large ? "mic-code" : "home-mic");
        place(this, qrTarget, pad - 7, pad - 7, edge + 14, height - pad);
        qr = new ImageView(context);
        qr.setBackground(surface(0xffffffff, 14, false));
        qr.setClipToOutline(true);
        qr.setScaleType(ImageView.ScaleType.FIT_XY);
        place(qrTarget, qr, 7, 7, edge, edge);
        placeholder = label(qrTarget, "", 22, SUB, true, 7, 7, edge, edge);
        placeholder.setGravity(Gravity.CENTER);
        placeholder.setBackground(surface(IDLE, 14, false));
        qrLoading = new LoadingView(context, scale);
        int spinner = LoadingView.SIZE;
        int offset = 7 + (edge - spinner) / 2;
        place(qrTarget, qrLoading, offset, offset, spinner, spinner);
        caption = label(qrTarget, "", large ? 24 : 19, BLUE, false, 0, edge + 7, edge + 14, height - pad - edge - 9);
        caption.setGravity(Gravity.CENTER);
        action(qrTarget, open);
        qrTarget.setOnFocusChangeListener((v,f)->v.setBackground(f ? surface(0xff304554,16,true) : null));
        label(this, "手机麦克风", large ? 36 : 28, TEXT, true, x, large ? 29 : 14, space - 180, large ? 55 : 46);
        count = label(this, "", large ? 23 : 19, BLUE, true, x + space - (large ? 183 : 148),
                large ? 34 : 18, large ? 183 : 148, large ? 45 : 37);
        count.setGravity(Gravity.CENTER);
        count.setBackground(surface(0xff293b47, 24, false));
        hint = label(this, "", large ? 22 : 19, SUB, false, x, large ? 90 : 59, space, large ? 42 : 32);
        int gap = large ? 18 : 14, width = (space - gap) / 2;
        int row = large ? 151 : 104, tileHeight = large ? 117 : 80;
        for (int i = 0; i < tiles.length; i++) {
            Tile tile = tiles[i] = new Tile(context, i+1, width, tileHeight);
            place(this, tile, x + (i%2)*(width+gap), row + (i/2)*(tileHeight+gap), width, tileHeight);
        }
        if (large) buildGuide(context);
    }

    private void buildGuide(Context context) {
        guide = new FrameLayout(context);
        details = new FrameLayout(context);
        for (FrameLayout box : new FrameLayout[]{guide, details}) {
            box.setBackground(surface(0xff222e37, 16, false));
            place(this, box, 33, 447, 1154, 185);
        }
        label(guide,"手机直连电视",24,BLUE,true,26,16,212,44);
        label(guide,"开麦后，声音只在局域网内传输。电视不保存录音。",22,TEXT,false,246,16,890,44);
        label(guide,"微信打不开？",24,BLUE,true,26,70,212,44);
        label(guide,"请用手机自带的相机重新扫码，在系统浏览器里打开。",22,TEXT,false,246,70,890,44);
        label(guide,"提示证书问题？",24,BLUE,true,26,124,212,44);
        label(guide,"证书由这台电视签发。可在下方核对，无法确认时请关闭网页。",22,TEXT,false,246,124,890,44);
        details.setVisibility(GONE);
        origin = label(details,"",22,BLUE,true,26,10,500,38);
        label(details,"请与手机证书详情逐项核对。信息不符或看不到时，请退出。",19,TEXT,false,534,10,606,38);
        label(details,"SHA-256",21,SUB,true,26,51,145,39);
        shaFirst = label(details,"",22,TEXT,false,175,51,950,39);
        shaLast = label(details,"",22,TEXT,false,175,87,950,39);
        label(details,"SHA-1",21,SUB,true,26,131,145,39);
        legacy = label(details,"",22,TEXT,false,175,131,950,39);
        for (TextView row : new TextView[]{shaFirst,shaLast,legacy}) row.setTypeface(Typeface.MONOSPACE);
    }

    boolean toggleDetails(MicServer.ConnectionInfo info) {
        boolean show = info != null && details.getVisibility() != VISIBLE;
        if (show) {
            origin.setText(info.origin);
            int split = info.sha256.indexOf(':', info.sha256.length()/2);
            shaFirst.setText(info.sha256.substring(0,split));
            shaLast.setText(info.sha256.substring(split+1));
            legacy.setText(info.sha1);
        }
        details.setVisibility(show ? VISIBLE : GONE);
        guide.setVisibility(show ? GONE : VISIBLE);
        return show;
    }

    void bind(Bitmap code, String state, MicRoster.Seat[] seats) {
        int online = 0;
        int occupied = 0;
        for (int i = 0; i < tiles.length; i++) {
            MicRoster.Seat seat = seats[i];
            if (seat != null && seat.connected()) online++;
            if (seat != null && seat.occupied()) occupied++;
            tiles[i].bind(seat);
        }
        count.setText("已连接  " + online + " / " + tiles.length);
        if (displayed != code) {
            displayed = code;
            qr.setImageBitmap(code);
            if (qr.getDrawable() != null) qr.getDrawable().setFilterBitmap(false);
        }
        boolean ready = code != null;
        qr.setVisibility(ready ? VISIBLE : INVISIBLE);
        placeholder.setVisibility(ready ? INVISIBLE : VISIBLE);
        boolean preparing = !ready && state.startsWith("正在准备");
        qrLoading.setLoading(preparing);
        placeholder.setText(preparing ? "" : "点击开启");
        caption.setText(ready ? (large ? "用手机相机扫码" : "放大二维码 · 连接帮助") : "手机麦克风");
        qrTarget.setContentDescription(caption.getText());
        hint.setText(preparing ? "" : !ready ? (state.isEmpty() ? "点击左侧开启手机扫码连接" : state)
                : occupied == tiles.length ? "麦位已满，可选中麦位移除手机"
                : occupied > 0 ? "同一 Wi-Fi 下扫码加入，选中麦位可移除"
                : large ? "手机连接同一 Wi-Fi，扫码后点「开麦」并允许使用麦克风"
                : "同一 Wi-Fi 下用手机相机扫码，遇到证书提示请看连接帮助");
    }

    boolean focusFirstPhone() {
        for (Tile tile : tiles) if (tile.isFocusable() && tile.requestFocus()) return true;
        return false;
    }

    private int pt(float value) { return Math.round(value * scale); }

    private GradientDrawable surface(int color, int radius, boolean focus) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(pt(radius));
        if (focus) d.setStroke(Math.max(1, pt(2)), BLUE);
        return d;
    }

    private void place(FrameLayout parent, View child, int x, int y, int w, int h) {
        LayoutParams lp = new LayoutParams(pt(w), pt(h));
        lp.leftMargin = pt(x);
        lp.topMargin = pt(y);
        parent.addView(child, lp);
    }

    private TextView label(FrameLayout parent, String value, int size, int color, boolean bold,
                           int x, int y, int w, int h) {
        TextView t = new TextView(getContext());
        t.setText(value);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, pt(size));
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER_VERTICAL);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        place(parent,t,x,y,w,h);
        return t;
    }

    private void action(View v, Runnable click) {
        v.setDefaultFocusHighlightEnabled(false);
        v.setFocusableInTouchMode(true);
        v.setOnTouchListener((view,e)->{
            if (e.getActionMasked()==MotionEvent.ACTION_DOWN) view.requestFocusFromTouch();
            return false;
        });
        v.setOnClickListener(ignored -> click.run());
    }

    private final class Tile extends FrameLayout {
        private final String number;
        private final TextView title, detail, badge;
        private final MicIcon icon;
        private MicRoster.Seat current;

        Tile(Context context, int position, int w, int h) {
            super(context);
            number = position + " 号麦";
            setTag("mic-seat-" + position);
            int side = large ? 62 : 46, left = large ? 98 : 74;
            icon = new MicIcon(context);
            place(this,icon,large ? 20 : 15,(h-side)/2,side,side);
            title = label(this,number,large ? 25 : 21,TEXT,true,left,large ? 15 : 9,w-left-12,large ? 43 : 33);
            detail = label(this,"",large ? 21 : 17,SUB,false,left,large ? 60 : 42,w-left-14,large ? 37 : 28);
            badge = label(this,"",large ? 21 : 17,SUB,false,w-(large ? 130 : 110),large ? 15 : 9,
                    large ? 111 : 95,large ? 43 : 33);
            badge.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            action(this,()->{
                if (current != null && current.occupied()) remove.accept(current);
            });
            setOnFocusChangeListener((v,f)->paintState());
            bind(null);
        }

        void bind(MicRoster.Seat seat) {
            if (seat == current && getBackground() != null) return;
            boolean occupied = seat != null && seat.occupied();
            if (!occupied && hasFocus()) qrTarget.requestFocus();
            current = seat;
            setClickable(occupied);
            setFocusableInTouchMode(occupied);
            setFocusable(occupied);
            String state = seat == null ? "空闲" : seat.state.label;
            badge.setText(state);
            detail.setText(seat == null ? "" : seat.name);
            int offset = seat == null ? pt(large ? 22 : 14) : 0;
            title.setTranslationY(offset);
            badge.setTranslationY(offset);
            title.setTextColor(occupied ? TEXT : SUB);
            setContentDescription(number + "，" + state + (seat == null ? "" : "，" + seat.name)
                    + (occupied ? "，按确定移除" : ""));
            paintState();
        }

        private void paintState() {
            boolean occupied = current != null && current.occupied();
            int color = !occupied ? SUB : current.state == MicRoster.State.LIVE ? GREEN
                    : current.state == MicRoster.State.READY ? BLUE : GOLD;
            setBackground(surface(hasFocus() ? 0xff344956 : occupied ? 0xff223339 : IDLE, 14, hasFocus()));
            badge.setTextColor(color);
            icon.tint = color;
            icon.muted = current != null && current.state == MicRoster.State.MUTED;
            icon.invalidate();
        }
    }

    private static final class MicIcon extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        int tint;
        boolean muted;
        MicIcon(Context context) { super(context); }
        @Override protected void onDraw(Canvas c) {
            c.save();
            c.scale(getWidth()/48f,getHeight()/48f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor((tint & 0xffffff) | 0x19000000);
            c.drawCircle(24,24,24,paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(2.3f);
            paint.setColor(tint);
            c.drawRoundRect(19,10,29,27,5,5,paint);
            c.drawArc(14,13,34,32,0,180,false,paint);
            c.drawLine(24,32,24,37,paint);
            c.drawLine(20,37,28,37,paint);
            if (muted) c.drawLine(12,11,36,36,paint);
            c.restore();
        }
    }
}
