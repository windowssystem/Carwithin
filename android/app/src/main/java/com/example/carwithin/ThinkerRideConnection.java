// SPDX-License-Identifier: AGPL-3.0-only
// Ported from the iOS implementation adapted from MOTO-HUB ThinkerRideTransport.kt (16b14b8).
// Copyright (C) 2026 Vincenzo Buonomano and the MOTO-HUB contributors.
package com.example.carwithin;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class ThinkerRideConnection implements Closeable {
    static final int CONTROL_PORT = 17818;
    static final int MIRROR_PORT = 15457;
    static final int VIDEO_PORT = 15456;

    private final InetAddress local;
    private final StreamProfile profile;
    private final BiConsumer<Runnable, Consumer<String>> startBle;
    private final Runnable stopBle;
    private final List<Closeable> sockets = new ArrayList<>();
    private final ExecutorService channels = Executors.newFixedThreadPool(3);
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1);
    private InetAddress peer;
    private OutputStream video;
    private boolean paired;
    private boolean negotiated;
    private boolean closed;
    private IOException failure;

    ThinkerRideConnection(InetAddress local, InetAddress expectedPeer, StreamProfile profile,
                          BiConsumer<Runnable, Consumer<String>> startBle, Runnable stopBle) {
        this.local = local;
        this.peer = expectedPeer;
        this.profile = profile;
        this.startBle = startBle;
        this.stopBle = stopBle;
        deadlines.setRemoveOnCancelPolicy(true);
    }

    void start() throws IOException, InterruptedException {
        try {
            // Android Network.bindSocket is for unconnected client sockets. These listeners
            // receive on the route's local interface address and reply over the accepted sockets.
            ServerSocket control = listen(CONTROL_PORT);
            ServerSocket mirror = listen(MIRROR_PORT);
            ServerSocket media = listen(VIDEO_PORT);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
            synchronized (this) {
                checkHealth();
                channels.execute(() -> handle(control, CONTROL_PORT));
                channels.execute(() -> handle(mirror, MIRROR_PORT));
                channels.execute(() -> handle(media, VIDEO_PORT));
                startBle.accept(this::paired, message -> shutdown(new IOException(message)));
                while (true) {
                    checkHealth();
                    if (paired && negotiated && video != null) return;
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) throw new SocketTimeoutException(profile.kove24() ? "等待凯越仪表回连超时，请核对仪表蓝牙和网络" : "等待仪表回连超时，请在仪表上长按向上键开启投屏");
                    TimeUnit.NANOSECONDS.timedWait(this, remaining);
                }
            }
        } catch (IOException | InterruptedException | RuntimeException e) {
            close();
            throw e;
        }
    }

    private void paired() {
        synchronized (this) {
            if (closed) return;
            paired = true;
            notifyAll();
        }
    }

    private ServerSocket listen(int port) throws IOException {
        ServerSocket listener = new ServerSocket();
        synchronized (this) {
            if (closed) {
                listener.close();
                checkHealth();
            }
            sockets.add(listener);
        }
        listener.setReuseAddress(true);
        try {
            listener.bind(new InetSocketAddress(local, port));
            return listener;
        } catch (BindException e) {
            throw new IOException("ThinkerRide 无法监听 " + local.getHostAddress() + ":" + port, e);
        }
    }

    private Socket accept(ServerSocket listener) throws IOException {
        while (true) {
            Socket socket = listener.accept();
            synchronized (this) {
                if (!closed && (peer == null || peer.equals(socket.getInetAddress()))) {
                    // In AP mode there is no predetermined remote address. All three
                    // dashboard channels must still come from the same device.
                    peer = socket.getInetAddress();
                    sockets.add(socket);
                    return socket;
                }
            }
            socket.close();
            checkHealth();
        }
    }

    private void handle(ServerSocket listener, int port) {
        try {
            Socket socket = accept(listener);
            listener.close();
            socket.setTcpNoDelay(true);
            OutputStream output = socket.getOutputStream();
            if (port == CONTROL_PORT) {
                control(socket, output);
            } else if (port == MIRROR_PORT) {
                pulse(output, 200);
            } else {
                write(output, ThinkerRideProtocol.videoHeader(profile.width(), profile.height()));
                synchronized (this) {
                    checkHealth();
                    video = output;
                    notifyAll();
                }
                pulse(output, 2000);
            }
        } catch (IOException e) {
            shutdown(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            shutdown(new IOException("ThinkerRide 会话中断", e));
        }
    }

    private void control(Socket socket, OutputStream output) throws IOException, InterruptedException {
        boolean travel = profile.kove24();
        socket.setSoTimeout(15_000);
        DataInputStream input = new DataInputStream(new java.io.BufferedInputStream(socket.getInputStream()));
        for (byte[] packet : ThinkerRideProtocol.initialControl(travel)) write(output, packet);
        while (true) {
            // The 2024 unit can leave control idle after the handshake. Keep a
            // deadline for partial packets, even when the first byte can wait.
            if (travel && negotiated) {
                socket.setSoTimeout(0);
                input.mark(1);
                if (input.read() == -1) throw new java.io.EOFException("凯越控制通道已断开");
                input.reset();
                socket.setSoTimeout(15_000);
            }
            if (ThinkerRideProtocol.readControl(input, travel)) write(output, ThinkerRideProtocol.KEEPALIVE);
            synchronized (this) {
                if (negotiated) continue;
            }
            Thread.sleep(100);
            write(output, ThinkerRideProtocol.handshake(travel));
            write(output, ThinkerRideProtocol.navigationQuery(2));
            write(output, ThinkerRideProtocol.navigationQuery(1));
            synchronized (this) {
                negotiated = true;
                notifyAll();
            }
        }
    }

    private void pulse(OutputStream output, int intervalMs) throws IOException, InterruptedException {
        while (true) {
            Thread.sleep(intervalMs);
            write(output, ThinkerRideProtocol.KEEPALIVE);
        }
    }

    synchronized void checkHealth() throws IOException {
        if (failure != null) throw failure;
        if (closed) throw new IOException("ThinkerRide 会话已关闭");
    }

    void send(byte[] annexB) throws IOException {
        OutputStream output;
        synchronized (this) {
            checkHealth();
            output = video;
        }
        if (output == null) throw new IOException("ThinkerRide 视频通道尚未连接");
        // One header at connection setup, then raw Annex-B access units.
        write(output, annexB);
    }

    private void write(OutputStream output, byte[] bytes) throws IOException {
        synchronized (output) {
            ScheduledFuture<?> timeout;
            try {
                timeout = deadlines.schedule(() -> shutdown(new SocketTimeoutException("ThinkerRide TCP 写入超时")), 2, TimeUnit.SECONDS);
            } catch (RejectedExecutionException e) {
                checkHealth();
                throw new IOException("ThinkerRide 无法写入 TCP", e);
            }
            try {
                output.write(bytes);
            } catch (IOException e) {
                shutdown(e);
                checkHealth();
            } finally {
                timeout.cancel(false);
            }
        }
    }

    @Override public void close() {
        shutdown(null);
    }

    private void shutdown(IOException error) {
        List<Closeable> resources;
        synchronized (this) {
            if (closed) return;
            closed = true;
            failure = error;
            video = null;
            resources = new ArrayList<>(sockets);
            sockets.clear();
            notifyAll();
        }
        for (Closeable socket : resources) {
            try { socket.close(); } catch (IOException ignored) {}
        }
        channels.shutdownNow();
        deadlines.shutdownNow();
        stopBle.run();
    }
}
