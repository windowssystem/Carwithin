package com.example.carwithin;

import android.graphics.*;
import android.media.*;
import android.os.*;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.locks.LockSupport;

public final class MirrorSession {
    public interface Listener {
        void log(String message);
        void stats(String message);
        default void geometry(int width, int height) {}
        default void negotiated() {}
        default PxcTrace pxcTrace() { return null; }
        default void peerRequestedFrame() {}
        default void firstSubmission() {}
        void finished();
        default void finished(String reason) { finished(); }
        default void input(boolean button, byte[] payload) {}
        default void acknowledged(long elapsed) {}
        default void transportLost(String reason) { finished(reason); }
        default void yadeaDisplay(int width, int height, int fps) {}
    }
    private static final class KcpLinkLost extends IOException {
        KcpLinkLost() { super("九号七寸 KCP 确认超时"); }
    }
    private static boolean isUdpTransportLoss(Exception error) {
        if (error instanceof SocketException || error instanceof KcpLinkLost) return true;
        for (Throwable cause = error.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof ErrnoException failure) {
                return failure.errno == OsConstants.ECONNREFUSED || failure.errno == OsConstants.EPIPE ||
                    failure.errno == OsConstants.ENETDOWN || failure.errno == OsConstants.ENETUNREACH ||
                    failure.errno == OsConstants.EHOSTUNREACH;
            }
        }
        return false;
    }
    public interface FrameSource {
        boolean draw(Canvas canvas, Paint paint, int frame);
        default long freshFrames() { return -1; }
        default long captureStartedNs() { return 0; }
        default long readyNs() { return 0; }
        default boolean freshFrame() { return true; }
        default boolean hasFreshFrame() { return true; }
        default void submitted() {}
        default long maxReadyGapNs() { return 0; }
        default boolean observeFrames(Runnable listener) { return false; }
        default void close() {}
    }
    private final android.content.Context context;
    private final P2pController.Route route;
    private final Listener listener;
    private final File capture;
    private final boolean repeatKey;
    private final StreamProfile profile;
    private final FrameSource source;
    private final ThinkerRideBle thinkerRideBle;
    private volatile boolean stopped;
    private volatile Thread jpegSender;
    private volatile DatagramSocket video,control;
    private volatile TailingConnection tailing;
    private volatile YunmoConnection yunmo;
    private volatile ZxmotoConnection zxmoto;
    private volatile NiuConnection niuConnection;
    private volatile Kove450RRConnection kove450RR;
    private volatile EryaConnection erya;
    private volatile TianYin150Connection eryaT150;
    private EryaPorts ports = new EryaPorts();
    void eryaPorts(EryaPorts value) { ports = value; }
    private volatile ThinkerRideConnection thinkerRide;
    private volatile ShouquConnection shouqu;
    private volatile YadeaConnection yadea;

    public MirrorSession(android.content.Context context,P2pController.Route route,File capture,boolean repeatKey,StreamProfile profile,FrameSource source,Listener listener) {
        this(context, route, capture, repeatKey, profile, source, listener, null);
    }

    MirrorSession(android.content.Context context, P2pController.Route route, File capture, boolean repeatKey,
                  StreamProfile profile, FrameSource source, Listener listener, ThinkerRideBle thinkerRideBle) {
        this.context=context.getApplicationContext();this.route=route;this.capture=capture;this.repeatKey=repeatKey;this.profile=profile;this.listener=listener;
        this.thinkerRideBle = thinkerRideBle;
        this.source=source!=null?source:(canvas,paint,frame)->{
            canvas.save();canvas.scale(canvas.getWidth()/848f,canvas.getHeight()/480f);TestPattern.draw(canvas,paint,frame,profile.fps());canvas.restore();return true;
        };
    }
    private VehicleProfile external;
    private volatile DeclaredOutput declared;
    void externalProfile(VehicleProfile value) { if (value != null && value.getRules() != null) external = value; }

    private volatile TailingSeven seven;
    private volatile PxcServer vogeServer;
    private final NinebotQuality quality = new NinebotQuality();

    private static void adjust(MediaCodec codec, int rate, boolean sync) {
        android.os.Bundle params = new android.os.Bundle();
        if (sync) params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
        if (rate > 0) params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, rate);
        try { codec.setParameters(params); } catch (RuntimeException ignored) { /* fixed-rate codec */ }
    }

    boolean restorePage() { TailingConnection session = tailing; return session != null && session.restorePage(); }

    public void stop() {
        stopped=true;
        DeclaredOutput previous = declared;
        if (previous != null) new Thread(previous::close,"preset-close").start();
        TailingSeven old = seven;
        if (old != null) old.close();
        PxcServer server = vogeServer;
        if (server != null) server.stop();
        LockSupport.unpark(jpegSender);
        ShouquConnection shouquSession=shouqu;
        if(shouquSession!=null)shouquSession.close();
        NiuConnection nx = niuConnection;
        if (nx != null) nx.close();
        EryaConnection eryaSession = erya;
        if (eryaSession != null) eryaSession.close();
        TianYin150Connection t150Session = eryaT150;
        if (t150Session != null) t150Session.close();
        Kove450RRConnection koveSession = kove450RR;
        if (koveSession != null) koveSession.close();
        ZxmotoConnection zxSession=zxmoto;
        if(zxSession!=null)zxSession.cancel();
        ThinkerRideConnection thinkerSession = thinkerRide;
        if (thinkerSession != null) thinkerSession.close();
        YunmoConnection yunmoSession = yunmo;
        if (yunmoSession != null) yunmoSession.close();
        TailingConnection connection=tailing;
        if(connection!=null) {
            if(profile.isZeeho() || profile.easyConn())connection.cancelVideoRead();
            else connection.close();
        }
        YadeaConnection yadeaSession = yadea;
        if (yadeaSession != null) yadeaSession.requestStop(600);

    }
    private DatagramSocket socket(int port) throws Exception {
        DatagramSocket s=new DatagramSocket(null);
        try {
            if(route.network()!=null)route.network().bindSocket(s);
            s.bind(new InetSocketAddress(route.local(),port));
            s.connect(route.remote(),port);s.setSoTimeout(1);s.setSendBufferSize(256*1024);
            return s;
        } catch(Exception e){s.close();throw e;}
    }
    public void run() {
        if (stopped) return;
        if (profile.transport()==StreamProfile.Transport.ERYA_JPEG_TCP && route!=null) { runEryaJpeg(); return; }
        if (profile.transport()==StreamProfile.Transport.YUNMO_TCP && route!=null) { runYunmo(); return; }
        if(profile.transport()==StreamProfile.Transport.TAILING_TCP && route!=null){runTailing();return;}
        if(profile.transport()==StreamProfile.Transport.SHOUQU_JPEG_TCP && route!=null){runShouqu();return;}
        if(profile.transport()==StreamProfile.Transport.YADEA_JPEG_UDP && route!=null){runYadea();return;}
        if (external != null && profile.codec()==StreamProfile.Codec.JPEG) { runDeclaredJpeg(); return; }
        if(profile.codec()==StreamProfile.Codec.JPEG){runJpeg();return;}
        boolean zeeho=(profile.isZeeho() || profile.easyConn()) && route!=null;
        TailingConnection pxc=zeeho?new TailingConnection(context,route,profile,listener):null;
        boolean koveHard = profile.transport()==StreamProfile.Transport.KOVE_800X_EY_TCP;
        Kove450RRConnection kove = (koveHard || profile.transport()==StreamProfile.Transport.KOVE_450RR_TCP) && route!=null
            ? new Kove450RRConnection(koveHard) : null;
        boolean tianying = profile.eryaH264();
        EryaConnection ity = profile.transport()==StreamProfile.Transport.ERYA_H264_TCP && !tianying && route!=null
            ? new EryaConnection(true) : null;
        erya = ity;
        TianYin150Connection t150 = tianying && route!=null
            ? new TianYin150Connection(profile, listener) : null;
        eryaT150 = t150;
        boolean usesThinkerRide = profile.thinkerRide();
        ThinkerRideConnection thinker = usesThinkerRide && route != null && thinkerRideBle != null
            ? new ThinkerRideConnection(route.local(), route.remote(), profile, thinkerRideBle::start, thinkerRideBle::close) : null;
        ShouquConnection sq = profile.transport()==StreamProfile.Transport.SHOUQU_SQ_TCP && route!=null
            ? new ShouquConnection(context,route,profile) : null;
        shouqu=sq;
        ZxmotoConnection zx = (profile.transport()==StreamProfile.Transport.ZXMOTO_820R_TCP || profile.zxmoto500rr()) && route!=null
            ? new ZxmotoConnection(profile, listener) : null;
        zxmoto=zx;
        TailingSeven t7 = profile.transport()==StreamProfile.Transport.TAILING_SEVEN && route!=null
                ? new TailingSeven(route.local(), route.remote()) : null;
        seven=t7;
        PxcServer voge = profile.transport()==StreamProfile.Transport.VOGE_PXC && route!=null
                ? new PxcServer(context,PxcLog.get(context),route.remote().getHostAddress(), message -> {
                    listener.log(message); return kotlin.Unit.INSTANCE;
                }) : null;
        vogeServer=voge;
        NiuConnection nx = profile.transport()==StreamProfile.Transport.NIU_NX_TCP && route!=null
                ? new NiuConnection() : null;
        niuConnection = nx;
        boolean tcp = ity != null || t150 != null || nx != null || external != null || t7 != null || voge != null || zeeho || kove != null || thinker != null || sq != null || zx != null;
        kove450RR = kove;
        thinkerRide = thinker;
        tailing=pxc;
        MediaCodec codec=null;GpuEncoderSurface gpu=null;Bitmap bitmap=null;FileOutputStream saved=null;
        long[] packets={0},bytes={0};int frames=0,replies=0,counter=0;long lastReply=0, lastAckReport=-1000;
        String transportFailure = null;
        try {
            if(stopped)return;
            boolean self=route==null;
            int width=profile.width(),height=profile.height(),fps=profile.fps(),bitrate=profile.bitrate();
            if (external != null) {
                declared = new DeclaredOutput(external,route);
                if (stopped) return;
                int[] size = declared.start();
                width=size[0];height=size[1];fps=size[2];
                if (((width|height)&1)!=0) throw new IOException("预设返回的 H.264 尺寸无效");
            } else if (t7 != null) {
                t7.start();
                listener.stats("台铃七寸等待仪表回连");
            } else if (voge != null) {
                listener.stats("无极 250RR 正在等待仪表协商");
                voge.startAndRemember(route.local().getHostAddress());
                while (!stopped && !voge.awaitMediaReady(500)) voge.checkHealth();
                if (stopped) return;
                voge.refreshNegotiated();
                width = voge.negotiatedWidth(); height = voge.negotiatedHeight();
                if (width < 128 || height < 128 || width > 1920 || height > 1080 || ((width|height)&1)!=0)
                    throw new IOException("无极协商尺寸无效");
                fps = Math.max(1, Math.min(30,voge.negotiatedFps()));
            } else if (usesThinkerRide) {
                if (thinker == null) throw new IOException("请先连接仪表 Wi-Fi 并选择仪表蓝牙");
                listener.stats(profile.kove24() ? "正在连接凯越蓝牙，等待本车仪表回连…" :
                    "请在仪表上确认蓝牙配对，并长按向上键（UP）开启投屏…");
                thinker.start();
                listener.stats("ThinkerRide 已连接 " + width + "×" + height + "，等待画面");
            } else if(sq!=null) {
                listener.stats("正在协商首驱 SQ H.264…");
                height=sq.start();
                listener.stats("首驱 SQ 已协商 "+width+"×"+height+"，等待画面");
            } else if (nx != null) {
                if (stopped) return;
                listener.stats("正在连接小牛 NX 风速 Pro…");
                nx.start(route, 11119);
                listener.stats("小牛仪表已应答，等待画面");
            } else if (ity != null) {
                if (stopped) return;
                listener.stats("正在协商凯越 650 ITY H.264…");
                EryaConnection.Size size = ity.start(route, ports);
                width = size.width();
                height = size.height();
                listener.stats("凯越 650 已协商 "+width+"×"+height+"，等待画面");
            } else if(t150!=null) {
                listener.stats("正在协商天鹰 TA150（Erya H.264）…");
                TianYin150Connection.Geometry size=t150.start(route);
                width=size.width();height=size.height();fps=size.fps();bitrate=size.bitrate();
                listener.stats("天鹰 TA150 已协商 "+width+"×"+height+"，等待画面");
            } else if(kove!=null) {
                listener.stats(koveHard?"正在协商凯越 800X 硬汉，请在仪表按 ESC":"正在协商凯越 450RR 曼岛Ⅱ H.264…");
                kove.start(route);
                listener.stats("凯越仪表已协商 "+width+"×"+height+"，等待画面");
            } else if(zx!=null) {
                String model = profile.zxmoto500rr() ? "张雪 500RR" : "张雪 820R";
                listener.stats("正在协商"+model+"…");
                ZxmotoConnection.Geometry geometry=zx.start(route);
                width=geometry.width();height=geometry.height();fps=geometry.fps();bitrate=geometry.bitrate();
                listener.stats(model+" 已协商 "+width+"×"+height+"，等待画面");
            } else if(pxc!=null) {
                pxc.start();
                width=pxc.mediaWidth();height=pxc.mediaHeight();
                listener.stats((profile.easyConn()?"EasyConn":"极核")+" 仪表已协商 "+width+"×"+height+"，等待画面");
            }
            else if(!self) {
                video=socket(5012);control=socket(5013);
                listener.log("UDP 已绑定 "+route.local().getHostAddress()+":5012/5013 → "+route.remote().getHostAddress()+
                    (route.network()==null?"（P2P 本地地址绑定）":"（P2P Network 绑定）"));
            }
            if (ity!=null || t150!=null || pxc!=null || kove!=null || zx!=null || nx!=null || sq!=null || thinker!=null || declared!=null)
                listener.negotiated();
            listener.geometry(width,height);
            if(capture!=null)saved=new FileOutputStream(capture);
            MediaFormat format=MediaFormat.createVideoFormat("video/avc",width,height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE,bitrate);format.setInteger(MediaFormat.KEY_FRAME_RATE,fps);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,profile.rc401()?0:nx!=null?2:1);
            format.setInteger(MediaFormat.KEY_PRIORITY,0);
            format.setInteger(MediaFormat.KEY_LATENCY,1); // Encoder hint; actual support is device dependent.
            if(Build.VERSION.SDK_INT>=29)format.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
            format.setInteger(MediaFormat.KEY_PROFILE, kove==null
                ? MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline : MediaCodecInfo.CodecProfileLevel.AVCProfileMain);
            int level=StreamProfile.avcLevel(width,height,fps);
            format.setInteger(MediaFormat.KEY_LEVEL,nx!=null?MediaCodecInfo.CodecProfileLevel.AVCLevel22:level==30?MediaCodecInfo.CodecProfileLevel.AVCLevel3:level==31?MediaCodecInfo.CodecProfileLevel.AVCLevel31:MediaCodecInfo.CodecProfileLevel.AVCLevel4);
            MediaCodecList encoders=new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            String name=encoders.findEncoderForFormat(format);
            boolean software=false;
            if (nx != null) {
                // The NX receiver was tested with the Android software encoder in #326.
                for (MediaCodecInfo info : encoders.getCodecInfos()) {
                    if (info.isEncoder() && (info.getName().equals("c2.android.avc.encoder")
                            || info.getName().equals("OMX.google.h264.encoder"))) {
                        name=info.getName();
                        software=true;
                        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
                        break;
                    }
                }
            }
            try {
                if(name==null)throw new IllegalStateException("没有Surface H.264编码器");
                codec=MediaCodec.createByCodecName(name);codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
                if (!software) gpu=new GpuEncoderSurface(codec.createInputSurface(),width,height);
                codec.start();
                listener.log(software ? "小牛 NX 使用软件编码器 YUV 输入" : "输入路径：OpenGL → 编码器Surface（省去CPU RGB→YUV，来源仍为Bitmap）");
            } catch(Exception e) {
                if(gpu!=null){gpu.close();gpu=null;}
                if(codec!=null){codec.release();codec=null;}
                listener.log("首选编码器初始化不可用，回退系统 YUV 输入："+e.getMessage());
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
                name=new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);
                if(name==null)throw new IllegalStateException("手机没有支持此配置的 H.264 编码器");
                codec=MediaCodec.createByCodecName(name);codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);codec.start();
            }
            if(Build.VERSION.SDK_INT>=29)listener.log("编码器能力：硬件加速="+codec.getCodecInfo().isHardwareAccelerated()+"，纯软件="+codec.getCodecInfo().isSoftwareOnly());
            listener.log("编码器 "+name+"，"+width+"×"+height+(kove==null?" Baseline / ":" Main / ")+fps+"fps / "+bitrate/1000+"kbps；约每"+(nx==null?"0.5":"2")+"秒请求关键帧");
            bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            int[] rgb=gpu==null?new int[width*height]:null;
            byte[] yRow=gpu==null?new byte[width]:null;
            NinebotProtocol protocol=new NinebotProtocol();MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            Kcp kcp=null;
            if(profile.transport()==StreamProfile.Transport.KCP && control!=null) {
                byte[] initial=NinebotProtocol.heartbeat(0);
                control.send(new DatagramPacket(initial,initial.length));
                byte[] reset=NinebotProtocol.bye();
                control.send(new DatagramPacket(reset,reset.length));
                long deadline=SystemClock.elapsedRealtime()+3000;
                Long conversation=null;
                while(!stopped && SystemClock.elapsedRealtime()<deadline) {
                    DatagramPacket response=new DatagramPacket(new byte[2048],2048);
                    try{control.receive(response);}catch(SocketTimeoutException e){continue;}
                    byte[] reply=Arrays.copyOf(response.getData(),response.getLength());
                    if(reply.length==24 && NinebotProtocol.heartbeatReply(reply)==0) {
                        conversation=NinebotProtocol.kcpConversation(reply);
                        break;
                    }
                }
                if(conversation==null)throw new IOException("七寸未完成KCP会话协商，请检查仪表投屏模式");
                kcp=new Kcp(conversation,(pkt,len)->{
                    if(stopped)throw new InterruptedIOException("已停止");
                    if(video!=null)video.send(new DatagramPacket(pkt,len));
                    packets[0]++;bytes[0]+=len;
                });
                kcp.setNodelay(1,10,2,true);
                kcp.setMtu(1400);kcp.setWndSize(10240,10240);
                listener.log("七寸KCP协商完成：conv="+conversation+"，MTU1400，窗口10240");
            }
            final Kcp kcpRef=kcp;
            byte[] csd=new byte[0];ByteArrayOutputStream partial=new ByteArrayOutputStream();
            long partialPts=-1;boolean partialKey=false;int submitted=0;
            long began=SystemClock.elapsedRealtime(),nextFrame=began,nextBeat=began+1000,nextSync=thinker==null?began+500:began,nextStats=began+1000,firstPts=-1,lastSubmittedAt=-1;
            Map<Integer,Long> probes=new LinkedHashMap<>();
            long lastStatsAt=began,lastSourceFrames=0,lastEncodedFrames=0,sourceFrames=0;
            record Pending(long captured,long ready,long drawStarted,long queued,boolean fresh) {}
            int appliedRate = bitrate;
            boolean submittedOutput = false;
            byte[] pendingVoge = null, lastVoge = null;
            boolean needVogeKey = true;
            Map<Long,Pending> inFlight=new HashMap<>();
            long conversionNs=0,conversionCount=0,codecNs=0,codecCount=0;
            long sourceNs=0,busNs=0,phoneNs=0,phoneMaxNs=0,freshCount=0,sendNs=0,sendMaxNs=0,sendCount=0;
            long inputMaxNs=0,lastOutputNs=0,outputGapMaxNs=0;int keyCount=0,maxFrameBytes=0;
            while(!stopped && (!self || SystemClock.elapsedRealtime()-began<3000)) {
                long now=SystemClock.elapsedRealtime();
                if (declared != null) declared.tick(now);
                if (t7 != null && t7.requestSync()) adjust(codec, 0, true);
                if (voge != null) {
                    voge.checkHealth();
                    if (voge.consumeFreshIdrResetRequest()) {
                        needVogeKey = true;
                        pendingVoge = lastVoge = null;
                        adjust(codec, 0, true);
                    }
                    if (voge.isMediaReady() && !needVogeKey && (pendingVoge != null || lastVoge != null) && voge.awaitFrameRequest(0)) {
                        if (pendingVoge != null) lastVoge = pendingVoge;
                        pendingVoge = null;
                        voge.sendAvc(lastVoge);
                        if (packets[0] == 0) listener.firstSubmission();
                        packets[0]++; bytes[0] += lastVoge.length;
                    }
                }
                if(nx!=null) nx.checkHealth();
                if(ity!=null) ity.check();
                if(t150!=null) t150.checkHealth();
                if(kove!=null) kove.tick(now);
                if(zx!=null) zx.checkHealth();
                if(thinker!=null) thinker.checkHealth();
                if(sq!=null) sq.checkHealth();
                if ((voge==null || (pendingVoge==null && inFlight.isEmpty())) &&
                        (kcpRef==null || kcpRef.waitSnd()<256) && inFlight.size()<2 && FramePacing.shouldSubmit(now,nextFrame,lastSubmittedAt,source.hasFreshFrame(),fps)) {
                    if(now>=nextSync) {Bundle b=new Bundle();b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0);codec.setParameters(b);nextSync=now+(nx==null?500:2000);}
                    long drawStartedNs=SystemClock.elapsedRealtimeNanos();
                    int input=source.draw(canvas,paint,submitted)?(gpu!=null?0:codec.dequeueInputBuffer(0)):-1;
                    if(input>=0) {
                        long pts=(now-began)*1000;
                        if(gpu!=null)gpu.submit(bitmap,pts,source.freshFrame());
                        else {
                            bitmap.getPixels(rgb,0,width,0,0,width,height);
                            Image image=codec.getInputImage(input);
                            if(image==null)throw new IllegalStateException("编码器未提供 YUV 输入图像，需适配此手机输入格式");
                            try{writeYuv(image,rgb,width,height,yRow);}finally{image.close();}
                            codec.queueInputBuffer(input,0,width*height*3/2,pts,0);
                        }
                        long queuedNs=SystemClock.elapsedRealtimeNanos();
                        conversionNs+=queuedNs-drawStartedNs;conversionCount++;
                        inputMaxNs=Math.max(inputMaxNs,queuedNs-drawStartedNs);
                        long captured=source.captureStartedNs(),ready=source.readyNs();
                        inFlight.put(pts,new Pending(captured>0?captured:drawStartedNs,ready>0?ready:drawStartedNs,drawStartedNs,queuedNs,source.freshFrame()));submitted++;
                        source.submitted();lastSubmittedAt=now;
                        nextFrame=FramePacing.nextDeadline(now,nextFrame,fps);
                    }
                }
                int output;
                while((output=codec.dequeueOutputBuffer(info,0))!=MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if(output==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat actual=codec.getOutputFormat();csd=new byte[0];
                        for(String k:new String[]{"csd-0","csd-1"})if(actual.containsKey(k))csd=Avc.join(csd,Avc.annexB(Avc.bytes(actual.getByteBuffer(k))));
                        listener.log("实际输出 "+actual);continue;
                    }
                    if(output<0)continue;
                    byte[] data;
                    try {
                        ByteBuffer b=codec.getOutputBuffer(output);
                        if(b==null||info.size==0)continue;
                        b.position(info.offset);b.limit(info.offset+info.size);data=Avc.bytes(b);
                    } finally {codec.releaseOutputBuffer(output,false);}
                    if((info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0){csd=Avc.annexB(data);continue;}
                    boolean key=(info.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0;
                    if(partial.size()>0 && partialPts!=info.presentationTimeUs)throw new IllegalStateException("编码器分片 PTS 不一致");
                    partialPts=info.presentationTimeUs;partialKey|=key;partial.write(data,0,data.length);
                    if((info.flags&MediaCodec.BUFFER_FLAG_PARTIAL_FRAME)!=0)continue;
                    Pending pending=inFlight.remove(info.presentationTimeUs);
                    if(pending!=null){codecNs+=SystemClock.elapsedRealtimeNanos()-pending.queued();codecCount++;}
                    data=Avc.annexB(partial.toByteArray());partial.reset();key=partialKey||Avc.hasNal(data,5);partialKey=false;
                    if(key && (!Avc.hasNal(data,7)||!Avc.hasNal(data,8)))data=Avc.join(csd,data);
                    if(key && (!Avc.hasNal(data,7)||!Avc.hasNal(data,8)))throw new IllegalStateException("关键帧缺少 SPS/PPS");
                    if ((thinker != null || zx != null || ity != null) && firstPts < 0 && !key) continue;
                    if(firstPts<0)firstPts=info.presentationTimeUs;
                    long timestamp=Math.max(0,(info.presentationTimeUs-firstPts)/1000);
                    if(saved!=null)saved.write(data);
                    long sendStartedNs=SystemClock.elapsedRealtimeNanos();
                    if (declared != null) {
                        declared.send(data,key,timestamp);
                        packets[0]++; bytes[0]+=data.length;
                    } else if (t7 != null) {
                        if (t7.offer(data,key)) { packets[0]++; bytes[0]+=data.length; }
                    } else if (voge != null) {
                        if (key) needVogeKey = false;
                        if (!needVogeKey && (pendingVoge == null || key)) pendingVoge = data;
                    } else if (nx != null) {
                        nx.send(data);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else if (ity != null) {
                        ity.send(data);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else if (t150 != null) {
                        if (t150.send(data,timestamp,now)) {
                            packets[0]++;
                            bytes[0]+=data.length;
                        }
                        if(now-lastAckReport>=1000){listener.acknowledged(now);lastAckReport=now;}
                    } else if(kove!=null) {
                        kove.send(data,timestamp);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else if (zx != null) {
                        zx.send(data,timestamp,now);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else if (thinker != null) {
                        thinker.send(data);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else if(sq!=null) {
                        sq.sendVideo(data);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else if(pxc!=null) {
                        try {
                            pxc.sendAvc(data);
                        } catch (IOException error) {
                            if (listener.pxcTrace() != null) listener.pxcTrace().failed(10920, error);
                            throw error;
                        }
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else protocol.sendFrame(data,timestamp,key,repeatKey,p->{
                        if(stopped)throw new InterruptedIOException("已停止");
                        if(kcpRef!=null){kcpRef.send(p);kcpRef.update(SystemClock.elapsedRealtime());}
                        else{if(video!=null)video.send(new DatagramPacket(p,p.length));packets[0]++;bytes[0]+=p.length;}
                    });frames++;
                    if (!submittedOutput && !self && voge == null && (packets[0] > 0 || kcpRef != null)) {
                        submittedOutput = true;
                        listener.firstSubmission();
                    }
                    long sentNs=SystemClock.elapsedRealtimeNanos(),sendElapsed=sentNs-sendStartedNs;
                    if(lastOutputNs>0)outputGapMaxNs=Math.max(outputGapMaxNs,sentNs-lastOutputNs);
                    lastOutputNs=sentNs;maxFrameBytes=Math.max(maxFrameBytes,data.length);if(key)keyCount++;
                    sendNs+=sendElapsed;sendMaxNs=Math.max(sendMaxNs,sendElapsed);sendCount++;
                    if(pending!=null && pending.fresh()) {
                        sourceNs+=Math.max(0,pending.ready()-pending.captured());
                        busNs+=Math.max(0,pending.drawStarted()-pending.ready());
                        long age=Math.max(0,sentNs-pending.captured());phoneNs+=age;phoneMaxNs=Math.max(phoneMaxNs,age);freshCount++;
                    }
                }
                now=SystemClock.elapsedRealtime();
                long fresh=source.freshFrames();sourceFrames=Math.max(sourceFrames,fresh<0?submitted:fresh);
                if(kcpRef!=null && video!=null) {
                    for(int n=0;n<16;n++) {
                        DatagramPacket ack=new DatagramPacket(new byte[2048],2048);
                        try{video.receive(ack);}catch(SocketTimeoutException e){break;}
                        if (kcpRef.input(Arrays.copyOf(ack.getData(),ack.getLength())) == 0 && now-lastAckReport >= 1000) {
                            listener.acknowledged(now);
                            lastAckReport=now;
                        }
                    }
                    kcpRef.update(now);
                    if(kcpRef.getState()<0)throw new KcpLinkLost();
                }
                if(control!=null) {
                    if(now>=nextBeat) {
                        byte[] beat=NinebotProtocol.heartbeat(++counter);control.send(new DatagramPacket(beat,beat.length));
                        probes.put(counter,now);while(probes.size()>8)probes.remove(probes.keySet().iterator().next());nextBeat=now+1000;
                    }
                    for(int n=0;n<8;n++) {
                        DatagramPacket response=new DatagramPacket(new byte[2048],2048);
                        try{control.receive(response);}catch(SocketTimeoutException e){break;}
                        byte[] p=Arrays.copyOf(response.getData(),response.getLength());int c=NinebotProtocol.heartbeatReply(p);
                        Long sent=probes.remove(c);
                        if (profile.transport()==StreamProfile.Transport.DIRECT) {
                            if (sent!=null) quality.sample(SystemClock.elapsedRealtime()-sent,now);
                            boolean sync = sent==null && quality.report(p,now);
                            int nextRate = quality.rate(bitrate);
                            if (sync || appliedRate!=nextRate) {
                                adjust(codec,nextRate,sync);
                                appliedRate=nextRate;
                                listener.log("九号自适应码率 " + nextRate/1000 + " kbps");
                            }
                        }
                        if(sent!=null){replies++;lastReply=now;listener.acknowledged(now);listener.log("RTCP #"+c+" 回应，往返 "+(SystemClock.elapsedRealtime()-sent)+"ms");}
                        else listener.log("RTCP RX "+p.length+"B "+NinebotProtocol.hex(p,48));
                    }
                }
                if(now>=nextStats) {
                    long elapsed=Math.max(1,now-lastStatsAt);
                    String rates=String.format(Locale.US,"来源 %.1f FPS · 编码 %.1f FPS",(sourceFrames-lastSourceFrames)*1000.0/elapsed,(frames-lastEncodedFrames)*1000.0/elapsed);
                    listener.stats((self?"本机自检":"发送中")+" · "+rates+"\n累计编码 "+frames+" 帧 · "+(tcp?"TCP":"RTP")+" "+packets[0]+" 包 / "+bytes[0]/1024+" KiB\n"+
                        (self?"未发送网络数据":zeeho?"仪表已请求 "+packets[0]+" 帧":sq!=null?"已提交 "+packets[0]+" 帧供仪表拉取":ity!=null||t150!=null||nx!=null||kove!=null||thinker!=null||zx!=null?"已发送 "+packets[0]+" 帧":"仪表 RTCP 回应 "+replies+" 次"+(lastReply==0?"；尚无回应":"；距上次 "+(now-lastReply)/1000+" 秒")));
                    listener.log("FPS："+rates+"，目标 "+fps+" FPS");
                    if(kcpRef!=null)listener.log("KCP待确认/排队："+kcpRef.waitSnd()+"段");
                    listener.log(String.format(Locale.US,"手机耗时：画面合成+输入准备 %.1f ms/帧，编码提交至输出 %.1f ms/帧，待编码 %d 帧（非端到端延迟）",
                        conversionNs/1e6/Math.max(1,conversionCount),codecNs/1e6/Math.max(1,codecCount),inFlight.size()));
                    if(freshCount>0)listener.log(String.format(Locale.US,"新来源帧：采集转换 %.1f ms，等候编码 %.1f ms，处理开始至发送返回 %.1f / 最大 %.1f ms（%d帧；不含仪表显示/空口排队）",
                        sourceNs/1e6/freshCount,busNs/1e6/freshCount,phoneNs/1e6/freshCount,phoneMaxNs/1e6,freshCount));
                    listener.log(String.format(Locale.US,"封包/发送：平均 %.1f / 最大 %.1f ms/帧",sendNs/1e6/Math.max(1,sendCount),sendMaxNs/1e6));
                    listener.log(String.format(Locale.US,"节奏：来源最大间隔 %.1f ms，输出最大间隔 %.1f ms，输入最长 %.1f ms，最大压缩帧 %.1f KiB，关键帧 %d（静止补帧间隔会变长）",
                        source.maxReadyGapNs()/1e6,outputGapMaxNs/1e6,inputMaxNs/1e6,maxFrameBytes/1024.0,keyCount));
                    inputMaxNs=0;outputGapMaxNs=0;keyCount=0;maxFrameBytes=0;
                    sourceNs=0;busNs=0;phoneNs=0;phoneMaxNs=0;freshCount=0;sendNs=0;sendMaxNs=0;sendCount=0;
                    conversionNs=0;conversionCount=0;codecNs=0;codecCount=0;
                    lastStatsAt=now;lastSourceFrames=sourceFrames;lastEncodedFrames=frames;
                    nextStats=now+1000;
                }
                LockSupport.parkNanos(1000000);
            }
            listener.log((self?"SELF_TEST_OK":"发送结束")+"：来源更新 "+sourceFrames+" 帧，编码 "+frames+" 帧，封包 "+packets[0]+" 个"+(tcp?"（TCP）":"，RTCP 回应 "+replies+" 次")+
                (capture==null?"":"，本机视频="+capture.getName()));
        } catch(Exception e) {
            if (!stopped) {
                if (listener.pxcTrace() != null) listener.pxcTrace().failed(0, e);
                listener.log("会话失败："+e.getClass().getSimpleName()+" / "+e.getMessage());
                if (route != null && !tcp && isUdpTransportLoss(e)) {
                    transportFailure = "九号仪表传输中断：" + e.getMessage();
                } else if (route != null && pxc != null && pxc.shouldReopen(e)) {
                    transportFailure = profile.zontes175V() ? "升仕 175V 传输中断" :
                        profile.cfmoto800Nk() ? "春风 800NK 标准版传输中断" : "无极 SR250GT 传输中断";
                } else if (zx != null && zx.shouldReopen(e)) {
                    transportFailure = "张雪 500RR 传输中断";
                } else if (t150 != null && e instanceof IOException) {
                    String reason = e.getMessage() == null ? "" : e.getMessage();
                    if (!reason.contains("仪表请求停止投屏") && !reason.contains("会话已停止"))
                        transportFailure = "天鹰 TA150 传输中断" + (reason.isEmpty() ? "" : "：" + reason);
                }
            }
        }
        finally {
            if (declared != null) declared.close();
            if (t7 != null) { t7.close(); seven=null; }
            if (voge != null) { voge.stop(); vogeServer=null; }
            if(sq!=null){sq.close();shouqu=null;}
            if(nx!=null){nx.close();niuConnection=null;}
            if(ity!=null){ity.close();erya=null;}
            if(kove!=null){kove.close();kove450RR=null;}
            if(zx!=null){if(stopped)zx.finish();else zx.close();zxmoto=null;}
            if(t150!=null){if(stopped)t150.close();else t150.finish();eryaT150=null;}
            if (thinker != null) {
                thinker.close();
                thinkerRide = null;
            }
            if(pxc!=null){pxc.finishMedia();pxc.close();tailing=null;}
            if(control!=null) {try {byte[] b=NinebotProtocol.bye();control.send(new DatagramPacket(b,b.length));}catch(Exception ignored){} control.close();control=null;}
            if(video!=null){video.close();video=null;}
            if(codec!=null){try{codec.stop();}catch(Exception ignored){}codec.release();}
            if(gpu!=null)gpu.close();
            if(bitmap!=null)bitmap.recycle();if(saved!=null)try{saved.close();}catch(IOException ignored){}
            source.close();
            if (thinker != null) thinkerRideBle.awaitClosed();
            if (transportFailure != null && !stopped) listener.transportLost(transportFailure);
            else listener.finished();
        }
    }
    private static boolean isTransientJpegSocketError(Exception error) {
        if (error instanceof PortUnreachableException || error instanceof NoRouteToHostException) return true;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ErrnoException errno) {
                return errno.errno == OsConstants.ECONNREFUSED || errno.errno == OsConstants.EHOSTUNREACH
                    || errno.errno == OsConstants.ENETUNREACH || errno.errno == OsConstants.ENETDOWN
                    || errno.errno == OsConstants.EADDRNOTAVAIL || errno.errno == OsConstants.ENOBUFS
                    || errno.errno == OsConstants.EAGAIN;
            }
        }
        return false;
    }

    private boolean openJpegSockets() throws Exception {
        boolean waitingForRoute = false;
        while (!stopped) {
            try {
                video = socket(NinebotProtocol.VIDEO_PORT);
                control = socket(NinebotProtocol.CONTROL_PORT);
                return true;
            } catch (Exception error) {
                if (video != null) {
                    video.close();
                    video = null;
                }
                if (!isTransientJpegSocketError(error)) throw error;
                if (!waitingForRoute) {
                    String message = "九号 4.3 寸：仪表网络尚未就绪，正在重试";
                    listener.stats(message);
                    listener.log(message + "（" + error.getMessage() + "）");
                    waitingForRoute = true;
                }
                SystemClock.sleep(250);
            }
        }
        return false;
    }

    private void runDeclaredJpeg() {
        Bitmap bitmap = null;
        String error = null;
        try {
            declared = new DeclaredOutput(external,route);
            if (stopped) return;
            int[] size = declared.start();
            listener.negotiated();
            listener.geometry(size[0],size[1]);
            bitmap = Bitmap.createBitmap(size[0],size[1],Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(65536);
            int frames = 0;
            long next = 0;
            while (!stopped) {
                long now = SystemClock.elapsedRealtime();
                declared.tick(now);
                if (now >= next && source.draw(canvas,paint,frames)) {
                    for (int q=80; q>=30; q-=10) {
                        buffer.reset();
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG,q,buffer)) throw new IOException("JPEG 编码失败");
                        if (buffer.size()<=external.getRules().getInt("frameLimit")) break;
                    }
                    declared.send(buffer.toByteArray(),false,System.currentTimeMillis());
                    source.submitted();
                    if (++frames == 1) { listener.firstSubmission(); listener.stats("外部预设已发送首帧"); }
                    next = now + 1000/size[2];
                }
                LockSupport.parkNanos(5000000);
            }
        } catch (Exception e) {
            if (!stopped) error = "外部预设连接失败，请检查网络和仪表应答";
        } finally {
            if (declared != null) declared.close();
            if (bitmap != null) bitmap.recycle();
            source.close();
            listener.finished(error);
        }
    }

    private void runJpeg() {
        Bitmap bitmap=null;FileOutputStream saved=null;
        NinebotJpegProtocol protocol=new NinebotJpegProtocol(new java.security.SecureRandom().nextInt());
        long timestampBase=new java.security.SecureRandom().nextInt()&0xffffffffL,lastTimestamp=timestampBase;
        long[] packetCount={0},byteCount={0};int frames=0,replies=0,counter=0;
        boolean self=route==null;
        NinebotJpegHeartbeat heartbeat = new NinebotJpegHeartbeat();
        String finishedReason = null;
        jpegSender = Thread.currentThread();
        boolean liveFrames = source.observeFrames(() -> LockSupport.unpark(jpegSender));
        try {
            if (!self && !openJpegSockets()) return;
            if(capture!=null)saved=new FileOutputStream(capture);
            bitmap=Bitmap.createBitmap(profile.width(),profile.height(),Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream encoded=new ByteArrayOutputStream(32768);
            long began=SystemClock.elapsedRealtime(),nextFrame=began,nextBeat=began,nextStats=began+1000;
            long lastFrame = -1;
            byte[] cachedJpeg = null;
            long priorFrames=0,priorAt=began;
            listener.log("JPEG/RTP："+profile.width()+"×"+profile.height()+" / "+profile.fps()+"FPS / 质量"+profile.jpegQuality()+"；1400字节分片，不使用H.264关键帧重复");
            if (!self) {
                listener.log("UDP "+route.local().getHostAddress()+":5012/5013 → "+route.remote().getHostAddress()+"（已验证P2P路由）");
                listener.stats("等待九号 4.3 寸仪表回应…");
            }
            while(!stopped && (!self || SystemClock.elapsedRealtime()-began<3000)) {
                long now=SystemClock.elapsedRealtime();
                if (!self) {
                    if (now >= nextBeat) {
                        int id = counter++;
                        byte[] probe = NinebotJpegProtocol.heartbeat(id);
                        try {
                            control.send(new DatagramPacket(probe, probe.length));
                            heartbeat.sent(id, SystemClock.elapsedRealtime());
                        } catch (IOException error) {
                            if (!isTransientJpegSocketError(error)) throw error;
                        }
                        nextBeat = now + 1_000;
                    }
                    for (int n = 0; n < 8 && !stopped; n++) {
                        DatagramPacket response = new DatagramPacket(new byte[2048], 2048);
                        try {
                            control.receive(response);
                        } catch (SocketTimeoutException timeout) {
                            break;
                        } catch (IOException error) {
                            if (!isTransientJpegSocketError(error)) throw error;
                            break;
                        }
                        byte[] packet = Arrays.copyOf(response.getData(), response.getLength());
                        int id = NinebotProtocol.heartbeatReply(packet);
                        long delay = heartbeat.receive(id, SystemClock.elapsedRealtime());
                        int oldQuality = quality.quality(profile.jpegQuality());
                        if (delay >= 0) quality.sample(delay, now);
                        else quality.report(packet, now, protocol.streamId());
                        if (oldQuality != quality.quality(profile.jpegQuality())) cachedJpeg = null;
                        if (delay >= 0) {
                            replies++;
                            listener.acknowledged(SystemClock.elapsedRealtime());
                            if (replies == 1) listener.log("九号 4.3 寸收到有效 RTCP 回应 #" + id + "，往返 " + delay + "ms");
                        }
                    }
                    now = SystemClock.elapsedRealtime();
                    NinebotJpegHeartbeat.State state = heartbeat.state(now);
                    if (state == NinebotJpegHeartbeat.State.LOST) {
                        finishedReason = "九号 4.3 寸仪表已停止回应，投屏已结束";
                        listener.log(finishedReason);
                        break;
                    }
                    if (state == NinebotJpegHeartbeat.State.WAITING) {
                        if (now >= nextStats) {
                            listener.stats("等待九号 4.3 寸仪表回应，请检查仪表是否已进入投屏模式");
                            nextStats = now + 1_000;
                        }
                        LockSupport.parkNanos(5_000_000);
                        continue;
                    }
                }
                if(now>=nextFrame && (!liveFrames || source.hasFreshFrame() || lastFrame >= 0 && now-lastFrame>=500)) {
                    if(source.draw(canvas,paint,frames)) {
                        if (cachedJpeg == null || !liveFrames || source.freshFrame()) {
                            encoded.reset();
                            if (!bitmap.compress(Bitmap.CompressFormat.JPEG,quality.quality(profile.jpegQuality()),encoded)) throw new IOException("JPEG编码失败");
                            cachedJpeg = encoded.toByteArray();
                        }
                        if (!self && heartbeat.state(SystemClock.elapsedRealtime()) != NinebotJpegHeartbeat.State.READY) continue;
                        byte[] data=cachedJpeg;lastTimestamp=(timestampBase+now-began)&0xffffffffL;
                        lastFrame = now;
                        if(saved!=null)saved.write(data);
                        try {
                            protocol.sendFrame(data,lastTimestamp,p->{
                                if(stopped)throw new InterruptedIOException("已停止");
                                if(video!=null)video.send(new DatagramPacket(p,p.length));packetCount[0]++;byteCount[0]+=p.length;
                            });
                            if (++frames == 1 && !self) listener.firstSubmission();
                        } catch (IOException error) {
                            if (!isTransientJpegSocketError(error)) throw error;
                        }
                        source.submitted();
                    }
                    nextFrame=liveFrames ? now + (1000 + profile.fps() - 1) / profile.fps()
                        : FramePacing.nextDeadline(SystemClock.elapsedRealtime(),nextFrame,profile.fps());
                }
                now=SystemClock.elapsedRealtime();
                if(now>=nextStats) {
                    long fresh=source.freshFrames();
                    String status = self ? "本机自检" : frames == 0 ? "仪表已回应，等待发送画面" : "手机已发送画面，仪表显示状态未知";
                    listener.stats(status+String.format(Locale.US," · %.1f FPS",(frames-priorFrames)*1000.0/Math.max(1,now-priorAt))+"\nJPEG "+frames+"帧 · RTP "+packetCount[0]+"包 / "+byteCount[0]/1024+"KiB · RTCP回应 "+replies+"次");
                    listener.log("JPEG统计：来源 "+(fresh<0?frames:fresh)+" 帧，编码 "+frames+" 帧，发送 "+packetCount[0]+" 包，回应 "+replies+" 次");
                    priorFrames=frames;priorAt=now;nextStats=now+1000;
                }
                long delay = liveFrames && !source.hasFreshFrame()
                    ? 20 : Math.max(1, Math.min(20, nextFrame - SystemClock.elapsedRealtime()));
                LockSupport.parkNanos(delay * 1_000_000);
            }
            listener.log((self?"JPEG_SELF_TEST_OK":"JPEG发送结束")+"：编码 "+frames+" 帧，RTP "+packetCount[0]+" 包，RTCP回应 "+replies+" 次"+(capture==null?"":"，本机文件="+capture.getName()));
        }catch(Exception e){
            if (!stopped) {
                finishedReason = "JPEG会话失败："+e.getClass().getSimpleName()+" / "+e.getMessage();
                listener.log(finishedReason);
            }
        }
        finally {
            source.observeFrames(null);
            jpegSender = null;
            if (control != null) {
                if (heartbeat.state(SystemClock.elapsedRealtime()) == NinebotJpegHeartbeat.State.READY) {
                    try {
                        byte[] goodbye = protocol.bye(lastTimestamp, System.currentTimeMillis());
                        control.send(new DatagramPacket(goodbye, goodbye.length));
                    } catch (IOException ignored) {}
                }
                control.close();
                control = null;
            }
            if(video!=null){video.close();video=null;}if(bitmap!=null)bitmap.recycle();
            if(saved!=null)try{saved.close();}catch(IOException ignored){}source.close();listener.finished(finishedReason);
        }
    }
    private void runEryaJpeg() {
        Bitmap bitmap = null;
        String reason = null;
        try (EryaConnection connection = new EryaConnection(false)) {
            erya = connection;
            if (stopped) return;
            listener.stats("正在协商凯越曼岛Ⅱ Erya JPEG…");
            EryaConnection.Size size = connection.start(route, ports);
            listener.geometry(size.width(),size.height());
            listener.negotiated();
            listener.stats("曼岛Ⅱ 已协商 "+size.width()+"×"+size.height()+"，等待图片应答");
            bitmap = Bitmap.createBitmap(size.width(),size.height(),Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
            int frames = 0;
            long next = SystemClock.elapsedRealtime();
            while (!stopped) {
                connection.check();
                long now = SystemClock.elapsedRealtime();
                if (now < next) {
                    LockSupport.parkNanos((next-now)*1_000_000);
                    continue;
                }
                if (source.draw(canvas,paint,frames)) {
                    jpeg.reset();
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG,profile.jpegQuality(),jpeg))
                        throw new IOException("JPEG 编码失败");
                    connection.send(jpeg.toByteArray());
                    source.submitted();
                    if (++frames == 1) {
                        listener.peerRequestedFrame();
                        listener.firstSubmission();
                        listener.stats("曼岛Ⅱ 已开始发送 JPEG");
                    }
                }
                next = FramePacing.nextDeadline(SystemClock.elapsedRealtime(),next,profile.fps());
            }
        } catch (Exception error) {
            if (!stopped) {
                reason = "Erya 投屏失败：" + error.getMessage();
                listener.log(reason);
            }
        } finally {
            erya = null;
            if (bitmap != null) bitmap.recycle();
            source.close();
            listener.finished(reason);
        }
    }

    private void runYadea() {
        Bitmap bitmap = null;
        String reason = null;
        YadeaConnection connection = new YadeaConnection(listener::log);
        yadea = connection;
        jpegSender = Thread.currentThread();
        try {
            if (stopped) return;
            listener.stats("正在连接雅迪仪表…");
            YadeaProtocol.Display display = connection.start(route);
            if (stopped) return;
            int width = display.width(), height = display.height(), fps = display.fps();
            // 雅迪 5 寸仪表 0x20 回来的是 800×384，但屏幕画面区实际按 800×400 显示（雅迪助手的约定）；
            // 按 384 出图会在上下各留一条黑边，接近全屏但铺不满。
            if (width == 800 && height < 480) height = 400;
            listener.yadeaDisplay(width, height, fps);
            listener.log("雅迪 JPEG / UDP：" + width + "×" + height + " / " + fps + "FPS；1434 字节分片，单帧上限 80 KiB");
            listener.stats("正在投屏 · " + width + "×" + height + " · JPEG · " + fps + " FPS，等待画面…");
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream encoded = new ByteArrayOutputStream(32768);
            int[] qualities = width * height > 320 * 240
                ? new int[]{72, 64, 54, 44, 34, 22, 12}
                : new int[]{80, 72, 62, 50, 35, 20, 10};
            int adaptiveIndex = 0, lowByteStreak = 0;
            byte[] cachedJpeg = null;
            source.observeFrames(() -> LockSupport.unpark(jpegSender));
            long began = SystemClock.elapsedRealtime();
            long nextFrame = began, nextHealth = began, nextStats = began + 1000, nextLog = began + 5000;
            long lastTransientLog = 0, statsAt = began, statsBytes = 0, statsMax = 0, totalBytes = 0;
            int frames = 0, datagrams = 0, skipped = 0, statsFrames = 0, statsSkipped = 0;
            while (!stopped) {
                long now = SystemClock.elapsedRealtime();
                if (now >= nextHealth) {
                    connection.checkHealth();
                    nextHealth = SystemClock.elapsedRealtime() + 100;
                    now = SystemClock.elapsedRealtime();
                }
                if (now >= nextFrame) {
                    boolean fresh = source.hasFreshFrame();
                    if ((fresh || cachedJpeg == null) && source.draw(canvas, paint, frames)) {
                        if (fresh || cachedJpeg == null) {
                            int startIndex = Math.min(adaptiveIndex, qualities.length - 1);
                            if (startIndex > 0 && lowByteStreak >= 8) {
                                startIndex--;
                                lowByteStreak = 0;
                            }
                            byte[] chosen = null;
                            int chosenIndex = -1;
                            for (int index = startIndex; index < qualities.length; index++) {
                                encoded.reset();
                                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, qualities[index], encoded)) break;
                                int size = encoded.size();
                                if (size > 0 && size <= YadeaProtocol.IMAGE_HARD_LIMIT) {
                                    chosen = encoded.toByteArray();
                                    chosenIndex = index;
                                    break;
                                }
                            }
                            if (chosen != null) {
                                cachedJpeg = chosen;
                                adaptiveIndex = chosenIndex;
                                if (chosenIndex > 0 && chosen.length <= YadeaProtocol.IMAGE_HARD_LIMIT * 72 / 100) lowByteStreak++;
                                else lowByteStreak = 0;
                            } else {
                                skipped++;
                                statsSkipped++;
                            }
                        }
                        source.submitted();
                    }
                    nextFrame = FramePacing.nextDeadline(SystemClock.elapsedRealtime(), nextFrame, fps);
                    if (cachedJpeg != null) {
                        try {
                            int packets = connection.sendJPEG(cachedJpeg, System.currentTimeMillis());
                            datagrams += packets;
                            frames++;
                            statsFrames++;
                            totalBytes += cachedJpeg.length;
                            statsBytes += cachedJpeg.length;
                            if (cachedJpeg.length > statsMax) statsMax = cachedJpeg.length;
                        } catch (IOException error) {
                            if (stopped) break;
                            if (!isTransientJpegSocketError(error)) throw error;
                            skipped++;
                            statsSkipped++;
                            long at = SystemClock.elapsedRealtime();
                            if (at - lastTransientLog >= 5000) {
                                lastTransientLog = at;
                                listener.log("雅迪 UDP 发送缓冲区繁忙，已跳过一帧：" + error.getMessage());
                            }
                        }
                    }
                }
                now = SystemClock.elapsedRealtime();
                if (now >= nextStats) {
                    listener.stats("正在投屏 · " + width + "×" + height + " · JPEG · " + fps + " FPS\n已发送 " +
                        frames + " 帧 · UDP " + datagrams + " 包 / " + totalBytes / 1024 + " KiB" +
                        (skipped > 0 ? " · 跳过 " + skipped + " 帧" : ""));
                    nextStats = now + 1000;
                }
                if (now >= nextLog) {
                    long elapsed = Math.max(1, now - statsAt);
                    listener.log(String.format(Locale.US, "雅迪窗口 %.1f 秒：发送 %.1f FPS，JPEG 平均 %.1f / 最大 %.1f KiB，跳过 %d 帧",
                        elapsed / 1000.0, statsFrames * 1000.0 / elapsed,
                        statsFrames == 0 ? 0.0 : statsBytes / 1024.0 / statsFrames,
                        statsMax / 1024.0, statsSkipped));
                    statsAt = now;
                    statsFrames = 0;
                    statsSkipped = 0;
                    statsBytes = 0;
                    statsMax = 0;
                    nextLog = now + 5000;
                }
                LockSupport.parkNanos(Math.max(1, Math.min(20, nextFrame - SystemClock.elapsedRealtime())) * 1_000_000L);
            }
            listener.log("雅迪发送结束：JPEG " + frames + " 帧，UDP " + datagrams + " 包 / " + totalBytes / 1024 + " KiB");
        } catch (Exception failure) {
            if (!stopped) {
                reason = "雅迪投屏失败：" + failure.getMessage();
                listener.log(reason);
            }
        } finally {
            source.observeFrames(null);
            jpegSender = null;
            if (stopped) connection.finish(500);
            else connection.close();
            yadea = null;
            if (bitmap != null) bitmap.recycle();
            source.close();
            listener.finished(reason);
        }
    }
    private void runYunmo() {
        Bitmap bitmap = null;
        String reason = null;
        try (YunmoConnection connection = new YunmoConnection()) {
            yunmo = connection;
            if (stopped) return;
            listener.stats("正在协商 Yunmo 仪表…");
            connection.start(route, profile.width(), profile.height());
            listener.negotiated();
            listener.stats("Yunmo 仪表已协商 "+profile.width()+"×"+profile.height()+"，等待画面");
            bitmap = Bitmap.createBitmap(profile.width(), profile.height(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
            int count = 0;
            long next = SystemClock.elapsedRealtime();
            while (!stopped) {
                long now = SystemClock.elapsedRealtime();
                if (now < next) {
                    LockSupport.parkNanos((next-now)*1_000_000);
                    continue;
                }
                if (source.draw(canvas,paint,count)) {
                    jpeg.reset();
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, profile.jpegQuality(), jpeg)) throw new IOException("JPEG 编码失败");
                    connection.send(jpeg.toByteArray());
                    source.submitted();
                    if (++count == 1) { listener.firstSubmission(); listener.stats("Yunmo 仪表已开始发送 JPEG"); }
                }
                next = FramePacing.nextDeadline(SystemClock.elapsedRealtime(), next, profile.fps());
            }
        } catch (Exception failure) {
            if (!stopped) {
                reason = "Yunmo 投屏失败：" + failure.getMessage();
                listener.log(reason);
            }
        } finally {
            yunmo = null;
            if (bitmap != null) bitmap.recycle();
            source.close();
            listener.finished(reason);
        }
    }

    private void runShouqu() {
        Bitmap bitmap=null;
        String reason=null;
        try(ShouquConnection connection=new ShouquConnection(context,route,profile)) {
            shouqu=connection;
            if(stopped)return;
            listener.stats("正在协商首驱仪表…");
            int height=connection.start();
            listener.negotiated();
            listener.stats("首驱仪表已协商 "+profile.width()+"×"+height+"，等待画面");
            bitmap=Bitmap.createBitmap(profile.width(),height,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);
            Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream jpeg=new ByteArrayOutputStream();
            int frames=0;
            long next=SystemClock.elapsedRealtime();
            while(!stopped) {
                connection.checkHealth();
                long now=SystemClock.elapsedRealtime();
                if(now>=next) {
                    if(source.hasFreshFrame() && source.draw(canvas,paint,frames)) {
                        for(int quality:new int[]{profile.jpegQuality(),50,35,20}) {
                            jpeg.reset();
                            if(bitmap.compress(Bitmap.CompressFormat.JPEG,quality,jpeg) &&
                                jpeg.size()<=ShouquConnection.MAX_JPEG_BYTES) {
                                connection.offer(jpeg.toByteArray());
                                if(++frames==1) { listener.firstSubmission(); listener.stats("首驱 JPEG 已就绪，等待仪表逐帧拉取"); }
                                break;
                            }
                        }
                        source.submitted();
                    }
                    next=FramePacing.nextDeadline(SystemClock.elapsedRealtime(),next,profile.fps());
                }
                LockSupport.parkNanos(Math.max(1,Math.min(25,next-now))*1_000_000);
            }
        } catch(Exception failure) {
            if(!stopped) {
                reason="首驱投屏失败："+failure.getMessage();
                listener.log(reason);
            }
        } finally {
            shouqu=null;
            if(bitmap!=null)bitmap.recycle();
            source.close();
            listener.finished(reason);
        }
    }

    private void runTailing() {
        Bitmap bitmap=null;TailingConnection connection=new TailingConnection(context,route,profile,listener);tailing=connection;
        try {
            if(stopped)return;
            connection.start();if(stopped)return;
            listener.negotiated();
            bitmap=Bitmap.createBitmap(profile.width(),profile.height(),Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream encoded=new ByteArrayOutputStream(32768);
            int frames=0,previous=0;long now=SystemClock.elapsedRealtime(),next=now,at=now,nextLog=now+5000;
            while(!stopped) {
                now=SystemClock.elapsedRealtime();
                if(now>=next) {
                    if(source.draw(canvas,paint,frames)) {
                        encoded.reset();if(!bitmap.compress(Bitmap.CompressFormat.JPEG,profile.jpegQuality(),encoded))throw new IOException("JPEG编码失败");
                        connection.send(encoded.toByteArray());if (++frames == 1) listener.firstSubmission();source.submitted();
                    }
                    next=FramePacing.nextDeadline(SystemClock.elapsedRealtime(),next,profile.fps());
                }
                if(now-at>=1000) {
                    listener.stats(String.format(Locale.US,"台铃会话已就绪 · %.1f FPS\nJPEG %d 帧 · 仪表反馈 %d 次",(frames-previous)*1000.0/(now-at),frames,frames));
                    previous=frames;at=now;
                }
                if(now>=nextLog){listener.log("台铃JPEG累计发送 "+frames+" 帧，仪表有效反馈 "+frames+" 次");nextLog=now+5000;}
                LockSupport.parkNanos(1000000);
            }
        }catch(Exception e){if(!stopped)listener.log("台铃投屏失败："+e.getClass().getSimpleName()+" / "+e.getMessage());}
        finally{connection.close();tailing=null;if(bitmap!=null)bitmap.recycle();source.close();listener.finished();}
    }
    private static void writeYuv(Image image,int[] rgb,int width,int height,byte[] yRow) {
        Image.Plane[] planes=image.getPlanes();
        if(planes.length!=3)throw new IllegalStateException("不是三平面 YUV420 图像");
        ByteBuffer y=planes[0].getBuffer(),u=planes[1].getBuffer(),v=planes[2].getBuffer();
        int y0=y.position(),u0=u.position(),v0=v.position();
        int ys=planes[0].getRowStride(),yp=planes[0].getPixelStride();
        int us=planes[1].getRowStride(),up=planes[1].getPixelStride();
        int vs=planes[2].getRowStride(),vp=planes[2].getPixelStride();
        for(int row=0;row<height;row++) {
          for(int col=0;col<width;col++) {
            int color=rgb[row*width+col],r=(color>>16)&255,g=(color>>8)&255,b=color&255;
            byte luma=(byte)clamp(((66*r+129*g+25*b+128)>>8)+16);
            if(yp==1)yRow[col]=luma;else y.put(y0+row*ys+col*yp,luma);
            if((row&1)==0 && (col&1)==0) {
                int ar=0,ag=0,ab=0;
                for(int dy=0;dy<2;dy++)for(int dx=0;dx<2;dx++){int p=rgb[(row+dy)*width+col+dx];ar+=(p>>16)&255;ag+=(p>>8)&255;ab+=p&255;}
                ar/=4;ag/=4;ab/=4;
                u.put(u0+(row/2)*us+(col/2)*up,(byte)clamp(((-38*ar-74*ag+112*ab+128)>>8)+128));
                v.put(v0+(row/2)*vs+(col/2)*vp,(byte)clamp(((112*ar-94*ag-18*ab+128)>>8)+128));
            }
          }
          if(yp==1){y.position(y0+row*ys);y.put(yRow,0,width);}
        }
    }
    private static int clamp(int n){return Math.max(0,Math.min(255,n));}
}
