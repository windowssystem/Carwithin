use super::Events;
use oxp_clink::{
    protocol::{FieldValue, Fields, Frame, FrameReader},
    trace::{ClinkTrace, ClinkTraceEvent}, ClinkConnection, ClinkLink, ClinkStream,
    ClinkTransport, Result, SocketProvider, StaticClinkLink, StdSockets, TcpTransport,
};
use std::{io, net::{Ipv4Addr, TcpListener, TcpStream}, sync::{Arc, Mutex}, time::{Duration, Instant, SystemTime, UNIX_EPOCH}};

pub(super) struct ObservedLink {
    pub(super) inner: StaticClinkLink,
    pub(super) events: Arc<Events>,
}

impl ClinkLink for ObservedLink {
    fn connect(&self, lost: Arc<dyn Fn(Option<String>) + Send + Sync>) -> Result<ClinkConnection> {
        let mut connection = self.inner.connect(lost)?;
        connection.transport = Arc::new(ObservedTransport {
            inner: Arc::new(TcpTransport::with_sockets(self.inner.0.clone(), Arc::new(ObservedSockets(self.events.clone())))), events: self.events.clone(),
        });
        Ok(connection)
    }

    fn disconnect(&self) -> Result<()> { self.inner.disconnect() }
}

struct ObservedSockets(Arc<Events>);

impl SocketProvider for ObservedSockets {
    fn listen(&self, local: Ipv4Addr, port: u16) -> Result<TcpListener> {
        let result = StdSockets.listen(local, port);
        self.0.diagnostic(format!("TCP 监听绑定 {local}:{port}；成功={}", result.is_ok()));
        result
    }

    fn connect(&self, local: Ipv4Addr, peer: Ipv4Addr, port: u16, timeout: Duration) -> Result<TcpStream> {
        self.0.diagnostic(format!("TCP 出站连接：绑定本机={local}，实际目标={peer}:{port}，连接超时={}ms", timeout.as_millis()));
        let result = StdSockets.connect(local, peer, port, timeout);
        match &result {
            Ok(socket) => self.0.diagnostic(format!("TCP 实际端点：本机={}，对端={}", socket.local_addr().map(|a| a.to_string()).unwrap_or_else(|_| "未取得".into()), socket.peer_addr().map(|a| a.to_string()).unwrap_or_else(|_| "未取得".into()))),
            Err(error) => {
                let detail = error.downcast_ref::<io::Error>().map(|e| format!("类别={:?}，errno={:?}", e.kind(), e.raw_os_error())).unwrap_or_else(|| "非系统 IO 错误；详情见协议错误记录".into());
                self.0.diagnostic(format!("TCP 连接未建立：{detail}"));
            }
        }
        result
    }
}

struct ObservedTransport {
    inner: Arc<dyn ClinkTransport>,
    events: Arc<Events>,
}

impl ClinkTransport for ObservedTransport {
    fn offer(&self, service: u16) -> Result<()> { self.inner.offer(service) }

    fn open(&self, service: u16, timeout: Duration) -> Result<Arc<dyn ClinkStream>> {
        let started = Instant::now();
        let result = self.inner.open(service, timeout);
        if service != 57209 { return result; }
        self.events.diagnostic(format!("配对 TCP 连接完成；成功={}，本次耗时={}ms", result.is_ok(), started.elapsed().as_millis()));
        result.map(|inner| Arc::new(ObservedStream { inner, events: self.events.clone(), response: Mutex::new(ResponseObservation::default()) }) as Arc<dyn ClinkStream>)
    }

    fn authenticated(&self) -> Result<()> { self.inner.authenticated() }
    fn release(&self, service: u16) { self.inner.release(service) }
}

struct ObservedStream {
    inner: Arc<dyn ClinkStream>,
    events: Arc<Events>,
    response: Mutex<ResponseObservation>,
}

#[derive(Default)]
struct ResponseObservation {
    reader: FrameReader,
    received: usize,
    done: bool,
    request_sequence: Option<u32>,
    request_version: Option<u64>,
    request_started: Option<Instant>,
    first_received: Option<Instant>,
}

