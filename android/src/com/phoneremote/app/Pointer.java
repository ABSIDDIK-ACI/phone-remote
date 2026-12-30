package com.phoneremote.app;

/** Turns gyroscope turns into mouse movement, whichever way the phone is rolled in the hand. */
final class Pointer {
    private static final float DEAD = 0.012f; // rad/s, hides hand tremor and sensor noise
    private final float[] up = {0, 0, 1};
    private long last;
    private double fx, fy;
    float gain = 1400; // pixels per radian at normal speed

    int rotation; // of the screen: 90 or 270 while the phone is held sideways like a game pad

    void reset() { last = 0; fx = fy = 0; }

    void gravity(float x, float y, float z) {
        float n = (float) Math.sqrt(x * x + y * y + z * z);
        if (n < 1) return;
        up[0] = x / n; up[1] = y / n; up[2] = z / n;
    }

    /** w = turn rates about the phone's own axes in rad/s. Returns whole pixels {right, down}. */
    int[] turn(float wx, float wy, float wz, long nanos) {
        double dt = last == 0 ? 0 : (nanos - last) / 1e9;
        last = nanos;
        if (dt <= 0 || dt > 0.1) return new int[]{0, 0};
        if (rotation != 0) { // the back of the phone points at the game
            double k = rotation == 90 ? 1 : -1, sx = -k * wy, ux = -k * up[1], uy = k * up[0], uz = up[2];
            double n = Math.sqrt(ux * ux + uy * uy), tip = n < 0.2 ? sx : (sx * uy - k * wx * ux) / n;
            return step(wx * up[0] + wy * up[1] + wz * up[2], tip, dt);
        }
        // The phone points along its long edge (+y). Right = forward x up, flattened to the horizon.
        double rx = up[2], rz = -up[0], n = Math.sqrt(rx * rx + rz * rz);
        if (n < 0.2) { rx = 1; rz = 0; } else { rx /= n; rz /= n; }
        double yaw = wx * up[0] + wy * up[1] + wz * up[2]; // + = left
        double pitch = wx * rx + wz * rz;                  // + = up
        return step(yaw, pitch, dt);
    }

    private int[] step(double yaw, double pitch, double dt) {
        double speed = Math.sqrt(yaw * yaw + pitch * pitch);
        if (speed < DEAD) return new int[]{0, 0};
        double g = gain * Math.min(1.8, 0.6 + speed * 0.5); // slow turns are finer
        fx -= yaw * dt * g;
        fy -= pitch * dt * g;
        int x = (int) fx, y = (int) fy;
        fx -= x; fy -= y;
        return new int[]{x, y};
    }
}
