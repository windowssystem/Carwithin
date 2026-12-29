// Derived from CarNine (c) 2026 xiaolu5hao, Apache-2.0. Modified for CarWithin. See bundled notices.
package com.example.carwithin.vendor.carlife;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * CarLife 车机端（HU）协议栈：连接本机 127.0.0.1 上的 7 个端口，完成 CarLife 2.0 握手
 * （版本协商 → 手机身份证明 → 内容加密协商 RSA/AES → 视频初始化 → 视频流 → 反向触控）。
 *
 * <p>协议依据：OPPO CarLife+ 组件 8.6.8 反编译 + OcarPlay 车载端实现。
 * 关键点：
 * <ul>
 *   <li>七个通道 = 七个 TCP 端口，本端是客户端（车机），手机端（Car+ 内的 CarLife 组件）监听；</li>
 *   <li>8 字节头（CMD/TOUCH/DATA）：u16 长度 | u16 保留 | u32 消息号；</li>
 *   <li>12 字节头（VIDEO/MEDIA/TTS/VR）：u32 长度 | u32 时间戳 | u32 消息号；</li>
 *   <li>加密协商后，CMD / TOUCH / VIDEO / MEDIA 的 body 都是 AES/ECB/PKCS5；帧头始终明文。</li>
 * </ul>
 */
public final class CarLifeLink {

    /** 全局日志出口（由 CarNineEngine 注入）。 */
    private static volatile java.util.function.Consumer<String> SINK;

    public static void setSink(java.util.function.Consumer<String> sink) {
        SINK = sink;
    }

    private static void d(String message) {
        java.util.function.Consumer<String> s = SINK;
        if (s != null) {
            s.accept(message);
        }
    }

    private static final String TAG = "CarLifeLink";

    // ------------------------------------------------------------------ 通道

    enum Channel {
        CMD(7240, 8),
        VIDEO(8240, 12),
        MEDIA(9240, 12),
        TTS(9241, 12),
        VR(9242, 12),
        TOUCH(9340, 8),
        DATA(9440, 8);

        final int port;
        final int headerSize;

        Channel(int port, int headerSize) {
            this.port = port;
            this.headerSize = headerSize;
        }

        boolean shortHeader() {
            return headerSize == 8;
        }
    }

    // ---------------------------------------------------------------- 消息号

    // 车机（本端）→ 手机
    static final int MSG_VERSION = 98305;              // {1:major, 2:minor}
    static final int MSG_RECEIVER_INFO = 98307;        // 车机品牌/型号/版本
    static final int MSG_VIDEO_INIT = 98311;           // {1:w, 2:h, 3:fps}
    static final int MSG_VIDEO_START = 98313;
    static final int MSG_RECEIVER_ID = 98343;          // {1:uuid}
    static final int MSG_PHONE_CHALLENGE = 98376;      // {1:"2.0;"+32hex}
    static final int MSG_VERIFIED_PHONE_RESULT = 98378;// {1:bool}
    static final int MSG_FEATURES = 98386;             // {1:n, 2:{1:key,2:value}}
    static final int MSG_RSA_PUBLIC_KEY = 98411;       // {1:base64(X509)}
    static final int MSG_AES_RECEIVED_ACK = 98413;     // 空 body（加密后 16 字节）
    static final int MSG_HU_AUTH_RESULT_ACK = 98380;   // 0x1804C 通道准入确认（空 body）

    // 手机 → 车机（本端）
    static final int MSG_MD_VERSION = 65538;           // {1:1} = 版本匹配
    static final int MSG_MD_INFO = 65540;              // {4:brand, 14:model, 20:sdk}
    static final int MSG_VIDEO_INIT_DONE = 65544;      // {1:w, 2:h, 3:fps}
    static final int MSG_MD_AUTHEN_RESPONSE = 65609;   // {1:proof}
    static final int MSG_MD_PHONE_ELIGIBLE = 65611;    // {1:bool}
    static final int MSG_MD_FEATURE_REQUEST = 65617;   // 0x10051 手机请求 HU 能力配置
    static final int MSG_MD_START_ENCRYPT = 65642;
    static final int MSG_MD_AES_KEY = 65644;           // {1:base64(RSA 密文)}
    static final int MSG_MD_ENCRYPT_READY = 65646;

    // 数据面
    static final int MSG_VIDEO_FRAME = 131073;         // 0x20001
    static final int MSG_TOUCH_DOWN = 425986;
    static final int MSG_TOUCH_UP = 425987;
    static final int MSG_TOUCH_MOVE = 425988;

    // --------------------------------------------------------------- 回调

    public interface Callback {
        /** 状态变化（用于 UI 显示）。 */
        void onState(String state);

        /** 手机端返回的实际画布尺寸与帧率。 */
        void onVideoInit(int width, int height, int fps);

        /** 一帧 H.264（Annex-B，已解密）。 */
        void onVideoFrame(byte[] data, long timestampSec);
        default void onAudioFormat(boolean navigation, int rate, int channels, int format) {}
        default void onAudioFrame(boolean navigation, byte[] data, boolean aac) {}
        default void onAudioStopped(boolean navigation, boolean pause) {}

        /** 会话结束（正常停止或出错）。 */
        void onClosed(String reason);
    }

    // --------------------------------------------------------------- 状态

    public interface CanvasResolver {
        /** 返回 {width, height, fps}；在收到手机端加密就绪、请求画布前调用，可短暂等待仪表协商尺寸。 */
        int[] resolve(int width, int height, int fps);
    }

    private final Callback callback;
    private final int reqWidth;
    private final int reqHeight;
    private final int reqFps;
    private volatile CanvasResolver canvasResolver;
    private volatile String receiverId = UUID.randomUUID().toString();
    private volatile String deviceModel = android.os.Build.MODEL;
    private volatile String btName = "CarWithin";
    private volatile String btAddress = "02:43:57:00:00:01";

    public void setCanvasResolver(CanvasResolver resolver) {
        this.canvasResolver = resolver;
    }

    /** 车机端标识；保持固定后 CarWith 会把横竖屏/分辨率设置稳定地保存到同一台“车机”下。 */
    public void setReceiverId(String id) {
        if (id != null && !id.trim().isEmpty()) {
            this.receiverId = id.trim();
        }
    }