impl ResponseObservation {
    fn request(&mut self, message: &[u8]) -> Option<String> {
        let frame = Frame::decode(message).ok()?;
        if frame.category != 3 || frame.method != 1 || frame.kind != 1 { return None; }
        let fields = Fields::decode(&frame.body).ok()?;
        self.request_sequence = Some(frame.sequence);
        self.request_version = match fields.0.get(&1) { Some(FieldValue::Varint(value)) => Some(*value), _ => None };
        self.request_started = Some(Instant::now());
        self.first_received = None;
        self.done = false;
        self.received = 0;
        self.reader.reset();
        let version = self.request_version.map(|v| format!("{v}（0x{v:04X}）")).unwrap_or_else(|| "未取得".into());
        Some(format!("认证请求摘要：版本={version}；{}；包含字段2={}，包含字段3={}；字段结构=[{}]；这不是认证成功事件", frame_header(&frame), fields.0.contains_key(&2), fields.0.contains_key(&3), field_layout(&fields)))
    }

    fn feed(&mut self, data: &[u8]) -> Vec<String> {
        if self.done { return Vec::new(); }
        if !data.is_empty() && self.first_received.is_none() { self.first_received = Some(Instant::now()); }
        self.received += data.len();
        if self.received > 64 * 1024 {
            self.done = true;
            self.reader.reset();
            return vec!["认证回复诊断已达到 64 KiB 采样上限；协议读取不受影响".into()];
        }
        match self.reader.feed(data) {
            Ok(frames) => {
                for frame in frames {
                    if frame.category == 3 && frame.method == 2 && frame.kind == 2 {
                        self.done = true;
                        self.reader.reset();
                        let sequence = self.request_sequence.map(|s| format!("请求={s}，回复={}，匹配={}", frame.sequence, s == frame.sequence)).unwrap_or_else(|| "未取得请求序号".into());
                        let first = self.request_started.zip(self.first_received).map(|(start, received)| received.saturating_duration_since(start).as_millis().to_string()).unwrap_or_else(|| "未知".into());
                        let completed = self.request_started.map(|start| start.elapsed().as_millis().to_string()).unwrap_or_else(|| "未知".into());
                        return vec![response_metadata(&frame), format!("认证收发对应：{sequence}；首个 TCP 数据距请求={first}ms，完整响应距请求={completed}ms；帧头 CRC 已由解析器校验，长度字段按网络字节序解析")];
                    }
                }
                Vec::new()
            }
            Err(error) => {
                let code = match error.to_string().as_str() {
                    "invalid_packet_crc" => "帧头 CRC 不匹配",
                    "invalid_packet_header" => "帧头标志或保留位不符合预期",
                    "invalid_packet_length" => "帧长度无效或超限",
                    _ => "其他帧解析错误",
                };
                self.done = true;
                self.reader.reset();
                vec![format!("认证回复诊断无法解析：{code}；累计收到={}字节；未改变交给协议库的原始字节", self.received)]
            }
        }
    }
}

fn frame_header(frame: &Frame) -> String {
    let now = SystemTime::now().duration_since(UNIX_EPOCH).map(|t| t.as_secs()).unwrap_or(0);
    format!("source={}，format={}，kind={}，category={}，method={}，序号={}，帧总长={}字节，报文UNIX秒={}，记录时本机UNIX秒={now}", frame.source, frame.format, frame.kind, frame.category, frame.method, frame.sequence, frame.body.len() + 20, frame.unix_seconds)
}

fn field_layout(fields: &Fields) -> String {
    fields.0.iter().take(24).map(|(id, value)| {
        let shape = match value {
            FieldValue::Varint(_) => "整数".into(),
            FieldValue::Bytes(bytes) => format!("字节串{}字节", bytes.len()),
            FieldValue::Fixed32(_) => "定长4字节".into(),
            FieldValue::Fixed64(_) => "定长8字节".into(),
        };
        format!("{id}:{shape}")
    }).collect::<Vec<_>>().join(",")
}

