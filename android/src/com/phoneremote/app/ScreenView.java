package com.phoneremote.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.text.*;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import org.json.*;

/** The PC's screen. Tap clicks, holding is a right click, holding and moving drags, two fingers zoom. */
@SuppressLint("ViewConstructor")
final class ScreenView extends FrameLayout {
    interface Pc { void send(String json); void close(); }

    private final Pc pc;
    private final Canvas picture = new Canvas();
    private volatile Bitmap bitmap;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix at = new Matrix();
    private final View show;
    private final TextView note, next;
    private final LinearLayout bar;
    private final EditText type;
    private final float dp;
    private int screen, screens = 1;
    private boolean over;
    float zoom = 1, cx = .5f, cy = .5f; // the part of the picture in the middle

    ScreenView(Context c, Pc pc) {
        super(c);
        this.pc = pc;
        dp = getResources().getDisplayMetrics().density;
        setBackgroundColor(0xff000000);
        setClickable(true); // nothing goes through to the page behind
        LinearLayout all = new LinearLayout(c);
        all.setOrientation(LinearLayout.VERTICAL);
        bar = new LinearLayout(c);
        bar.setPadding(px(8), px(4), px(8), px(4));
        bar.addView(button("Close", v -> pc.close()));
        bar.addView(button("Keyboard", v -> keyboard()));
        bar.addView(button("Whole screen", v -> { zoom = 1; cx = cy = .5f; redraw(); }));
        next = button("Next screen", v -> { screen = (screen + 1) % screens; start(); });
        next.setVisibility(GONE);
        bar.addView(next);
        HorizontalScrollView s = new HorizontalScrollView(c);
        s.setHorizontalScrollBarEnabled(false);
        s.addView(bar);
        all.addView(s, new LinearLayout.LayoutParams(-1, -2));
        show = new Show(c);
        show.setContentDescription("PC screen");
        all.addView(show, new LinearLayout.LayoutParams(-1, 0, 1));
        type = new EditText(c);
        type.setHint(Say.t(c, "Type here, it appears on the PC"));
        type.setTextColor(0xffffffff);
        type.setHintTextColor(0xffb4c4bc);
        type.setInputType(InputType.TYPE_CLASS_TEXT);
        type.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        type.setVisibility(GONE);
        typing();
        all.addView(type, new LinearLayout.LayoutParams(-1, -2));
        addView(all, new LayoutParams(-1, -1));
        note = new TextView(c);
        note.setTextColor(0xffffffff);
        note.setTextSize(17);
        note.setText(Say.t(c, "Waiting for the picture"));
        note.setGravity(Gravity.CENTER);
        note.setPadding(px(24), 0, px(24), 0);
        LayoutParams l = new LayoutParams(-1, -2, Gravity.CENTER);
        addView(note, l);
        start();
    }

    private int px(float v) { return Math.round(v * dp); }

