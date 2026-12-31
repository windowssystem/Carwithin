package com.example.carwithin

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class LanPreviewServer(
    address: Inet4Address,
    private val frameSnapshot: () -> Pair<Long, ByteArray>?,
    private val touch: (Int, Float, Float) -> Unit,
    private val viewport: (String, Int, Int) -> Unit,
    port: Int = 9888,
    private val frameIntervalMs: Long = 16,
    private val avc: BrowserAvcFeed? = null,
    private val audio: BrowserAudioFeed? = null,
    private val requestKeyframe: () -> Unit = {},
    private val enableJpeg: () -> Unit = {},
    private val onVideoSent: (String) -> Unit = {},
    private val batteryOverlay: (Int, Int) -> ByteArray? = { _, _ -> null },
) : AutoCloseable {
    private val token = UUID.randomUUID().toString()
    private val server = ServerSocket().apply {
        try { bind(InetSocketAddress(address, port), 8) } catch (failure: Exception) {
            close()
            throw failure
        }
    }
    // Report completed writes, not just a loaded HTML page or a listening socket.
    private class VideoPulse(private val format: String, private val notifySent: (String) -> Unit) {
        private var last: Long? = null
        fun sent() {
            val now = System.nanoTime()
            if (last?.let { now - it < 1_000_000_000L } == true) return
            last = now
            notifySent(format)
        }
    }

    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val workers = ThreadPoolExecutor(0, 8, 30, TimeUnit.SECONDS, SynchronousQueue())
    private val acceptThread = Thread(::accept, "CarWithin LAN preview")
    val url = "http://${address.hostAddress}:${server.localPort}/"

    init { acceptThread.start() }

    private fun accept() {
        while (!server.isClosed) {
            val socket = try { server.accept() } catch (_: SocketException) { break }
            clients.add(socket)
            if (server.isClosed) {
                clients.remove(socket)
                socket.close()
                break
            }
            try {
                workers.execute {
                    try { socket.use(::serve) }
                    catch (_: java.io.IOException) { }
                    finally { clients.remove(socket) }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                clients.remove(socket)
                socket.close()
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 3_000
        val input = BufferedInputStream(socket.getInputStream())
        val request = readLine(input)?.split(' ') ?: return
        if (request.size != 3) return
        var headersComplete = false
        for (i in 0 until 40) {
            val header = readLine(input) ?: return
            if (header.isEmpty()) { headersComplete = true; break }
        }
        if (!headersComplete) return
        val output = socket.getOutputStream()
        val path = request[1].substringBefore('?')
        when {
            request[0] == "GET" && path == "/" -> {
                val body = PAGE.replace("__SESSION__", token).replace("__SOUND__", (audio != null).toString()).toByteArray()
                output.ascii("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                output.write(body)
            }
            request[0] == "GET" && legacyPage.matches(path) -> {
                output.ascii("HTTP/1.1 302 Found\r\nLocation: /\r\nCache-Control: no-store\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            }
            request[0] == "GET" && path == "/$token/video" -> {
                socket.tcpNoDelay = true
                enableJpeg()
                stream(BufferedOutputStream(output, 64 * 1024))
            }
            request[0] == "GET" && path == "/$token/battery" -> {
                val size = request[1].substringAfter('?', "").split(',', limit = 2)
                val width = size.first().toIntOrNull()
                val height = size.getOrNull(1)?.toIntOrNull()
                val png = if (width != null && height != null && width in 1..8192 && height in 1..8192)
                    batteryOverlay(width, height) else null
                if (png == null) {
                    output.ascii("HTTP/1.1 204 No Content\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
                } else {
                    output.ascii("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nCache-Control: no-store\r\nContent-Length: ${png.size}\r\nConnection: close\r\n\r\n")
                    output.write(png)
                }
            }
            request[0] == "GET" && path == "/$token/avc" && avc != null -> {
                socket.tcpNoDelay = true
                val pulse = VideoPulse("H.264", onVideoSent)
                val viewer = avc.join()
                var sentHeader = false
                try {
                    output.ascii("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
                    output.flush()
                    requestKeyframe()
                    while (!server.isClosed && !viewer.closed) {
                        val packet = viewer.packets.poll(6, TimeUnit.SECONDS) ?: break
                        if (viewer.closed || packet.isEmpty()) break
                        output.write(packet)
                        output.flush()
                        // The first packet only advertises the codec and MP4 initialization.
                        if (sentHeader) pulse.sent() else sentHeader = true
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } finally { avc.leave(viewer) }
            }
            request[0] == "GET" && path == "/$token/audio" && audio != null -> {
                socket.tcpNoDelay = true
                val queue = audio.join()
                try {
                    output.ascii("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
                    output.flush()
                    val idle = ByteArray(12)
                    while (!server.isClosed) {
                        output.write(queue.poll(2, TimeUnit.SECONDS) ?: idle)
                        output.flush()
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } finally { audio.leave(queue) }
            }
            request[0] == "POST" && path == "/$token/screen" -> {
                val fields = request[1].substringAfter('?', "").split(',')
                val id = fields.getOrNull(0).orEmpty()
                val w = fields.getOrNull(1)?.toIntOrNull()
                val h = fields.getOrNull(2)?.toIntOrNull()
                if (id.matches(Regex("[a-z0-9-]{8,36}")) && w != null && h != null && w in 64..8192 && h in 64..8192) {
                    viewport(id, w, h)
                }
                output.ascii("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n")
            }
            request[0] == "POST" && path == "/$token/touch" -> {
                val fields = request[1].substringAfter('?', "").split(',')
                val action = fields.getOrNull(0)?.toIntOrNull()
                val x = fields.getOrNull(1)?.toFloatOrNull()
                val y = fields.getOrNull(2)?.toFloatOrNull()
                if (action in 0..3 && x != null && y != null && x in 0f..1f && y in 0f..1f) {
                    touch(checkNotNull(action), x, y)
                    output.ascii("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n")
                } else output.ascii("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            }
            else -> output.ascii("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
        }
    }

    private fun stream(output: OutputStream) {
        output.ascii("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
        output.flush()
        val pulse = VideoPulse("MJPEG", onVideoSent)
        var last = -1L
        while (!server.isClosed) {
            val started = System.nanoTime()
            val frame = frameSnapshot()
            if (frame != null && frame.first != last) {
                val jpeg = frame.second
                output.ascii("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n\r\n")
                output.write(jpeg)
                output.ascii("\r\n")
                output.flush()
                pulse.sent()
                last = frame.first
            }
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            try { Thread.sleep((frameIntervalMs - elapsed).coerceAtLeast(1)) } catch (_: InterruptedException) { return }
        }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val result = StringBuilder()
        repeat(2048) {
            val byte = input.read()
            if (byte == -1) return null
            if (byte == 10) return result.toString().trimEnd('\r')
            result.append(byte.toChar())
        }
        return null
    }

    private fun OutputStream.ascii(value: String) = write(value.toByteArray(Charsets.US_ASCII))

    override fun close() {
        runCatching { server.close() }
        clients.forEach { runCatching { it.close() } }
        workers.shutdownNow()
    }

    private companion object {
        val legacyPage = Regex("/[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}/?")
        val PAGE = """
            <!doctype html><html lang="zh-CN"><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>CarWithin</title><base href="/__SESSION__/">
            <style>html,body{margin:0;width:100%;height:100%;overflow:hidden;background:#10151d;color:white;font:16px system-ui}
            #screen{position:relative;width:100%;height:100%;touch-action:none;user-select:none}
            img,video{width:100%;height:100%;object-fit:contain;pointer-events:none}
            #battery{position:absolute;inset:0}
            button{position:fixed;right:12px;top:12px;padding:8px 12px;border:0;border-radius:8px;background:#172437d9;color:white}
            #sound{right:82px}</style>
            <div id="screen"><video muted playsinline hidden></video><img alt="等待 CarLife 画面" draggable="false" hidden><img id="battery" alt="" draggable="false" hidden></div><button id="fullscreen" type="button">全屏</button><button id="sound" type="button" hidden>开启声音</button>
            <script>
            const screenView=document.querySelector('#screen'), video=document.querySelector('video'), jpeg=document.querySelector('img');
            let pointer=null, chain=Promise.resolve(), moved=0;
            // Use the newest continuous MSE range. Seek only on startup, gaps or a large backlog.
            function chaseLive(v,ranges,first){
              if(!ranges.length||document.hidden)return;
              const i=ranges.length-1,start=ranges.start(i),end=ranges.end(i);
              const lag=end-v.currentTime;
              const jump=first||lag>2||v.currentTime<start-0.05||lag< -0.05;
              if(jump&&!v.seeking)v.currentTime=Math.max(start,end-0.2);
              const rate=jump?1:lag>0.8?1.5:lag>0.3?1.15:1;
              if(v.playbackRate!==rate)v.playbackRate=rate;
            }
            async function playAvc(){
              if(!window.MediaSource||!window.fetch||!window.ReadableStream)throw Error('MSE unavailable');
              const controller=new AbortController(), media=new MediaSource();
              const url=URL.createObjectURL(media);
              const opened=new Promise(resolve=>media.addEventListener('sourceopen',resolve,{once:true}));
              const deadline=setTimeout(()=>controller.abort(),7000);
              let watchdog, lastTime=-1, lastProgress=performance.now();
              const failStream=()=>controller.abort();
              video.addEventListener('error',failStream);
              const aborted=new Promise((_,reject)=>controller.signal.addEventListener('abort',
                ()=>reject(Error('AVC stalled')),{once:true}));
              aborted.catch(()=>{}); // A fetch can fail before the first race is attached.
              // A decoder may never fire updateend or resolve play() after a stream change.
              video.hidden=false; video.src=url;
              try{
                const response=await fetch('avc',{signal:controller.signal});
                if(!response.ok||!response.body)throw Error('AVC unavailable');
                const reader=response.body.getReader();
                let prefix=new Uint8Array(0);
                while(prefix.length<6){
                  const chunk=await reader.read();
                  if(chunk.done)throw Error('Missing codec');
                  const full=new Uint8Array(prefix.length+chunk.value.length);
                  full.set(prefix); full.set(chunk.value,prefix.length); prefix=full;
                }
                const codec=new TextDecoder().decode(prefix.subarray(0,6));
                if(!/^[0-9a-f]{6}$/.test(codec))throw Error('Invalid codec');
                const mime='video/mp4; codecs="avc1.'+codec+'"';
                if(!MediaSource.isTypeSupported(mime))throw Error('Unsupported codec');
                await Promise.race([opened,aborted]);
                const sb=media.addSourceBuffer(mime);
                const update=action=>new Promise((resolve,reject)=>{
                  if(controller.signal.aborted){reject(Error('AVC stalled'));return;}
                  const cleanup=()=>{sb.removeEventListener('updateend',done);sb.removeEventListener('error',fail);controller.signal.removeEventListener('abort',fail);};
                  const done=()=>{cleanup();resolve();},fail=()=>{cleanup();reject(Error('AVC stalled'));};
                  sb.addEventListener('updateend',done);sb.addEventListener('error',fail);controller.signal.addEventListener('abort',fail);
                  try{action();}catch(e){cleanup();reject(e);}
                });
                let bytes=prefix.subarray(6), playing=false;
                for(;;){
                  if(bytes.length)await update(()=>sb.appendBuffer(bytes));
                  if(sb.buffered.length){
                    const start=sb.buffered.start(0);
                    chaseLive(video,sb.buffered,!playing);
                    if(!playing){
                      await Promise.race([video.play(),aborted]);
                      playing=true;clearTimeout(deadline);
                      watchdog=setInterval(()=>{
                        const now=performance.now();
                        if(document.hidden||video.currentTime!==lastTime){
                          lastTime=video.currentTime;lastProgress=now;
                        }else if(now-lastProgress>3000)failStream();
                      },500);
                    }
                    if(video.currentTime-start>8)await update(()=>sb.remove(start,video.currentTime-3));
                  }
                  const chunk=await reader.read();
                  if(chunk.done)throw Error('AVC ended');
                  bytes=chunk.value;
                }
              }catch(error){
                if(controller.signal.aborted)throw Error('AVC stalled');
                throw error;
              }finally{
                video.removeEventListener('error',failStream);
                clearInterval(watchdog);clearTimeout(deadline);controller.abort();
                video.playbackRate=1;video.removeAttribute('src');video.load();
                URL.revokeObjectURL(url);video.hidden=true;
              }
            }
            // A new SPS/size ends the previous fragmented MP4 stream. Reopen it before falling back.
            async function followCanvas(){
              let failures=0;
              while(failures<3){
                if(document.hidden)await new Promise(resolve=>{
                  const resume=()=>{if(!document.hidden){
                    document.removeEventListener('visibilitychange',resume);resolve();
                  }};
                  document.addEventListener('visibilitychange',resume);
                });
                const began=performance.now();
                try{await playAvc();}catch(error){
                  if(error.message!=='AVC stalled'&&error.message!=='AVC ended'&&error.message!=='Missing codec'&&!(error instanceof TypeError))break;
                  if(document.hidden)continue;
                  failures=performance.now()-began>10000?1:failures+1;
                  await new Promise(resolve=>setTimeout(resolve,250*failures));
                }
              }
              jpeg.src='video';jpeg.hidden=false;
            }
            followCanvas();
            const sound=document.querySelector('#sound'), AudioCtor=window.AudioContext||window.webkitAudioContext;
            sound.hidden=!__SOUND__||!AudioCtor;
            let audioSession=null;
            sound.onclick=async()=>{
              if(audioSession){audioSession.abort();return;}
              const controller=new AbortController(), context=new AudioCtor();
              audioSession=controller; sound.textContent='关闭声音';
              const gain=context.createGain();gain.connect(context.destination);
              controller.signal.addEventListener('abort',()=>{gain.gain.value=0;},{once:true});
              let next=0, pending=new Uint8Array(0);
              try{
                await context.resume();
                const response=await fetch('audio',{signal:controller.signal,cache:'no-store'});
                if(!response.ok||!response.body)throw Error('audio unavailable');
                const reader=response.body.getReader();
                for(;;){
                  const chunk=await reader.read();if(chunk.done)break;
                  const data=new Uint8Array(pending.length+chunk.value.length);
                  data.set(pending);data.set(chunk.value,pending.length);
                  const view=new DataView(data.buffer);let offset=0;
                  while(data.length-offset>=12){
                    const rate=view.getUint32(offset), channels=view.getUint32(offset+4), size=view.getUint32(offset+8);
                    if(!size){offset+=12;continue;}
                    if(size>65536||rate<7350||rate>96000||channels<1||channels>2||size%(channels*2))throw Error('invalid PCM');
                    if(data.length-offset-12<size)break;
                    const frames=size/(channels*2);
                    if(next<context.currentTime||next>context.currentTime+0.4)next=context.currentTime+0.09;
                    if(next<context.currentTime+0.35){
                      const buffer=context.createBuffer(channels,frames,rate);
                      for(let ch=0;ch<channels;ch++){
                        const out=buffer.getChannelData(ch);
                        for(let i=0;i<frames;i++)out[i]=view.getInt16(offset+12+2*(i*channels+ch),true)/32768;
                      }
                      const source=context.createBufferSource();source.buffer=buffer;source.connect(gain);source.start(next);
                      next+=buffer.duration;
                    }
                    offset+=12+size;
                  }
                  pending=data.slice(offset);
                }
              }catch(e){}finally{
                controller.abort();await context.close();audioSession=null;sound.textContent='开启声音';
              }
            };
            function pictureSize(){return jpeg.hidden?[video.videoWidth,video.videoHeight]:[jpeg.naturalWidth,jpeg.naturalHeight];}
            const battery=document.querySelector('#battery');
            let batteryUrl;
            async function refreshBattery(){
              try{
                const [width,height]=pictureSize();
                const response=await fetch('battery?'+[width||innerWidth,height||innerHeight].join(','));
                const next=response.status===200?URL.createObjectURL(await response.blob()):null;
                if(batteryUrl)URL.revokeObjectURL(batteryUrl);
                batteryUrl=next;
                battery.hidden=!next;
                if(next)battery.src=next;else battery.removeAttribute('src');
              }catch(e){battery.hidden=true;}
              finally{setTimeout(refreshBattery,1000);}
            }
            refreshBattery();
            let id=Math.random().toString(36).slice(2)+Math.random().toString(36).slice(2);
            try {id=sessionStorage.getItem('carwithin-screen')||id;sessionStorage.setItem('carwithin-screen',id);} catch(e){}
            const fullscreen=document.querySelector('#fullscreen');
            fullscreen.hidden=!document.documentElement.requestFullscreen;
            fullscreen.onclick=()=>{const change=document.fullscreenElement?document.exitFullscreen():document.documentElement.requestFullscreen();if(change)change.catch(()=>{});};
            document.addEventListener('fullscreenchange',()=>{fullscreen.textContent=document.fullscreenElement?'退出全屏':'全屏';});
            let resizeTimer; function report(){if(document.hidden)return;fetch('screen?'+[id,innerWidth,innerHeight].join(','),{method:'POST'}).catch(()=>{});}
            addEventListener('resize',()=>{clearTimeout(resizeTimer);resizeTimer=setTimeout(report,300);});
            addEventListener('pageshow',report);document.addEventListener('visibilitychange',report);
            setInterval(report,5000);report();
            function point(e){
              const r=screenView.getBoundingClientRect();
              const [width,height]=pictureSize();
              const scale=Math.min(r.width/width,r.height/height);
              const w=width*scale,h=height*scale;
              return [(e.clientX-r.left-(r.width-w)/2)/w,(e.clientY-r.top-(r.height-h)/2)/h];
            }
            function send(action,e){
              const clamp=v=>Math.min(1,Math.max(0,v));
              const [x,y]=point(e).map(clamp);
              chain=chain.then(()=>fetch('touch?'+[action,x,y].join(','),{method:'POST'})).catch(()=>{});
            }
            screenView.onpointerdown=e=>{if(pointer!==null||!pictureSize()[0])return;
              const [x,y]=point(e); if(x<0||x>1||y<0||y>1)return;
              pointer=e.pointerId; screenView.setPointerCapture(pointer); send(0,e);};
            screenView.onpointermove=e=>{if(pointer===e.pointerId&&Date.now()-moved>55){moved=Date.now();send(2,e);}};
            screenView.onpointerup=e=>{if(pointer===e.pointerId){send(1,e);pointer=null;}};
            screenView.onpointercancel=e=>{if(pointer===e.pointerId){send(3,e);pointer=null;}};
            </script></html>
        """.trimIndent()
    }
}