fn response_metadata(frame: &Frame) -> String {
    let Ok(fields) = Fields::decode(&frame.body) else {
        return "认证回复字段无法解析；未记录报文内容".into();
    };
    let version = match fields.0.get(&1) {
        Some(FieldValue::Varint(value)) => format!("{value}（0x{value:04X}）；当前库允许={}", [1, 0x0501, 0x0601, 0x0701, 0x0901].contains(value)),
        None => "字段缺失；当前库将缺失值读取为 0".into(),
        _ => "字段存在，但不是整数类型".into(),
    };
    let result = match fields.0.get(&7) {
        Some(FieldValue::Varint(value)) => value.to_string(),
        None => "字段缺失".into(),
        _ => "非整数类型".into(),
    };
    format!("认证回复摘要：版本={version}；结果字段7={result}；{}；字段总数={}，前24项结构=[{}]；连接码是否有效仍以完整认证校验为准", frame_header(frame), fields.0.len(), field_layout(&fields))
}

impl ClinkStream for ObservedStream {
    fn read(&self, buffer: &mut [u8]) -> io::Result<usize> {
        let result = self.inner.read(buffer);
        match &result {
            Ok(0) => self.events.diagnostic("配对 TCP 读取结束（EOF）；结合本机释放记录判断断开来源".into()),
            Ok(size) => {
                self.events.diagnostic(format!("配对 TCP 收到 {size} 字节；尚需协议解析；未记录报文内容"));
                for line in self.response.lock().unwrap().feed(&buffer[..*size]) { self.events.diagnostic(line); }
            },
            Err(error) if matches!(error.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) => {},
            Err(error) => self.events.diagnostic(format!("配对 TCP 读取失败；类别={:?}，errno={:?}", error.kind(), error.raw_os_error())),
        }
        result
    }

    fn write_all(&self, message: &[u8]) -> io::Result<()> {
        if let Some(line) = self.response.lock().unwrap().request(message) { self.events.diagnostic(line); }
        let result = self.inner.write_all(message);
        match &result {
            Ok(()) => self.events.diagnostic(format!("配对 TCP 写入完成：{} 字节；仅表示本机写入成功，不代表车机接受", message.len())),
            Err(error) => self.events.diagnostic(format!("配对 TCP 写入失败；类别={:?}，errno={:?}", error.kind(), error.raw_os_error())),
        }
        result
    }

    fn set_read_timeout(&self, timeout: Option<Duration>) -> io::Result<()> { self.inner.set_read_timeout(timeout) }

    fn shutdown(&self) -> io::Result<()> {
        self.events.diagnostic("本机释放配对 TCP；不单独视为对端断开".into());
        self.inner.shutdown()
    }
}