    private TextView button(String t, OnClickListener f) {
        TextView b = new TextView(getContext());
        b.setText(Say.t(getContext(), t));
        b.setTextColor(0xfff1f7f3);
        b.setTextSize(16);
        b.setTypeface(null, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(px(18), 0, px(18), 0);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xff26312e);
        g.setCornerRadius(px(24));
        b.setBackground(g);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, px(48));
        l.setMarginEnd(px(8));
        b.setLayoutParams(l);
        b.setOnClickListener(f);
        return b;
    }

    private void start() { pc.send("{\"t\":\"view\",\"ok\":true,\"x\":" + screen + "}"); }

    /** From the PC: which screen this is, or why there is none. */
    void message(JSONObject m) {
        String why = m.optString("s");
        if (!why.isEmpty()) { over = true; synchronized (picture) { bitmap = null; } show.invalidate(); note.setText(Say.t(getContext(), why)); note.setVisibility(VISIBLE); return; }
        screen = m.optInt("n");
        screens = Math.max(1, m.optInt("of", 1));
        next.setVisibility(screens > 1 ? VISIBLE : GONE);
    }

    /** The PC was unlocked again. */
    void again() { if (over) { over = false; start(); } }

    /** One piece of the picture, on the thread of the link. */
    void data(byte[] b) {
        if (b.length < 14) return;
        int w = u16(b, 4), h = u16(b, 6), x = u16(b, 8), y = u16(b, 10);
        if (w == 0 || h == 0 || w > 4096 || h > 4096) return;
        Bitmap t = BitmapFactory.decodeByteArray(b, 14, b.length - 14);
        synchronized (picture) {
            if (bitmap == null || bitmap.getWidth() != w || bitmap.getHeight() != h) {
                Bitmap n = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                picture.setBitmap(n);
                bitmap = n;
            }
            if (t != null) picture.drawBitmap(t, x, y, null);
        }
        if ((b[1] & 1) == 0) return;
        pc.send("{\"t\":\"viewed\"}");
        post(() -> { note.setVisibility(GONE); redraw(); });
    }

    private static int u16(byte[] b, int i) { return (b[i] & 255) << 8 | b[i + 1] & 255; }

    // ---- where things are ----
    private void redraw() {
        Bitmap b = bitmap;
        if (b == null || show.getWidth() == 0) return;
        float w = show.getWidth(), h = show.getHeight(), k = Math.min(w / b.getWidth(), h / b.getHeight()) * zoom;
        float pw = b.getWidth() * k, ph = b.getHeight() * k;
        // never leave empty space beside a picture that is larger than the view
        float hx = Math.min(.5f, w / pw / 2), hy = Math.min(.5f, h / ph / 2);
        cx = Math.max(hx, Math.min(1 - hx, cx));
        cy = Math.max(hy, Math.min(1 - hy, cy));
        at.setScale(k, k);
        at.postTranslate(w / 2 - cx * pw, h / 2 - cy * ph);
        show.invalidate();
    }

    /** The place on the PC's screen under a finger, or null beside the picture. */
    private int[] place(float x, float y, boolean keep) {
        Bitmap b = bitmap;
        Matrix back = new Matrix();
        if (b == null || !at.invert(back)) return null;
        float[] p = {x, y};
        back.mapPoints(p);
        float fx = p[0] / b.getWidth(), fy = p[1] / b.getHeight();
        if (!keep && (fx < 0 || fy < 0 || fx > 1 || fy > 1)) return null;
        return new int[]{Math.round(Math.max(0, Math.min(1, fx)) * 65535), Math.round(Math.max(0, Math.min(1, fy)) * 65535)};
    }

    private void act(String k, int[] p) { if (p != null) pc.send("{\"t\":\"at\",\"k\":\"" + k + "\",\"x\":" + p[0] + ",\"y\":" + p[1] + "}"); }

    private final class Show extends View {
        private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private float x0, y0, x, y, span, wheel, wheelX;
        private long sent;
        private boolean moved, held, dragging, two;
        private final Runnable hold = () -> { held = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); };

        Show(Context c) { super(c); }

        @Override protected void onSizeChanged(int w, int h, int a, int b) { redraw(); }

        @Override protected void onDraw(Canvas c) {
            synchronized (picture) { if (bitmap != null) c.drawBitmap(bitmap, at, paint); }
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            float mx = 0, my = 0;
            int n = e.getPointerCount(), up = e.getActionMasked() == MotionEvent.ACTION_POINTER_UP ? e.getActionIndex() : -1, k = 0;
            for (int i = 0; i < n; i++) if (i != up) { mx += e.getX(i); my += e.getY(i); k++; }
            mx /= k;
            my /= k;
            float s = 0;
            if (k > 1) for (int i = 0; i < n; i++) if (i != up) s += Math.hypot(e.getX(i) - mx, e.getY(i) - my) / k;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    x0 = x = mx; y0 = y = my;
                    moved = held = dragging = two = false;
                    wheel = wheelX = 0;
                    postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                    removeCallbacks(hold);
                    if (dragging) { act("up", place(x, y, true)); dragging = false; }
                    two = true;
                    x = mx; y = my; span = s;
                    return true;
                case MotionEvent.ACTION_POINTER_UP:
                    x = mx; y = my; span = s;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!moved && !two && Math.hypot(mx - x0, my - y0) < slop) return true;
                    if (!moved && !two) {
                        moved = true;
                        removeCallbacks(hold);
                        if (held) { dragging = true; act("down", place(x0, y0, true)); }
                    }
                    if (dragging) {
                        x = mx; y = my;
                        if (e.getEventTime() - sent > 25) { sent = e.getEventTime(); act("move", place(x, y, true)); }
                    } else if (two || zoom > 1.01f) pan(mx, my, k > 1 && span > 0 ? s / span : 1);
                    else scroll(mx, my);
                    x = mx; y = my;
                    if (s > 0) span = s;
                    return true;
                case MotionEvent.ACTION_UP:
                    removeCallbacks(hold);
                    if (dragging) act("up", place(mx, my, true));
                    else if (!moved && !two) { act(held ? "right" : "tap", place(x0, y0, false)); if (!held) performClick(); }
                    dragging = false;
                    return true;
                default:
                    removeCallbacks(hold);
                    if (dragging) act("up", place(x, y, true));
                    dragging = false;
                    return true;
            }
        }

        @Override public boolean performClick() { return super.performClick(); }

        /** Moves and grows the picture so that what is under the fingers stays there. */
        private void pan(float mx, float my, float grow) {
            int[] was = place(x, y, true);
            if (was == null) return;
            zoom = Math.max(1, Math.min(8, zoom * grow));
            Bitmap b = bitmap;
            float k = Math.min((float) getWidth() / b.getWidth(), (float) getHeight() / b.getHeight()) * zoom;
            cx = was[0] / 65535f - (mx - getWidth() / 2f) / (b.getWidth() * k);
            cy = was[1] / 65535f - (my - getHeight() / 2f) / (b.getHeight() * k);
            redraw();
        }

        /** With the whole screen shown, a finger moves what is under it, such as a page. */
        private void scroll(float mx, float my) {
            wheel += (my - y) * 3 / dp;
            wheelX -= (mx - x) * 3 / dp;
            int v = (int) (wheel / 40) * 40, h = (int) (wheelX / 40) * 40;
            if (v == 0 && h == 0) return;
            wheel -= v;
            wheelX -= h;
            int[] p = place(x0, y0, true);
            if (p != null) pc.send("{\"t\":\"at\",\"k\":\"wheel\",\"x\":" + p[0] + ",\"y\":" + p[1] + ",\"v\":[" + h + "," + v + "]}");
        }
    }

    // ---- keyboard ----
    private String was = "";

    private void keyboard() {
        InputMethodManager m = getContext().getSystemService(InputMethodManager.class);
        if (type.getVisibility() == VISIBLE) { m.hideSoftInputFromWindow(type.getWindowToken(), 0); type.setVisibility(GONE); was = ""; type.setText(""); return; }
        type.setVisibility(VISIBLE);
        type.requestFocus();
        m.showSoftInput(type, 0);
    }

    /** Sends only what changed, so suggestions and corrections work. */
    private void typing() {
        type.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable e) {
                String now = e.toString();
                int i = 0;
                while (i < now.length() && i < was.length() && now.charAt(i) == was.charAt(i)) i++;
                if (i > 0 && Character.isHighSurrogate(was.charAt(i - 1))) i--;
                for (int n = was.codePointCount(i, was.length()); n > 0; n--) key("backspace");
                if (i < now.length()) try { pc.send(new JSONObject().put("t", "tx").put("s", now.substring(i)).toString()); } catch (JSONException x) { throw new IllegalStateException(x); }
                was = now;
            }
        });
        type.setOnEditorActionListener((v, a, e) -> { if (e != null && e.getAction() != KeyEvent.ACTION_DOWN) return true; key("enter"); was = ""; type.setText(""); return true; });
        type.setOnKeyListener((v, k, e) -> { if (k == KeyEvent.KEYCODE_DEL && e.getAction() == KeyEvent.ACTION_DOWN && was.isEmpty()) key("backspace"); return false; });
    }

    private void key(String k) { pc.send("{\"t\":\"ky\",\"k\":\"" + k + "\",\"m\":[]}"); }
}
