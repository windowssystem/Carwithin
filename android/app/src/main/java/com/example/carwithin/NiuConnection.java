package com.example.carwithin;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;

/** NX Wind Pro TCP framing from wirket's PR #326. One socket per dashboard session. */
final class NiuConnection implements AutoCloseable {
    private static final byte[] PROBE = {0x5a, (byte)0xa5, 0, 10, 5, 9, 0, 0, 0, 0, 1, 0x1c, (byte)0xd3, (byte)0x96};
    private static final byte[] HELLO = {0x5a, (byte)0xa5, 0, 6, 5, 7, 0, 0x34, 0x68, (byte)0x96};
    private static final int CHUNK = 4096;
    private final Socket socket = new Socket();
    private volatile IOException failure;
    private OutputStream output;

    void start(P2pController.Route route, int port) throws IOException, InterruptedException {
        Kove450RRConnection.connect(socket, route, port);
        output = socket.getOutputStream();
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        output.write(PROBE);
        Thread.sleep(350);
        output.write(HELLO);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        byte[] buffer = new byte[8192];
        do {
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining <= 0) throw new SocketTimeoutException("小牛仪表握手超时");
            socket.setSoTimeout((int)remaining);
        } while (readReply(in, buffer) != 0x0607);
        Thread.sleep(220);
        output.write(HELLO);
        socket.setSoTimeout(0);
        Thread reader = new Thread(() -> {
            try {
                while (!socket.isClosed()) readReply(in, buffer);
            } catch (IOException e) {
                if (!socket.isClosed()) {
                    failure = new IOException("小牛仪表连接中断", e);
                    close();
                }
            }
        }, "NIU NX replies");
        reader.setDaemon(true);
        reader.start();
    }

    static int readReply(DataInputStream in, byte[] buffer) throws IOException {
        int prev = -1;
        for (int skipped = 0; skipped < 8192; skipped++) {
            int b = in.readUnsignedByte();
            if (prev == 0x5a && b == 0xa5) {
                int length = in.readUnsignedShort();
                if (length < 3 || length > buffer.length) throw new IOException("小牛回复长度异常");
                in.readFully(buffer, 0, length);
                if (buffer[length - 1] != (byte)0x96) throw new IOException("小牛回复帧尾异常");
                return (buffer[0] & 255) << 8 | (buffer[1] & 255);
            }
            prev = b;
        }
        throw new IOException("小牛回复缺少帧头");
    }

    void checkHealth() throws IOException {
        if (failure != null) throw failure;
        if (socket.isClosed()) throw new IOException("小牛会话已停止");
    }

    void send(byte[] frame) throws IOException {
        checkHealth();
        writeFrame(output, frame);
    }

    static void writeFrame(OutputStream out, byte[] frame) throws IOException {
        int size = frame.length;
        if (size == 0 || size > 0xffffff) throw new IOException("小牛视频帧长度异常");
        byte[] packet = new byte[CHUNK + 20];
        packet[0] = 0x5a;
        packet[1] = (byte)0xa5;
        packet[4] = 3;
        packet[5] = 5;
        packet[12] = (byte)(size >>> 16);
        packet[13] = (byte)(size >>> 8);
        packet[14] = (byte)size;
        for (int pos = 0; pos < size; pos += CHUNK) {
            int n = Math.min(CHUNK, size - pos);
            int remaining = (size - pos - 1) / CHUNK;
            packet[2] = (byte)((n + 16) >>> 8);
            packet[3] = (byte)(n + 16);
            packet[15] = (byte)(remaining >>> 8);
            packet[16] = (byte)remaining;
            System.arraycopy(frame, pos, packet, 17, n);
            packet[17 + n] = packet[18 + n] = 0;
            packet[19 + n] = (byte)0x96;
            out.write(packet, 0, n + 20);
        }
    }

    @Override public void close() {
        try { socket.close(); } catch (IOException ignored) { }
    }
}