fn metadata(event: ClinkTraceEvent) -> Option<String> {
    match event {
        ClinkTraceEvent::Media { live_frames, placeholder_frames, dropped_frames, video_bytes, rtp_packets, rtp_bytes, .. } =>
            Some(format!("视频累计统计：实际视频帧={live_frames}，占位帧={placeholder_frames}，丢帧={dropped_frames}，视频字节={video_bytes}，RTP包={rtp_packets}，RTP字节={rtp_bytes}")),
        ClinkTraceEvent::Video { event, source, codec, width, height, .. } if matches!(event.as_str(), "format" | "codec_mismatch" | "live" | "freeze" | "reanchor" | "muxer_codec") =>
            Some(format!("视频阶段={event}，编码={}，尺寸={width:?}×{height:?}，时序/来源={}；不记录视频内容", codec.unwrap_or_default(), source.chars().take(160).collect::<String>())),
        ClinkTraceEvent::Rtsp { direction, start_line, body, .. } => {
            let mut words = start_line.split_whitespace();
            let method = words.next().unwrap_or("");
            let code = if method == "RTSP/1.0" { words.next().and_then(|w| w.parse::<u16>().ok()) } else { None };
            let teardown = body.lines().any(|line| line.trim() == "wfd_trigger_method: TEARDOWN");
            (matches!(method, "SETUP" | "PLAY" | "PAUSE" | "TEARDOWN" | "RTSP/1.0") || teardown)
                .then(|| format!("RTSP 阶段：方向={direction}，方法/响应={method}，响应码={code:?}，退出触发={teardown}，正文={}字节；不记录 URL、头部或正文", body.len()))
        }
        ClinkTraceEvent::Socket { service, event, port, .. } => {
            let service = match service.as_str() { "auth" => "配对", "cert" => "证书", "control" => "控制", "media" => "媒体", "rtsp" => "RTSP", "uibc" => "触控", "sensor" => "传感器", _ => "其他" };
            let event = match event.as_str() { "DIAL" => "开始连接", "CONNECTED" => "连接已建立", "LISTEN" => "监听已就绪", "ACCEPTED" => "收到反向连接", "CLOSED" => "连接已释放", "ERROR" => "发生错误", _ => return None };
            Some(format!("{service} 通道：{event}；逻辑服务端口={port}"))
        }
        ClinkTraceEvent::Frame { direction, service, category, method, kind, sequence, body_size, .. } if service == "auth" => {
            let direction = match direction.as_str() { "TX" => "准备发送", "RX" => "收到完整协议帧", _ => return None };
            Some(format!("配对协议：{direction}；category={category}，method={method}，kind={kind}，序号={sequence}，正文={body_size}字节；未记录字段和内容"))
        }
        // 控制消息能区分显示配置、请求关键帧、退出及未知方法；不导出任何字段或正文。
        ClinkTraceEvent::Frame { direction, service, category, method, kind, sequence, body_size, fields, .. } if service == "control" && method != 1 => {
            // 只输出明确属于能力配置的整数白名单；MAC、SDK 字符串、图标和其他字节均不输出。
            let capability = if category == 1 && method == 25 && direction == "RX" {
                let values = [(2,"屏幕宽"),(3,"屏幕高"),(5,"显示宽"),(6,"显示高"),(10,"数据模式"),(18,"workModes"),(23,"HEVC")]
                    .iter().map(|(id, name)| match fields.get(id) {
                        Some(oxp_clink::trace::ClinkTraceField::Number(value)) => format!("{name}={value}"),
                        _ => format!("{name}=未提供整数"),
                    }).collect::<Vec<_>>().join("，");
                format!("；车机能力=[{values}]")
            } else { String::new() };
            Some(format!("CarLink 控制阶段：方向={direction}，category={category}，method={method}，kind={kind}，序号={sequence}，正文={body_size}字节{capability}；不记录其他字段和内容"))
        }
        ClinkTraceEvent::Negotiation { mode, decoders, audio, rtp_port, display, .. } => {
            let mode: String = mode.chars().take(80).collect();
            let display: String = display.chars().take(80).collect();
            let codecs = decoders.iter().take(8).map(|v| v.chars().take(32).collect::<String>()).collect::<Vec<_>>().join(",");
            Some(format!("投屏协商摘要：模式={mode}，解码器=[{codecs}]，音频={audio}，RTP端口={rtp_port}，显示={display}"))
        }
        _ => None,
    }
}

