package com.example.carwithin;

public record StreamProfile(int width, int height, int fps, int bitrate, int rotation, Scale scale, Codec codec, int jpegQuality, Transport transport, boolean qj550Es) {
    /** Temporary product gate. Set true to restore Ninebot 4.3 UI, preset and saved profiles. Protocol sources stay intact. */
    public static final boolean NINEBOT_JPEG43_ENABLED = true;
    public boolean isAvailable(){return NINEBOT_JPEG43_ENABLED || codec!=Codec.JPEG || transport==Transport.TAILING_TCP;}
    public enum Codec { H264, JPEG }
    public enum Scale { FIT, CROP, STRETCH }
    /** DIRECT sends the private RTP straight to UDP 5012 (five-inch / 4.3-inch). KCP wraps it in
     *  the ikcp conv=3 reliable layer the seven-inch meter requires on the same port. */
    public enum Transport { DIRECT, KCP, TAILING_TCP, ZEEHO_TCP, YUNMO_TCP, KOVE_450RR_TCP, SHOUQU_JPEG_TCP, SHOUQU_SQ_TCP, ZEEHO_SE_PLUS_TCP, ZEEHO_AE2_TCP, KOVE_800X_EY_TCP, EASYCONN_TCP, NS150LA_TCP, NS150GX_TCP, NS125LA_TCP, RT150E_TCP, THINKERRIDE_TCP, EASYCONN_BLE_TCP, CFMOTO_800MTX_TCP, ZONTES_150D_TCP, NWT150_PRO_2025_TCP, ZXMOTO_820R_TCP, UFR150VVL_TCP, QJ600RS_TCP, KOVE800X_TRAVEL23_TCP, RC401_TCP, VOGE_SR250GT_TCP, ZXMOTO_500RR_TCP, PXC_HEARTBEAT_TCP, STORR500_TCP, PXC_LEGACY, PXC_NK_ADVANCED, PXC_552X_25, VOGE_PXC, TAILING_SEVEN, LIKEMOTO_TCP, NIU_NX_TCP, CFMOTO_800NK_TCP, ZONTES_175V_TCP, ERYA_H264_TCP, ERYA_JPEG_TCP, KOVE24_TCP, YADEA_JPEG_UDP }
    public StreamProfile(int width,int height,int fps,int bitrate,int rotation,Scale scale) {
        this(width,height,fps,bitrate,rotation,scale,Codec.H264,80,Transport.DIRECT,false);
    }
    public StreamProfile(int width,int height,int fps,int bitrate,int rotation,Scale scale,Codec codec,int jpegQuality) {
        this(width,height,fps,bitrate,rotation,scale,codec,jpegQuality,Transport.DIRECT,false);
    }
    public StreamProfile(int width,int height,int fps,int bitrate,int rotation,Scale scale,Codec codec,int jpegQuality,Transport transport) {
        this(width,height,fps,bitrate,rotation,scale,codec,jpegQuality,transport,false);
    }
    public static StreamProfile defaults() {
        return h264(848,480);
    }
    /** Seven-inch iOS capture: 1024×600 Baseline L3.1 carried over KCP (conv=3). Nominal 25 FPS from
     *  the decoder; bitrate still unverified so it keeps the shared 2 Mbps default. */
    public static StreamProfile sevenInch() {
        return new StreamProfile(1024,600,25,2000000,0,Scale.FIT,Codec.H264,80,Transport.KCP);
    }
    private static StreamProfile h264(int width, int height) {
        return new StreamProfile(width,height,20,2000000,0,Scale.FIT);
    }
    public static StreamProfile jpeg43(){return new StreamProfile(480,272,10,1500000,0,Scale.FIT,Codec.JPEG,80);}
    public static StreamProfile tailing43(){return new StreamProfile(480,272,20,1500000,0,Scale.FIT,Codec.JPEG,80,Transport.TAILING_TCP);}
    public static StreamProfile zeeho62(){return new StreamProfile(1024,480,25,2500000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_TCP);}
    public static StreamProfile zeehoAe5i(){
        return new StreamProfile(1024,600,25,3750000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_TCP);
    }
    public static StreamProfile zeehoAe4i(){
        return new StreamProfile(2048,968,25,8000000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_TCP);
    }
    /** 极核 AE3 / AE3i 5 寸：媒体协商上报 1600×770，按上报尺寸原样编码。 */
    public static StreamProfile zeehoAe3(){
        return new StreamProfile(1600,770,25,6000000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_TCP);
    }
    public static StreamProfile zeehoSePlus(){
        return zeehoSePlus(800,480);
    }
    public static StreamProfile zeehoSePlus(int width,int height){
        return new StreamProfile(width,height,25,2500000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_SE_PLUS_TCP,false);
    }
    /** 钱江赛 550ES：复用极核 SE+ 传输与媒体协商，但用独立标记区分档位，避免在其他极核/钱江档里误判 qj_moto 热点。 */
    public static StreamProfile qj550Es(int width,int height){
        return new StreamProfile(width,height,25,2500000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_SE_PLUS_TCP,true);
    }
    public static StreamProfile zeehoAe2(){
        return new StreamProfile(1024,480,25,2500000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_AE2_TCP);
    }
    public static StreamProfile easyConn(int width,int height,int fps,int bitrate) {
        return new StreamProfile(width,height,fps,bitrate,0,Scale.FIT,Codec.H264,80,Transport.EASYCONN_TCP);
    }
    public static StreamProfile easyConn(int width,int height,int fps,int bitrate,Transport variant) {
        return new StreamProfile(width,height,fps,bitrate,0,Scale.FIT,Codec.H264,80,variant);
    }
    boolean rc401(){return transport==Transport.RC401_TCP;}
    boolean hondaWake(){return transport==Transport.NS150LA_TCP || transport==Transport.NS150GX_TCP;}
    boolean hondaTft(){return transport==Transport.NS125LA_TCP || transport==Transport.RT150E_TCP || transport==Transport.LIKEMOTO_TCP;}
    boolean likemoto(){return transport==Transport.LIKEMOTO_TCP;}
    boolean nwt150Pro2025(){return transport==Transport.NWT150_PRO_2025_TCP;}
    boolean vogeSr250Gt(){return transport==Transport.VOGE_SR250GT_TCP;}
    boolean cfmoto800Nk(){return transport==Transport.CFMOTO_800NK_TCP;}
    boolean usesMtxHandshake(){return cfmoto800Mtx() || cfmoto800Nk() || vogeSr250Gt();}
    boolean zontes175V(){return transport==Transport.ZONTES_175V_TCP;}
    boolean discoversEasyConn(){return cfmoto800Nk() || zontes175V();}
    boolean retriesPxc(){return cfmoto800Nk() || vogeSr250Gt() || zontes175V();}
    boolean erya(){return transport==Transport.ERYA_H264_TCP || transport==Transport.ERYA_JPEG_TCP;}
    boolean kove24(){return transport==Transport.KOVE24_TCP;}
    boolean thinkerRide(){return transport==Transport.THINKERRIDE_TCP || kove24();}
    boolean cfmoto800Mtx(){return transport==Transport.CFMOTO_800MTX_TCP;}
    boolean easyConnBle(){return transport==Transport.EASYCONN_BLE_TCP;}
    boolean zontes150D(){return transport==Transport.ZONTES_150D_TCP;}
    boolean ufr150Vvl(){return transport==Transport.UFR150VVL_TCP;}
    boolean qj600Rs(){return transport==Transport.QJ600RS_TCP;}
    boolean travel23(){return transport==Transport.KOVE800X_TRAVEL23_TCP;}
    boolean storr500(){return transport==Transport.STORR500_TCP;}
    boolean legacyPxc(){return transport==Transport.PXC_LEGACY || transport==Transport.PXC_NK_ADVANCED || transport==Transport.PXC_552X_25;}
    boolean controlHeartbeat(){return legacyPxc() || zontes175V() || usesMtxHandshake() || qj600Rs() || transport==Transport.PXC_HEARTBEAT_TCP;}
    boolean binaryClock(){return qj600Rs() || travel23();}
    boolean easyConn(){return legacyPxc() || zontes175V() || transport==Transport.EASYCONN_TCP || transport==Transport.PXC_HEARTBEAT_TCP || storr500() || hondaWake() || hondaTft() || easyConnBle() || usesMtxHandshake() || zontes150D() || nwt150Pro2025()
        || ufr150Vvl() || qj600Rs() || travel23() || rc401();}
    String pxcPackage(String fallback) {
        if (legacyPxc()) return "com.cfmoto.cfmotointernational";
        if (rc401()) return "net.easyconn.carman.neutral";
        if (ufr150Vvl()) return "com.steelmate.hjcnmoto";
        if (likemoto()) return "net.easyconn.carman.motofun";
        return (transport==Transport.RT150E_TCP || easyConnBle() || zontes150D()) ? "net.easyconn.carman.easyride" :
            hondaWake() || hondaTft() ? "com.sundirohonda.app" : fallback;
    }
    public static StreamProfile kove650(){
        return new StreamProfile(1280,640,25,2457600,0,Scale.FIT,Codec.H264,80,Transport.ERYA_H264_TCP);
    }
    public static StreamProfile kove450Erya(){
        return new StreamProfile(640,352,10,1500000,0,Scale.FIT,Codec.JPEG,80,Transport.ERYA_JPEG_TCP);
    }
    public static StreamProfile kove24Travel(){
        return new StreamProfile(600,1024,30,1843200,0,Scale.FIT,Codec.H264,80,Transport.KOVE24_TCP);
    }
    public static StreamProfile kove625x(){return new StreamProfile(640,480,20,1500000,0,Scale.FIT,Codec.JPEG,80,Transport.YUNMO_TCP);}
    public static StreamProfile shouqu43(){
        return new StreamProfile(480,208,5,1500000,0,Scale.FIT,Codec.JPEG,65,Transport.SHOUQU_JPEG_TCP);
    }
    public static StreamProfile shouqu5Jpeg(){
        return new StreamProfile(800,480,5,1500000,0,Scale.FIT,Codec.JPEG,65,Transport.SHOUQU_JPEG_TCP);
    }
    public static StreamProfile shouquSq(int width,int height){
        return new StreamProfile(width,height,20,width==800?320000:2000000,0,Scale.FIT,Codec.H264,80,Transport.SHOUQU_SQ_TCP);
    }
    public static StreamProfile kove450RR(){
        return new StreamProfile(640,352,30,2000000,0,Scale.FIT,Codec.H264,80,Transport.KOVE_450RR_TCP);
    }
    public static StreamProfile kove450RREasyConn(){
        return new StreamProfile(640,352,30,4194304,0,Scale.FIT,Codec.H264,80,Transport.EASYCONN_BLE_TCP);
    }
    public static StreamProfile kove450R(){
        return thinkerRide(1280, 640);
    }
    public static StreamProfile thinkerRide(int width, int height){
        return new StreamProfile(width, height, 30, width * height * 3, 0, Scale.FIT, Codec.H264, 80, Transport.THINKERRIDE_TCP);
    }
    boolean zxmoto500rr(){return transport==Transport.ZXMOTO_500RR_TCP;}
    public static StreamProfile zxmoto500rrProfile() {
        return new StreamProfile(800,400,30,4000000,0,Scale.FIT,Codec.H264,80,Transport.ZXMOTO_500RR_TCP);
    }
    public static StreamProfile zxmoto820r() {
        return new StreamProfile(1600,736,30,4000000,0,Scale.FIT,Codec.H264,80,Transport.ZXMOTO_820R_TCP);
    }
    /** 天鹰 TA150：Erya/EYLink H.264 / TCP，480×800 竖屏 30fps，热点网关 192.168.1.1，控制 11113 + 画面 11111。 */
    public static StreamProfile eryaH264Profile() {
        return new StreamProfile(480,800,30,2000000,0,Scale.FIT,Codec.H264,80,Transport.ERYA_H264_TCP);
    }
    boolean eryaH264(){return transport==Transport.ERYA_H264_TCP && width==480 && height==800;}
    /** 雅迪 S600（5 寸仪表）：TCP 8888 握手/心跳 + UDP 8889 分片 JPEG，默认按协商尺寸（回退 800×480@10）。 */
    public static StreamProfile yadeaProfile() {
        return new StreamProfile(800, 480, 10, 1500000, 0, Scale.FIT, Codec.JPEG, 80, Transport.YADEA_JPEG_UDP);
    }
    boolean yadea(){return transport==Transport.YADEA_JPEG_UDP;}
    public static StreamProfile kove800XHard(){
        return new StreamProfile(592,800,30,2500000,0,Scale.FIT,Codec.H264,80,Transport.KOVE_800X_EY_TCP);
    }
    public static StreamProfile moriniXCape1200(){return yunmo(1024,464);}
    public static StreamProfile niuNx(){
        return new StreamProfile(800,480,13,1200000,0,Scale.FIT,Codec.H264,80,Transport.NIU_NX_TCP);
    }
    public static StreamProfile symHusky150(){
        return new StreamProfile(800,352,20,1500000,0,Scale.FIT,Codec.JPEG,80,Transport.YUNMO_TCP);
    }
    public static StreamProfile symCruisym250(){
        return new StreamProfile(800,352,10,1500000,0,Scale.STRETCH,Codec.JPEG,90,Transport.YUNMO_TCP);
    }
    private static StreamProfile yunmo(int width,int height){
        return new StreamProfile(width,height,10,1500000,0,Scale.FIT,Codec.JPEG,80,Transport.YUNMO_TCP);
    }
    boolean isZeeho(){return transport==Transport.ZEEHO_TCP || adaptiveZeeho();}
    boolean adaptiveZeeho(){return transport==Transport.ZEEHO_SE_PLUS_TCP || transport==Transport.ZEEHO_AE2_TCP;}
    boolean usesNewZeehoMedia(){
        return adaptiveZeeho() || transport==Transport.ZEEHO_TCP && (height==600 || width==2048 || (width==1600 && height==770));
    }
    boolean acceptsMediaSize(int reportedWidth,int reportedHeight){
        if(transport==Transport.TAILING_TCP) return reportedWidth==width && reportedHeight==height;
        if(transport==Transport.ZEEHO_SE_PLUS_TCP)
            return reportedWidth>=64 && reportedHeight>=64 && reportedWidth<=1920 && reportedHeight<=1080 &&
                reportedWidth>=reportedHeight && reportedWidth%2==0 && reportedHeight%2==0;
        if(transport==Transport.ZEEHO_AE2_TCP)
            return reportedWidth>=240 && reportedHeight>=240 && reportedWidth<=1920 && reportedHeight<=1080;
        if(transport==Transport.YADEA_JPEG_UDP)
            return reportedWidth>=320 && reportedWidth<=4096 && reportedHeight>=160 && reportedHeight<=2160;
        if(transport!=Transport.ZEEHO_TCP) return false;
        if(usesNewZeehoMedia()) return reportedWidth==width && reportedHeight==height;
        return reportedWidth==1024 && (reportedHeight==480 || reportedHeight==484 || reportedHeight==488);
    }
    public String label(){
        if (eryaH264()) return "天鹰 TA150 H.264 / TCP";
        if (erya()) return "Erya " + (codec==Codec.JPEG ? "JPEG" : "H.264") + " / TCP";
        if (kove24()) return "Kove24 H.264 / TCP";
        if (zontes175V()) return "EasyConn H.264 / TCP";
        return transport==Transport.NIU_NX_TCP?"小牛 NX H.264 / TCP":transport==Transport.EASYCONN_BLE_TCP?"EasyConn BLE H.264 / TCP":transport==Transport.YADEA_JPEG_UDP?"雅迪 S600 JPEG / UDP":transport==Transport.THINKERRIDE_TCP?"ThinkerRide H.264 / TCP":transport==Transport.ZEEHO_SE_PLUS_TCP?"极核 SE+ 5/5.5 寸 H.264 / TCP":transport==Transport.ZEEHO_AE2_TCP?"极核 AE2 Pro 5 寸 H.264 / TCP":transport==Transport.ZEEHO_TCP?(width==1600?"极核 AE3 / AE3i 5 寸 H.264 / TCP":"极核 6.2 寸 H.264 / TCP"):transport==Transport.TAILING_TCP?"台铃 4.3 寸 JPEG / TCP":transport==Transport.YUNMO_TCP?"Yunmo JPEG / TCP":codec==Codec.JPEG?"九号 4.3 寸 JPEG（测试）":transport==Transport.KCP?"九号 7 寸 H.264 / KCP（实验）":"九号 H.264";}
    public String encode(){return width+","+height+","+fps+","+bitrate+","+rotation+","+scale.ordinal()+","+codec.ordinal()+","+jpegQuality+","+transport.ordinal()+(qj550Es?",1":"");}
    public static StreamProfile decode(String text) {
        String[] v=text.split(",");
        if(v.length!=6 && v.length!=8 && v.length!=9 && v.length!=10)throw new IllegalArgumentException("配置字段不完整");
        boolean qj550Es = v.length==10 && v[9].equals("1");
        return new StreamProfile(Integer.parseInt(v[0]),Integer.parseInt(v[1]),Integer.parseInt(v[2]),Integer.parseInt(v[3]),Integer.parseInt(v[4]),Scale.values()[Integer.parseInt(v[5])],v.length>=8?Codec.values()[Integer.parseInt(v[6])]:Codec.H264,v.length>=8?Integer.parseInt(v[7]):80,v.length>=9?Transport.values()[Integer.parseInt(v[8])]:Transport.DIRECT,qj550Es);
    }
    public boolean requiresLevel4() {
        return avcLevel()>=40;
    }
    public int avcLevel() {
        return avcLevel(width,height,fps);
    }
    static int avcLevel(int width,int height,int fps) {
        int w=(width+15)/16,h=(height+15)/16,mb=w*h;
        if(mb<=1620 && mb*fps<=40500 && w*w<=1620*8 && h*h<=1620*8)return 30;
        if(mb<=3600 && mb*fps<=108000 && w*w<=3600*8 && h*h<=3600*8)return 31;
        return 40;
    }
    public StreamProfile {
        if(qj550Es && transport!=Transport.ZEEHO_SE_PLUS_TCP)
            throw new IllegalArgumentException("赛 550ES 档需要 SE+ 传输");
        if ((transport == Transport.ERYA_H264_TCP || transport == Transport.KOVE24_TCP || transport == Transport.ZONTES_175V_TCP) && codec != Codec.H264 ||
                transport == Transport.ERYA_JPEG_TCP && codec != Codec.JPEG)
            throw new IllegalArgumentException("视频编码与仪表协议不符");
        if (transport == Transport.THINKERRIDE_TCP && codec != Codec.H264)
            throw new IllegalArgumentException("ThinkerRide TCP 模式需要 H.264");
        if((transport==Transport.ZEEHO_SE_PLUS_TCP || transport==Transport.ZEEHO_AE2_TCP) && codec!=Codec.H264)
            throw new IllegalArgumentException("极核 TCP 模式需要 H.264");
        if(transport==Transport.ZEEHO_TCP && (codec!=Codec.H264 ||
                !(width==1024 && (height==480 || height==600) || width==2048 && height==968
                  || width==1600 && height==770)))
            throw new IllegalArgumentException("极核 TCP 模式需要预设对应的 H.264 尺寸");
        if(transport==Transport.TAILING_TCP && codec!=Codec.JPEG)throw new IllegalArgumentException("台铃TCP模式仅支持JPEG");
        if(transport==Transport.YADEA_JPEG_UDP && codec!=Codec.JPEG)throw new IllegalArgumentException("雅迪UDP模式仅支持JPEG");
        int maxWidth=transport==Transport.ZEEHO_TCP?2048:1920;
        if(width<64||height<64||width>maxWidth||height>1920||(long)width*height>2073600||width%2!=0||height%2!=0)
            throw new IllegalArgumentException("宽高须为允许范围内的偶数，总像素不超过1920×1080");
        if(fps<5||fps>30||bitrate<250000||bitrate>8000000||rotation%90!=0||rotation<0||rotation>270||scale==null||codec==null||transport==null||jpegQuality<30||jpegQuality>95)
            throw new IllegalArgumentException("帧率5–30，码率250–8000kbps，旋转0/90/180/270度");
    }
    /** Output placement in display coordinates, independent of Android so scaling can be tested. */
    public float[] rect(int sourceWidth,int sourceHeight) {
        return rect(sourceWidth, sourceHeight, width, height);
    }

    float[] rect(int sourceWidth,int sourceHeight,int width,int height) {
        if(sourceWidth<=0||sourceHeight<=0)throw new IllegalArgumentException("源尺寸无效");
        int w=rotation%180==0?sourceWidth:sourceHeight,h=rotation%180==0?sourceHeight:sourceWidth;
        if(scale==Scale.STRETCH)return new float[]{0,0,width,height};
        float ratio=scale==Scale.FIT?Math.min((float)width/w,(float)height/h):Math.max((float)width/w,(float)height/h);
        float rw=w*ratio,rh=h*ratio;return new float[]{(width-rw)/2,(height-rh)/2,(width+rw)/2,(height+rh)/2};
    }
}
