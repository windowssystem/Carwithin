use oxp_clink::{
    protocol::AuthIdentity, ClinkAddresses, ClinkListener, ClinkOutput, ClinkState, PinProvider,
    ClinkHevcMode, Result, StaticClinkLink, TrustStore,
};
use oxp_core::model::{
    ControlEvent, Origin, OutputCapabilities, OutputSink, OutputStats, SessionPhase, SessionState,
    VideoCodec, VideoFormat, VideoFrame,
};
use serde_json::{json, Value};
use std::{
    collections::VecDeque,
    ffi::{c_char, CStr},
    fs::{self, OpenOptions},
    io::{self, Write},
    net::Ipv4Addr,
    os::unix::fs::OpenOptionsExt,
    path::{Path, PathBuf},
    slice,
    sync::{
        atomic::{AtomicUsize, Ordering},
        Arc, Condvar, Mutex, OnceLock,
    },
    time::{Duration, Instant},
};

mod diagnostics;
mod wire;

#[cfg(test)]
mod compatibility_tests;

const SESSION_ID: i64 = 1;

// 超过同步等待期限的旧会话仍持有资源，直到生命周期实际结束前禁止创建下一轮。
static RETIRING: Mutex<Vec<Box<Session>>> = Mutex::new(Vec::new());

fn is_retiring() -> bool {
    let mut retired = RETIRING.lock().unwrap();
    retired.retain(|session| !session.output.await_closed(Duration::ZERO));
    !retired.is_empty()
}

fn video_options() -> oxp_clink::session::SessionOptions {
    oxp_clink::session::SessionOptions { hevc: ClinkHevcMode::Off, ..Default::default() }
}

struct Session {
    output: ClinkOutput,
    events: Arc<Events>,
}

#[derive(Default)]
struct Events {
    queue: Mutex<VecDeque<Vec<u8>>>,
    pairing: Mutex<Pairing>,
    reply_ready: Condvar,
    origin: OnceLock<Instant>,
    diagnostic_count: AtomicUsize,
    wire_samples: AtomicUsize, // 每轮 RTP 头部采样计数；只保留前 24 包的结构，Events 创建时归零。
}

#[derive(Default)]
struct Pairing {
    pending: bool,
    cancelled: bool,
    reply: Option<String>,
}

impl Events {
    fn diagnostic(&self, message: String) {
        if !message.contains("shutdown ") && self.diagnostic_count.fetch_add(1, Ordering::Relaxed) >= 192 {
            return;
        }
        let elapsed = self.origin.get_or_init(Instant::now).elapsed().as_millis();
        self.emit(json!({"type": "diagnostic", "message": format!("[CarLink 握手 +{elapsed}ms] {message}")}));
    }

    fn emit(&self, value: Value) {
        let mut queue = self.queue.lock().unwrap();
        if queue.len() == 128 {
            queue.pop_front();
        }
        queue.push_back(value.to_string().into_bytes());
    }

    fn ask(&self, kind: &str) -> Option<String> {
        let mut pairing = self.pairing.lock().unwrap();
        if pairing.cancelled {
            return None;
        }
        pairing.pending = true;
        self.diagnostic(format!("等待用户处理配对请求：{kind}；不记录输入内容"));
        self.emit(json!({"type": kind}));
        let (mut pairing, _) = self
            .reply_ready
            .wait_timeout_while(pairing, Duration::from_secs(120), |p| {
                p.reply.is_none() && !p.cancelled
            })
            .unwrap();
        pairing.pending = false;
        self.diagnostic(format!("配对输入等待结束；已提供输入={}，已取消={}", pairing.reply.is_some(), pairing.cancelled));
        pairing.reply.take()
    }
}

impl PinProvider for Events {
    fn request_pin(&self, _: &str) -> Option<String> {
        self.ask("pin")
            .filter(|s| s.len() == 6 && s.bytes().all(|b| b.is_ascii_digit()))
    }

    fn confirm_pairing(&self, _: &str) -> bool {
        self.ask("confirm").as_deref() == Some("approve")
    }

    fn pin_incorrect(&self, _: &str) {
        self.emit(json!({"type": "pin-incorrect"}));
    }

    fn cancel(&self) {
        self.pairing.lock().unwrap().cancelled = true;
        self.reply_ready.notify_all();
    }
}

impl ClinkListener for Events {
    // 只输出协议库固定的媒体状态；不导出原始帧、音频、SSID 或配对内容。
    fn diagnostic(&self, message: &str) {
        if message.starts_with("rtp ") || message.starts_with("video ") || message.starts_with("shutdown ") || message.starts_with("control ") || message.starts_with("frame record_skipped ") {
            self.diagnostic(format!("媒体诊断：{}", message.chars().take(200).collect::<String>()));
        }
    }

    fn profile_mismatch(&self, source: &str, targets: &[String]) {
        self.diagnostic(format!("视频规格不匹配：实际={}，车机=[{}]", source.chars().take(64).collect::<String>(), targets.iter().take(8).map(|s| s.chars().take(64).collect::<String>()).collect::<Vec<_>>().join(",")));
    }

