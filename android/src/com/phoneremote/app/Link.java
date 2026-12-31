package com.phoneremote.app;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Finds the PC over Wi-Fi, Bluetooth or the internet, keeps the connection up and sends messages in order. */
final class Link {
    interface Listener { void onLink(String state, String via, String why); void onMessage(JSONObject m); }
    static final UUID SERVICE = UUID.fromString("5e1f0a92-7c34-4b0e-9d61-2f8a43c715e0"); // same as bt_windows.go

    private final Context ctx;
    private final Vault vault;
    private final Listener ui;
    private volatile Thread worker;
    private volatile Proto proto;
    private volatile Closeable sock, trying;
    private volatile Object attempt; // the search for a nearby PC that is still wanted
    private volatile boolean far;
    private volatile long heard;
    private ExecutorService writer = Executors.newSingleThreadExecutor();
    /** Copies files, when this link belongs to a part of the app that does that. */
    volatile Files files;
    /** Gets the pieces of the PC's screen while it is shown. */
    volatile java.util.function.Consumer<byte[]> screen;
    volatile java.util.function.BooleanSupplier browse = () -> false;
    /** For work in the background: never goes over the internet. */
    boolean nearOnly;
    /** Only waits for notifications, sparing the battery. Gives way to any other link. */
    boolean rest;
    static int REST_WAIT = 300000;
    private final Object gate = new Object();
    private boolean hurry;
    private static final Map<String, Link> current = new HashMap<>(); // a PC keeps one connection per phone, so there is one for each PC here too
    private final Set<String> strangers = Collections.synchronizedSet(new HashSet<>()); // addresses where another PC answered
    private int dx, dy;
    private boolean moveQueued;
    /** Set when the user taps Connect with Bluetooth: Android may then show its pairing prompt once. */
    volatile boolean mayPair;

    Link(Context c, Vault v, Listener l) { ctx = c; vault = v; ui = l; }

    private static final class Wire {
        final InputStream in; final OutputStream out; final Closeable c; final String via; String mac = "", host = ""; boolean sure;
        Wire(InputStream i, OutputStream o, Closeable c, String v) { in = i; out = o; this.c = c; via = v; }
    }

    synchronized void start() {
        if (worker != null || !vault.paired()) return;
        Link old;
        synchronized (current) { old = current.put(vault.slot, this); }
        if (old != null && old != this) old.stop();
        strangers.clear();
        Thread t = new Thread(this::run, "link");
        worker = t;
        t.start();
    }

    boolean running() { return worker != null; }
    static boolean active(String slot) { synchronized (current) { Link l = current.get(slot); return l != null && l.running() && !l.rest; } }

    /** Tells the PC that files can be copied, and if it may look at the phone's folders. */
    void caps() { if (files != null) send("{\"t\":\"caps\",\"ok\":" + browse.getAsBoolean() + "}"); }

    boolean now(byte[] b) {
        Proto pr = proto;
        if (pr == null) return false;
        try { pr.send(b); return true; } catch (IOException e) { close(sock); return false; }
    }

    synchronized void stop() {
        Thread t = worker;
        worker = null;
        attempt = null;
        close(sock);
        close(trying);
        if (t != null) t.interrupt();
        if (t != null && !rest) NotesService.poke();
    }

    /** The internet connection says goodbye when it closes, and Android ends an app that does that on its main thread. */
    static void close(Closeable c) {
        if (c == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) { new Thread(() -> shut(c), "close").start(); return; }
        shut(c);
    }

    private static void shut(Closeable c) { try { c.close(); } catch (IOException ignored) { } }

