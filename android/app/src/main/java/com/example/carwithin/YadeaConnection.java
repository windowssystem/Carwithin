package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
// Port of App/YadeaConnection.swift (adapted from HyperCar YadeaTransport.kt, GPL-3.0).
import android.net.Network;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Locale;
import java.util.function.Consumer;

/** Single-session TCP 8888 (control) + UDP 8889 (JPEG datagrams) client for Yadea dashboards. */
final class YadeaConnection implements AutoCloseable {
    private static final long HEARTBEAT_INTERVAL_NS = 1_000_000_000L;

    private final Object lock = new Object();
    private final Consumer<String> log;
    private final YadeaProtocol.ReplyReader reader = new YadeaProtocol.ReplyReader();
    private Socket tcp;
    private DatagramSocket udp;
    private volatile boolean connected;
    private volatile boolean closed;
    private boolean stopDeadlineArmed;
    private long lastHeartbeat;
    private int nextSequence = 1;

    YadeaConnection(Consumer<String> log) {
        this.log = log != null ? log : message -> {};
    }

    YadeaProtocol.Display start(P2pController.Route route) throws IOException {
        return start(route.local(), route.remote(), route.network(),
            YadeaProtocol.CONTROL_PORT, YadeaProtocol.VIDEO_PORT, 3000, 8000);
    }

    YadeaProtocol.Display start(InetAddress local, InetAddress target, Network network,
                               int tcpPort, int udpPort, int connectTimeoutMs, int startTimeoutMs) throws IOException {
        Socket tcpSocket = new Socket();
        DatagramSocket udpSocket = null;
        try {
            if (network != null) network.bindSocket(tcpSocket);
            tcpSocket.bind(new InetSocketAddress(local, 0));
            tcpSocket.setTcpNoDelay(true);
            udpSocket = new DatagramSocket(null);
            if (network != null) network.bindSocket(udpSocket);
            udpSocket.bind(new InetSocketAddress(local, 0));
            udpSocket.connect(new InetSocketAddress(target, udpPort));
            udpSocket.setSendBufferSize(256 * 1024);
        } catch (IOException error) {
            try { tcpSocket.close(); } catch (IOException ignored) {}
            if (udpSocket != null) udpSocket.close();
            throw error;
        }
        synchronized (lock) {
            if (closed || tcp != null) {
                try { tcpSocket.close(); } catch (IOException ignored) {}
                udpSocket.close();
                throw new IOException("雅迪会话已停止");
            }
            tcp = tcpSocket;
            udp = udpSocket;
        }
        try {
            log.accept("雅迪连接：" + local.getHostAddress() + " → " + target.getHostAddress() +
                "（TCP " + tcpPort + " / UDP " + udpPort + "）");
            tcpSocket.connect(new InetSocketAddress(target, tcpPort), connectTimeoutMs);
            tcpSocket.setKeepAlive(true);
            writeFully(tcpSocket, YadeaProtocol.startupNow());
            lastHeartbeat = System.nanoTime();
            byte[] payload = awaitReply(tcpSocket, YadeaProtocol.START_RESPONSE, startTimeoutMs, 8);
            YadeaProtocol.Display display = payload != null ? YadeaProtocol.display(payload) : null;
            if (display == null) display = YadeaProtocol.Display.fallback();
            if (display.negotiated()) {
                String formatText = display.imageFormat() == null
                    ? "-" : String.format(Locale.ROOT, "0x%02X", display.imageFormat());
                String capsText = display.capabilities() == null
                    ? "-" : String.format(Locale.ROOT, "0x%02X", display.capabilities());
                log.accept("雅迪仪表已协商：" + display.width() + "×" + display.height() + " @ " + display.fps() +
                    " FPS（format=" + formatText + ", caps=" + capsText + "）");
            } else {
                log.accept("雅迪仪表未返回有效画面参数，使用回退规格 " + display.width() + "×" + display.height() +
                    " @ " + display.fps() + " FPS");
            }
            connected = true;
            return display;
        } catch (IOException error) {
            close();
            throw error;
        }
    }

    /** Sends one JPEG as 1434-byte fragments over UDP 8889. Returns the datagram count. */
    int sendJPEG(byte[] jpeg, long capturedAtMs) throws IOException {
        if (jpeg == null || jpeg.length == 0) return 0;
        DatagramSocket socket = activeUDP();
        int sequence = nextSequence;
        nextSequence++;
        if (nextSequence == 0) nextSequence = 1;
        return YadeaProtocol.forEachImageDatagram(jpeg, sequence, capturedAtMs, datagram -> {
            if (closed) throw new IOException("雅迪会话已停止");
            socket.send(new DatagramPacket(datagram, datagram.length));
        });
    }