    fn state(&self, state: ClinkState) {
        self.emit(json!({"type": "state", "value": format!("{state:?}")}));
    }

    fn error(&self, error: &str) {
        let message: String = error.chars().take(240).collect();
        self.emit(json!({"type": "error", "message": message}));
    }
}

impl OutputSink for Events {
    fn capabilities(&self, _: OutputCapabilities) {}
    fn stats(&self, _: OutputStats) {}
    fn request_restart(&self, _: Origin) {
        self.emit(json!({"type": "keyframe"}));
    }

    fn control(&self, event: ControlEvent) {
        match event {
            ControlEvent::Touch {
                screen: 0,
                contacts,
                ..
            } => self.emit(json!({
                "type": "touch",
                "points": contacts.iter().filter(|p| p.pressed)
                    .map(|p| json!([p.id, p.x, p.y])).collect::<Vec<_>>(),
            })),
            ControlEvent::Key {
                code, down: true, ..
            } => {
                self.emit(json!({"type": "key", "code": code.wire_code()}));
            }
            ControlEvent::KeyFrameRequest { screen: 0, .. } => {
                self.emit(json!({"type": "keyframe"}));
            }
            _ => {}
        }
    }
}

struct FileTrust(PathBuf, Arc<Events>);

fn read(path: &Path) -> io::Result<Option<Vec<u8>>> {
    match fs::read(path) {
        Ok(bytes) => Ok(Some(bytes)),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(error) => Err(error),
    }
}

fn write(path: &Path, data: &[u8]) -> io::Result<()> {
    let stage = path.with_extension("tmp");
    let mut file = OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .mode(0o600)
        .open(&stage)?;
    file.write_all(data)?;
    file.sync_all()?;
    fs::rename(stage, path)
}

impl FileTrust {
    fn peer(&self, id: &str) -> Result<PathBuf> {
        let address: Ipv4Addr = id.parse()?;
        // Swift 已按用户选中的 BLE 标识分配独立目录；临时 IP 改变不应丢失同一车机的公钥。
        // 目录仅用于查找，快速认证仍验证公钥；不自动同意公钥替换。
        if self.0.parent().and_then(Path::file_name).is_some_and(|name| name == "vehicles") {
            return Ok(self.0.join("peer.bin"));
        }
        Ok(self.0.join(format!("peer-{address}.bin")))
    }
}

impl TrustStore for FileTrust {
    fn load_identity(&self) -> Result<Option<AuthIdentity>> {
        let Some(bytes) = read(&self.0.join("identity.bin"))? else {
            self.1.diagnostic("本地 CarLink 配对身份不存在，将由协议库生成；与 Apple MFi 身份分开".into());
            return Ok(None);
        };
        self.1.diagnostic("已读取本地 CarLink 配对身份；未记录内容".into());
        let length = usize::from(*bytes.first().ok_or("Missing CarLink identity")?);
        let private = bytes.get(1..1 + length).ok_or("Invalid CarLink identity")?;
        Ok(Some(AuthIdentity::new(private, &bytes[1 + length..])?))
    }

    fn save_identity(&self, identity: &AuthIdentity) -> Result<()> {
        let private = identity.pkcs8()?;
        let mut bytes = vec![u8::try_from(private.len())?];
        bytes.extend(private);
        bytes.extend(identity.public_key());
        Ok(write(&self.0.join("identity.bin"), &bytes)?)
    }

    fn load_peer_key(&self, id: &str) -> Result<Option<Vec<u8>>> {
        let key = read(&self.peer(id)?)?;
        self.1.diagnostic(format!("本地车机配对信任记录存在={}；未记录密钥内容", key.is_some()));
        Ok(key)
    }

    fn save_peer_key(&self, id: &str, key: &[u8]) -> Result<()> {
        write(&self.peer(id)?, key)?;
        self.1.diagnostic("已保存通过协议验证的车机公钥，后续尝试快速认证；未保存连接码".into());
        Ok(())
    }

    fn forget_peer(&self, id: &str) -> Result<()> {
        match fs::remove_file(self.peer(id)?) {
            Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
            result => Ok(result?),
        }
    }
}