    private void run() {
        Thread me = Thread.currentThread();
        long wait = 800;
        while (worker == me) {
            ui.onLink("connecting", "", "");
            Wire w = null;
            String why = "";
            try {
                byte[] id = Proto.unhex(vault.p.getString("id", "")), key = vault.linkKey();
                String mode = vault.p.getString("mode", "auto");
                if (nearOnly && mode.equals("net")) mode = "auto";
                w = reach(hosts(), vault.p.getInt("port", 47815), vault.p.getString("bt", ""), mode, vault.p.getString("pcId", ""), mayPair);
                if (worker == me) mayPair = false;
                sock = w.c;
                far = w.via.equals(INTERNET);
                if (worker != me) break;
                Proto pr = greet(w, Proto.DEVICE, id, key);
                proto = pr;
                heard = SystemClock.elapsedRealtime();
                wait = 800;
                strangers.clear();
                SharedPreferences.Editor ed = vault.p.edit().putString("last", w.via);
                if (!w.mac.isEmpty()) ed.putString("bt", w.mac);
                ed.apply();
                via = w.via;
                ui.onLink("connected", w.via, "");
                caps();
                if (rest) pr.send("{\"t\":\"rest\"}");
                if (!far && PcNotes.wanted(vault)) pr.send(PcNotes.ask(vault));
                Thread ping = pinger(me, pr, w.c);
                try {
                    while (worker == me) {
                        byte[] b = pr.next();
                        heard = SystemClock.elapsedRealtime();
                        if (b.length > 0 && b[0] == 1) { if (files != null) files.data(b); continue; }
                        if (b.length > 0 && b[0] == 2) { java.util.function.Consumer<byte[]> s = screen; if (s != null) s.accept(b); continue; }
                        JSONObject m = new JSONObject(new String(b, StandardCharsets.UTF_8));
                        if (files != null && m.optString("t").equals("f")) { files.handle(m); continue; }
                        if (files != null && m.optString("t").equals("st") && m.optBoolean("files") && !far) files.up();
                        if ("st".equals(m.optString("t")) && m.optString("bt").length() == 17) vault.p.edit().putString("bt", m.getString("bt")).apply();
                        if (m.has("ips") && m.getJSONArray("ips").length() > 0) vault.p.edit().putString("hosts", m.getJSONArray("ips").join(",").replace("\"", "")).apply();
                        if (m.has("macs")) vault.p.edit().putString("macs", m.getJSONArray("macs").join(",").replace("\"", "")).apply();
                        if (m.optString("t").equals("toast")) { PcNotes.show(ctx, vault, m); continue; }
                        if (m.optString("t").equals("notes")) PcNotes.answer(vault, m);
                        if (rest && m.optString("t").equals("st") && !m.optBoolean("notes")) { stop(); break; } // an older program on the PC
                        if (m.has("relay")) saveRelay(m.optJSONObject("relay"));
                        ui.onMessage(m);
                    }
                } finally { ping.interrupt(); }
            } catch (Proto.Refused e) {
                // An address can belong to another PC by now. Leave it out and look for the right one.
                String at = w == null || w.sure ? "" : w.host + w.mac;
                if (!at.isEmpty() && strangers.add(at)) { close(w.c); continue; }
                why = "refused";
            } catch (NotReached e) {
                why = e.getMessage();
                if (worker == me) mayPair = false;
            } catch (Exception e) {
                why = "lost";
            }
            proto = null;
            if (files != null) files.down();
            if (w != null) close(w.c);
            if (worker != me) break;
            ui.onLink("offline", "", why);
            try { synchronized (gate) { if (!hurry) gate.wait(wait); if (hurry) wait = 400; hurry = false; } } catch (InterruptedException e) { break; }
            wait = Math.min(rest ? REST_WAIT : 6000, wait * 2);
        }
        if (worker == null) ui.onLink("stopped", "", "");
    }

    private Thread pinger(Thread owner, Proto pr, Closeable c) {
        Thread t = new Thread(() -> {
            try {
                while (worker == owner) {
                    Thread.sleep(rest ? 60000 : 4000);
                    if (SystemClock.elapsedRealtime() - heard > (rest ? 600000 : 13000)) { close(c); return; }
                    pr.send("{\"t\":\"ping\"}");
                }
            } catch (InterruptedException | IOException e) { /* link ended */ }
        }, "ping");
        t.start();
        return t;
    }

    /** The phone woke up or joined a network: look for the PC now, or check that it is still there. */
    void nudge() {
        Proto pr = proto;
        if (pr == null) { synchronized (gate) { hurry = true; gate.notifyAll(); } return; }
        Closeable s = sock;
        long at = SystemClock.elapsedRealtime();
        new Thread(() -> {
            try { pr.send("{\"t\":\"ping\"}"); Thread.sleep(6000); if (heard < at && proto == pr) close(s); }
            catch (IOException e) { close(s); } catch (InterruptedException e) { /* ended */ }
        }, "nudge").start();
    }

    /** The key exchange has to finish quickly, or the connection is dropped. */
    private static Proto greet(Wire w, int mode, byte[] id, byte[] key) throws Exception {
        Timer t = new Timer(true);
        t.schedule(new TimerTask() { public void run() { close(w.c); } }, 8000);
        try { return new Proto(w.in, w.out, mode, id, key); } finally { t.cancel(); }
    }

    static final String INTERNET = "Internet";
    static final int NEAR_FIRST = 5000;

    /** The PC tells a nearby phone how to reach it from far away. */
    private void saveRelay(JSONObject r) {
        SharedPreferences.Editor e = vault.p.edit();
        if (r == null) e.remove("relay"); else e.putString("relay", r.toString());
        e.apply();
    }