    /**
     * 按输出车型声明独立的“车机”身份（型号名、蓝牙名、蓝牙地址）。
     *
     * <p>CarWith 的「我的车」按车机身份分别保存竖屏显示与分辨率：若天鹰 TA150 与雅迪共用同一身份，
     * 两者会互相覆盖成同一个全局设置（竖屏 ↔ 横屏冲突）。这里按车型生成稳定的合成蓝牙地址，
     * 让每台输出车型在 CarWith 里成为一台独立车辆。
     */
    public void setModelIdentity(String key, String label) {
        String safeKey = key == null || key.trim().isEmpty() ? "CarWithin" : key.trim();
        String safeLabel = label == null || label.trim().isEmpty() ? "CarWithin" : label.trim();
        this.deviceModel = safeLabel;
        this.btName = safeLabel;
        this.btAddress = syntheticBtAddress(safeKey);
    }

    private static String syntheticBtAddress(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(("CarWithin-HU-" + key).getBytes(StandardCharsets.UTF_8));
            return String.format(Locale.US, "02:43:57:%02X:%02X:%02X",
                    digest[0] & 0xFF, digest[1] & 0xFF, digest[2] & 0xFF);
        } catch (Exception e) {
            return "02:43:57:00:00:01";
        }
    }

    private final Map<Channel, Socket> sockets = new java.util.concurrent.ConcurrentHashMap<>();
    private final Object writeLock = new Object();

    private volatile boolean running;
    private volatile boolean closed;

    // 握手状态
    private volatile boolean versionMatched;
    private volatile boolean mdInfoSeen;
    private volatile boolean challengeIssued;
    private volatile boolean phoneVerified;
    private volatile boolean eligible = true;
    private volatile boolean encryptionAsked;
    private volatile boolean aesAckSent;
    private volatile boolean mdEncryptReady;
    private volatile boolean featureRequested;
    private volatile boolean featuresSent;
    private volatile boolean videoInitSent;
    private volatile boolean videoStarted;
    private String mdBrand = "";
    private String mdModel = "";
    private String mdSdk = "";
    private String challengeHex = "";
    private KeyPair rsaKeyPair;
    private byte[] aesKey;
    private volatile boolean encryptionOn;

    private volatile int canvasWidth;
    private volatile int canvasHeight;
    private volatile int canvasFps;

    private final java.util.ArrayDeque<int[]> touchQueue = new java.util.ArrayDeque<>();
    private volatile boolean touchThreadStarted;
    private volatile String lastStep = "刚连上";
    private int cmdLogCount;
    /** Protocol traits of the phone-side host; the defaults keep the OPPO-verified 4.0 behaviour. */
    private int protocolMinor;
    private boolean deferredChannels;
    private boolean officialDeviceInfo;
    private volatile boolean cmdLoopStarted;
    private volatile boolean versionSent;
    /**
     * Bumped whenever the current set of sockets is abandoned (failed attempt, teardown). Reader
     * threads capture it and exit quietly when it no longer matches, so a socket closed by a retry
     * can never be reported as "the session died".
     */
    private static final long CHANNEL_WAIT_MS = 2000L;
    private volatile int generation;
    private final AtomicLong videoBytes = new AtomicLong();
    private final AtomicLong videoFrames = new AtomicLong();

    public CarLifeLink(Callback callback, int width, int height, int fps) {
        this.callback = callback;
        this.reqWidth = width;
        this.reqHeight = height;
        this.reqFps = fps;
    }

    /**
     * Applies the host's protocol traits (see {@code LocalCarLifeHost}).
     *
     * <p>Xiaomi CarWith negotiates CarLife 4.1 and keeps VIDEO..DATA closed until it has seen the HU
     * version, so the version handshake has to run while CMD is the only open channel. OPPO Car+
     * opens all seven ports up front and negotiates 4.0.
     */
    public void configureHost(int protocolMinor, boolean deferredChannels, boolean officialDeviceInfo) {
        this.protocolMinor = protocolMinor;
        this.deferredChannels = deferredChannels;
        this.officialDeviceInfo = officialDeviceInfo;
    }

    public int getCanvasWidth() {
        return canvasWidth;
    }

    public int getCanvasHeight() {
        return canvasHeight;
    }

    public long getVideoBytes() {
        return videoBytes.get();
    }

    public long getVideoFrames() {
        return videoFrames.get();
    }

    public boolean isClosed() {
        return closed;
    }

    public boolean isVideoStarted() {
        return videoStarted;
    }

    public boolean isEncryptionOn() {
        return encryptionOn;
    }

    /**
     * 请求手机重新出一个关键帧：重复发送 HU_VIDEO_START。
     *
     * <p>CarLife 协议没有单独的关键帧请求消息，但官方车机在开始推流时会发 98313；
     * 重复一次是代价最低的试探（手机不支持时只会忽略）。失败不影响现有流。
     */
    public boolean requestKeyframe() {
        if (closed || !videoStarted) {
            return false;
        }
        try {
            sendCmd(MSG_VIDEO_START, new byte[0]);
            d("已请求关键帧（重发 HU_VIDEO_START）");
            return true;
        } catch (Exception e) {
            d("请求关键帧失败: " + e.getMessage());
            return false;
        }
    }

    // ------------------------------------------------------------ 连接

    /** 依次连接 7 个端口；在 {@code deadlineMs} 之前不断重试（手机端可能还在启动）。 */
    public void connect(long deadlineMs) {
        running = true;
        long deadline = System.nanoTime() + deadlineMs * 1_000_000L;
        int attempt = 0;
        InetAddress loopback;
        try {
            loopback = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        } catch (Exception e) {
            close("无效的回环地址: " + e);
            return;
        }

        while (running && !closed) {
            attempt++;
            try {
                abandonAttempt();
                Socket cmd = open(loopback, Channel.CMD, deadline, 500);
                install(Channel.CMD, cmd);
                if (deferredChannels) {
                    // CarWith keeps the media channels closed until it receives the HU version, so the
                    // negotiation has to happen before opening them (otherwise this deadlocks until
                    // the connect deadline).
                    sendVersion();
                    startCmdLoop();
                    openRemaining(loopback, deadline);
                } else {
                    for (Channel ch : Channel.values()) {
                        if (ch == Channel.CMD) {
                            continue;
                        }
                        install(ch, open(loopback, ch, deadline, 800));
                    }
                }
                state("七个通道全部连通");
                d("七个通道全部连通（第 " + attempt + " 次尝试）");
                startThreads();
                return;
            } catch (SocketTimeoutException e) {
                abandonAttempt();
                if (System.nanoTime() > deadline) {
                    state("等待手机端监听超时");
                    d("等待 127.0.0.1 端口超时（" + deadlineMs + "ms）");
                    close("等待手机端监听超时");
                    return;
                }
            } catch (ConnectException e) {
                abandonAttempt();
                if (attempt == 1 || attempt % 5 == 0) {
                    state("等待手机端监听（第 " + attempt + " 次尝试）");
                    d("端口未监听，重试中：第 " + attempt + " 次");
                }
                sleep(400);
            } catch (IOException e) {
                abandonAttempt();
                d("连接异常：" + e);
                sleep(400);
            }
        }
    }

    private synchronized void install(Channel channel, Socket socket) throws IOException {
        if (closed) {
            socket.close();
            throw new IOException("会话已停止");
        }
        sockets.put(channel, socket);
    }

    private Socket open(InetAddress addr, Channel ch, long deadline, int wantMs) throws IOException {
        int budget = budget(deadline, wantMs);
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(addr, ch.port), budget);
        } catch (IOException e) {
            s.close();
            throw e;
        }
        s.setTcpNoDelay(true);
        d("已连接 " + ch + " 端口 " + ch.port);
        return s;
    }

    private static int budget(long deadline, int wantMs) throws SocketTimeoutException {
        long left = (deadline - System.nanoTime()) / 1_000_000L;
        if (left <= 0) {
            throw new SocketTimeoutException("deadline");
        }
        return (int) Math.min(wantMs, left);
    }

    private void startThreads() {
        startCmdLoop();
        int gen = generation;
        daemon("carlife-video", () -> readLoop(Channel.VIDEO, sockets.get(Channel.VIDEO), gen));
        for (Channel ch : new Channel[]{Channel.MEDIA, Channel.TTS, Channel.VR, Channel.DATA}) {
            daemon("carlife-" + ch.name().toLowerCase(), () -> readLoop(ch, sockets.get(ch), gen));
        }
        // 车机先发版本协商（延后开通道的路径已经提前发过，不能重发：重复协商会被对端当成异常）
        if (!versionSent) {
            daemon("carlife-hello", () -> {
                sleep(120);
                try {
                    sendVersion();
                } catch (IOException e) {
                    d("发送版本协商失败：" + e);
                }
            });
        }
    }

    private void startCmdLoop() {
        if (cmdLoopStarted) {
            return;
        }
        cmdLoopStarted = true;
        int gen = generation;
        Socket socket = sockets.get(Channel.CMD);
        daemon("carlife-cmd", () -> readLoop(Channel.CMD, socket, gen));
    }

    /** Head-unit version negotiation, sent at most once per connection attempt. */
    private void sendVersion() throws IOException {
        if (versionSent) {
            return;
        }
        versionSent = true;
        sendCmd(MSG_VERSION, new Proto.Writer().int32(1, 4).int32(2, protocolMinor).toByteArray());
    }

    /** Opens VIDEO..DATA, waiting for a host that only exposes them after the version handshake. */
    /**
     * Opens VIDEO..TOUCH/DATA after the version handshake.
     *
     * <p>Each channel gets its own bounded wait ({@link #CHANNEL_WAIT_MS}). A channel that does not
     * appear within that window makes the current attempt fail with an {@link IOException}, so the
     * connect loop can abandon it and retry with fresh sockets; waiting for the overall deadline
     * instead would turn a recoverable half-open attempt into a session timeout.
     */
    private void openRemaining(InetAddress addr, long deadline) throws IOException {
        for (Channel ch : Channel.values()) {
            if (ch == Channel.CMD) {
                continue;
            }
            long channelDeadline = Math.min(deadline, System.nanoTime() + CHANNEL_WAIT_MS * 1_000_000L);
            boolean announced = false;
            while (true) {
                if (!running || closed) {
                    throw new IOException("会话已停止");
                }
                try {
                    install(ch, open(addr, ch, channelDeadline, 500));
                    break;
                } catch (SocketTimeoutException e) {
                    if (System.nanoTime() >= deadline) {
                        throw e;
                    }
                    throw new IOException("等待手机开通 " + ch + " 通道超时（" + CHANNEL_WAIT_MS + "ms）");
                } catch (ConnectException e) {
                    if (!announced) {
                        announced = true;
                        state("等待手机开放 " + ch + " 通道");
                    }
                    sleep(300);
                }
            }
        }
    }

    static String nameOf(int id) {
        switch (id) {
            case MSG_MD_VERSION: return "MD_VERSION";
            case MSG_MD_INFO: return "MD_INFO";
            case MSG_MD_PHONE_ELIGIBLE: return "MD_PHONE_ELIGIBLE";
            case MSG_MD_FEATURE_REQUEST: return "MD_FEATURE_CONFIG_REQUEST";
            case MSG_MD_AUTHEN_RESPONSE: return "MD_AUTHEN_RESPONSE";
            case MSG_MD_START_ENCRYPT: return "MD_RSA_PUBLIC_KEY_REQ";
            case MSG_MD_AES_KEY: return "MD_AES_KEY";
            case MSG_MD_ENCRYPT_READY: return "MD_ENCRYPT_READY";
            case MSG_VIDEO_INIT_DONE: return "MD_VIDEO_INIT_DONE";
            case MSG_VIDEO_FRAME: return "VIDEO_FRAME";
            case MSG_VERSION: return "HU_VERSION";
            case MSG_RECEIVER_INFO: return "HU_RECEIVER_INFO";
            case MSG_VIDEO_INIT: return "HU_VIDEO_INIT";
            case MSG_VIDEO_START: return "HU_VIDEO_START";
            case MSG_RECEIVER_ID: return "HU_RECEIVER_ID";
            case MSG_PHONE_CHALLENGE: return "HU_PHONE_CHALLENGE";
            case MSG_VERIFIED_PHONE_RESULT: return "HU_VERIFIED_PHONE_RESULT";
            case MSG_FEATURES: return "HU_FEATURES";
            case MSG_RSA_PUBLIC_KEY: return "HU_RSA_PUBLIC_KEY";
            case MSG_AES_RECEIVED_ACK: return "HU_AES_RECEIVED_ACK";
            default: return "0x" + Integer.toHexString(id);
        }
    }

    private static void daemon(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------ 读循环

    private void readLoop(Channel ch, Socket socket, int attemptGeneration) {
        if (socket == null) {
            return;
        }
        String why = "手机端关闭了" + ch + "通道";
        try (InputStream in = socket.getInputStream()) {
            while (running && !closed && attemptGeneration == generation) {
                Frame f = readFrame(in, ch);
                if (f == null) {
                    break;
                }
                if (ch == Channel.CMD) {
                    synchronized (this) {
                        if (closed || attemptGeneration != generation) {
                            return;
                        }
                        dispatch(f);
                    }
                } else {
                    dispatch(f);
                }
            }
        } catch (java.net.SocketException e) {
            why = ch + " 通道被本端关闭（" + e.getMessage() + "）";
        } catch (Exception e) {
            why = ch + " 通道异常：" + e;
        }
        synchronized (this) {
            if (closed || attemptGeneration != generation) {
                return;
            }
            d("通道结束：" + why);
            if (ch == Channel.VIDEO) {
                close("视频通道断开：" + why);
                return;
            }
            if (ch == Channel.CMD) {
                close(why + "（最后一步：" + lastStep + "）");
            }
        }
    }

    private void dispatch(Frame f) throws Exception {
        switch (f.channel) {
            case CMD:
                onCmd(f.messageId, f.body);
                break;
            case VIDEO: {
                if (!videoStarted || f.messageId != MSG_VIDEO_FRAME) {
                    return;
                }
                byte[] body = f.body;
                if (encryptionOn && body.length > 0) {
                    body = tryDecrypt(body, "VIDEO");
                }
                if (body.length == 0) {
                    return;
                }
                long n = videoFrames.incrementAndGet();
                long total = videoBytes.addAndGet(body.length);
                if (n <= 3) {
                    d("视频帧 #" + n + " 字节=" + body.length + " 累计=" + total
                            + " 加密=" + encryptionOn);
                }
                callback.onVideoFrame(body, f.timestamp);
                break;
            }
            case MEDIA:
            case TTS:
                onAudio(f);
                break;
            case VR:
            case DATA:
                break;
            default:
                break;
        }
    }

    private final java.util.Set<Integer> observedAudioFrames =
        java.util.concurrent.ConcurrentHashMap.newKeySet();

    private void onAudio(Frame frame) {
        boolean navigation = frame.channel == Channel.TTS;
        int id = frame.messageId;
        if (observedAudioFrames.size() < 16 && observedAudioFrames.add(id)) {
            android.util.Log.i("CarWithinAudio", "CarLife " + frame.channel + " 消息 0x"
                + Integer.toHexString(id) + "，载荷 " + frame.body.length + " 字节");
        }
        if (id == 0x00030002 || id == 0x00030003 || id == 0x00040002) {
            callback.onAudioStopped(navigation, id == 0x00030003);
            return;
        }
        if (id != 0x00030001 && id != 0x00040001 && id != 0x00030006 &&
            id != 0x00030007 && id != 0x00040003 && id != 0x00040004) return;
        byte[] body = frame.body;
        if (body.length == 0) return;
        // vivo Jovi InCar also encrypts TTS; tryDecrypt keeps the plaintext when it is not encrypted.
        if (encryptionOn && body.length % 16 == 0) body = tryDecrypt(body, navigation ? "TTS" : "MEDIA");
        try {
            if (id == 0x00030001 || id == 0x00040001) {
                callback.onAudioFormat(navigation, Proto.Reader.intField(body, 1, 0),
                    Proto.Reader.intField(body, 2, 0), Proto.Reader.intField(body, 3, 0));
            } else {
                callback.onAudioFrame(navigation, body, id == 0x00030007 || id == 0x00040004);
            }
        } catch (RuntimeException error) {
            d("忽略无效音频数据：" + error.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------ 控制面

    private void onCmd(int id, byte[] body) throws Exception {
        if (cmdLogCount < 60) {
            cmdLogCount++;
            d("← CMD " + id + " (" + nameOf(id) + ") 长度=" + body.length
                    + (encryptionOn ? " 已加密" : ""));
        }
        if (encryptionOn && body.length > 0) {
            body = tryDecrypt(body, "CMD 0x" + Integer.toHexString(id));
        }
        switch (id) {
            case MSG_MD_VERSION: {
                lastStep = "版本协商";
                int v = Proto.Reader.intField(body, 1, 0);
                versionMatched = (v == 1);
                state("版本协商：" + (versionMatched ? "匹配" : "不匹配(" + v + ")"));
                maybeChallenge();
                break;
            }
            case MSG_MD_INFO: {
                lastStep = "手机信息";
                if (mdInfoSeen) {
                    return;
                }
                mdInfoSeen = true;
                mdBrand = nullToEmpty(Proto.Reader.strField(body, 4));
                mdModel = nullToEmpty(Proto.Reader.strField(body, 14));
                mdSdk = nullToEmpty(Proto.Reader.strField(body, 20));
                d("手机信息 brand=" + mdBrand + " model=" + mdModel + " sdk=" + mdSdk);
                maybeChallenge();
                break;
            }
            case MSG_MD_AUTHEN_RESPONSE: {
                lastStep = "身份证明";
                String proof = Proto.Reader.strField(body, 1);
                if (proof == null || proof.isEmpty()) {
                    throw new IOException("手机端证明为空");
                }
                if (!challengeIssued) {
                    throw new IOException("未发送挑战就收到证明");
                }
                boolean ok = expectedProof(mdBrand, mdModel, mdSdk, challengeHex).equalsIgnoreCase(proof);
                phoneVerified = ok;
                state("手机身份证明：" + (ok ? "通过" : "失败"));
                d("proof 校验 " + (ok ? "通过" : "失败"));
                sendCmd(MSG_VERIFIED_PHONE_RESULT, new Proto.Writer().bool(1, ok).toByteArray());
                if (!ok) {
                    close("手机身份证明校验失败");
                    return;
                }
                sendCmd(MSG_RECEIVER_INFO, receiverInfo());
                sendCmd(MSG_RECEIVER_ID, new Proto.Writer()
                        .str(1, officialDeviceInfo ? receiverId : UUID.randomUUID().toString()).toByteArray());
                // 身份证明通过后立即主动声明能力配置（CarWith 4.x 依赖它才继续加密握手）；
                // 若之后手机还会发 0x10051 请求，则再应答一次。
                askContentEncryption();
                break;
            }
            case MSG_MD_PHONE_ELIGIBLE: {
                lastStep = "通道准入";
                if (officialDeviceInfo) {
                    // CarWith 4.1：0x1004B 是通道准入结果（{1:1}），必须回 0x1804C 确认，
                    // 否则 CarWith 不会继续发 0x10051 能力请求，也就不会应用 DISABLE_RESOLUTION_OPTION。
                    int admitted = Proto.Reader.intField(body, 1, 0);
                    eligible = admitted == 1;
                    state("通道准入：" + (eligible ? "通过" : "被拒绝"));
                    if (!eligible) {
                        close("手机端拒绝本次会话");
                        break;
                    }
                    sendCmd(MSG_HU_AUTH_RESULT_ACK, new byte[0]);
                } else {
                    eligible = Proto.Reader.boolField(body, 1);
                    state("手机资格：" + (eligible ? "通过" : "被拒绝"));
                    if (!eligible) {
                        close("手机端拒绝本次会话");
                    }
                }
                break;
            }
            case MSG_MD_FEATURE_REQUEST: {
                lastStep = "能力协商";
                boolean firstRequest = !featureRequested;
                featureRequested = true;
                d("手机请求能力配置 (0x10051)");
                // 身份证明通过后已主动声明过一次，但 CarWith 只认收到 0x10051 请求后的能力响应：
                // 这里必须再回一次，否则 DISABLE_RESOLUTION_OPTION 不生效，画布仍按全局分辨率缩放。
                if (officialDeviceInfo && phoneVerified && (firstRequest || !featuresSent)) askContentEncryption();
                break;
            }
            // 注：能力声明不能延迟到收到 0x10051 之后——实测 CarWith 若收不到 HU_FEATURES 会停住，
            // 连加密握手都不会继续，因此身份证明通过后仍保持主动告知。
            case MSG_MD_START_ENCRYPT: {
                lastStep = "RSA 公钥";
                if (!phoneVerified || !eligible || encryptionAsked || rsaKeyPair != null || mdEncryptReady) {
                    return;
                }
                encryptionAsked = true;
                // 兜底：CarWith 没来得及发 0x10051 就请求加密时，也要先把能力配置发出去。
                if (officialDeviceInfo && !featuresSent) askContentEncryption();
                KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
                kpg.initialize(2048);
                rsaKeyPair = kpg.generateKeyPair();
                java.util.Base64.Encoder enc = java.util.Base64.getEncoder();
                sendCmd(MSG_RSA_PUBLIC_KEY, new Proto.Writer()
                        .str(1, enc.encodeToString(rsaKeyPair.getPublic().getEncoded()))
                        .toByteArray());
                state("已发送 RSA-2048 公钥");
                break;
            }
            case MSG_MD_AES_KEY: {
                lastStep = "AES 密钥";
                String wrapped = Proto.Reader.strField(body, 1);
                if (rsaKeyPair == null || wrapped == null) {
                    throw new IOException("缺少协商后的 AES 密钥");
                }
                byte[] cipherText = java.util.Base64.getDecoder().decode(wrapped);
                if (cipherText.length != 256) {
                    throw new IOException("RSA 密文长度异常: " + cipherText.length);
                }
                Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                rsa.init(Cipher.DECRYPT_MODE, rsaKeyPair.getPrivate());
                byte[] key = rsa.doFinal(cipherText);
                if (key.length != 16 && key.length != 24 && key.length != 32) {
                    throw new IOException("AES 密钥长度异常: " + key.length);
                }
                aesKey = key;
                encryptionOn = true;
                rsaKeyPair = null;
                sendCmd(MSG_AES_RECEIVED_ACK, new byte[0]);
                aesAckSent = true;
                state("AES-" + (key.length * 8) + " 已协商，控制与视频已加密");
                d("AES-" + (key.length * 8) + " 密钥已安装");
                break;
            }
            case MSG_MD_ENCRYPT_READY: {
                lastStep = "请求画布";
                if (body.length != 0 || !aesAckSent || mdEncryptReady) {
                    return;
                }
                mdEncryptReady = true;
                videoInitSent = true;
                int initWidth = reqWidth, initHeight = reqHeight, initFps = reqFps;
                CanvasResolver resolver = canvasResolver;
                if (resolver != null) {
                    try {
                        int[] resolved = resolver.resolve(reqWidth, reqHeight, reqFps);
                        if (resolved != null && resolved.length >= 3 &&
                                resolved[0] >= 16 && resolved[1] >= 16 && resolved[2] > 0) {
                            initWidth = resolved[0];
                            initHeight = resolved[1];
                            initFps = resolved[2];
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
                sendCmd(MSG_VIDEO_INIT, new Proto.Writer()
                        .int32(1, initWidth).int32(2, initHeight).int32(3, initFps).toByteArray());
                state("请求画布 " + initWidth + "x" + initHeight + "@" + initFps);
                break;
            }
            case MSG_VIDEO_INIT_DONE: {
                lastStep = "开始推流";
                int w = Proto.Reader.intField(body, 1, 0);
                int h = Proto.Reader.intField(body, 2, 0);
                int f = Proto.Reader.intField(body, 3, 0);
                if (w <= 0 || h <= 0 || f <= 0 || w > 4096 || h > 4096 || f > 240) {
                    throw new IOException("无效的视频参数 " + w + "x" + h + "@" + f);
                }
                canvasWidth = w;
                canvasHeight = h;
                canvasFps = f;
                state("画布 " + w + "x" + h + " @" + f + "fps");
                d("VIDEO_INIT_DONE " + w + "x" + h + "@" + f);
                callback.onVideoInit(w, h, f);
                if (!videoStarted && mdEncryptReady) {
                    videoStarted = true;
                    sendCmd(MSG_VIDEO_START, new byte[0]);
                    state("已请求开始推流");
                }
                break;
            }
            default:
                d("收到未处理消息 0x"
                        + Integer.toHexString(id) + " body=" + body.length);
                break;
        }
    }

    private void maybeChallenge() {
        if (challengeIssued || !versionMatched || !mdInfoSeen) {
            return;
        }
        try {
            byte[] rnd = new byte[16];
            new SecureRandom().nextBytes(rnd);
            StringBuilder sb = new StringBuilder(32);
            for (byte b : rnd) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            challengeHex = sb.toString();
            challengeIssued = true;
            sendCmd(MSG_PHONE_CHALLENGE, new Proto.Writer().str(1, "2.0;" + challengeHex).toByteArray());
            state("已发送手机身份挑战");
            d("已发送手机身份挑战");
        } catch (IOException e) {
            d("发送挑战失败：" + e);
        }
    }

    private boolean exactCanvas;

    /** Independent of the device-info dialect. Baidu otherwise maps custom sizes to 16:9. */
    public void preferExactCanvas() {
        exactCanvas = true;
    }

    private void askContentEncryption() {
        try {
            Proto.Writer feature = new Proto.Writer().str(1, "CONTENT_ENCRYPTION").int32(2, 1);
            // 与 HyperCar 一致：本应用不采集车机麦克风，VOICE_MIC=1 表示不用车机麦。
            Proto.Writer voiceMic = officialDeviceInfo
                    ? new Proto.Writer().str(1, "VOICE_MIC").int32(2, 1)
                    : null;
            // CarWith keeps its own resolution policy unless it is told to disable it; without this the
            // canvas asked for in 0x18007 can come back with a different height (1024×608 → 1024×576).
            Proto.Writer resolution = officialDeviceInfo || exactCanvas
                    ? new Proto.Writer().str(1, "DISABLE_RESOLUTION_OPTION").int32(2, 1)
                    : null;
            int count = 1 + (voiceMic == null ? 0 : 1) + (resolution == null ? 0 : 1);
            Proto.Writer body = new Proto.Writer().int32(1, count)
                    .message(2, feature.toByteArray());
            if (voiceMic != null) {
                body.message(2, voiceMic.toByteArray());
            }
            if (resolution != null) {
                body.message(2, resolution.toByteArray());
            }
            sendCmd(MSG_FEATURES, body.toByteArray());
            if (featuresSent) {
                d("已按手机请求重发能力配置");
            } else {
                featuresSent = true;
                state(resolution == null ? "已声明内容加密能力" : "已声明内容加密与固定分辨率能力");
            }
        } catch (IOException e) {
            d("发送能力声明失败：" + e);
        }
    }

    /**
     * HU 设备信息（0x18003）。旧格式字段含义与官方 CarlifeDeviceInfo 不一致，但 OPPO Car+ 不校验；
     * CarWith 会读官方字段号，因此仅在 officialDeviceInfo 的宿主上发送官方布局。
     */
    private byte[] receiverInfo() {
        if (!officialDeviceInfo) {
            return new Proto.Writer()
                    .str(1, "Android")
                    .str(2, android.os.Build.MANUFACTURER)
                    .str(3, android.os.Build.MODEL)
                    .str(4, String.valueOf(android.os.Build.VERSION.SDK_INT))
                    .str(5, "CarLocal")
                    .toByteArray();
        }
        return new Proto.Writer()
                .str(1, "Android")
                .str(2, android.os.Build.BOARD)
                .str(3, android.os.Build.BOOTLOADER)
                .str(4, android.os.Build.BRAND)
                .str(5, android.os.Build.CPU_ABI)
                .str(6, android.os.Build.CPU_ABI2)
                .str(7, android.os.Build.DEVICE)
                .str(8, android.os.Build.DISPLAY)
                .str(9, android.os.Build.FINGERPRINT)
                .str(10, android.os.Build.HARDWARE)
                .str(11, android.os.Build.HOST)
                .str(12, "carlocal")
                .str(13, "CarWithin")
                .str(14, deviceModel)
                .str(15, android.os.Build.PRODUCT)
                .str(19, android.os.Build.VERSION.RELEASE)
                .str(23, btAddress)
                .str(24, btName)
                .toByteArray();
    }

    /** 手机端证明：lower_hex(MD5("CARLIFE" + brand + model + sdk + challengeHex))。 */
    private static String expectedProof(String brand, String model, String sdk, String challengeHex)
            throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        md.update("CARLIFE".getBytes(StandardCharsets.US_ASCII));
        md.update(brand.getBytes(StandardCharsets.UTF_8));
        md.update(model.getBytes(StandardCharsets.UTF_8));
        md.update(sdk.getBytes(StandardCharsets.UTF_8));
        md.update(challengeHex.getBytes(StandardCharsets.UTF_8));
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(32);
        for (byte b : digest) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private void sendCmd(int messageId, byte[] body) throws IOException {
        byte[] wire = encryptionOn ? aesOrThrow(Cipher.ENCRYPT_MODE, body) : body;
        writeFrame(Channel.CMD, messageId, wire);
        d("TX CMD 0x" + Integer.toHexString(messageId)
                + " body=" + wire.length + " 加密=" + encryptionOn);
    }

    // ------------------------------------------------------------ 触控

    /**
     * 回传触控；坐标以手机返回的画布像素为单位。
     * 可以从 UI 线程调用：真正的 socket 写由 carlife-touch 线程执行（否则会抛 NetworkOnMainThreadException）。
     */
    public boolean touch(int action, int x, int y) {
        if (closed || !videoStarted) {
            return false;
        }
        int messageId;
        if (action == android.view.MotionEvent.ACTION_DOWN) {
            messageId = MSG_TOUCH_DOWN;
        } else if (action == android.view.MotionEvent.ACTION_UP) {
            messageId = MSG_TOUCH_UP;
        } else {
            messageId = MSG_TOUCH_MOVE;
        }
        int cw = Math.max(1, canvasWidth);
        int chh = Math.max(1, canvasHeight);
        int px = Math.max(0, Math.min(cw - 1, x));
        int py = Math.max(0, Math.min(chh - 1, y));
        synchronized (touchQueue) {
            if (messageId == MSG_TOUCH_MOVE && touchQueue.size() > 8) {
                return true; // 手势跟手优先：积压时丢弃过时的 MOVE
            }
            touchQueue.add(new int[]{messageId, px, py});
            ensureTouchThread();
            touchQueue.notifyAll();
        }
        return true;
    }

    // CarlifeCarHardKeyCode is a single protobuf int on the existing encrypted touch channel.
    private static final int MSG_HARD_KEY = 0x68008;
    public boolean dashboardKey(int code) {
        if (closed || !videoStarted) return false;
        synchronized (touchQueue) {
            if (touchQueue.size() >= 12) return false;
            touchQueue.add(new int[]{MSG_HARD_KEY,code});
            ensureTouchThread();
            touchQueue.notifyAll();
        }
        return true;
    }

    private void ensureTouchThread() {
        if (touchThreadStarted) {
            return;
        }
        touchThreadStarted = true;
        daemon("carlife-touch", () -> {
            while (running && !closed) {
                int[] cmd;
                synchronized (touchQueue) {
                    if (touchQueue.isEmpty()) {
                        try {
                            touchQueue.wait(200);
                        } catch (InterruptedException ignored) {
                        }
                        continue;
                    }
                    cmd = touchQueue.poll();
                }
                try {
                    Proto.Writer fields = new Proto.Writer().int32(1, cmd[1]);
                    if (cmd[0] != MSG_HARD_KEY) fields.int32(2,cmd[2]);
                    byte[] body = fields.toByteArray();
                    byte[] wire = encryptionOn ? aesOrThrow(Cipher.ENCRYPT_MODE, body) : body;
                    writeFrame(Channel.TOUCH, cmd[0], wire);
                } catch (Exception e) {
                    d("触控发送失败：" + e);
                }
            }
        });
    }

    // ------------------------------------------------------------ 帧收发

    private static final class Frame {
        final Channel channel;
        final int messageId;
        final int timestamp;
        final int reserved;
        final byte[] body;

        Frame(Channel channel, int messageId, int timestamp, int reserved, byte[] body) {
            this.channel = channel;
            this.messageId = messageId;
            this.timestamp = timestamp;
            this.reserved = reserved;
            this.body = body;
        }
    }

    private Frame readFrame(InputStream in, Channel ch) throws IOException {
        byte[] head = new byte[ch.headerSize];
        int first = in.read();
        if (first < 0) {
            return null;
        }
        head[0] = (byte) first;
        readFully(in, head, 1, ch.headerSize - 1);

        int bodyLen;
        int timestamp = 0;
        int reserved = 0;
        int messageId;
        if (ch.shortHeader()) {
            bodyLen = ((head[0] & 0xFF) << 8) | (head[1] & 0xFF);
            reserved = ((head[2] & 0xFF) << 8) | (head[3] & 0xFF);
            messageId = ((head[4] & 0xFF) << 24) | ((head[5] & 0xFF) << 16)
                    | ((head[6] & 0xFF) << 8) | (head[7] & 0xFF);
        } else {
            bodyLen = ((head[0] & 0xFF) << 24) | ((head[1] & 0xFF) << 16)
                    | ((head[2] & 0xFF) << 8) | (head[3] & 0xFF);
            timestamp = ((head[4] & 0xFF) << 24) | ((head[5] & 0xFF) << 16)
                    | ((head[6] & 0xFF) << 8) | (head[7] & 0xFF);
            messageId = ((head[8] & 0xFF) << 24) | ((head[9] & 0xFF) << 16)
                    | ((head[10] & 0xFF) << 8) | (head[11] & 0xFF);
        }

        int limit = ch.shortHeader() ? 32767 : 2 * 1024 * 1024;
        if (bodyLen < 0 || bodyLen > limit) {
            throw new IOException("帧长度异常 " + bodyLen + " (通道 " + ch + ")");
        }
        byte[] body = new byte[bodyLen];
        if (bodyLen > 0) {
            readFully(in, body, 0, bodyLen);
        }
        return new Frame(ch, messageId, timestamp, reserved, body);
    }

    private void writeFrame(Channel ch, int messageId, byte[] body) throws IOException {
        Socket s = sockets.get(ch);
        if (s == null || !s.isConnected()) {
            throw new IOException("通道未连接 " + ch);
        }
        int limit = ch.shortHeader() ? 32767 : 2 * 1024 * 1024;
        if (body.length > limit) {
            throw new IOException("帧超长 " + body.length);
        }
        byte[] head = new byte[ch.headerSize];
        if (ch.shortHeader()) {
            head[0] = (byte) ((body.length >>> 8) & 0xFF);
            head[1] = (byte) (body.length & 0xFF);
            head[2] = 0;
            head[3] = 0;
            int2(head, 4, messageId);
        } else {
            int2(head, 0, body.length);
            int2(head, 4, (int) (System.currentTimeMillis() / 1000));
            int2(head, 8, messageId);
        }
        synchronized (writeLock) {
            OutputStream out = s.getOutputStream();
            out.write(head);
            out.write(body);
            out.flush();
        }
    }

    private static void readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        int read = 0;
        while (read < len) {
            int r = in.read(buf, off + read, len - read);
            if (r < 0) {
                throw new EOFException("帧被截断");
            }
            read += r;
        }
    }

    private static void int2(byte[] b, int off, int v) {
        b[off] = (byte) ((v >>> 24) & 0xFF);
        b[off + 1] = (byte) ((v >>> 16) & 0xFF);
        b[off + 2] = (byte) ((v >>> 8) & 0xFF);
        b[off + 3] = (byte) (v & 0xFF);
    }

    // ------------------------------------------------------------ 加密

    private int decryptFallbacks;

    /** 尝试解密；失败时按明文返回（对端可能未加密某些消息，需要容错）。 */
    private byte[] tryDecrypt(byte[] body, String what) {
        try {
            return aes(Cipher.DECRYPT_MODE, body);
        } catch (Exception e) {
            if (decryptFallbacks < 5) {
                decryptFallbacks++;
                d("解密失败，按明文处理：" + what + " 长度=" + body.length + " " + e);
            }
            return body;
        }
    }

    private byte[] aes(int mode, byte[] in) throws Exception {
        Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
        c.init(mode, new SecretKeySpec(aesKey, "AES"));
        return c.doFinal(in);
    }

    private byte[] aesOrThrow(int mode, byte[] in) throws IOException {
        try {
            return aes(mode, in);
        } catch (Exception e) {
            throw new IOException("AES " + (mode == Cipher.ENCRYPT_MODE ? "加密" : "解密") + "失败: " + e);
        }
    }

    // ------------------------------------------------------------ 生命周期

    public void stop() {
        close("已停止");
    }

    private synchronized void close(String reason) {
        if (closed) {
            return;
        }
        closed = true;
        running = false;
        generation++;
        closeSockets();
        d("会话结束：" + reason);
        callback.onClosed(reason);
    }

    /**
     * Drops the sockets of a failed attempt without ending the session. Readers notice the generation
     * change and return silently instead of calling {@link #close(String)} for the next attempt.
     */
    private synchronized void abandonAttempt() {
        if (closed) {
            return;
        }
        generation++;
        closeSockets();
        cmdLoopStarted = false;
        versionSent = false;
        versionMatched = false;
        mdInfoSeen = false;
        challengeIssued = false;
        phoneVerified = false;
        eligible = true;
        encryptionAsked = false;
        aesAckSent = false;
        mdEncryptReady = false;
        featureRequested = false;
        featuresSent = false;
        videoInitSent = false;
        videoStarted = false;
        mdBrand = "";
        mdModel = "";
        mdSdk = "";
        challengeHex = "";
        rsaKeyPair = null;
        aesKey = null;
        encryptionOn = false;
        canvasWidth = 0;
        canvasHeight = 0;
        canvasFps = 0;
        lastStep = "刚连上";
    }

    private void closeSockets() {
        for (Socket s : new ArrayList<>(sockets.values())) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        sockets.clear();
    }

    private void state(String s) {
        callback.onState(s);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    // ------------------------------------------------- 极简 protobuf（写）

    static final class Proto {
        private Proto() {}

        static final class Writer {
            private final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();

            private void varint(long v) {
                while ((v & ~0x7FL) != 0) {
                    out.write((int) ((v & 0x7F) | 0x80));
                    v >>>= 7;
                }
                out.write((int) v);
            }

            private void tag(int field, int wire) {
                varint(((long) field << 3) | wire);
            }

            Writer int32(int field, int v) {
                tag(field, 0);
                varint(v);
                return this;
            }

            Writer bool(int field, boolean v) {
                tag(field, 0);
                varint(v ? 1 : 0);
                return this;
            }

            Writer str(int field, String v) {
                byte[] b = v.getBytes(StandardCharsets.UTF_8);
                tag(field, 2);
                varint(b.length);
                out.write(b, 0, b.length);
                return this;
            }

            Writer message(int field, byte[] b) {
                tag(field, 2);
                varint(b.length);
                out.write(b, 0, b.length);
                return this;
            }

            byte[] toByteArray() {
                return out.toByteArray();
            }
        }

        static final class Reader {
            private Reader() {}

            static Map<Integer, List<Object>> all(byte[] b) {
                Map<Integer, List<Object>> map = new LinkedHashMap<>();
                int p = 0;
                while (p < b.length) {
                    long t = 0;
                    int shift = 0;
                    while (p < b.length) {
                        int x = b[p++] & 0xFF;
                        t |= (long) (x & 0x7F) << shift;
                        if ((x & 0x80) == 0) {
                            break;
                        }
                        shift += 7;
                    }
                    int field = (int) (t >>> 3);
                    int wire = (int) (t & 7);
                    Object value;
                    if (wire == 0) {
                        long v = 0;
                        int sh = 0;
                        while (p < b.length) {
                            int x = b[p++] & 0xFF;
                            v |= (long) (x & 0x7F) << sh;
                            if ((x & 0x80) == 0) {
                                break;
                            }
                            sh += 7;
                        }
                        value = v;
                    } else if (wire == 2) {
                        long len = 0;
                        int sh = 0;
                        while (p < b.length) {
                            int x = b[p++] & 0xFF;
                            len |= (long) (x & 0x7F) << sh;
                            if ((x & 0x80) == 0) {
                                break;
                            }
                            sh += 7;
                        }
                        int n = (int) Math.min(len, b.length - p);
                        byte[] r = new byte[n];
                        System.arraycopy(b, p, r, 0, n);
                        p += n;
                        value = r;
                    } else if (wire == 5) {
                        if (p + 4 > b.length) {
                            break;
                        }
                        p += 4;
                        value = 0L;
                    } else {
                        break;
                    }
                    map.computeIfAbsent(field, k -> new ArrayList<>()).add(value);
                }
                return map;
            }

            static int intField(byte[] b, int field, int def) {
                List<Object> l = all(b).get(field);
                if (l == null || l.isEmpty()) {
                    return def;
                }
                Object v = l.get(0);
                return v instanceof Long ? (int) (long) (Long) v : def;
            }

            static boolean boolField(byte[] b, int field) {
                return intField(b, field, 0) != 0;
            }

            static String strField(byte[] b, int field) {
                List<Object> l = all(b).get(field);
                if (l == null || l.isEmpty()) {
                    return null;
                }
                Object v = l.get(0);
                return v instanceof byte[] ? new String((byte[]) v, StandardCharsets.UTF_8) : null;
            }
        }
    }
}