// 使用当前建链回应的端口；地址、口令等发现逻辑由 iOS 外壳负责，不在协议库内猜测。
fn start(head_unit: &str, local: &str, trust_dir: &Path, auth_port: u16) -> Result<Session> {
    use oxp_clink::placeholder::PlaceholderVideo;
    if auth_port == 0 { return Err("invalid_auth_port".into()); }
    fs::create_dir_all(trust_dir)?;
    let events = Arc::new(Events::default());
    let mut addresses = ClinkAddresses::new(head_unit.parse()?, local.parse()?);
    addresses.auth_port = auth_port;
    events.diagnostic(format!("创建连接；本机={local}，车机候选={head_unit}:{auth_port}；TCP 是否连通以连接完成事件为准"));
    let link = Arc::new(diagnostics::ObservedLink { inner: StaticClinkLink(addresses), events: events.clone() });
    let mut options = video_options();
    options.media_tap = Some(events.clone());
    let placeholder = oxp_clink::placeholder::BundledPlaceholderVideo::new()?;
    // 启动前核对将要注入实际输出的素材，不能在完成配对后才发现本地画布不匹配。
    if (placeholder.format().width,placeholder.format().height,placeholder.fps(),placeholder.frames().len()) != (1280,640,30,30) {
        return Err("startup_placeholder_canvas_mismatch".into());
    }
    events.diagnostic("启动占位视频自检：1280×640@30，30 帧，与本版协商画布一致；尚未出画".into());
    let output = ClinkOutput::new(link, events.clone(), Arc::new(FileTrust(trust_dir.into(), events.clone())))?
        .with_placeholder(Arc::new(placeholder))
        .with_options(options)?
        .with_listener(events.clone())
        .with_trace(events.clone());
    events.diagnostic("视频输出策略：H.264，HEVC=OFF；A07 2:1 画布 1280×640@30，8 Mbps，受限 Baseline Level ≤ 3.1；WFD 不宣告 AAC 音轨".into());
    output.open(events.clone())?;
    output.on_session(&SessionState {
        id: SESSION_ID,
        phase: SessionPhase::Active,
        reason: None,
    });
    Ok(Session { output, events })
}

// Swift calls every entry point on its receiver queue. The Rust workers only share Events.
#[no_mangle]
unsafe extern "C" fn cw_vehicle_open(
    head_unit: *const c_char,
    local: *const c_char,
    directory: *const c_char,
    auth_port: u16,
) -> *mut Session {
    if is_retiring() { return std::ptr::null_mut(); }
    let session = (|| {
        let head = CStr::from_ptr(head_unit).to_str()?;
        let local = CStr::from_ptr(local).to_str()?;
        let dir = CStr::from_ptr(directory).to_str()?;
        start(head, local, Path::new(dir), auth_port)
    })();
    session.map_or(std::ptr::null_mut(), |session| {
        Box::into_raw(Box::new(session))
    })
}

#[no_mangle]
unsafe extern "C" fn cw_vehicle_format(
    session: &Session,
    config: *const u8,
    length: usize,
    fps: u32,
) -> bool {
    let bytes = slice::from_raw_parts(config, length);
    match VideoFormat::create(0, VideoCodec::H264, Arc::from(bytes), Some(fps.into())) {
        Ok(format) => {
            session.output.on_video_format(0, Some(Arc::new(format)));
            true
        }
        Err(_) => false,
    }
}

#[no_mangle]
unsafe extern "C" fn cw_vehicle_video(
    session: &Session,
    bytes: *const u8,
    length: usize,
    pts: i64,
    key: bool,
) {
    session.output.on_video_frame(VideoFrame {
        data: Arc::from(slice::from_raw_parts(bytes, length)),
        screen: 0,
        session: SESSION_ID,
        pts_us: pts,
        key_frame: key,
        received_at_nanos: oxp_core::monotonic_nanos(),
    });
}

#[no_mangle]
unsafe extern "C" fn cw_vehicle_poll(session: &Session, target: *mut u8, capacity: usize) -> usize {
    let Some(event) = session.events.queue.lock().unwrap().pop_front() else {
        return 0;
    };
    if event.len() > capacity {
        return 0;
    }
    std::ptr::copy_nonoverlapping(event.as_ptr(), target, event.len());
    event.len()
}

#[no_mangle]
unsafe extern "C" fn cw_vehicle_reply(session: &Session, value: *const c_char) {
    let mut pairing = session.events.pairing.lock().unwrap();
    if pairing.pending && !pairing.cancelled && pairing.reply.is_none() {
        pairing.reply = Some(CStr::from_ptr(value).to_string_lossy().into_owned());
        session.events.reply_ready.notify_all();
    }
}

#[no_mangle]
unsafe extern "C" fn cw_vehicle_begin_close(session: &Session) {
    session.events.cancel();
    session.output.close();
}

// 只在接收串行队列等待；毫秒上限由 iOS 外壳控制，返回 true 才表示生命周期结束。
#[no_mangle]
unsafe extern "C" fn cw_vehicle_wait_closed(session: &Session, timeout_ms: u32) -> bool {
    session.output.await_closed(Duration::from_millis(u64::from(timeout_ms.min(3000))))
}

#[no_mangle]
extern "C" fn cw_vehicle_is_retiring() -> bool { is_retiring() }

#[no_mangle]
unsafe extern "C" fn cw_vehicle_close(session: *mut Session) {
    let session = Box::from_raw(session);
    session.events.cancel();
    session.output.close();
    if !session.output.await_closed(Duration::ZERO) { RETIRING.lock().unwrap().push(session); }
}
