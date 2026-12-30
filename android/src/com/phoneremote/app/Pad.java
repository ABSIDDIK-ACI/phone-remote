package com.phoneremote.app;

/**
 * The game pad: puts together what the fingers do on the screen and how the phone is tilted or turned.
 * The whole state goes out each time, so a lost message never leaves a button stuck.
 */
final class Pad {
    interface Out { void send(String json); void move(int x, int y); }
    static final int REPEAT = 500; // ms; the PC lets go of everything after 1500 ms of silence
    private static final float DEAD = 0.03f;

    private final Out out;
    private String game = "", last = "";
    private boolean xbox, arrows, tilt, fresh;
    private final int[] v = new int[7]; // buttons, lt, rt, lx, ly, rx, ry
    private float roll, lean, centre, level, range = 35;
    private int ax, ay;
    private long sent;

    Pad(Out out) { this.out = out; }

    synchronized boolean on() { return !game.isEmpty(); }
    synchronized boolean tilting() { return tilt; }

    synchronized void open(String game, boolean xbox, boolean arrows, float range) {
        if (!game.equals("shoot") && !game.equals("drive")) { close(); return; }
        this.game = game; this.xbox = xbox; this.arrows = arrows; this.range = range;
        java.util.Arrays.fill(v, 0);
        ax = ay = 0; tilt = false; centre = 0; last = ""; sent = 0;
    }

    synchronized void close() {
        if (game.isEmpty()) return;
        game = "";
        tilt = false;
        out.send("{\"t\":\"gp\",\"s\":\"\"}");
    }

    synchronized void fingers(String s) {
        String[] p = s.split(",");
        if (p.length != 7) return;
        int[] n = new int[7];
        try { for (int i = 0; i < 7; i++) n[i] = Integer.parseInt(p[i]); } catch (NumberFormatException e) { return; }
        System.arraycopy(n, 0, v, 0, 7);
    }

    /** For walking, the way the phone is held at that moment is standing still. A wheel starts level. */
    synchronized void tilt(boolean on) { tilt = fresh = on; centre = 0; }
    /** The way the phone is held now is straight ahead. */
    synchronized void center() { centre = Math.max(-45, Math.min(45, roll)); level = lean; }

    /** Which way is up, along the screen as it is held: x to the right, y to the top, z towards the eyes. */
    synchronized void up(float x, float y, float z) {
        double n = Math.sqrt(x * x + y * y + z * z);
        if (n < 1) return;
        float r = (float) Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, -x / n)))); // right edge down is positive
        float l = (float) Math.toDegrees(Math.atan2(z, y)); // top edge away from you is positive
        if (fresh) { fresh = false; roll = r; lean = l; if (game.equals("shoot")) center(); return; }
        roll += (r - roll) * 0.5f; // evens out a shaky hand
        lean += (l - lean) * 0.5f;
    }

    synchronized float steer() {
        return part(roll - centre, range);
    }

    private static float part(float angle, float range) {
        float s = Math.max(-1, Math.min(1, angle / range)), a = Math.abs(s);
        return a < DEAD ? 0 : Math.signum(s) * (a - DEAD) / (1 - DEAD);
    }

    /** Turning the phone aims: with the mouse, or with the right stick of a controller. */
    synchronized void aim(int x, int y) {
        if (game.isEmpty() || (x | y) == 0) return;
        if (!xbox) { out.move(x, y); return; }
        ax += x; ay += y;
    }

    /** Called about 60 times a second, less often over the internet. ms is the time since the last call. */
    synchronized void tick(long now, int ms) {
        if (game.isEmpty()) return;
        int[] s = v.clone();
        if (tilt && game.equals("drive")) s[3] = Math.round(steer() * 32767);
        else if (tilt && s[3] == 0 && s[4] == 0) { // walking: a thumb on the stick goes first
            float x = part(roll - centre, 22), y = part(lean - level, 22);
            s[3] = Math.round(x * 32767); s[4] = Math.round(y * 32767);
        }
        if (xbox) { s[5] = stick(s[5], ax, ms); s[6] = stick(s[6], -ay, ms); }
        ax = ay = 0;
        String m = "{\"t\":\"gp\",\"s\":\"" + game + "\",\"k\":\"" + (xbox ? "x" : "k") + "\",\"b\":\"" + (arrows ? "arrows" : "wasd") + "\",\"v\":" + java.util.Arrays.toString(s).replace(" ", "") + "}";
        if (m.equals(last) && now - sent < REPEAT) return;
        last = m; sent = now;
        out.send(m);
    }

    private static int stick(int finger, int moved, int ms) {
        if (moved == 0) return finger;
        double d = moved / (double) Math.max(1, ms) / 4.5;                // 1 is a quick turn of the wrist
        double p = Math.signum(d) * (0.22 + 0.78 * Math.min(1, Math.abs(d))); // games ignore the first fifth of a stick
        return (int) Math.max(-32767, Math.min(32767, finger + p * 32767));
    }
}
