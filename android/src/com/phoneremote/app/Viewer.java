package com.phoneremote.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.*;
import android.graphics.pdf.PdfRenderer;
import android.media.*;
import android.os.*;
import android.os.storage.StorageManager;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.List;
import java.util.concurrent.*;

/** Shows files that stay on the PC: photos, videos, music, PDF and text. Nothing is saved on the phone. */
@SuppressLint("ViewConstructor")
final class Viewer extends FrameLayout {
    interface Host {
        PcFile open(Item i);
        void close();
        /** Copies the file to the phone after all. then gets "" or what went wrong, on any thread. */
        void copy(Item i, java.util.function.Consumer<String> then);
        boolean slow();
    }

    static final class Item {
        final String name, kind;
        final long size;
        Item(String name, String kind, long size) { this.name = name; this.kind = kind; this.size = size; }
    }

    private static final int PHOTO = 80 << 20, TEXT = 300 << 10;
    private final Host host;
    private final List<Item> items;
    private final ExecutorService work = Executors.newCachedThreadPool();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final float dp = getResources().getDisplayMetrics().density;
    private final LinearLayout top, foot, media;
    private final FrameLayout stage;
    private final TextView title, note, copy, prev, next, play, times;
    private final SeekBar seek;
    private int at, page, pages;
    private volatile int turn; // what was asked for before this no longer counts
    private PcFile file;
    private Player player;
    private Pdf pdf;
    private Photo photo;

