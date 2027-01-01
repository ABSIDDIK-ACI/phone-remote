package com.phoneremote.app;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** A file that stays on the PC and is read from there piece by piece. Nothing of it is saved on the phone. Plain Java. */
final class PcFile implements Closeable {
    private static final int KEEP = 24 << 20; // in memory, per file
    final String name;
    private final Files files;
    private final String path;
    private final int block;
    private final Map<Long, FutureTask<byte[]>> near = new LinkedHashMap<>(16, .75f, true);
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private volatile long size, time = -1;
    private volatile boolean closed;
    long patience = 20000;

    PcFile(Files f, String path, String name, boolean slow) { files = f; this.path = path; this.name = name; block = slow ? 32 << 10 : 256 << 10; }

    /** Asks the PC first, because the list of the folder may be old by now. */
    long size() throws IOException { if (time == -1) get(0); return size; }

    /** Fills b as far as the file goes. -1 at the end of the file. ahead: how many more pieces to fetch already. */
    int read(long at, byte[] b, int off, int n, int ahead) throws IOException {
        if (n == 0) return 0;
        if (at >= size()) return -1;
        int done = 0;
        while (done < n && at + done < size) {
            long k = (at + done) / block;
            piece(k);
            for (long j = k + 1; j <= k + ahead && j * block < size; j++) piece(j);
            byte[] d = get(k);
            int from = (int) (at + done - k * block), c = Math.min(n - done, d.length - from);
            if (c <= 0) throw new Files.Failed("This file cannot be read.");
            System.arraycopy(d, from, b, off + done, c);
            done += c;
        }
        return done;
    }

    /** The whole file, for things that are not large. */
    byte[] all(int most) throws IOException { return all(most, p -> { }); }

    byte[] all(int most, java.util.function.IntConsumer percent) throws IOException {
        byte[] b = new byte[(int) Math.min(size(), most)];
        for (int i = 0; i < b.length; ) { int n = read(i, b, i, Math.min(block, b.length - i), 4); if (n < 0) return Arrays.copyOf(b, i); i += n; percent.accept((int) (100L * i / b.length)); }
        return b;
    }

    private byte[] get(long k) throws IOException {
        FutureTask<byte[]> t = piece(k);
        try { return t.get(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new InterruptedIOException(); }
        catch (CancellationException e) { throw new Files.Failed("Closed."); }
        catch (ExecutionException e) {
            synchronized (this) { near.remove(k, t); } // the next one to ask tries again
            throw e.getCause() instanceof IOException ? (IOException) e.getCause() : new IOException(e.getCause());
        }
    }

    private FutureTask<byte[]> piece(long k) throws IOException {
        FutureTask<byte[]> t;
        synchronized (this) {
            if (closed) throw new Files.Failed("Closed.");
            t = near.get(k);
            if (t != null) return t;
            near.put(k, t = new FutureTask<>(() -> fetch(k)));
            for (Iterator<FutureTask<byte[]>> i = near.values().iterator(); near.size() > KEEP / block && i.hasNext(); ) if (i.next().isDone()) i.remove();
            pool.execute(t);
        }
        return t;
    }

    /** When the link drops, for example while the app was away, it waits for it to come back. */
    private byte[] fetch(long k) throws IOException, InterruptedException {
        long end = System.nanoTime() + patience * 1_000_000;
        while (true) {
            try {
                if (!files.await(Math.max(0, (end - System.nanoTime()) / 1_000_000))) throw new Files.Failed("The PC was not found nearby.");
                Files.Piece p = files.read(path, name, k * block, block);
                byte[] b = p.bytes();
                synchronized (this) {
                    if (time == -1) { time = p.time; size = p.size; }
                    if (time != p.time || size != p.size) throw new Files.Failed("The file changed on the PC. Open it again.");
                }
                if (b.length != Math.min(block, Math.max(0, size - k * block))) throw new Files.Failed("This file cannot be read.");
                return b;
            } catch (Files.Failed e) { if (closed || !Files.DROPPED.equals(e.getMessage()) || System.nanoTime() > end) throw e; }
        }
    }

    @Override public void close() {
        List<FutureTask<byte[]>> l;
        synchronized (this) { closed = true; l = new ArrayList<>(near.values()); near.clear(); }
        for (FutureTask<byte[]> t : l) t.cancel(true);
        pool.shutdownNow();
    }
}
