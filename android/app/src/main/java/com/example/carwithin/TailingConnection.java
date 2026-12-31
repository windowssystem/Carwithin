package com.example.carwithin;

import android.os.Build;
import android.util.Base64;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Cipher;

/** PXC Android TCP session for the supported Tailing and Zeeho displays. */
final class TailingConnection implements AutoCloseable {
    private final P2pController.Route route;
    private final MirrorSession.Listener listener;
    private final StreamProfile profile;
    private final LegacyPulls legacy;
    private final PxcTrace trace;
    private final List<Closeable> resources=new CopyOnWriteArrayList<>();
    private final ExecutorService threads=Executors.newCachedThreadPool();
    private final CountDownLatch identified=new CountDownLatch(1),videoArrived=new CountDownLatch(1),mediaStarted=new CountDownLatch(1);
    private String phoneId;
    private boolean videoPrefixSent;
    private volatile int easyConnFramesSent;
    private long lastRestore = -3000;

    synchronized boolean restorePage() {
        Socket control = reverseControl;
        long now = android.os.SystemClock.elapsedRealtime();
        if (closed || control == null || control.isClosed() || easyConnFramesSent == 0 ||
                profile.transport() != StreamProfile.Transport.NS125LA_TCP || now-lastRestore < 3000) return false;
        lastRestore = now;
        try {
            threads.execute(() -> {
                if (closed || reverseControl != control) return;
                try { sendControl(control,0x201d0,null); listener.log("已请求本田仪表切回投屏"); }
                catch (IOException e) { listener.log("本田仪表恢复请求失败"); }
            });
            return true;
        } catch (java.util.concurrent.RejectedExecutionException ignored) { return false; }
    }
    private final Set<String> controlCodes = new LinkedHashSet<>();
    private final Set<String> mediaCodes = new LinkedHashSet<>();
    private boolean summaryLogged;

    private synchronized void remember(Set<String> codes, int command) {
        if (codes.size() < 32) codes.add("0x" + Integer.toHexString(command));
    }

    private synchronized void logSummary() {
        if (summaryLogged || (controlCodes.isEmpty() && mediaCodes.isEmpty())) return;
        summaryLogged = true;
        listener.log("EasyConn 命令汇总 10922=" + controlCodes + " " + mediaPort() + "=" + mediaCodes);
    }