    boolean hasRelay() { return vault.p.contains("relay"); }

    private Wire internet() throws IOException {
        try {
            JSONObject r = new JSONObject(vault.p.getString("relay", ""));
            Ws x = new Ws(r.getString("u") + "/v1/" + r.getString("r") + "/phone", r.getString("k"), 8000);
            return new Wire(x.input, x.out, x, INTERNET);
        } catch (JSONException e) { throw new NotReached("norelay");
        } catch (Ws.Status e) { throw new NotReached(e.code == 404 ? "pcoff" : "noinet");
        } catch (IOException e) { throw new NotReached("noinet"); }
    }

    /** A nearby PC is always preferred. The internet link is prepared meanwhile and used when nothing nearby answers. */
    private Wire reach(List<String> hosts, int port, String bt, String mode, String pcId, boolean mayPair) throws IOException {
        if (mode.equals("net")) return internet();
        if (!mode.equals("auto") || nearOnly || !hasRelay() || mayPair) return near(hosts, port, bt, mode, pcId, mayPair);
        Object me = new Object();
        attempt = me;
        FutureTask<Wire> a = new FutureTask<>(() -> near(hosts, port, bt, mode, pcId, false)), b = new FutureTask<>(this::internet);
        new Thread(a, "near").start();
        new Thread(b, "far").start();
        Wire got = null;
        try {
            String why = "bt";
            try { got = a.get(NEAR_FIRST, TimeUnit.MILLISECONDS); return got; }
            catch (TimeoutException e) { /* still looking */ }
            catch (ExecutionException e) { why = reason(e); }
            String no;
            try { got = b.get(); return got; } catch (ExecutionException e) { no = reason(e); }
            try { got = a.get(); return got; } catch (ExecutionException e) { why = reason(e); }
            throw new NotReached(no.equals("pcoff") && (why.equals("network") || why.equals("bt")) ? no : why);
        } catch (InterruptedException e) { throw new InterruptedIOException();
        } finally {
            if (attempt == me) attempt = null;
            Wire keep = got;
            if (keep != null && keep.via.equals(INTERNET)) close(trying); // ends a Bluetooth attempt that is still running
            new Thread(() -> { drop(a, keep); drop(b, keep); }, "drop").start();
        }
    }

    private static String reason(ExecutionException e) { return e.getCause() instanceof NotReached ? e.getCause().getMessage() : "network"; }

    private static void drop(Future<Wire> f, Wire keep) {
        try { Wire w = f.get(); if (w != keep) close(w == null ? null : w.c); } catch (InterruptedException | ExecutionException e) { /* nothing to close */ }
    }

    private List<String> hosts() {
        List<String> l = new ArrayList<>();
        for (String h : vault.p.getString("hosts", "").split(",")) if (!h.isEmpty()) l.add(h);
        return l;
    }

    static final class NotReached extends IOException { NotReached(String s) { super(s); } }