    /** Non-blocking poll of pending TCP replies (catching EOF / RST / NRC) plus 1 Hz heartbeats. */
    void checkHealth() throws IOException {
        Socket socket = activeTCP();
        try {
            drainReplies();
            InputStream in = socket.getInputStream();
            byte[] buffer = new byte[4096];
            socket.setSoTimeout(1);
            while (true) {
                int count;
                try {
                    count = in.read(buffer);
                } catch (SocketTimeoutException timeout) {
                    break;
                }
                if (count < 0) throw new IOException("雅迪仪表已断开连接");
                if (count == 0) break;
                reader.append(buffer, 0, count);
                drainReplies();
            }
            long now = System.nanoTime();
            if (now - lastHeartbeat >= HEARTBEAT_INTERVAL_NS) {
                writeFully(socket, YadeaProtocol.heartbeatNow());
                lastHeartbeat = now;
            }
        } catch (IOException error) {
            close();
            throw error;
        }
    }

    /**
     * Interrupts connecting sessions immediately, or arms a bounded stop deadline so a connected
     * session can finish sending NAV_END (0x13) cleanly without ever blocking teardown.
     */
    void requestStop(long deadlineMs) {
        boolean closeImmediately = false;
        synchronized (lock) {
            if (closed) return;
            if (!connected) closeImmediately = true;
            else if (!stopDeadlineArmed) {
                stopDeadlineArmed = true;
                scheduleClose(deadlineMs);
            }
        }
        if (closeImmediately) close();
    }

    /** Best-effort graceful NAV_END (0x13) handshake before closing sockets. */
    void finish(long timeoutMs) {
        Socket socket;
        synchronized (lock) {
            if (closed || tcp == null) return;
            socket = tcp;
            if (!stopDeadlineArmed) {
                stopDeadlineArmed = true;
                scheduleClose(Math.max(200, timeoutMs + 250));
            }
        }
        try {
            writeFully(socket, YadeaProtocol.end());
            awaitReply(socket, YadeaProtocol.END_RESPONSE, (int) timeoutMs, 0);
        } catch (IOException ignored) {
            // Best-effort teardown; peer may have disconnected already.
        }
        close();
    }

    @Override
    public void close() {
        Socket tcpSocket;
        DatagramSocket udpSocket;
        synchronized (lock) {
            if (closed) return;
            closed = true;
            connected = false;
            tcpSocket = tcp;
            udpSocket = udp;
            tcp = null;
            udp = null;
        }
        if (tcpSocket != null) {
            try { tcpSocket.close(); } catch (IOException ignored) {}
        }
        if (udpSocket != null) udpSocket.close();
    }

    private void scheduleClose(long delayMs) {
        Thread thread = new Thread(() -> {
            try {
                Thread.sleep(Math.max(1, delayMs));
            } catch (InterruptedException ignored) {}
            close();
        }, "Yadea stop deadline");
        thread.setDaemon(true);
        thread.start();
    }

    private Socket activeTCP() throws IOException {
        synchronized (lock) {
            if (closed || tcp == null) throw new IOException("雅迪会话已停止");
            return tcp;
        }
    }

    private DatagramSocket activeUDP() throws IOException {
        synchronized (lock) {
            if (closed || udp == null) throw new IOException("雅迪会话已停止");
            return udp;
        }
    }

    private byte[] awaitReply(Socket socket, int command, int timeoutMs, int minPayloadBytes) throws IOException {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        InputStream in = socket.getInputStream();
        byte[] buffer = new byte[4096];
        while (true) {
            YadeaProtocol.Reply reply;
            while ((reply = pollReply()) != null) {
                if (reply.command() == command && reply.payload().length >= minPayloadBytes) {
                    return reply.payload();
                }
            }
            long remainingNs = deadline - System.nanoTime();
            if (remainingNs <= 0) return null;
            int timeout = (int) Math.max(1, Math.min(Integer.MAX_VALUE, (remainingNs + 999_999L) / 1_000_000L));
            socket.setSoTimeout(timeout);
            int count;
            try {
                count = in.read(buffer);
            } catch (SocketTimeoutException timeoutError) {
                return null;
            }
            if (count < 0) throw new IOException("雅迪仪表已断开连接");
            if (count == 0) continue;
            reader.append(buffer, 0, count);
        }
    }

    private void drainReplies() throws IOException {
        while (pollReply() != null) {}
    }

    private YadeaProtocol.Reply pollReply() throws IOException {
        YadeaProtocol.Reply reply = reader.poll();
        if (reply == null) return null;
        if (reply.command() == YadeaProtocol.NEGATIVE_RESPONSE) {
            String code = reply.payload().length > 0
                ? String.format(Locale.ROOT, "0x%02X", reply.payload()[0] & 0xFF) : "unknown";
            throw new IOException("雅迪仪表拒绝请求（NRC " + code + "）");
        }
        return reply;
    }

    private static void writeFully(Socket socket, byte[] data) throws IOException {
        socket.getOutputStream().write(data);
        socket.getOutputStream().flush();
    }
}