impl ClinkTrace for Events {
    fn record(&self, event: ClinkTraceEvent) {
        if let Some(message) = metadata(event) { self.diagnostic(message); }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use oxp_clink::trace::ClinkTraceField;
    use std::{collections::BTreeMap, sync::atomic::{AtomicBool, Ordering}};

    #[test]
    fn car_config_logs_numeric_capabilities_without_bluetooth_or_blob_previews() {
        let fields = BTreeMap::from([
            (1, ClinkTraceField::Bytes { length: 14, preview: "secret-fixture".into() }),
            (2, ClinkTraceField::Number(2560)), (18, ClinkTraceField::Number(520)),
            (17, ClinkTraceField::Bytes { length: 14, preview: "secret-fixture".into() }),
        ]);
        let event = ClinkTraceEvent::Frame { at_nanos: 0, session: 1, direction: "RX".into(), port: 57219, service: "control".into(), category: 1, method: 25, kind: 2, sequence: 4, body_size: 93, fields };
        let line = metadata(event).unwrap();
        assert!(line.contains("workModes=520") && line.contains("屏幕宽=2560"));
        assert!(!line.contains("secret-fixture"));
    }

    #[test]
    fn trace_omits_payload_fields_addresses_and_unselected_events() {
        let fields = BTreeMap::from([(1, ClinkTraceField::Bytes { length: 14, preview: "secret-fixture".into() })]);
        let event = ClinkTraceEvent::Frame { at_nanos: 0, session: 1, direction: "RX".into(), port: 57209, service: "auth".into(), category: 1, method: 2, kind: 3, sequence: 4, body_size: 14, fields };
        let line = metadata(event).unwrap();
        assert!(line.contains("收到完整协议帧"));
        assert!(!line.contains("secret-fixture"));
        let event = ClinkTraceEvent::Rtsp { at_nanos: 0, session: 1, direction: "RX".into(), start_line: "secret-fixture".into(), headers: BTreeMap::new(), body: "secret-fixture".into() };
        assert!(metadata(event).is_none());
        let event = ClinkTraceEvent::Rtsp { at_nanos: 0, session: 1, direction: "RX".into(), start_line: "SETUP rtsp://secret-fixture/ RTSP/1.0".into(), headers: BTreeMap::from([("private".into(), "secret-fixture".into())]), body: "secret-fixture".into() };
        let line = metadata(event).unwrap();
        assert!(line.contains("SETUP"));
        assert!(line.contains("14字节"));
        assert!(!line.contains("secret-fixture"));
    }

    struct FakeStream { bytes: Mutex<Vec<u8>>, timed_out: AtomicBool }
    impl ClinkStream for FakeStream {
        fn read(&self, buffer: &mut [u8]) -> io::Result<usize> {
            if self.timed_out.load(Ordering::Relaxed) { return Err(io::ErrorKind::TimedOut.into()); }
            let mut bytes = self.bytes.lock().unwrap();
            let length = buffer.len().min(bytes.len());
            buffer[..length].copy_from_slice(&bytes[..length]);
            bytes.drain(..length);
            Ok(length)
        }
        fn write_all(&self, message: &[u8]) -> io::Result<()> { self.bytes.lock().unwrap().extend_from_slice(message); Ok(()) }
        fn set_read_timeout(&self, _: Option<Duration>) -> io::Result<()> { Ok(()) }
        fn shutdown(&self) -> io::Result<()> { Ok(()) }
    }

    #[test]
    fn observation_preserves_stream_bytes_eof_and_timeout() {
        let events = Arc::new(Events::default());
        let inner = Arc::new(FakeStream { bytes: Mutex::new(Vec::new()), timed_out: AtomicBool::new(false) });
        let stream = ObservedStream { inner: inner.clone(), events: events.clone(), response: Mutex::new(ResponseObservation::default()) };
        stream.write_all(b"secret-fixture").unwrap();
        let mut buffer = [0; 32];
        let count = stream.read(&mut buffer).unwrap();
        assert_eq!(&buffer[..count], b"secret-fixture");
        assert_eq!(stream.read(&mut buffer).unwrap(), 0);
        let count = events.queue.lock().unwrap().len();
        inner.timed_out.store(true, Ordering::Relaxed);
        assert_eq!(stream.read(&mut buffer).unwrap_err().kind(), io::ErrorKind::TimedOut);
        let queue = events.queue.lock().unwrap();
        assert_eq!(queue.len(), count);
        for line in queue.iter() { assert!(!String::from_utf8_lossy(line).contains("secret-fixture")); }
    }

    fn response_frame(version: Option<FieldValue>) -> Frame {
        let mut values = BTreeMap::from([(2, FieldValue::Bytes(b"secret-fixture".to_vec())), (7, FieldValue::Varint(0))]);
        if let Some(version) = version { values.insert(1, version); }
        Frame { sequence: 1, unix_seconds: 0, source: 0, format: 1, kind: 2, category: 3, method: 2, body: Fields(values).encode().unwrap() }
    }

    #[test]
    fn response_versions_missing_fields_and_field_types_are_distinguished() {
        for (version, expected) in [
            (Some(FieldValue::Varint(0x0701)), "0x0701"),
            (Some(FieldValue::Varint(0x0601)), "当前库允许=true"),
            (Some(FieldValue::Varint(0x0301)), "当前库允许=false"),
            (None, "字段缺失"),
            (Some(FieldValue::Bytes(b"secret-fixture".to_vec())), "不是整数类型"),
        ] {
            let line = response_metadata(&response_frame(version));
            assert!(line.contains(expected));
            assert!(!line.contains("secret-fixture"));
        }
    }

    #[test]
    fn response_observation_handles_every_split_without_repeating_or_exposing_payload() {
        let bytes = response_frame(Some(FieldValue::Varint(0x0301))).encode().unwrap();
        for split in 0..bytes.len() {
            let mut observer = ResponseObservation::default();
            assert!(observer.feed(&bytes[..split]).is_empty());
            let lines = observer.feed(&bytes[split..]);
            assert_eq!(lines.len(), 2);
            assert!(lines[0].contains("0x0301"));
            assert!(!lines[0].contains("secret-fixture"));
            assert!(observer.feed(&bytes).is_empty());
        }
        let mut observer = ResponseObservation::default();
        assert_eq!(observer.feed(&vec![0; 65537]).len(), 1);
        assert!(observer.feed(&bytes).is_empty());
    }

    #[test]
    fn request_response_sequence_and_retry_are_observed_without_changing_bytes() {
        let mut request = response_frame(Some(FieldValue::Varint(0x0701)));
        request.method = 1;
        request.kind = 1;
        request.source = 1;
        request.sequence = 42;
        let mut observer = ResponseObservation::default();
        let line = observer.request(&request.encode().unwrap()).unwrap();
        assert!(line.contains("0x0701"));
        assert!(!line.contains("secret-fixture"));
        let mut response = response_frame(Some(FieldValue::Varint(0x0301)));
        response.sequence = 41;
        let lines = observer.feed(&response.encode().unwrap());
        assert!(lines[1].contains("匹配=false"));
        observer.request(&request.encode().unwrap()).unwrap();
        response.sequence = 42;
        let lines = observer.feed(&response.encode().unwrap());
        assert!(lines[1].contains("匹配=true"));
    }

    #[test]
    fn crc_failures_and_metadata_size_are_visible_without_raw_payload() {
        let mut frame = response_frame(Some(FieldValue::Varint(u64::MAX)));
        let mut fields = Fields::decode(&frame.body).unwrap();
        for id in 100..132 { fields.0.insert(id, FieldValue::Bytes(b"secret-fixture".to_vec())); }
        frame.body = fields.encode().unwrap();
        let mut bytes = frame.encode().unwrap();
        let mut observer = ResponseObservation::default();
        for line in observer.feed(&bytes) {
            assert!(!line.contains("secret-fixture"));
            assert!(serde_json::to_vec(&serde_json::json!({"type":"diagnostic", "message":line})).unwrap().len() < 4096);
        }
        bytes[18] ^= 1;
        let mut observer = ResponseObservation::default();
        let lines = observer.feed(&bytes);
        assert!(lines[0].contains("CRC 不匹配"));
        assert!(!lines[0].contains("secret-fixture"));
    }

    #[test]
    fn socket_observation_keeps_loopback_connection_and_payload_intact() {
        let events = Arc::new(Events::default());
        let sockets = ObservedSockets(events.clone());
        let listener = sockets.listen(Ipv4Addr::LOCALHOST, 0).unwrap();
        let port = listener.local_addr().unwrap().port();
        let server = std::thread::spawn(move || {
            let (mut peer, _) = listener.accept().unwrap();
            std::io::Write::write_all(&mut peer, b"secret-fixture").unwrap();
        });
        let mut socket = sockets.connect(Ipv4Addr::LOCALHOST, Ipv4Addr::LOCALHOST, port, Duration::from_secs(3)).unwrap();
        let mut bytes = [0; 14];
        std::io::Read::read_exact(&mut socket, &mut bytes).unwrap();
        assert_eq!(&bytes, b"secret-fixture");
        server.join().unwrap();
        let queue = events.queue.lock().unwrap();
        assert!(queue.iter().any(|line| String::from_utf8_lossy(line).contains("TCP 实际端点")));
        for line in queue.iter() { assert!(!String::from_utf8_lossy(line).contains("secret-fixture")); }
    }
}
