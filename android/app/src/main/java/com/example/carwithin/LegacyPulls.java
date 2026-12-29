package com.example.carwithin;

import java.io.*;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.*;

/** Legacy EasyConn has two interchangeable pull sockets. The reader for each socket waits
 * until its whole frame is written before it processes any more messages on that socket. */
final class LegacyPulls {
    private record Pull(Socket socket, CountDownLatch sent) {}
    private static final Pull STOP = new Pull(null, new CountDownLatch(0));
    private final BlockingQueue<Pull> queue = new ArrayBlockingQueue<>(2);
    private volatile boolean stopped;

    void request(Socket socket) throws IOException, InterruptedException {
        Pull pull = new Pull(socket, new CountDownLatch(1));
        if (stopped || !queue.offer(pull)) throw new IOException("旧版投屏拉帧通道已关闭或繁忙");
        if (!stopped && !pull.sent.await(7, TimeUnit.SECONDS))
            throw new SocketTimeoutException("旧版投屏等待编码超时");
    }

    void send(byte[] frame) throws IOException {
        int prefix = Avc.startLength(frame, 0);
        if (frame.length < 5 || frame.length > 8 * 1024 * 1024 || prefix == 0)
            throw new IOException("旧版投屏 H.264 帧格式无效");
        Pull pull;
        try {
            pull = queue.poll(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("旧版投屏已停止");
        }
        if (stopped || pull == STOP) throw new IOException("旧版投屏已停止");
        if (pull == null) throw new SocketTimeoutException("旧版投屏拉帧超时");
        try {
            int pad = prefix == 3 ? 1 : 0;
            OutputStream out = pull.socket.getOutputStream();
            out.write(ByteBuffer.allocate(4 + pad).order(ByteOrder.LITTLE_ENDIAN).putInt(frame.length + pad).array());
            out.write(frame);
            out.flush();
        } finally {
            pull.sent.countDown();
        }
    }

    void stop() {
        stopped = true;
        Pull pull;
        while ((pull = queue.poll()) != null) pull.sent.countDown();
        queue.offer(STOP);
    }
}