    Viewer(Context c, List<Item> items, int first, Host host) {
        super(c);
        this.host = host;
        this.items = items;
        setBackgroundColor(0xff000000);
        setClickable(true); // nothing goes through to the page behind
        stage = new FrameLayout(c);
        addView(stage, new LayoutParams(-1, -1));
        note = text(17, true);
        note.setGravity(Gravity.CENTER);
        note.setPadding(px(28), px(12), px(28), px(12));
        addView(note, new LayoutParams(-1, -2, Gravity.CENTER));
        top = row();
        top.addView(button("Close", v -> host.close()));
        title = text(16, true);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        copy = button("Copy to phone", v -> copy());
        ((LinearLayout.LayoutParams) copy.getLayoutParams()).setMarginStart(px(8));
        top.addView(copy);
        addView(top, new LayoutParams(-1, -2, Gravity.TOP));
        foot = new LinearLayout(c);
        foot.setOrientation(LinearLayout.VERTICAL);
        foot.setBackgroundColor(0xb0000000);
        media = row();
        seek = new SeekBar(c);
        seek.setContentDescription(Say.t(c, "Position"));
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff5fd6a4));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(0xff5fd6a4));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { if (user && player != null) times(p, player.length); }
            @Override public void onStartTrackingTouch(SeekBar s) { ui.removeCallbacks(hide); }
            @Override public void onStopTrackingTouch(SeekBar s) { if (player != null) player.seek(s.getProgress()); later(); }
        });
        media.addView(seek, new LinearLayout.LayoutParams(0, px(48), 1));
        times = text(14, false);
        media.addView(times);
        foot.addView(media);
        LinearLayout keys = row();
        keys.setGravity(Gravity.CENTER);
        prev = button("Previous", v -> step(-1));
        play = button("Pause", v -> { if (player != null) player.toggle(); later(); });
        next = button("Next", v -> step(1));
        for (TextView b : new TextView[]{prev, play, next}) { ((LinearLayout.LayoutParams) b.getLayoutParams()).setMarginStart(px(8)); keys.addView(b); }
        foot.addView(keys);
        addView(foot, new LayoutParams(-1, -2, Gravity.BOTTOM));
        show(first);
    }

    // ---- pieces of the screen ----
    private int px(float v) { return Math.round(v * dp); }
    private String say(String s) { return Say.t(getContext(), s); }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(getContext());
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(px(10), px(6), px(10), px(6));
        return l;
    }

    private TextView text(int sp, boolean bold) {
        TextView t = new TextView(getContext());
        t.setTextColor(0xffffffff);
        t.setTextSize(sp);
        if (bold) t.setTypeface(null, Typeface.BOLD);
        t.setShadowLayer(px(3), 0, 0, 0xff000000);
        return t;
    }

    private TextView button(String t, OnClickListener f) {
        TextView b = text(16, true);
        b.setText(say(t));
        b.setGravity(Gravity.CENTER);
        b.setSingleLine();
        b.setPadding(px(16), 0, px(16), 0);
        b.setMinWidth(px(56));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xe626312e);
        g.setCornerRadius(px(24));
        b.setBackground(g);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, px(48));
        l.setMarginEnd(px(8));
        b.setLayoutParams(l);
        b.setOnClickListener(f);
        return b;
    }

    private void tell(String s) { note.setText(say(s)); note.setVisibility(s.isEmpty() ? GONE : VISIBLE); }
    private static String why(Throwable e, String other) { return e instanceof Files.Failed ? e.getMessage() : other; }

    /** Keeps clear of the camera and the rounded corners. */
    void edges(int a, int b) { top.setPadding(px(10), px(6) + a, px(10), px(6)); foot.setPadding(0, 0, 0, b); }

    private final Runnable hide = () -> tools(false);
    private void tools(boolean on) { top.setVisibility(on ? VISIBLE : GONE); foot.setVisibility(on ? VISIBLE : GONE); later(); }
    private void tapped() { tools(top.getVisibility() != VISIBLE); }
    /** While a video plays, the buttons go away by themselves. */
    private void later() { ui.removeCallbacks(hide); if (player != null && player.video && player.playing()) ui.postDelayed(hide, 3500); }

    // ---- which file ----
    Item item() { return items.get(at); }

    private void step(int d) {
        if (pdf != null) { if (page + d >= 0 && page + d < pages) { page += d; paint(); } return; }
        if (at + d >= 0 && at + d < items.size()) show(at + d);
    }

    private void show(int i) {
        end();
        at = i;
        Item f = item();
        title.setText(f.name);
        copy.setText(say("Copy to phone"));
        copy.setEnabled(true);
        boolean plays = f.kind.equals("video") || f.kind.equals("audio");
        media.setVisibility(plays ? VISIBLE : GONE);
        play.setVisibility(plays ? VISIBLE : GONE);
        turning(at > 0, at < items.size() - 1);
        tools(true);
        tell(plays && f.kind.equals("video") && host.slow() ? "Loading. Videos are slow over Bluetooth, Wi-Fi or a hotspot is better." : "Loading");
        int t = turn;
        PcFile p = file = host.open(f);
        switch (f.kind) {
            case "image": work.execute(() -> image(p, t)); break;
            case "text": work.execute(() -> words(p, t)); break;
            case "pdf": work.execute(() -> openPdf(p, t)); break;
            default: player = new Player(p, f.kind.equals("video"));
        }
    }

    private void turning(boolean back, boolean on) {
        prev.setVisibility(back || on ? VISIBLE : GONE);
        next.setVisibility(back || on ? VISIBLE : GONE);
        prev.setEnabled(back); prev.setAlpha(back ? 1 : .4f);
        next.setEnabled(on); next.setAlpha(on ? 1 : .4f);
    }

    /** Takes away what is shown. Slow things end on another thread. */
    private void end() {
        turn++;
        ui.removeCallbacks(hide);
        PcFile f = file;
        Player m = player;
        Pdf d = pdf;
        file = null; player = null; pdf = null; photo = null;
        if (f != null) f.close(); // first, so that nobody waits for the PC
        if (m != null) m.end();
        if (d != null) work.execute(d::end);
        stage.removeAllViews();
        setKeepScreenOn(false);
    }

    void close() { end(); work.shutdown(); }

    /** The app went to the background. */
    void pause() { if (player != null) player.pause(); }

    private void copy() {
        int t = turn;
        copy.setEnabled(false);
        copy.setText(say("Copying"));
        host.copy(item(), err -> ui.post(() -> {
            if (t != turn) return;
            copy.setText(say(err.isEmpty() ? "Copied" : "Copy to phone"));
            copy.setEnabled(!err.isEmpty());
            if (!err.isEmpty()) Toast.makeText(getContext(), say(err), Toast.LENGTH_LONG).show();
        }));
    }

    private void then(int t, Runnable r) { ui.post(() -> { if (t == turn) r.run(); }); }

    // ---- photos ----
    private void image(PcFile p, int t) {
        try {
            if (p.size() > PHOTO) throw new Files.Failed("This picture is too large to show here. Copy it to the phone to see it.");
            byte[] b = p.all(PHOTO, n -> then(t, () -> { if (note.getVisibility() == VISIBLE) note.setText(say("Loading") + " " + n + "%"); }));
            Drawable d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(b)), (dec, info, src) -> {
                int w = info.getSize().getWidth(), h = info.getSize().getHeight(), k = 1;
                while (w / k > 4096 || h / k > 4096 || (long) w * h / k / k > 16_000_000) k++;
                if (k > 1) dec.setTargetSampleSize(k);
            });
            then(t, () -> { tell(""); picture(d); if (d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) d).start(); });
        } catch (IOException | RuntimeException | OutOfMemoryError e) { android.util.Log.w("PhoneRemote", "picture", e); then(t, () -> tell(why(e, "This picture cannot be shown here. Copy it to the phone to open it in another app."))); }
    }

    private void picture(Drawable d) {
        if (photo == null) { stage.removeAllViews(); photo = new Photo(getContext()); photo.setContentDescription(item().name); stage.addView(photo, new LayoutParams(-1, -1)); }
        photo.set(d);
    }

    /** A picture with zoom. Swiping sideways goes to the next one. */
    final class Photo extends View {
        private Drawable d;
        float zoom = 1, x, y; // x, y: how far the middle was moved
        private final GestureDetector g;
        private final ScaleGestureDetector s;

        Photo(Context c) {
            super(c);
            s = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector e) { zoom(zoom * e.getScaleFactor(), e.getFocusX(), e.getFocusY()); return true; }
            });
            g = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent e) { return true; }
                @Override public boolean onSingleTapConfirmed(MotionEvent e) { tapped(); return true; }
                @Override public boolean onDoubleTap(MotionEvent e) { zoom(zoom > 1.05f ? 1 : 3, e.getX(), e.getY()); return true; }
                @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) { if (zoom > 1.01f) { x -= dx; y -= dy; fit(); } return true; }
                @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                    if (a == null || zoom > 1.01f || s.isInProgress() || b.getPointerCount() > 1 || Math.abs(b.getX() - a.getX()) < px(60) || Math.abs(vx) < Math.abs(vy)) return false;
                    step(vx < 0 ? 1 : -1);
                    return true;
                }
            });
        }

        void set(Drawable n) {
            if (d != null) d.setCallback(null);
            d = n;
            d.setCallback(this);
            zoom = 1; x = y = 0;
            invalidate();
        }

        private float base() { return Math.min(getWidth() / (float) d.getIntrinsicWidth(), getHeight() / (float) d.getIntrinsicHeight()); }

        private void zoom(float z, float fx, float fy) {
            if (d == null) return;
            z = Math.max(1, Math.min(12, z));
            float k = z / zoom, mx = fx - getWidth() / 2f, my = fy - getHeight() / 2f;
            x = mx - (mx - x) * k;
            y = my - (my - y) * k;
            zoom = z;
            fit();
        }

        private void fit() {
            float k = base() * zoom, a = Math.max(0, (d.getIntrinsicWidth() * k - getWidth()) / 2), b = Math.max(0, (d.getIntrinsicHeight() * k - getHeight()) / 2);
            x = Math.max(-a, Math.min(a, x));
            y = Math.max(-b, Math.min(b, y));
            invalidate();
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { if (d != null && w > 0) fit(); }
        @Override protected boolean verifyDrawable(Drawable w) { return w == d || super.verifyDrawable(w); }
        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) { s.onTouchEvent(e); g.onTouchEvent(e); return true; }

        @Override protected void onDraw(Canvas c) {
            if (d == null || getWidth() == 0) return;
            float k = base() * zoom;
            c.save();
            c.translate(getWidth() / 2f + x, getHeight() / 2f + y);
            c.scale(k, k);
            int w = d.getIntrinsicWidth(), h = d.getIntrinsicHeight();
            c.translate(-w / 2f, -h / 2f);
            d.setBounds(0, 0, w, h);
            d.setFilterBitmap(true);
            d.draw(c);
            c.restore();
        }
    }

    // ---- text ----
    private void words(PcFile p, int t) {
        try {
            String s = decode(p.all(TEXT), p.size() > TEXT);
            boolean cut = p.size() > TEXT;
            then(t, () -> {
                tell(cut ? "" : s.isEmpty() ? "This file is empty." : "");
                TextView v = new TextView(getContext());
                v.setText(cut ? s + "\n\n" + say("The file goes on. Copy it to the phone to read the rest.") : s);
                v.setTextColor(0xffe6eeea);
                v.setTextSize(15);
                v.setTypeface(Typeface.MONOSPACE);
                v.setTextIsSelectable(true);
                v.setPadding(px(16), px(12), px(16), px(24));
                ScrollView r = new ScrollView(getContext());
                r.addView(v);
                LayoutParams l = new LayoutParams(-1, -1);
                l.topMargin = top.getHeight();
                l.bottomMargin = foot.getHeight();
                stage.addView(r, l);
            });
        } catch (IOException | RuntimeException e) { then(t, () -> tell(why(e, "This file cannot be read."))); }
    }

    /** UTF-8 or UTF-16 as Windows writes them, or else the older Western code page. */
    static String decode(byte[] b, boolean cut) {
        if (b.length >= 2 && b[0] == -1 && b[1] == -2) return new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE);
        if (b.length >= 2 && b[0] == -2 && b[1] == -1) return new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE);
        int from = b.length >= 3 && b[0] == (byte) 0xef && b[1] == (byte) 0xbb && b[2] == (byte) 0xbf ? 3 : 0;
        ByteBuffer in = ByteBuffer.wrap(b, from, b.length - from);
        java.nio.CharBuffer out = java.nio.CharBuffer.allocate(b.length + 1);
        CoderResult r = StandardCharsets.UTF_8.newDecoder().decode(in, out, false); // where the piece ends in the middle of a letter, that one is left out
        if (r.isError() || !cut && in.hasRemaining()) return new String(b, Charset.forName("windows-1252"));
        out.flip();
        return out.toString();
    }

    // ---- PDF ----
    private final class Pdf {
        final HandlerThread reads = new HandlerThread("pdf");
        final PdfRenderer r;

        Pdf(PcFile p) throws IOException {
            reads.start();
            ParcelFileDescriptor fd = getContext().getSystemService(StorageManager.class).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, new ProxyFileDescriptorCallback() {
                @Override public long onGetSize() throws android.system.ErrnoException { try { return p.size(); } catch (IOException e) { throw new android.system.ErrnoException("size", android.system.OsConstants.EIO); } }
                @Override public int onRead(long at, int n, byte[] b) throws android.system.ErrnoException {
                    try { return Math.max(0, p.read(at, b, 0, n, 1)); } catch (IOException e) { throw new android.system.ErrnoException("read", android.system.OsConstants.EIO); }
                }
                @Override public void onRelease() { }
            }, new Handler(reads.getLooper()));
            try { r = new PdfRenderer(fd); } catch (IOException | RuntimeException e) { fd.close(); reads.quitSafely(); throw e; }
        }

        synchronized Bitmap draw(int n, int width) {
            try (PdfRenderer.Page g = r.openPage(n)) {
                float k = Math.min(Math.min(2400, width * 2) / (float) g.getWidth(), 4000f / g.getHeight());
                Bitmap b = Bitmap.createBitmap(Math.max(1, Math.round(g.getWidth() * k)), Math.max(1, Math.round(g.getHeight() * k)), Bitmap.Config.ARGB_8888);
                b.eraseColor(0xffffffff);
                g.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return b;
            }
        }

        synchronized void end() { try { r.close(); } catch (RuntimeException e) { android.util.Log.w("PhoneRemote", "pdf", e); } reads.quitSafely(); }
    }

    private void openPdf(PcFile p, int t) {
        try {
            p.read(0, new byte[1], 0, 1, 0); // says what is wrong, if anything is
            Pdf d = new Pdf(p);
            ui.post(() -> { if (t != turn) { new Thread(d::end).start(); return; } pdf = d; page = 0; pages = d.r.getPageCount(); paint(); });
        } catch (SecurityException e) { then(t, () -> tell("This PDF needs a password, so it cannot be shown here."));
        } catch (IOException | RuntimeException e) { then(t, () -> tell(why(e, "This PDF cannot be shown here. Copy it to the phone to open it in another app."))); }
    }

    private void paint() {
        int t = turn, n = page;
        Pdf d = pdf;
        turning(n > 0, n < pages - 1);
        title.setText((n + 1) + " / " + pages + "  " + item().name);
        tell("Loading");
        int w = Math.max(720, Math.min(getWidth(), getHeight()));
        work.execute(() -> {
            if (t != turn || n != page) return; // already further on
            try { Bitmap b = d.draw(n, w); then(t, () -> { if (n == page) { tell(""); picture(new BitmapDrawable(getResources(), b)); } }); }
            catch (RuntimeException | OutOfMemoryError e) { then(t, () -> { if (n == page) tell("This page cannot be shown."); }); }
        });
    }

    // ---- videos and music ----
    private void times(int a, int b) { times.setText(clock(a) + " / " + clock(b)); }
    static String clock(int ms) { int s = Math.max(0, ms) / 1000; return s < 3600 ? String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60) : String.format(java.util.Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60); }

    private final class Player implements SurfaceHolder.Callback {
        final boolean video;
        private final MediaPlayer m = new MediaPlayer();
        private final AudioManager am = getContext().getSystemService(AudioManager.class);
        private final AudioAttributes kind;
        private final AudioFocusRequest focus;
        private boolean ready, over, wanted = true, failed;
        private SurfaceView picture;
        int length;

        Player(PcFile p, boolean video) {
            this.video = video;
            kind = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(video ? AudioAttributes.CONTENT_TYPE_MOVIE : AudioAttributes.CONTENT_TYPE_MUSIC).build();
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(kind).setOnAudioFocusChangeListener(f -> { if (f == AudioManager.AUDIOFOCUS_LOSS || f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause(); }, ui).build();
            m.setAudioAttributes(kind);
            m.setOnPreparedListener(x -> prepared());
            m.setOnVideoSizeChangedListener((x, w, h) -> shape());
            m.setOnInfoListener((x, what, extra) -> { if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) tell("Loading"); else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) tell(""); return true; });
            m.setOnSeekCompleteListener(x -> tell(""));
            m.setOnCompletionListener(x -> finished());
            m.setOnErrorListener((x, what, extra) -> { broken(p); return true; });
            if (video) {
                picture = new SurfaceView(getContext());
                picture.getHolder().addCallback(this);
                stage.setOnClickListener(v -> tapped());
                stage.addView(picture, new LayoutParams(-1, -1, Gravity.CENTER));
                stage.addOnLayoutChangeListener((v, a, b, c, d, e, f, g, h) -> { if (c - a != g - e || d - b != h - f) ui.post(this::shape); });
            } else stage.setOnClickListener(null);
            times(0, 0);
            seek.setProgress(0);
            seek.setEnabled(false);
            look();
            try {
                m.setDataSource(new MediaDataSource() {
                    @Override public int readAt(long at, byte[] b, int off, int n) throws IOException { return p.read(at, b, off, n, 6); }
                    @Override public long getSize() throws IOException { return p.size(); }
                    @Override public void close() { }
                });
                m.prepareAsync();
            } catch (RuntimeException e) { broken(p); }
        }

        private void prepared() {
            if (over) return;
            ready = true;
            length = Math.max(0, m.getDuration());
            seek.setMax(Math.max(1, length));
            seek.setEnabled(length > 0);
            times(0, length);
            tell("");
            shape();
            if (wanted) start();
        }

        private void start() {
            if (!ready || over) return;
            if (am.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { wanted = false; look(); return; } // a call, for example
            m.start();
            setKeepScreenOn(video);
            look();
            tick.run();
            later();
        }

        private final Runnable tick = new Runnable() {
            @Override public void run() {
                ui.removeCallbacks(this);
                if (over || !ready) return;
                int n = m.getCurrentPosition();
                if (!seek.isPressed()) { seek.setProgress(n); times(n, length); }
                if (m.isPlaying()) ui.postDelayed(this, 400);
            }
        };

        boolean playing() { return !over && ready && m.isPlaying(); }
        void toggle() { if (over || failed) return; if (!ready) { wanted = !wanted; look(); } else if (m.isPlaying()) pause(); else { wanted = true; start(); } }
        void pause() { wanted = false; if (playing()) m.pause(); setKeepScreenOn(false); look(); if (video && !over) tools(true); }
        void seek(int ms) { if (!ready || over) return; tell("Loading"); m.seekTo(ms, video ? MediaPlayer.SEEK_CLOSEST : MediaPlayer.SEEK_CLOSEST_SYNC); times(ms, length); }
        private void look() { play.setText(say(wanted ? "Pause" : "Play")); }

        private void finished() {
            if (over || failed) return;
            if (!video && at < items.size() - 1) { step(1); return; } // the next song
            pause();
            seek.setProgress(length);
        }

        /** The player only says that something is wrong, the file says what. */
        private void broken(PcFile p) {
            if (over || failed) return;
            failed = true;
            ready = false;
            int t = turn;
            work.execute(() -> {
                String s = video ? "This phone cannot play this video. Copy it to the phone to open it in another app." : "This phone cannot play this sound. Copy it to the phone to open it in another app.";
                try { p.read(0, new byte[1], 0, 1, 0); } catch (IOException e) { s = why(e, s); }
                String w = s;
                then(t, () -> { wanted = false; look(); setKeepScreenOn(false); tools(true); tell(w); });
            });
        }

        /** As large as it fits, in its own shape. */
        private void shape() {
            if (over || picture == null) return;
            int w = ready ? m.getVideoWidth() : 0, h = ready ? m.getVideoHeight() : 0, a = stage.getWidth(), b = stage.getHeight();
            if (w == 0 || h == 0 || a == 0 || b == 0) return;
            float k = Math.min(a / (float) w, b / (float) h);
            picture.setLayoutParams(new LayoutParams(Math.round(w * k), Math.round(h * k), Gravity.CENTER));
        }

        void end() {
            over = true;
            ui.removeCallbacks(tick);
            am.abandonAudioFocusRequest(focus);
            work.execute(m::release);
        }

        @Override public void surfaceCreated(SurfaceHolder h) { if (!over) m.setDisplay(h); }
        @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int b) { }
        @Override public void surfaceDestroyed(SurfaceHolder h) { if (!over) m.setDisplay(null); }
    }
}
