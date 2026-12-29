package com.example.carwithin;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** 台铃七寸的三个反向通道，只允许已选路由的对端回连。 */
final class TailingSeven implements Closeable {
    private final InetAddress local, remote;
    private final ScheduledExecutorService workers = Executors.newScheduledThreadPool(5);
    private final Set<Closeable> resources = ConcurrentHashMap.newKeySet();
    private final ArrayBlockingQueue<byte[]> frames = new ArrayBlockingQueue<>(4);
    private final AtomicBoolean sync = new AtomicBoolean();
    private volatile boolean stopped;
    private volatile Socket video;
    private boolean needsKey = true;

    TailingSeven(InetAddress local, InetAddress remote) { this.local = local; this.remote = remote; }

    void start() throws IOException {
        try {
            for (int port : new int[]{15456,15457,17818}) {
                ServerSocket listener = new ServerSocket();
                track(listener);
                listener.setReuseAddress(true);
                listener.bind(new InetSocketAddress(local, port), 2);
                workers.execute(() -> accept(listener, port));
            }
        } catch (IOException | RuntimeException e) { close(); throw e; }
    }

    private synchronized void track(Closeable c) throws IOException {
        if (stopped) { c.close(); throw new IOException("台铃已停止"); }
        resources.add(c);
    }

    private void accept(ServerSocket listener, int port) {
        while (!stopped) {
            Socket client = null;
            try {
                client = listener.accept();
                track(client);
                if (!remote.equals(client.getInetAddress())) continue;
                client.setTcpNoDelay(true);
                if (port == 15456) sendVideo(client);
                else if (port == 17818) control(client);
                else while (!stopped) {
                    send(client, 2, 1, new byte[0]);
                    Thread.sleep(450);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException ignored) {
                if (listener.isClosed()) return;
            } finally {
                if (client != null) {
                    resources.remove(client);
                    quiet(client);
                }
            }
        }
    }

    boolean requestSync() { return sync.getAndSet(false); }

    synchronized boolean offer(byte[] data, boolean key) {
        if (video == null || stopped) return false;
        if (frames.remainingCapacity() == 0) {
            frames.clear();
            needsKey = true;
            sync.set(true);
        }
        if (needsKey && !key) return false;
        needsKey = false;
        return frames.offer(data);
    }

    static byte[] header() {
        ByteBuffer h = ByteBuffer.allocate(69);
        h.put((byte)0).put("android".getBytes(StandardCharsets.US_ASCII));
        h.position(65);
        return h.putShort((short)1024).putShort((short)600).array();
    }

    private void sendVideo(Socket s) throws IOException, InterruptedException {
        OutputStream out = s.getOutputStream();
        synchronized (this) { frames.clear(); needsKey = true; video = s; sync.set(true); }
        workers.execute(() -> {
            try { while (s.getInputStream().read() >= 0) { /* EOF monitor */ } }
            catch (IOException ignored) {} finally { quiet(s); }
        });
        try {
            out.write(header());
            while (!stopped && !s.isClosed()) {
                byte[] next = frames.poll(250, TimeUnit.MILLISECONDS);
                if (next == null) continue;
                ScheduledFuture<?> guard = workers.schedule(() -> quiet(s), 2, TimeUnit.SECONDS);
                try { out.write(next); } finally { guard.cancel(false); }
            }
        } finally { synchronized (this) { video = null; frames.clear(); } }
    }

    static byte[] packet(int type, int cmd, byte[] payload) {
        boolean tail = type == 238 && cmd == 253;
        ByteBuffer b = ByteBuffer.allocate(payload.length + (tail ? 7 : 6));
        b.put((byte)type).put((byte)cmd).putInt(payload.length).put(payload);
        if (tail) b.put((byte)255);
        return b.array();
    }

    private static void send(Socket s, int type, int cmd, byte[] payload) throws IOException {
        synchronized (s) { s.getOutputStream().write(packet(type, cmd, payload)); }
    }

    private void control(Socket s) throws IOException {
        byte[] empty = new byte[0];
        send(s,238,253,"{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"GET\"}".getBytes(StandardCharsets.UTF_8));
        send(s,1,1,empty);
        send(s,1,23,new byte[]{0,0,0,2});
        send(s,1,12,Arrays.copyOf("CarWithin".getBytes(StandardCharsets.UTF_8),256));
        ScheduledFuture<?> beat = workers.scheduleWithFixedDelay(() -> {
            try { send(s,2,1,empty); } catch (IOException e) { quiet(s); }
        },2,2,TimeUnit.SECONDS);
        try {
            DataInputStream in = new DataInputStream(s.getInputStream());
            while (!stopped) {
                s.setSoTimeout(0);
                int t = in.readUnsignedByte();
                s.setSoTimeout(2500);
                int c = in.readUnsignedByte(), length = in.readInt();
                if (length < 0 || length > 65536) throw new IOException("控制帧过长");
                in.readFully(new byte[length + (t==238 && c==253 ? 1 : 0)]);
                if (t==2 && c==1) send(s,2,1,empty);
                if (t!=1 || length!=0) continue;
                if (c==1) send(s,1,2,Arrays.copyOf(("CarWithin "+BuildConfig.VERSION_NAME).getBytes(StandardCharsets.UTF_8),512));
                if (c==14) send(s,1,15,new byte[]{0,0,0,7});
                if (c==20) send(s,1,21,new byte[]{0,0,0,2});
            }
        } finally { beat.cancel(false); }
    }

    private static void quiet(Closeable c) { try { c.close(); } catch (IOException ignored) {} }
    public synchronized void close() {
        stopped = true;
        resources.forEach(TailingSeven::quiet);
        resources.clear();
        frames.clear();
        workers.shutdownNow();
    }
}
