package com.example.carwithin;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Erya function 7 sends a whole access unit, unlike the existing 450RR function 0 NAL stream.
 * Wire format follows App/EryaProtocol.swift and App/EryaConnection.swift. */
final class EryaConnection implements AutoCloseable {
    private static final int MAX = 2 * 1024 * 1024;
    private final boolean h264;
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1);
    private volatile Socket control, video;
    private volatile boolean closed;
    private IOException failure;
    private Size size;
    private boolean permit;
    private boolean writing;
    private long began;
    private long lastReply;

    record Size(int width, int height) {}

    EryaConnection(boolean h264) {
        this.h264 = h264;
        timer.setRemoveOnCancelPolicy(true);
    }

    static Size parameters(byte[] body, boolean h264) throws IOException {
        if (body.length != 11) throw new IOException("Erya 参数不完整");
        ByteBuffer data = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN);
        int w = (Short.toUnsignedInt(data.getShort(4)) + 1) & ~1;
        int h = (Short.toUnsignedInt(data.getShort(6)) + 1) & ~1;
        int codec = Short.toUnsignedInt(data.getShort(9));
        // Both dimensions must accommodate OutputDisplayArea.MIN_SIZE.
        if (w < OutputDisplayArea.MIN_SIZE || h < OutputDisplayArea.MIN_SIZE || w > 2560 || h > 2560 || w * h > 4194304)
            throw new IOException("Erya 仪表尺寸异常");
        if (codec != (h264 ? 2000 : 420))
            throw new IOException("Erya 编码不符，请核对车型及 JPEG / H.264 档位");
        return new Size(w, h);
    }

    static byte[] request(boolean h264) {
        // JPEG start requests 640×480; the OK response supplies the actual visible size.
        return Kove450RRConnection.packet(4,4).putShort((short)(h264 ? 640 : 480))
            .putShort((short)(h264 ? 1280 : 640)).array();
    }

    static byte[] packet(byte[] data, long millis) throws IOException {
        if (data.length == 0 || data.length > MAX - 4) throw new IOException("Erya 帧长度异常");
        return Kove450RRConnection.packet(7, data.length+4).putInt((int)millis).put(data).array();
    }

    Size start(P2pController.Route route, EryaPorts ports) throws Exception {
        try {
            Socket c = connect(route, ports.getControl(), true);
            if (h264) {
                byte[] body = "{\"fun\":\"activate\",\"type\":\"1\"}".getBytes(StandardCharsets.UTF_8);
                c.getOutputStream().write(ByteBuffer.allocate(10+body.length).putShort((short)0x4559)
                    .putInt(body.length).putInt(0).put(body).array());
            }
            receive(c,true);
            Socket v = connect(route, ports.getVideo(), false);
            synchronized (this) { lastReply = began = System.nanoTime(); }
            receive(v,false);
            for (int i=0; i<16; i++) {
                write(request(h264));
                long until = System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(500);
                synchronized (this) {
                    check();
                    while (size == null) {
                        long remaining = until-System.nanoTime();
                        if (remaining <= 0) break;
                        TimeUnit.NANOSECONDS.timedWait(this, remaining);
                        check();
                    }
                    if (size != null) return size;
                }
            }
            throw new SocketTimeoutException("Erya 参数协商超时，请核对仪表端口");
        } catch (Exception error) {
            close();
            throw error;
        }
    }

    private Socket connect(P2pController.Route route, int port, boolean isControl) throws Exception {
        for (int i=0; ; i++) {
            Socket s = new Socket();
            synchronized (this) {
                if (closed) { s.close(); check(); }
                if (isControl) control = s; else video = s;
            }
            try {
                Kove450RRConnection.connect(s, route, port);
                return s;
            } catch (ConnectException refused) {
                s.close();
                if (i == 2) throw new IOException("Erya 端口 "+port+" 连接失败，请确认仪表已打开互联",refused);
                synchronized (this) { check(); wait(500); check(); }
            }
        }
    }

    private void receive(Socket socket, boolean isControl) {
        new Thread(() -> {
            try (DataInputStream in = new DataInputStream(socket.getInputStream())) {
                int idle = 0;
                while (!closed) {
                    socket.setSoTimeout(0);
                    int first = in.readUnsignedByte();
                    socket.setSoTimeout(5000);
                    int prefix = (first<<8) | in.readUnsignedByte();
                    if (isControl) {
                        if (prefix != 0x4559) throw new IOException("Erya 控制帧头异常");
                        int length = in.readInt(), extra = in.readInt();
                        if (extra < 0 || extra > MAX) throw new IOException("Erya 附件长度异常");
                        JSONObject event = readJson(in, length, 65536);
                        if (extra != 0) in.readFully(new byte[extra]);
                        if ("mirrorControl".equals(event.optString("fun")) && "0".equals(event.optString("type")))
                            throw new IOException("仪表请求停止投屏");
                        continue;
                    }
                    if (h264 && prefix == 0xfefe && ++idle <= 16) continue;
                    idle = 0;
                    if (prefix == 0x4f4b) {
                        byte[] body = new byte[11];
                        in.readFully(body);
                        Size next = parameters(body,h264);
                        synchronized (this) {
                            if (size != null && !size.equals(next)) throw new IOException("Erya 尺寸改变，请重新连接");
                            size = next;
                            lastReply = System.nanoTime();
                            notifyAll();
                        }
                    } else {
                        if (prefix != 0xaabb || in.readUnsignedShort() != 0xcc0f)
                            throw new IOException("Erya 媒体响应帧头异常");
                        in.readInt();
                        JSONObject event = readJson(in,Integer.reverseBytes(in.readInt()),4096);
                        synchronized (this) {
                            if (event.has("ack")) permit = true;
                            if (event.has("ack") || event.has("ver")) lastReply = System.nanoTime();
                            notifyAll();
                        }
                    }
                }
            } catch (EOFException ended) {
                fail(new IOException(isControl ? "Erya 仪表已断开控制连接" : "Erya 仪表已断开视频连接", ended));
            } catch (Exception e) {
                // Do not expose the JSON message or user data in a diagnostic.
                fail(e instanceof IOException ? (IOException)e : new IOException("Erya 消息格式错误"));
            }
        }, isControl ? "Erya control" : "Erya video").start();
    }

    private static JSONObject readJson(DataInputStream in, int length, int max) throws Exception {
        if (length <= 0 || length > max) throw new IOException("Erya 消息长度异常");
        byte[] data = new byte[length];
        in.readFully(data);
        return new JSONObject(new String(data, StandardCharsets.UTF_8));
    }

    synchronized void check() throws IOException {
        if (failure != null) throw failure;
        if (closed) throw new IOException("Erya 已关闭");
        if (!h264 && size != null && System.nanoTime()-lastReply > TimeUnit.SECONDS.toNanos(12))
            throw new SocketTimeoutException("Erya 等待仪表反馈超时");
    }

    void send(byte[] frame) throws IOException, InterruptedException {
        synchronized (this) {
            check();
            if (size == null) throw new IOException("Erya 视频尚未就绪");
            if (h264 && Avc.startLength(frame,0) == 0) throw new IOException("Erya 需要 Annex B 画面");
            if (!h264) {
                long end = System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
                while (!permit) {
                    long remaining = end-System.nanoTime();
                    if (remaining <= 0) throw new SocketTimeoutException("Erya 等待图片 ACK 超时");
                    TimeUnit.NANOSECONDS.timedWait(this,remaining);
                    check();
                }
                permit = false;
            }
        }
        write(packet(frame,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-began)));
    }

    private void write(byte[] packet) throws IOException {
        ScheduledFuture<?> alarm;
        synchronized (this) {
            check();
            writing = true;
            alarm = timer.schedule(() -> fail(new SocketTimeoutException("Erya 写入超时")), 3, TimeUnit.SECONDS);
        }
        try { video.getOutputStream().write(packet); }
        finally { alarm.cancel(false); synchronized (this) { writing = false; } }
    }

    private void fail(IOException e) {
        synchronized (this) {
            if (closed || failure != null) return;
            failure = e;
        }
        close();
    }

    @Override public void close() {
        boolean graceful;
        synchronized (this) {
            if (closed) return;
            closed = true;
            graceful = size != null && failure == null && !writing;
            notifyAll();
        }
        if (!graceful) {
            release();
            return;
        }
        // stop() may run on the UI thread. Bound the optional function-5 goodbye.
        timer.schedule(this::release, 150, TimeUnit.MILLISECONDS);
        new Thread(() -> {
            try { video.getOutputStream().write(Kove450RRConnection.packet(5,0).array()); }
            catch (IOException ignored) {}
            finally { release(); }
        }, "Erya stop").start();
    }

    private void release() {
        timer.shutdownNow();
        try { if (video != null) video.close(); } catch (IOException ignored) {}
        try { if (control != null) control.close(); } catch (IOException ignored) {}
    }
}