    private Network wifi() {
        ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return n;
        }
        return null;
    }

    /** Tries Wi-Fi and Bluetooth; either one is enough. The one that worked last goes first. */
    private Wire near(List<String> hosts, int port, String bt, String mode, String pcId, boolean mayPair) throws IOException {
        boolean btFirst = mode.equals("bt") || mode.equals("auto") && vault.p.getString("last", "").equals("Bluetooth");
        String why = "network";
        for (int k = 0; k < 2; k++) {
            if (btFirst == (k == 0)) {
                if (mode.equals("wifi")) continue;
                try { return bluetooth(bt, mayPair); } catch (NotReached e) { why = e.getMessage(); }
            } else if (!mode.equals("bt")) {
                Wire w = network(hosts, port, pcId);
                if (w != null) return w;
            }
        }
        // Only other PCs answered. With one PC it is likely the same one, with this phone removed.
        throw new NotReached(!strangers.isEmpty() && vault.pcs().size() < 2 ? "refused" : why);
    }

    private Wire network(List<String> hosts, int port, String pcId) {
        Network n = wifi();
        List<String> l = new ArrayList<>(hosts);
        l.removeAll(strangers);
        Wire w = first(n, l, port);
        if (w != null || pcId.isEmpty()) return w;
        String h = discover(n, port, pcId);
        if (h == null || (w = tcp(n, h, port)) == null) return null;
        w.sure = true; // it answered with this PC's own number
        l = hosts(); l.remove(h); l.add(0, h);
        vault.p.edit().putString("hosts", String.join(",", l.subList(0, Math.min(5, l.size())))).apply();
        return w;
    }

    /** All known addresses at once, so a wrong network costs a second and a half and not more. */
    private static Wire first(Network n, List<String> hosts, int port) {
        if (hosts.isEmpty()) return null;
        ExecutorService x = Executors.newCachedThreadPool();
        CompletionService<Wire> c = new ExecutorCompletionService<>(x);
        for (String h : hosts) c.submit(() -> tcp(n, h, port));
        x.shutdown();
        Wire got = null;
        try {
            for (int i = 0; i < hosts.size(); i++) {
                Wire w = c.take().get();
                if (got == null) got = w; else if (w != null) close(w.c);
                if (got != null) { int rest = hosts.size() - i - 1; if (rest > 0) new Thread(() -> { for (int k = 0; k < rest; k++) try { Wire o = c.take().get(); if (o != null) close(o.c); } catch (Exception e) { return; } }).start(); break; }
            }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); } catch (ExecutionException ignored) { }
        return got;
    }

    private static Wire tcp(Network n, String host, int port) {
        Socket s = null;
        try {
            s = n != null ? n.getSocketFactory().createSocket() : new Socket();
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(host, port), 1500);
            Wire w = new Wire(s.getInputStream(), s.getOutputStream(), s, "Wi-Fi");
            w.host = host;
            return w;
        } catch (IOException | IllegalArgumentException e) { close(s); return null; }
    }

    private String discover(Network n, int port, String pcId) {
        byte[] q = ("PRMQ1" + pcId).getBytes(StandardCharsets.US_ASCII);
        try (DatagramSocket u = new DatagramSocket()) {
            if (n != null) n.bindSocket(u);
            u.setBroadcast(true);
            u.setSoTimeout(500);
            Set<InetAddress> to = new LinkedHashSet<>();
            to.add(InetAddress.getByName("255.255.255.255"));
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces()))
                for (InterfaceAddress a : i.getInterfaceAddresses()) if (a.getBroadcast() != null) to.add(a.getBroadcast());
            for (int k = 0; k < 2; k++) {
                for (InetAddress a : to) try { u.send(new DatagramPacket(q, q.length, a, port)); } catch (IOException ignored) { }
                DatagramPacket r = new DatagramPacket(new byte[128], 128);
                try {
                    u.receive(r);
                    if (new String(r.getData(), 0, r.getLength(), StandardCharsets.US_ASCII).equals("PRMR1" + pcId)) return r.getAddress().getHostAddress();
                } catch (SocketTimeoutException ignored) { }
            }
        } catch (IOException ignored) { }
        return null;
    }

    static final int[] WAKE_PORTS = {9, 7};

    /** What a sleeping network adapter listens for: six times FF, then its own address sixteen times. */
    static byte[] magic(String mac) {
        byte[] a = Proto.unhex(mac.replace(":", "")), b = new byte[102];
        for (int i = 0; i < 102; i++) b[i] = i < 6 ? (byte) 255 : a[(i - 6) % 6];
        return b;
    }

    /** Asks the PC to wake up. Says false when this phone is on no network that the PC could be on. */
    boolean wake() {
        String macs = vault.p.getString("macs", "");
        Network n = wifi();
        boolean sent = false;
        try (DatagramSocket u = new DatagramSocket()) {
            if (n != null) n.bindSocket(u);
            u.setBroadcast(true);
            Set<InetAddress> to = new LinkedHashSet<>();
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces()))
                for (InterfaceAddress a : i.getInterfaceAddresses()) if (a.getBroadcast() != null) to.add(a.getBroadcast());
            if (to.isEmpty()) return false; // only mobile data
            to.add(InetAddress.getByName("255.255.255.255"));
            for (String h : hosts()) try { to.add(InetAddress.getByAddress(ip(h))); } catch (IOException | IllegalArgumentException ignored) { }
            for (int k = 0; k < 5; k++) {
                for (String m : macs.split(",")) if (m.length() == 17) {
                    byte[] b = magic(m);
                    for (InetAddress a : to) for (int port : WAKE_PORTS) try { u.send(new DatagramPacket(b, b.length, a, port)); sent = true; } catch (IOException ignored) { }
                }
                SystemClock.sleep(150);
            }
        } catch (IOException ignored) { }
        return sent;
    }

    private static byte[] ip(String h) {
        String[] p = h.split("\\.");
        if (p.length != 4) throw new IllegalArgumentException();
        byte[] b = new byte[4];
        for (int i = 0; i < 4; i++) b[i] = (byte) Integer.parseInt(p[i]);
        return b;
    }

    boolean canWake() { return !vault.p.getString("macs", "").isEmpty(); }

    private volatile String via = "";
    String via() { return via; }
    boolean far() { return far; }
    boolean wantsBluetooth() { String m = vault.p.getString("mode", "auto"); return m.equals("auto") || m.equals("bt"); }

    boolean canBluetooth() {
        return Build.VERSION.SDK_INT < 31 || ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    /** macs may be empty: then the computers already paired with this phone are tried. */
    @SuppressLint("MissingPermission")
    private Wire bluetooth(String macs, boolean mayPair) throws IOException {
        if (!canBluetooth()) throw new NotReached("btperm");
        BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
        BluetoothAdapter a = bm == null ? null : bm.getAdapter();
        if (a == null) throw new NotReached("network");
        if (!a.isEnabled()) throw new NotReached("btoff");
        List<BluetoothDevice> to = new ArrayList<>();
        if (BluetoothAdapter.checkBluetoothAddress(macs)) to.add(a.getRemoteDevice(macs));
        else for (BluetoothDevice d : a.getBondedDevices())
            if (!strangers.contains(d.getAddress()) && (d.getBluetoothClass() == null || d.getBluetoothClass().getMajorDeviceClass() == BluetoothClass.Device.Major.COMPUTER)) to.add(d);
        if (to.isEmpty()) throw new NotReached("btunknown");
        boolean strange = false;
        Object mine = attempt;
        for (BluetoothDevice d : to) {
            if (attempt != mine) break;
            boolean bonded = d.getBondState() == BluetoothDevice.BOND_BONDED;
            // This app encrypts and checks everything itself, so an unpaired link is safe and needs no prompt.
            Wire w = rfcomm(d, bonded);
            if (w == null && !bonded) { strange = true; if (mayPair) w = rfcomm(d, true); }
            if (w != null) return w;
        }
        throw new NotReached(strange && !mayPair ? "btpair" : "bt");
    }

    @SuppressLint("MissingPermission")
    private Wire rfcomm(BluetoothDevice d, boolean secure) {
        BluetoothSocket s = null;
        try {
            s = secure ? d.createRfcommSocketToServiceRecord(SERVICE) : d.createInsecureRfcommSocketToServiceRecord(SERVICE);
            trying = s;
            s.connect();
            Wire w = new Wire(s.getInputStream(), s.getOutputStream(), s, "Bluetooth");
            w.mac = d.getAddress();
            w.sure = d.getAddress().equals(vault.p.getString("bt", ""));
            return w;
        } catch (IOException e) { close(s); return null; }
    }

    /** Runs on its own thread. Returns null when paired, otherwise a reason code. */
    String pair(List<String> hosts, int port, String bt, String code) {
        Wire w = null;
        try {
            w = near(hosts, port, bt, hosts.isEmpty() ? "bt" : bt.isEmpty() ? "wifi" : "auto", "", true);
            Proto pr = greet(w, Proto.PAIR, new byte[16], Proto.pairKey(code));
            String name = Build.MODEL;
            pr.send(new JSONObject().put("t", "pair").put("s", name).toString());
            JSONObject r = new JSONObject(pr.recv());
            if (!r.optString("t").equals("paired")) return "refused";
            Vault v = vault.place(r.getString("pcId"));
            v.clear();
            v.saveLinkKey(Vault.unb64(r.getString("key")));
            v.p.edit().putString("id", r.getString("id")).putString("pc", r.getString("pc")).putString("pcId", r.getString("pcId"))
                .putString("hosts", String.join(",", hosts)).putInt("port", port).putString("bt", w.mac.isEmpty() ? bt : w.mac).putString("last", w.via).commit();
            v.select();
            return null;
        } catch (Proto.Refused e) { return "refused";
        } catch (NotReached e) { return e.getMessage();
        } catch (Exception e) { return "lost";
        } finally { if (w != null) close(w.c); }
    }

    boolean send(String json) {
        Proto pr = proto;
        if (pr == null) return false;
        writer.execute(() -> put(pr, json));
        return true;
    }

    private void put(Proto pr, String json) {
        if (pr != proto) return;
        try { pr.send(json); } catch (IOException e) { close(sock); }
    }

    /** Movement is added up while the link is busy, so a slow link never builds a backlog. */
    void move(int x, int y) {
        Proto pr = proto;
        if (pr == null || (x | y) == 0) return;
        synchronized (this) { dx += x; dy += y; if (moveQueued) return; moveQueued = true; }
        writer.execute(() -> {
            int a, b;
            if (far) SystemClock.sleep(30); // fewer, larger steps keep the relay within its free limit
            synchronized (this) { a = dx; b = dy; dx = dy = 0; moveQueued = false; }
            put(pr, "{\"t\":\"mv\",\"x\":" + a + ",\"y\":" + b + "}");
        });
    }
}