    boolean shouldReopen(Exception error) {
        if (!profile.retriesPxc() || easyConnFramesSent == 0) return false;
        // A worker closing the video socket can mask the original control/media error.
        Exception cause = failure != null ? failure : error;
        return cause instanceof EOFException || cause instanceof SocketTimeoutException || cause instanceof SocketException;
    }
    private final List<Socket> rcControls = new CopyOnWriteArrayList<>();
    private volatile Socket reverseControl;
    private boolean switchFrontPending;
    private String pendingSerialResult;
    private boolean logged10040;
    private boolean loggedHeartbeat;
    private boolean loggedP2cHeartbeatAck;
    private boolean loggedMediaHeartbeat;
    private boolean zeeho(){return profile.isZeeho();}
    private boolean qj550Es(){return profile.qj550Es();}
    private int videoPort(){return profile.zontes150D()?10710:10920;}
    private int mediaPort(){return profile.zontes150D()?10711:10921;}
    private volatile int mediaWidth,mediaHeight;
    int mediaWidth(){return mediaWidth;}
    int mediaHeight(){return mediaHeight;}
    private String brand(){return profile.easyConn()?"EasyConn":zeeho()?"极核":"台铃";}
    private volatile boolean closed;
    private volatile Socket video;
    private volatile IOException failure;
    private final android.content.Context context;
    private KeyPair keys;
    private volatile String instrumentIdentity;
    private volatile byte[] signedIdentity;
    TailingConnection(android.content.Context context,P2pController.Route route,StreamProfile profile,MirrorSession.Listener listener){this.context=context;this.route=route;this.profile=profile;this.listener=listener;
        trace = listener.pxcTrace();
        legacy = profile.legacyPxc() ? new LegacyPulls() : null;}
    private <T extends Closeable> T track(T c)throws IOException {
        resources.add(c);if(closed){c.close();throw new IOException(brand()+"会话已停止");}return c;
    }
    void start()throws Exception {
        loadIdentity();
        // All listeners must exist before announcing the phone to the instrument.
        for(int port:new int[]{10922,mediaPort(),videoPort()}) {
            ServerSocket server=track(new ServerSocket());server.setReuseAddress(true);
            try{server.bind(new InetSocketAddress(route.local(),port));}
            catch(BindException e){throw new IOException(brand()+" TCP "+port+"被占用，请退出官方App投屏后重试",e);}
            threads.execute(()->accept(server,port));
        }
        listener.stats(brand()+" Wi-Fi 已连接 · 正在协商投屏会话");
        EasyConnDiscovery.Endpoint advertised = null;
        if (profile.discoversEasyConn()) {
            advertised = EasyConnDiscovery.find(context, route);
            String model = profile.zontes175V() ? "175V" : "800NK";
            listener.log(model + (advertised == null ? " 未发现匹配服务，使用默认端口" : " 已发现当前仪表的 EasyConn 服务"));
        }
        boolean allowReverse = profile.hondaWake() || profile.nwt150Pro2025();
        for (int attempt=1; ; attempt++) {
            check();
            if (allowReverse && identified.getCount()==0) break;
            boolean useService = advertised != null && attempt <= 2;
            int port = useService ? advertised.getPort() : 10930;
            try (Socket s=outbound(port)) {
                String packageName=useService ? advertised.getPackageName() : profile.pxcPackage(context.getPackageName());
                s.getOutputStream().write(TailingProtocol.message(0x70000010,new JSONObject()
                    .put("phoneType",profile.zontes150D()?"iOS":"Android").put("packageName",packageName).toString()));
                TailingProtocol.Message reply=TailingProtocol.read(s.getInputStream(),zeeho() || profile.easyConn());
                if(reply.command()!=0x70000011||!json(reply).optBoolean("status"))
                    throw new IOException("仪表未接受投屏连接请求");
                listener.log(brand()+" "+port+" 唤醒成功");
                break;
            } catch (IOException error) {
                listener.log(brand()+" "+port+" 第 "+attempt+" 次连接失败："+error.getMessage());
                if (!profile.easyConn() || closed) throw error;
                // A valid reverse identity exchange can finish while the wake probe is timing out.
                if (allowReverse) {
                    if (identified.await(1200, TimeUnit.MILLISECONDS)) break;
                } else if (attempt < 4) {
                    Thread.sleep(1200);
                }
                if (attempt == 4) throw error;
            }
        }
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        while(!closed && failure==null && (identified.getCount()!=0||videoArrived.getCount()!=0||mediaStarted.getCount()!=0||(profile.usesNewZeehoMedia() && reverseControl==null))) {
            if(System.nanoTime()>=deadline)throw new SocketTimeoutException(brand()+"会话未就绪，请退出官方投屏后重试；必要时重新连接仪表");
            Thread.sleep(50);
        }
        check();listener.log(brand()+"投屏会话已就绪：TCP"+videoPort()+"，等待逐帧反馈");
    }
    private void loadIdentity()throws Exception {
        if (legacy != null) {
            // The legacy wire format expects a 162-byte public key and a 128-byte HUID reply.
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(1024);
            keys = generator.generateKeyPair();
            phoneId = UUID.randomUUID().toString();
            return;
        }
        synchronized(TailingConnection.class) {
            boolean rsa2048 = profile.usesNewZeehoMedia() || (profile.easyConn() && !profile.easyConnBle());
            String identity = rsa2048 ? "zeeho_identity_2048" : "tailing_identity";
            android.content.SharedPreferences prefs=context.getSharedPreferences(identity, android.content.Context.MODE_PRIVATE);
            String pub=prefs.getString("public",null),priv=prefs.getString("private",null);
            if(pub!=null&&priv!=null) {
                KeyFactory f=KeyFactory.getInstance("RSA");
                keys=new KeyPair(f.generatePublic(new X509EncodedKeySpec(Base64.decode(pub,Base64.NO_WRAP))),f.generatePrivate(new PKCS8EncodedKeySpec(Base64.decode(priv,Base64.NO_WRAP))));
            } else {
                KeyPairGenerator g=KeyPairGenerator.getInstance("RSA");g.initialize(rsa2048?2048:1024);keys=g.generateKeyPair();
            }
            phoneId=prefs.getString("phone_id",null);if(phoneId==null)phoneId=UUID.randomUUID().toString();
            if(!prefs.edit().putString("public",Base64.encodeToString(keys.getPublic().getEncoded(),Base64.NO_WRAP))
                    .putString("private",Base64.encodeToString(keys.getPrivate().getEncoded(),Base64.NO_WRAP)).putString("phone_id",phoneId).commit())
                throw new IOException("无法保存投屏本机身份");
        }
    }
    private Socket outbound(int port)throws IOException {
        Socket s=track(new Socket());if(route.network()!=null)route.network().bindSocket(s);
        s.bind(new InetSocketAddress(route.local(),0));s.connect(new InetSocketAddress(route.remote(),port),3000);s.setSoTimeout(3000);return s;
    }
    private void accept(ServerSocket server,int port) {
        try {
            while(!closed) {
                Socket s=track(server.accept());
                if(!route.remote().equals(s.getInetAddress())){s.close();continue;}
                s.setTcpNoDelay(true);s.setSoTimeout(10000);
                if (legacy != null && port != 10922) {
                    videoArrived.countDown();
                    threads.execute(() -> handle(s, port));
                } else if(port==videoPort()){if(video!=null){s.close();continue;}video=s;videoArrived.countDown();listener.log(brand()+" "+port+" 视频通道已接入");}
                else {listener.log(brand()+" "+port+" 通道已接入");threads.execute(()->handle(s,port));}
            }
        }catch(Exception e){
            if (!closed && profile.easyConn()) {
                listener.log("EasyConn " + port + " 通道异常：" + e.getClass().getSimpleName() + " / " + e.getMessage());
            }
            fail(e, port);
        }
    }
    private void handle(Socket s,int port) {
        try {
            if (profile.easyConn()) {
                if (port==mediaPort() || port==videoPort()) easyConnMedia(s); else easyConnControl(s);
                return;
            }
            if(port==10921) { auxiliary(s);return; }
            PushbackInputStream in=new PushbackInputStream(s.getInputStream());
            while(!closed) {
                if(profile.usesNewZeehoMedia() && reverseControl!=null) {
                    s.setSoTimeout(0);
                    int first=in.read();
                    if(first<0) throw new EOFException("极核控制连接已关闭");
                    s.setSoTimeout(5000);
                    in.unread(first);
                }
                TailingProtocol.Message m=TailingProtocol.read(in,zeeho());int cmd=m.command();String response=null;boolean reply=true;
                switch(cmd) {
                    case 0x10000:case 0x20000:case 0x10740:case 0x10040:case 0x70000000:break;
                    case 0x103b0:
                        if(profile.transport()==StreamProfile.Transport.ZEEHO_SE_PLUS_TCP) {
                            sendControl(s,cmd+1,m.id(),null);reply=false;break;
                        }
                        if(!profile.usesNewZeehoMedia())throw new IOException("未支持的仪表扩展通知");
                        break;
                    case 0x103a0:case 0x10470:case 0x104a0:case 0x10020:
                        if(profile.transport()==StreamProfile.Transport.ZEEHO_SE_PLUS_TCP)
                            sendControl(s,cmd+1,m.id(),null);
                        else if(!profile.usesNewZeehoMedia())throw new IOException("未支持的仪表扩展通知");
                        reply=false;
                        break;
                    case 0x10350:
                        if (zeeho() && identified.getCount()==0) listener.input(true,m.payload());
                        break;
                    case 0x10690:case 0x10780:case 0x103e0:
                        if(!zeeho())throw new IOException("意外的 PXC 能力消息");
                        break;
                    case 0x0:case 0x20591:case 0x70000001:reply=false;break;
                    case 0x10010:
                        JSONObject info=json(m);
                        String name=info.optString("HUName");
                        boolean mirroring=info.optBoolean("supportScreenMirroring");
                        // 仅当当前选中的是 550ES 专用档位（profile.qj550Es 标记）才走独立名称校验；
                        // 不能按热点前缀推断，否则“显示全部”里在其他极核/钱江档手选 qj_moto 热点时会误用本规则。
                        // 其余 zeeho 档位保持极核原厂规则；两类 zeeho 路径都要求 supportScreenMirroring=true。
                        boolean qj550Es = qj550Es();
                        boolean nameOk = zeeho()
                                ? (qj550Es
                                    ? DeviceCatalog.matchesQj550EsHuName(route.target().name(), name)
                                    : DeviceCatalog.matchesZeehoHuName(route.target().name(), name))
                                : "TL-DASH-V2".equals(name);
                        // 日志仅记录必要的名称与能力位，不打印 HUID 或完整原始报文（隐私）。
                        listener.log(brand()+" 0x10010 仪表上报：HUName="+name
                                +"，supportScreenMirroring="+mirroring
                                +(qj550Es?"，赛550ES专用档位":""));
                        // zeeho 路径（含赛 550ES）要求名称匹配且支持投屏；TL-DASH-V2 路径仅校验名称，保持原行为。
                        boolean capabilityOk = !zeeho() || mirroring;
                        if(!nameOk || !capabilityOk)
                            throw new IOException("仪表身份或投屏能力与所选配置不一致");
                        String huid=info.optString("HUID");if(huid.isEmpty())throw new IOException("仪表未提供会话身份");
                        instrumentIdentity=huid;response=phoneInfo(huid);identified.countDown();listener.log(brand()+"能力已核对："+name);break;
                    case 0x10450:
                        long time=System.currentTimeMillis();response=new JSONObject().put("time",time).put("currentTime",time+TimeZone.getDefault().getOffset(time)).put("currentTimeZone",TimeZone.getDefault().getID()).toString();break;
                    case 0x80000010:reply=false;break;
                    case 0x20021:case 0x20031:case 0x204c1:case 0x20051:case 0x205a1:reply=false;break; // Responses, never requests.
                    default:
                        if(!profile.usesNewZeehoMedia())
                            throw new IOException("未支持的 "+brand()+" 协商命令 0x"+Integer.toHexString(cmd));
                        listener.log("极核未处理控制通知 0x"+Integer.toHexString(cmd));
                        reply=false;
                }
                if(reply)sendControl(s,cmd+1,profile.usesNewZeehoMedia()?m.id():0,response);
                if(cmd==0x20000 && zeeho() && reverseControl==null) {
                    if(profile.usesNewZeehoMedia()) {
                        sendControl(s,0x204c0,1,"{\"state\":0,\"msg\":\"\"}");
                        sendControl(s,0x20020,2,display(2));
                        sendControl(s,0x20030,3,display());
                        sendControl(s,0x20050,4,null);
                        sendControl(s,0x205a0,5,"{\"isMaskVisible\":false}");
                    }
                    sendControl(s,0x20590,profile.usesNewZeehoMedia()?6:0,"{\"control\":1}");
                    reverseControl=s;
                    threads.execute(()->zeehoKeepalive(s));
                } else if(cmd==0x20000 && !zeeho()) {
                    sendControl(s,0x20490,"{\"status\":0}");
                    sendControl(s,0x20020,display(2));
                    // Full-frame mirroring uses SAME mode while the host's native navigation UI is backgrounded.
                    sendControl(s,0x20030,display());
                    sendControl(s,0x20050,null);
                    sendControl(s,0x205a0,"{\"isMaskVisible\":false}");
                    // Reverse control receives replies, not the instrument's primary-channel heartbeats.
                    // Keep it active as in the successful capture, even for a static image source.
                    threads.execute(()->{
                        try{while(!closed&&!s.isClosed()){Thread.sleep(2000);sendControl(s,0x20030,display());}}
                        catch(Exception e){fail(e);}
                    });
                }
            }
        }catch(Exception e){
            if (!closed && profile.easyConn()) {
                listener.log("EasyConn " + port + " 通道异常：" + e.getClass().getSimpleName() + " / " + e.getMessage());
            }
            fail(e, port);
        }
    }
    private void zeehoKeepalive(Socket s) {
        try {
            boolean newMedia=profile.usesNewZeehoMedia();
            int identifier=7;
            while(!closed && !s.isClosed()) {
                Thread.sleep(newMedia?2000:1000);
                if(!closed)sendControl(s,0x70000000,newMedia?identifier++:0,null);
            }
        } catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(IOException e){fail(e);}
    }
    private void controlKeepalive(Socket socket) {
        try {
            int id = 1;
            while (!closed && !socket.isClosed()) {
                Thread.sleep(2000);
                if (!closed && !socket.isClosed()) {
                    sendControl(socket,0x70000000,profile.usesMtxHandshake() || profile.travel23() ? id++ : 0,null);
                    if (trace != null) trace.sentHeartbeat();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            if (!closed && !socket.isClosed()) fail(e, 10922);
        }
    }

    private void sendControl(Socket s,int command,String json)throws IOException {
        sendControl(s,command,0,json);
    }
    private void sendControl(Socket s,int command,int identifier,String json)throws IOException {
        synchronized(s){s.getOutputStream().write(TailingProtocol.message(command,identifier,json));s.getOutputStream().flush();}
    }
    private void sendControlBytes(Socket s,int command,int identifier,byte[] payload)throws IOException {
        synchronized(s){s.getOutputStream().write(TailingProtocol.messageBytes(command,identifier,payload));s.getOutputStream().flush();}
    }
    private String display()throws Exception {return display(1);}
    private String display(int mode)throws Exception {
        android.view.WindowManager windows = context.getSystemService(android.view.WindowManager.class);
        android.view.Display display = windows.getDefaultDisplay();
        android.graphics.Point size = new android.graphics.Point();
        display.getRealSize(size);
        int[] phone = {size.x, size.y, display.getRotation()};
        int width=mode==2?Math.min(phone[0],phone[1]):phone[0],height=mode==2?Math.max(phone[0],phone[1]):phone[1];
        return new JSONObject().put("displayRotation",mode==2?0:phone[2]).put("width",width).put("height",height)
                .put("enableAccessibility",false).put("enableAOAHid",false).put("mode",mode).toString();
    }
    private JSONObject json(TailingProtocol.Message m)throws Exception {
        String payload = TailingProtocol.jsonText(m.payload(), zeeho());
        return new JSONObject(payload);
    }
    private String phoneInfo(String huid)throws Exception {
        Cipher rsa=Cipher.getInstance("RSA/ECB/PKCS1Padding");rsa.init(Cipher.ENCRYPT_MODE,keys.getPrivate());
        byte[] identity=huid.getBytes(StandardCharsets.UTF_8);if(identity.length>(profile.usesNewZeehoMedia()?245:117))throw new IOException("仪表身份长度异常");
        signedIdentity=rsa.doFinal(identity);
        JSONObject j=new JSONObject().put("pxcVersion","1.0.2").put("phoneUUID",phoneId).put("phoneBrand",Build.BRAND).put("phoneModel",Build.MODEL)
            .put("phoneOsVersion",Integer.toString(Build.VERSION.SDK_INT)).put("phoneOs","Android").put("package",context.getPackageName())
            .put("versionCode",BuildConfig.VERSION_CODE).put("token",0).put("pubkey",Base64.encodeToString(keys.getPublic().getEncoded(),Base64.NO_WRAP))
            .put("encryptedHUID",Base64.encodeToString(signedIdentity,Base64.NO_WRAP)).put("bluetoothName","").put("supportH264IFrame",zeeho());
        if(profile.usesNewZeehoMedia())j.put("supportFunction",128).put("mirrorRequestReconnect",true);
        else if(zeeho())j.put("supportFunctionEx",1073741952);else j.put("supportFunction",128);
        return j.toString();
    }
    private void easyConnP2cKeepalive(Socket s) {
        try {
            while (!closed && !s.isClosed()) {
                Thread.sleep(2000);
                if (!closed && !s.isClosed()) sendControl(s, 0x70000000, 0, null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            if (!closed) listener.log("EasyConn P2C 心跳发送失败：" + e.getMessage());
            fail(e);
        }
    }

    private static final java.time.format.DateTimeFormatter CLOCK_FORMAT =
        java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSSSSS", Locale.ROOT)
            .withResolverStyle(java.time.format.ResolverStyle.STRICT);

    static byte[] easyConnTimeSyncReply(byte[] payload) {
        int length = Math.max(45, payload == null ? 0 : payload.length);
        byte[] out = new byte[length];
        if (payload != null && payload.length > 0) {
            System.arraycopy(payload, 0, out, 0, Math.min(payload.length, length));
        }
        if (payload == null || payload.length < 16) {
            ByteBuffer head = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
            head.putInt(-2).putInt(0).putInt(1).putInt(0);
        }
        boolean echo = false;
        if (payload != null && payload.length >= 45) {
            // Only echo a complete, valid wire timestamp. Never send unparsed status bytes as time.
            String stamp = new String(payload, 16, 29, StandardCharsets.US_ASCII);
            try {
                java.time.LocalDateTime time = java.time.LocalDateTime.parse(stamp, CLOCK_FORMAT);
                echo = time.getYear() > 1971;
            } catch (java.time.format.DateTimeParseException ignored) {
                // A blank, truncated or impossible date needs a fresh local timestamp.
            }
        }
        if (!echo) {
            String text = java.time.LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS)
                .format(CLOCK_FORMAT);
            byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(bytes, 0, out, 16, 29);
        }
        return out;
    }
    // RC401 opens two 10922 channels and only one consumes SWITCH_FRONT.
    private void showRcScreen() throws IOException {
        for (Socket channel : rcControls) sendControl(channel, 0x201d0, null);
    }

    private void renewRcScreen(Socket primary) {
        try {
            while (!closed) {
                Thread.sleep(2000);
                if (closed) return;
                sendControl(primary, 0x70000000, null);
                if (mediaStarted.getCount() == 0) showRcScreen();
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IOException error) {
            if (!closed) fail(error);
        }
    }

    void easyConnControl(Socket socket) throws Exception {
        if (profile.rc401()) {
            synchronized (this) {
                rcControls.add(socket);
                if (rcControls.size() == 1) threads.execute(() -> renewRcScreen(socket));
            }
        }
        socket.setSoTimeout(0);
        boolean keepaliveStarted = false;
        while (!closed) {
            TailingProtocol.Message request=TailingProtocol.read(socket.getInputStream(),true);
            check();
            int command=request.command();
            remember(controlCodes, command);
            if (trace != null && (command == 0x70000000 || command == 0x70000001)) trace.received(command);
            int replyId = legacy == null ? request.id() : 0;
            // Each control socket owns one heartbeat, even if its role is announced twice.
            boolean clockRequest = profile.binaryClock() && (command==0x10430 || command==0x10450);
            boolean startsKeepalive = profile.controlHeartbeat() && (command==0x10000 || command==0x20000)
                || clockRequest;
            if (startsKeepalive && !keepaliveStarted) {
                keepaliveStarted = true;
                threads.execute(() -> controlKeepalive(socket));
            }
            if (legacy != null && command != 0x10010 && command != 0x103e0) {
                // OpenCfMoto ControlChannelHandler. Never acknowledge a reply again.
                if (command == 0x10600) {
                    sendControlBytes(socket, command + 1, 0, easyConnTimeSyncReply(request.payload()));
                } else if ((command & 1) == 0) {
                    sendControl(socket, command + 1, 0, null);
                }
                continue;
            }
            if (clockRequest) {
                // Match travelClockReply in App/PxcConnection.swift. The payload is binary, not JSON.
                sendControlBytes(socket, command + 1, 0, easyConnTimeSyncReply(request.payload()));
                continue;
            }
            String response=null;
            switch (command) {
                case 0x10000,0x10690,0x70000000 -> {
                    if (command == 0x70000000) {
                        if (!loggedHeartbeat) {
                            loggedHeartbeat = true;
                            listener.log("EasyConn 收到首条心跳 0x70000000");
                        }
                    } else {
                        listener.log("EasyConn 10922 收到 0x" + Integer.toHexString(command));
                    }
                }
                case 0x70000001 -> {
                    if (!loggedP2cHeartbeatAck) {
                        loggedP2cHeartbeatAck = true;
                        listener.log("EasyConn P2C 收到首条心跳回应 0x70000001");
                    }
                    continue;
                }
                case 0x20000 -> {
                    sendControl(socket,command+1,replyId,null);
                    if (profile.zontes150D()) {
                        sendControl(socket,0x202d0,4,null);
                        sendControl(socket,0x20020,8,display(2));
                        continue;
                    }
                    if (profile.hondaTft() || profile.easyConnBle()) {
                        boolean sendSwitch;
                        String serialResult;
                        boolean startKeepalive;
                        synchronized (this) {
                            startKeepalive = profile.easyConnBle() && reverseControl == null;
                            reverseControl=socket;
                            sendSwitch=switchFrontPending;
                            switchFrontPending=false;
                            serialResult=pendingSerialResult;
                            pendingSerialResult=null;
                        }
                        listener.log("EasyConn P2C 通道就绪 (0x20000)");
                        if (profile.easyConnBle()) {
                            sendControl(socket,0x20020,display(2));
                            listener.log("EasyConn → 已发 0x20020 显示参数");
                        }
                        if (serialResult != null) {
                            sendControl(socket,0x201c0,serialResult);
                            listener.log("EasyConn → P2C 已补发 0x201c0 授权通过");
                        }
                        if (sendSwitch) {
                            sendControl(socket,0x201d0,null);
                            listener.log("EasyConn → 已补发 0x201d0 SWITCH_FRONT");
                        }
                        if (startKeepalive) {
                            threads.execute(() -> easyConnP2cKeepalive(socket));
                        }
                    }
                    continue;
                }
                case 0x10040,0x10430,0x103b0,0x104a0,0x10630 -> {
                    if (!profile.hondaWake() && !profile.hondaTft() && !profile.rc401() && !profile.easyConnBle() && !profile.usesMtxHandshake() &&
                        !profile.qj600Rs() && !profile.travel23() && !profile.nwt150Pro2025() && !(profile.ufr150Vvl() && command == 0x10630)) continue;
                    if (command == 0x10040) {
                        if (!logged10040) {
                            logged10040 = true;
                            listener.log("EasyConn 收到 0x10040");
                        }
                    } else {
                        listener.log("EasyConn 10922 收到 0x" + Integer.toHexString(command));
                    }
                }
                case 0x10600 -> {
                    if (!profile.cfmoto800Mtx() && !profile.cfmoto800Nk()) continue;
                    sendControlBytes(socket,command+1,replyId,easyConnTimeSyncReply(request.payload()));
                    continue;
                }
                case 0x10200 -> {
                    if (!profile.zontes150D()) continue;
                }
                case 0x107a0 -> {
                    if (!profile.ufr150Vvl()) continue;
                }
                case 0x10450 -> {
                    // SR250GT advertises no clock correction. Do not send a time value
                    // or an empty timestamp that firmware could interpret as epoch zero.
                    if (profile.vogeSr250Gt()) {
                        listener.log("无极 SR250GT 已跳过仪表校时请求 0x10450");
                        continue;
                    }
                    if (!profile.hondaWake() && !profile.hondaTft() && !profile.rc401() && !profile.easyConnBle() && !profile.usesMtxHandshake()
                        && !profile.zontes150D() && !profile.nwt150Pro2025()) continue;
                    listener.log("EasyConn 10922 收到时间同步 0x10450");
                    long now=System.currentTimeMillis();
                    TimeZone zone=TimeZone.getDefault();
                    java.text.SimpleDateFormat date=new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss:SSS", Locale.ROOT);
                    date.setTimeZone(zone);
                    response=new JSONObject().put("time",now).put("currentTime",now+zone.getOffset(now))
                        .put("currentTimeZone",zone.getID()).put("dateTime",date.format(new Date(now))).toString();
                }
                case 0x10010 -> {
                    JSONObject info=json(request);
                    String identity=info.optString("HUID",info.optString("huid"));
                    int maxIdentityBytes = (profile.easyConnBle() || legacy != null) ? 117 : 245;
                    if (identity.isEmpty() || identity.getBytes(StandardCharsets.UTF_8).length>maxIdentityBytes)
                        throw new IOException("EasyConn 仪表身份无效");
                    if (instrumentIdentity!=null && !instrumentIdentity.equals(identity))
                        throw new IOException("EasyConn 仪表身份改变");
                    Cipher rsa=Cipher.getInstance("RSA/ECB/PKCS1Padding");
                    rsa.init(Cipher.ENCRYPT_MODE,keys.getPrivate());
                    byte[] signed = rsa.doFinal(identity.getBytes(StandardCharsets.UTF_8));
                    if (profile.zontes150D()) signedIdentity = signed;
                    boolean easyRideLike = profile.hondaTft() || profile.easyConnBle();
                    JSONObject replyObj=new JSONObject().put("pxcVersion","1.0.2").put("phoneUUID",phoneId)
                        .put("phoneBrand",Build.BRAND).put("phoneModel",Build.MODEL).put("phoneOs","Android")
                        .put("phoneOsVersion",Build.VERSION.RELEASE).put("package",profile.pxcPackage(context.getPackageName()))
                        .put("versionCode",easyRideLike?100:BuildConfig.VERSION_CODE).put("token",0)
                        .put("pubkey",Base64.encodeToString(keys.getPublic().getEncoded(),Base64.NO_WRAP))
                        .put("encryptedHUID",Base64.encodeToString(signed,Base64.NO_WRAP))
                        .put("bluetoothName","CarWithin").put("supportH264IFrame",true)
                        .put("supportFunction",profile.usesMtxHandshake()?128:(easyRideLike?info.optInt("supportFunction"):0))
                        .put("appVersionFingerPrint",easyRideLike?"1.0.0":"carwithin");
                    if (legacy != null) {
                        boolean advanced = profile.transport() == StreamProfile.Transport.PXC_NK_ADVANCED;
                        replyObj.put("versionCode", 126).put("supportFunction", advanced ? 128 : 0)
                            .put("supportSyncCorrectTime", false).put("appVersionFingerPrint", "opencfmoto-poc");
                        if (advanced) replyObj.put("supportScreenTouch", true);
                    }
                    if (profile.easyConnBle()) replyObj.put("supportFunctionEx", 0);
                    if (profile.usesMtxHandshake()) replyObj.put("supportSyncCorrectTime",false);
                    response=replyObj.toString();
                    sendControl(socket,command+1,replyId,response);
                    instrumentIdentity=identity;
                    identified.countDown();
                    listener.log("EasyConn 仪表身份已核对");
                    continue;
                }
                case 0x103e0 -> {
                    if (identified.getCount()!=0) throw new IOException("EasyConn 未完成仪表身份交换");
                    if (profile.transport()!=StreamProfile.Transport.NS150LA_TCP) sendControl(socket,command+1,replyId,null);
                    JSONObject reqJson=json(request);
                    String sn=reqJson.optString("sn");
                    String clientSet=(profile.hondaWake() || profile.easyConnBle()) ? "" : "easy_conn";
                    String statusJson=new JSONObject().put("isOk",true).put("errCode",0).put("errMsg","")
                        .put("id",sn).put("client_set",clientSet).toString();
                    if (profile.easyConnBle()) {
                        Socket p2c;
                        synchronized (this) {
                            p2c = reverseControl;
                            if (p2c == null) pendingSerialResult = statusJson;
                        }
                        if (p2c != null) {
                            sendControl(p2c,0x201c0,statusJson);
                            listener.log("EasyConn P2C 已发 0x201c0 (sn=" + sn + ")");
                        } else {
                            listener.log("EasyConn 0x103e0 已回，等待 P2C 补发 0x201c0");
                        }
                    } else {
                        sendControl(socket,0x201c0,statusJson);
                        listener.log("EasyConn 10922 已回应 0x103e0 + 0x201c0");
                    }
                    continue;
                }
                default -> {
                    listener.log("EasyConn 10922 其他命令 0x" + Integer.toHexString(command) + " (" + request.payload().length + "B)");
                    int high=command & 0xff000000;
                    if ((!profile.hondaTft() && !profile.easyConnBle() && !profile.usesMtxHandshake() && !profile.qj600Rs() &&
                        !profile.travel23() && !profile.nwt150Pro2025() && profile.transport()!=StreamProfile.Transport.NS150GX_TCP) ||
                        (command & 1)!=0 || high==0x80000000 || high==0x60000000 ||
                        command==0x40010 || command==0x30020 || command==0x30030 ||
                        command==0x30040 || command==0x102b0) continue;
                    if (profile.likemoto() && (command == 0x20020 || command == 0x20030))
                        response = likemotoDisplayInfo().toString();
                }
            }
            sendControl(socket,command+1,replyId,response);
        }
    }

    private JSONObject likemotoDisplayInfo() {
        android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int w = dm.widthPixels > 0 ? dm.widthPixels : profile.width();
        int h = dm.heightPixels > 0 ? dm.heightPixels : profile.height();
        try {
            return new JSONObject().put("displayRotation", 0).put("width", w).put("height", h)
                .put("enableAccessibility", false).put("enableAOAHid", true).put("mode", 2);
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] easyConnCaptureReply(byte[] payload) throws IOException {
        return easyConnCaptureReply(payload,false);
    }

    static byte[] easyConnCaptureReply(byte[] payload,boolean align16) throws IOException {
        if (payload.length<4) throw new IOException("EasyConn 媒体配置过短");
        ByteBuffer data=ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int width=Short.toUnsignedInt(data.getShort()), height=Short.toUnsignedInt(data.getShort());
        boolean valid=align16
            ? width>=240 && width<=1920 && height>=240 && height<=1920 && (long)width*height<=1920L*1080L
            : width>=240 && width<=1920 && height>=240 && height<=1080;
        if (!valid) throw new IOException("EasyConn 媒体尺寸无效");
        int alignedWidth=align16?(width&~15):(width&~1);
        int alignedHeight=align16?(height&~15):((height+1)&~1);
        int encoder=payload.length>=12?data.getInt(8):2;
        return ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN).putInt(encoder==0?2:encoder)
            .putShort((short)alignedWidth).putShort((short)alignedHeight)
            .put(payload.length>=30?payload[29]:(byte)0).array();
    }

    static byte[] travel23CaptureReply(byte[] payload) throws IOException {
        byte[] reply = Arrays.copyOf(easyConnCaptureReply(payload),8);
        ByteBuffer sizes = ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer request = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        sizes.putInt(0,0);
        sizes.putShort(4,(short)(Short.toUnsignedInt(request.getShort(0)) & ~15));
        sizes.putShort(6,(short)(Short.toUnsignedInt(request.getShort(2)) & ~15));
        return reply;
    }

    private void easyConnMedia(Socket socket) throws Exception {
        socket.setSoTimeout(0);
        while (!closed) {
            var request=TailingProtocol.readAuxiliary(socket.getInputStream());
            check();
            remember(mediaCodes, request.command());
            byte[] response;
            switch (request.command()) {
                case 16 -> {
                    response=profile.travel23() ? travel23CaptureReply(request.payload()) : profile.zontes150D()
                        ? zontes150DCaptureReply(request.payload(),signedIdentity)
                        : easyConnCaptureReply(request.payload(),profile.usesMtxHandshake() || profile.storr500() || legacy != null);
                    if (profile.transport() == StreamProfile.Transport.PXC_552X_25) {
                        ByteBuffer.wrap(response).order(ByteOrder.LITTLE_ENDIAN)
                            .putShort(4, (short)profile.width()).putShort(6, (short)profile.height());
                    }
                    if (profile.rc401() || profile.hondaTft() || profile.transport()==StreamProfile.Transport.NS150LA_TCP || profile.easyConnBle()) {
                        ByteBuffer.wrap(response).order(ByteOrder.LITTLE_ENDIAN).putInt(0,3);
                        if ((!profile.hondaTft() && !profile.rc401() && !profile.easyConnBle()) || response[8]==0) response=Arrays.copyOf(response,8);
                    }
                    ByteBuffer size=ByteBuffer.wrap(response).order(ByteOrder.LITTLE_ENDIAN);
                    int replyEncoder=size.getInt(0);
                    int width=Short.toUnsignedInt(size.getShort(4)), height=Short.toUnsignedInt(size.getShort(6));
                    synchronized (this) {
                        if (mediaWidth!=0 && (width!=mediaWidth || height!=mediaHeight))
                            throw new IOException("EasyConn 会话内媒体尺寸改变");
                        mediaWidth=width;
                        mediaHeight=height;
                    }
                    if (trace != null) trace.negotiated(width, height, replyEncoder);
                    listener.log("EasyConn 媒体协商："+width+"×"+height+" encoder="+replyEncoder+" (resp="+response.length+"B)");
                }
                case 48 -> response=new byte[]{3,0,0,0,1,0,0,0};
                case 64 -> {
                    response=new byte[0];
                    if (trace != null) trace.received(0x40);
                    if (!loggedMediaHeartbeat) {
                        loggedMediaHeartbeat = true;
                        listener.log("EasyConn 10921 收到首条媒体心跳 0x40");
                    }
                }
                case 32 -> {
                    if (mediaStarted.getCount()==0) listener.input(false,request.payload());
                    continue;
                }
                case 96 -> response="{\"state\":0}".getBytes(StandardCharsets.UTF_8);
                case 114 -> {
                    if (legacy == null) continue;
                    // A pull on the other socket can arrive before the start ACK writer resumes.
                    if (request.payload().length != 0 || !mediaStarted.await(1, TimeUnit.SECONDS))
                        throw new IOException("旧版投屏拉帧时序或格式无效");
                    legacy.request(socket);
                    continue;
                }
                case 112, 128 -> {
                    if (request.command() == 128 && legacy == null) continue;
                    if (mediaWidth==0) throw new IOException("EasyConn 媒体未配置");
                    response=new byte[0];
                    listener.log("EasyConn 收到 0x" + Integer.toHexString(request.command()) + " 推流启动请求");
                }
                default -> {
                    listener.log("EasyConn 10921 其他命令 0x" + Integer.toHexString(request.command()) + " (" + request.payload().length + "B)");
                    continue;
                }
            }
            int token = legacy != null || (profile.travel23() && request.command()==16) ? 0 : request.token();
            socket.getOutputStream().write(TailingProtocol.auxiliary(request.command()+1,token,response));
            if (request.command()==16 && (profile.hondaTft() || profile.easyConnBle())) {
                Socket p2c;
                synchronized (this) {
                    p2c = reverseControl;
                    if (p2c == null) switchFrontPending = true;
                }
                if (p2c != null) {
                    sendControl(p2c,0x201d0,null);
                    listener.log("EasyConn → 已发 0x201d0 SWITCH_FRONT");
                }
            }
            if (profile.rc401() && (request.command()==16 || request.command()==112)) showRcScreen();
            if (request.command()==112 || request.command()==128) mediaStarted.countDown();
        }
    }

    static byte[] zontes150DCaptureReply(byte[] payload, byte[] signed) throws IOException {
        if (payload.length <= 32 || signed == null) throw new IOException("升仕 150D 媒体身份回显不匹配");
        byte[] echo;
        try {
            // The field may contain NUL padding after the base64 bytes.
            int end = payload.length;
            while (end > 32 && payload[end - 1] == 0) end--;
            echo = java.util.Base64.getDecoder().decode(Arrays.copyOfRange(payload,32,end));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("升仕 150D 媒体身份回显格式无效",invalid);
        }
        if (!MessageDigest.isEqual(echo,signed)) throw new IOException("升仕 150D 媒体身份回显不匹配");
        byte[] reply = Arrays.copyOf(easyConnCaptureReply(payload),8);
        ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN).putInt(2);
        return reply;
    }

    private void auxiliary(Socket s)throws Exception {
        InputStream in=s.getInputStream();OutputStream out=s.getOutputStream();
        boolean configured=false;s.setSoTimeout(0);
        while(!closed) {
            TailingProtocol.Auxiliary request=TailingProtocol.readAuxiliary(in);
            int command=request.command(),token=request.token();byte[] payload=request.payload();
            switch(command) {
                case 16:
                    if(payload.length<32)throw new IOException("台铃媒体配置过短");
                    int dimensions=ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt();
                    if(!profile.acceptsMediaSize(dimensions&65535,dimensions>>>16))throw new IOException("仪表媒体参数与配置不符："+(dimensions&65535)+"×"+(dimensions>>>16));
                    if(!identified.await(5,TimeUnit.SECONDS))throw new IOException("媒体配置早于有效仪表身份");
                    byte[] echoed=Base64.decode(Arrays.copyOfRange(payload,32,payload.length),Base64.DEFAULT);
                    if(!Arrays.equals(echoed,signedIdentity))throw new IOException("台铃媒体身份回显不匹配");
                    Cipher rsa=Cipher.getInstance("RSA/ECB/PKCS1Padding");rsa.init(Cipher.DECRYPT_MODE,keys.getPublic());
                    if(!instrumentIdentity.equals(new String(rsa.doFinal(echoed),StandardCharsets.UTF_8)))throw new IOException("台铃媒体身份校验失败");
                    int width=profile.adaptiveZeeho()?(dimensions&65535)&~1:profile.width();
                    int height=profile.adaptiveZeeho()?(dimensions>>>16)&~1:profile.height();
                    if (profile.transport()==StreamProfile.Transport.ZEEHO_TCP &&
                            !profile.usesNewZeehoMedia() && (dimensions>>>16)==484) height=484;
                    if(mediaStarted.getCount()==0 && (width!=mediaWidth || height!=mediaHeight))
                        throw new IOException(brand()+"仪表在启动后更改媒体尺寸");
                    mediaWidth=width;mediaHeight=height;
                    byte[] response=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(zeeho()?2:1).putShort((short)width).putShort((short)height).array();
                    out.write(TailingProtocol.auxiliary(17,token,response));out.flush();configured=true;
                    listener.log("台铃媒体配置已回应："+payload.length+"字节，身份回显核对通过");break;
                case 112:
                    if(!configured)throw new IOException("仪表在媒体配置前请求启动");
                    out.write(TailingProtocol.auxiliary(113,token,null));out.flush();mediaStarted.countDown();
                    listener.log("台铃媒体启动请求0x70已回应0x71");break;
                case 64:
                    out.write(TailingProtocol.auxiliary(65,token,null));out.flush();break;
                case 48:
                    out.write(TailingProtocol.auxiliary(49,token,ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(5002).putInt(1).array()));out.flush();break;
                case 96:
                    // Only the captured single-frame pull mode is implemented; no movie credits.
                    out.write(TailingProtocol.auxiliary(97,token,"{\"supportFunction\":0}".getBytes(StandardCharsets.UTF_8)));out.flush();break;
                case 32:
                    if (configured && mediaStarted.getCount()==0) listener.input(false,payload);
                    break;
                default:
                    out.write(TailingProtocol.auxiliary(32514,token,null));out.flush();
                    listener.log("台铃配套通道暂不支持0x"+Integer.toHexString(command));break;
            }
        }
    }
    void send(byte[] jpeg)throws IOException {
        check();Socket s=video;if(s==null)throw new IOException("台铃视频通道未连接");
        s.setSoTimeout(5000);
        TailingProtocol.Auxiliary request=TailingProtocol.readAuxiliary(s.getInputStream());
        if(request.command()!=114||request.payload().length!=0)throw new IOException("台铃逐帧请求格式不匹配");
        TailingProtocol.writeJpeg(s.getOutputStream(),jpeg);
    }
    void sendAvc(byte[] annexB)throws IOException {
        check();
        if (legacy != null) {
            legacy.send(annexB);
            easyConnFramesSent++;
            return;
        }
        Socket s=video;
        if(s==null)throw new IOException(brand()+"视频通道未连接");
        s.setSoTimeout(5000);
        if (profile.easyConn()) {
            if (annexB.length < 5 || annexB.length > 8*1024*1024 || Avc.startLength(annexB,0)==0)
                throw new IOException("EasyConn H.264 帧格式无效");
            if (Avc.startLength(annexB,0)==3) annexB=Avc.join(new byte[1],annexB);
            var request=TailingProtocol.readAuxiliary(s.getInputStream());
            check();
            if (request.command()!=114 || request.payload().length!=0)
                throw new IOException("EasyConn 拉帧格式无效");
            var out=s.getOutputStream();
            if (easyConnFramesSent == 0) listener.peerRequestedFrame();
            if (profile.zontes150D() && easyConnFramesSent == 0) out.write(new byte[8]);
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(annexB.length).array());
            out.write(annexB);
            out.flush();
            easyConnFramesSent++;
            if (trace != null) trace.frame(easyConnFramesSent, annexB);
            if (profile.retriesPxc() && easyConnFramesSent % 30 == 1)
                listener.acknowledged(android.os.SystemClock.elapsedRealtime());
            if (easyConnFramesSent == 1) {
                StringBuilder head = new StringBuilder();
                int n = Math.min(12, annexB.length);
                for (int i = 0; i < n; i++) {
                    if (i > 0) head.append(' ');
                    head.append(String.format(Locale.ROOT, "%02x", annexB[i] & 0xff));
                }
                listener.log("EasyConn 第 1 帧 H.264 已发送（" + annexB.length + " 字节，头=[" + head + "]）");
            } else if (easyConnFramesSent <= 3 || easyConnFramesSent % 60 == 0) {
                listener.log("EasyConn 第 " + easyConnFramesSent + " 帧 H.264 已发送（" + annexB.length + " 字节）");
            }
            if (easyConnFramesSent == 1 && profile.easyConnBle()) {
                Socket p2c = reverseControl;
                if (p2c != null) {
                    try {
                        sendControl(p2c, 0x201d0, null);
                        listener.log("EasyConn → 首帧后已发 0x201d0 SWITCH_FRONT");
                    } catch (IOException ignored) { }
                }
            }
            return;
        }
        if(!TailingProtocol.feedback(TailingProtocol.exact(s.getInputStream(),8)))
            throw new IOException("极核逐帧请求格式不匹配");
        OutputStream out=s.getOutputStream();
        if(!videoPrefixSent){out.write(new byte[8]);videoPrefixSent=true;}
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(annexB.length).array());
        out.write(annexB);
        out.flush();
    }
    void cancelVideoRead() {
        if (legacy != null) legacy.stop();
        Socket socket=video;
        // Wake a blocked frame request. The session worker still owns the control channel.
        if(socket!=null)try{socket.shutdownInput();}
        catch(IOException ignored){}
    }
    void finishMedia() {
        Socket control=reverseControl;
        if(!profile.easyConn() && !closed && control!=null)try{sendControl(control,0x20590,"{\"control\":0}");}
        catch(IOException ignored){}
    }
    private void check()throws IOException {if(failure!=null)throw failure;if(closed)throw new IOException(brand()+"会话已停止");}
    private void fail(Exception e) { fail(e, 0); }
    private void fail(Exception e, int port) {
        synchronized (this) {
            if (closed || failure != null) return;
            if (trace != null) trace.failed(port, e);
            failure = e instanceof IOException ? (IOException)e : new IOException(e);
        }
        close();
    }
    @Override public void close() {
        closed = true;
        if (legacy != null) legacy.stop();
        logSummary();
        for (Closeable resource : resources) {
            try { resource.close(); } catch (IOException ignored) {}
        }
        threads.shutdownNow();
    }
}
