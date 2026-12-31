package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
// Port of App/EryaConnection.swift (ityH264) + App/EryaProtocol.swift for Android.
import android.os.SystemClock;
import org.json.JSONObject;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class TianYin150Connection implements AutoCloseable {
    record Geometry(int width, int height, int fps, int bitrate) {}

    static final int MAX_PAYLOAD = 2 * 1024 * 1024;
    private static final String ACTIVATE_JSON = "{\"fun\":\"activate\",\"type\":\"1\"}";
    private static final List<String> CONTROL_EVENTS = Arrays.asList("mirrorControl", "closeHeart", "funSwitch", "active");

    private final StreamProfile profile;
    private final MirrorSession.Listener listener;
    private final CountDownLatch ready = new CountDownLatch(1);
    private final Object writeLock = new Object();
    private volatile Socket control;
    private volatile Socket video;
    private volatile Geometry geometry;
    private volatile IOException failure;
    private volatile boolean closed;
    private volatile long lastReply;
    private volatile long began;
    private volatile long carTime;
    private volatile boolean waitingKey;
    private volatile boolean streaming;
    private volatile boolean videoHeartbeatLogged;
    private volatile Thread periodic;
    private int frames;

    TianYin150Connection(StreamProfile profile, MirrorSession.Listener listener) {
        this.profile = profile;
        this.listener = listener;
    }

    Geometry start(P2pController.Route route) throws IOException, InterruptedException {
        try {
            Socket c = connect(route, 11113, true);
            control = c;
            c.getOutputStream().write(controlPacket(ACTIVATE_JSON));
            startReader(c, true);
            Socket v = connect(route, 11111, false);
            video = v;
            began = SystemClock.elapsedRealtime();
            lastReply = began;
            startReader(v, false);
            byte[] start = startPacket(profile.width(), profile.height());
            for (int attempt = 1; attempt <= 16; attempt++) {
                checkHealth();
                v.getOutputStream().write(start);
                if (listener != null) listener.log("Erya 启动请求 " + attempt + "/16，等待 OK 参数");
                if (ready.await(500, TimeUnit.MILLISECONDS)) {
                    IOException problem = failure;
                    if (problem != null) throw problem;
                    Geometry size = geometry;
                    if (size != null) {
                        if (listener != null) {
                            listener.log("Erya 已协商 " + size.width() + "×" + size.height() + " encoding=2000（H.264）");
                            listener.log("Erya 协议：视频 func 0（逐 NAL）＋周期 WIDTH_HEIGHT(6) " + size.width() + "×" + size.height());
                        }
                        startPeriodic();
                        return size;
                    }
                }
            }
            throw error("仪表未返回 OK 画面参数，请核对仪表互联页面、Wi-Fi 与 11111/11113 端口");
        } catch (IOException | InterruptedException problem) {
            close();
            throw problem;
        }
    }

    private Socket connect(P2pController.Route route, int port, boolean isControl) throws IOException, InterruptedException {
        String channel = isControl ? "控制" : "画面";
        for (int attempt = 1; attempt <= 3; attempt++) {
            if (closed) throw error("会话已停止");
            Socket socket = new Socket();
            if (listener != null)
                listener.log("Erya " + channel + " TCP → " + route.remote().getHostAddress() + ":" + port + "（" + attempt + "/3）");
            try {
                Kove450RRConnection.connect(socket, route, port);
                try {
                    socket.setKeepAlive(true);
                    socket.setTcpNoDelay(true);
                    socket.setSendBufferSize(512 * 1024);
                    socket.setReceiveBufferSize(512 * 1024);
                } catch (IOException ignored) { }
                if (listener != null) listener.log("Erya " + channel + "已连接");
                return socket;
            } catch (IOException problem) {
                try { socket.close(); } catch (IOException ignored) { }
                if (!(problem instanceof ConnectException)) throw problem;
                if (listener != null) listener.log("Erya " + channel + "端口 " + port + " 拒绝连接");
                if (attempt == 3)
                    throw error(channel + "端口 " + port + " 拒绝连接；请核对仪表 Wi-Fi、互联页面及官方 App 是否占用连接");
                Thread.sleep(500);
            }
        }
        throw error("会话已停止");
    }

    private void startReader(Socket socket, boolean isControl) {
        Thread thread = new Thread(() -> {
            try {
                DataInputStream in = new DataInputStream(socket.getInputStream());
                if (isControl) readControlLoop(socket, in);
                else readVideoLoop(socket, in);
            } catch (Exception problem) {
                fail(problem);
            }
        }, isControl ? "Erya control" : "Erya video");
        thread.setDaemon(true);
        thread.start();
    }

    private void readControlLoop(Socket socket, DataInputStream in) throws IOException {
        while (!closed) {
            socket.setSoTimeout(1000);
            int first;
            try {
                first = in.readUnsignedByte();
            } catch (SocketTimeoutException idle) {
                continue;
            }
            socket.setSoTimeout(5000);
            int second = in.readUnsignedByte();
            if (first != 0x45 || second != 0x59) throw error("控制帧头不匹配");
            int jsonLength = in.readInt();
            int extraLength = in.readInt();
            if (jsonLength <= 0 || jsonLength > 65536 || extraLength < 0 || extraLength > MAX_PAYLOAD)
                throw error("控制帧长度异常");
            byte[] body = new byte[jsonLength];
            in.readFully(body);
            if (extraLength > 0) in.readFully(new byte[extraLength]);
            JSONObject event;
            try {
                event = new JSONObject(new String(body, StandardCharsets.UTF_8));
            } catch (Exception malformed) {
                throw error("控制 JSON 异常");
            }
            // Control messages also prove the peer is alive while we wait for CarLife frames.
            lastReply = SystemClock.elapsedRealtime();
            String fun = event.optString("fun", "");
            if (CONTROL_EVENTS.contains(fun)) {
                if (listener != null) listener.log("Erya 控制事件 " + fun);
            } else if (listener != null) {
                listener.log("Erya 收到控制消息（内容省略）");
            }
            if ("mirrorControl".equals(fun) && "0".equals(String.valueOf(event.opt("type"))))
                throw error("仪表请求停止投屏");
        }
    }

    private void readVideoLoop(Socket socket, DataInputStream in) throws IOException {
        while (!closed) {
            socket.setSoTimeout(15000);
            int first;
            try {
                first = in.readUnsignedByte();
            } catch (SocketTimeoutException idle) {
                continue;
            }
            socket.setSoTimeout(5000);
            int second = in.readUnsignedByte();
            int guard = 0;
            while (first == 0xfe && second == 0xfe && guard++ < 16) {
                first = in.readUnsignedByte();
                second = in.readUnsignedByte();
            }
            if (first == 0x4f && second == 0x4b) {
                byte[] body = new byte[11];
                in.readFully(body);
                if (listener != null) listener.log("Erya OK 原始参数：portrait=" + u16(body, 0) + "×" + u16(body, 2)
                    + "，landscape=" + u16(body, 4) + "×" + u16(body, 6)
                    + "，fps=" + (body[8] & 0xff) + "，tail=" + u16(body, 9));
                Geometry parsed = parseGeometry(body, profile);
                Geometry old = geometry;
                if (old != null && !old.equals(parsed)) throw error("参数改变，请重新连接");
                geometry = parsed;
                lastReply = SystemClock.elapsedRealtime();
                ready.countDown();
            } else if (first == 0xaa && second == 0xbb) {
                byte[] header = new byte[10];
                in.readFully(header);
                if ((header[0] & 0xff) != 0xcc || (header[1] & 0xff) != 0x0f)
                    throw error("响应功能不匹配");
                int length = (header[6] & 0xff) | ((header[7] & 0xff) << 8)
                    | ((header[8] & 0xff) << 16) | ((header[9] & 0xff) << 24);
                if (length <= 0 || length > 4096) throw error("响应长度异常");
                byte[] data = new byte[length];
                in.readFully(data);
                JSONObject json;
                try {
                    json = new JSONObject(new String(data, StandardCharsets.UTF_8));
                } catch (Exception malformed) {
                    throw error("响应 JSON 异常");
                }
                if (json.has("ack") || json.has("ver")) {
                    lastReply = SystemClock.elapsedRealtime();
                    if (!videoHeartbeatLogged && listener != null) {
                        videoHeartbeatLogged = true;
                        listener.log("Erya 画面通道心跳已收到（ver/ack）");
                    }
                }
                long stamp = json.optLong("timestamp", 0L);
                if (stamp > 0 && stamp < 86_400_000L) carTime = stamp;
            } else {
                throw error("响应帧头不匹配（需要 OK 或 AA BB CC）");
            }
        }
    }

    static Geometry parseGeometry(byte[] body, StreamProfile profile) throws IOException {
        if (body.length != 11) throw error("OK 画面参数长度无效");
        int portraitWidth = u16(body, 0);
        int portraitHeight = u16(body, 2);
        int landscapeWidth = u16(body, 4);
        int landscapeHeight = u16(body, 6);
        int encoding = u16(body, 9);
        if (encoding != 2000) throw error("仅支持 H.264（encoding=2000），仪表返回 encoding=" + encoding);
        boolean hasPortrait = portraitWidth > 0 && portraitHeight > 0;
        boolean hasLandscape = landscapeWidth > 0 && landscapeHeight > 0;
        boolean preferPortrait = profile.height() > profile.width();
        int width = preferPortrait && hasPortrait ? portraitWidth : hasLandscape ? landscapeWidth : portraitWidth;
        int height = preferPortrait && hasPortrait ? portraitHeight : hasLandscape ? landscapeHeight : portraitHeight;
        width = (width + 1) & ~1;
        height = (height + 1) & ~1;
        if (width < 16 || height < 16 || width > 2560 || height > 2560 || (long) width * height > 4_194_304)
            throw error("仪表上报尺寸超出支持范围");
        return new Geometry(width, height, profile.fps(), profile.bitrate());
    }

    private static int u16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
    }

    static byte[] packet(int function, byte[] payload) {
        return ByteBuffer.allocate(12 + payload.length).order(ByteOrder.LITTLE_ENDIAN)
            .put((byte) 0xaa).put((byte) 0xbb).put((byte) 0xcc).put((byte) function)
            .putInt(0).putInt(payload.length).put(payload).array();
    }

    static byte[] controlPacket(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(10 + body.length).order(ByteOrder.BIG_ENDIAN)
            .put((byte) 0x45).put((byte) 0x59).putInt(body.length).putInt(0).put(body).array();
    }

    static byte[] startPacket(int width, int height) {
        int shortSide = Math.min(width, height), longSide = Math.max(width, height);
        return packet(4, new byte[] {
            (byte) shortSide, (byte) (shortSide >> 8),
            (byte) longSide, (byte) (longSide >> 8)
        });
    }

    static byte[] widthHeightPacket(int width, int height) {
        return packet(6, new byte[] {
            (byte) width, (byte) (width >> 8),
            (byte) height, (byte) (height >> 8)
        });
    }

    static List<byte[]> videoPackets(byte[] annexB, long milliseconds) throws IOException {
        if (annexB == null || annexB.length == 0 || annexB.length > MAX_PAYLOAD - 4)
            throw error("H.264 帧长度异常");
        List<int[]> starts = new ArrayList<>();
        int offset = 0;
        while (offset + 2 < annexB.length) {
            int size = 0;
            if (annexB[offset] == 0 && annexB[offset + 1] == 0) {
                if (annexB[offset + 2] == 1) size = 3;
                else if (offset + 3 < annexB.length && annexB[offset + 2] == 0 && annexB[offset + 3] == 1) size = 4;
            }
            if (size != 0) {
                starts.add(new int[] {offset, size});
                offset += size;
            } else {
                offset++;
            }
        }
        if (starts.isEmpty()) throw error("H.264 Annex-B 起始码异常");
        for (int i = 0; i < starts.get(0)[0]; i++)
            if (annexB[i] != 0) throw error("H.264 Annex-B 起始码异常");
        List<byte[]> packets = new ArrayList<>(starts.size());
        for (int i = 0; i < starts.size(); i++) {
            int begin = starts.get(i)[0] + starts.get(i)[1];
            int end = i + 1 < starts.size() ? starts.get(i + 1)[0] : annexB.length;
            int length = end - begin;
            if (length <= 0 || length > MAX_PAYLOAD - 8) throw error("H.264 NAL 长度异常");
            ByteBuffer payload = ByteBuffer.allocate(8 + length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt((int) milliseconds)
                .put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 1);
            payload.put(annexB, begin, length);
            packets.add(packet(0, payload.array()));
        }
        return packets;
    }

    private void writeRaw(Socket socket, byte[] data) throws IOException {
        synchronized (writeLock) {
            OutputStream out = socket.getOutputStream();
            out.write(data);
            out.flush();
        }
    }

    private void startPeriodic() {
        Thread thread = new Thread(() -> {
            try {
                while (!closed) {
                    Geometry size = geometry;
                    Socket socket = video;
                    if (size == null || socket == null || socket.isClosed()) return;
                    writeRaw(socket, widthHeightPacket(size.width(), size.height()));
                    for (int i = 0; i < 20 && !closed; i++) Thread.sleep(100);
                }
            } catch (InterruptedException ignored) {
            } catch (IOException problem) {
                fail(problem);
            }
        }, "Erya size");
        thread.setDaemon(true);
        periodic = thread;
        thread.start();
    }

    boolean send(byte[] annexB, long timestamp, long now) throws IOException {
        checkHealth();
        Socket socket = video;
        if (socket == null || socket.isClosed() || geometry == null) throw error("媒体通道未就绪");
        long elapsed = Math.max(0, now - began) & 0xffffffffL;
        long clock = carTime;
        if (clock > 0) {
            long lag = Math.abs(elapsed - clock);
            if (lag > 2000) {
                if (!waitingKey && listener != null)
                    listener.log("Erya 画面滞后 " + lag + " ms，等待关键帧追帧");
                waitingKey = true;
            }
            if (waitingKey) {
                if (!isKeyFrame(annexB)) return false;
                waitingKey = false;
            }
        }
        List<byte[]> packets = videoPackets(annexB, elapsed);
        synchronized (writeLock) {
            OutputStream out = socket.getOutputStream();
            for (byte[] packet : packets) out.write(packet);
            out.flush();
        }
        streaming = true;
        lastReply = SystemClock.elapsedRealtime();
        int count;
        synchronized (this) { count = ++frames; }
        if (count == 1 || count % 100 == 0) {
            if (listener != null)
                listener.log("Erya H.264 已发送 " + count + " 帧（" + annexB.length + " 字节，" + packets.size() + " 个 NAL）");
        }
        return true;
    }

    static boolean isKeyFrame(byte[] annexB) {
        for (int i = 0; i + 3 < annexB.length; i++) {
            if (annexB[i] != 0 || annexB[i + 1] != 0) continue;
            int header;
            if (annexB[i + 2] == 1) header = i + 3;
            else if (annexB[i + 2] == 0 && i + 4 < annexB.length && annexB[i + 3] == 1) header = i + 4;
            else continue;
            if (header < annexB.length && (annexB[header] & 0x1f) == 5) return true;
        }
        return false;
    }

    void checkHealth() throws IOException {
        IOException problem = failure;
        if (problem != null) throw problem;
        if (closed) throw error("会话已停止");
        // Before the first frame (CarLife on Android is connected manually) there is nothing to send,
        // and some ITY clusters only reply to video frames. Start the 12s watchdog once streaming begins.
        if (streaming && SystemClock.elapsedRealtime() - lastReply > 12000)
            throw error("等待仪表心跳或 ACK 超时");
    }

    boolean shouldReopen(Exception ignored) {
        return false;
    }

    private synchronized void fail(Exception problem) {
        if (closed || failure != null) return;
        String message = problem.getMessage();
        if (message == null || message.trim().isEmpty()) message = problem.getClass().getSimpleName();
        failure = message.startsWith("天鹰 TA150 ") ? new IOException(message, problem) : error(message);
        ready.countDown();
    }

    private static IOException error(String message) {
        return new IOException("天鹰 TA150 " + message);
    }

    void finish() {
        try {
            Socket socket = video;
            if (failure == null && socket != null && !socket.isClosed() && geometry != null)
                writeRaw(socket, packet(5, new byte[0]));
        } catch (IOException ignored) {
        } finally {
            close();
        }
    }

    @Override
    public void close() {
        if (closed) {
            ready.countDown();
            return;
        }
        closed = true;
        ready.countDown();
        Thread timer = periodic;
        periodic = null;
        if (timer != null) timer.interrupt();
        Socket v = video;
        video = null;
        if (v != null) try { v.close(); } catch (IOException ignored) { }
        Socket c = control;
        control = null;
        if (c != null) try { c.close(); } catch (IOException ignored) { }
    }
}
