"""补齐固定上游的应用目录／启动状态和 A07 空请求；保留认证与非空 GCM 校验。"""
from pathlib import Path
import sys


def replace_once(path, original, replacement):
    source = path.read_text(encoding="utf-8")
    if replacement in source:
        assert source.count(replacement) == 1
        return
    assert source.count(original) == 1, f"Unexpected upstream control layout: {path.name}"
    path.write_text(source.replace(original, replacement), encoding="utf-8")


upstream = Path(sys.argv[1])
session = upstream / "rust/oxp-clink/src/session.rs"
module = upstream / "rust/oxp-clink/src/qiyuan_app.rs"
module.write_text(Path(__file__).with_name("carlink_app.rs").read_text(encoding="utf-8"), encoding="utf-8")
replace_once(upstream / "rust/oxp-clink/src/lib.rs", "pub mod session;", "mod qiyuan_app;\npub mod session;")
replace_once(session, "    malformed_sensor: u64,\n}", "    malformed_sensor: u64,\n    app: crate::qiyuan_app::Catalog, // 每个 Owner 独立持有本轮应用发布与可见状态。\n}")
# 生产构造和上游测试构造使用同样的初始目录状态；重复执行不重置已有源文件。
source = session.read_text(encoding="utf-8")
initial = "malformed_sensor: 0,"
initialized = initial + "\n            app: Default::default(),"
if initialized not in source:
    assert source.count(initial) == 4, "Unexpected Owner constructor count"
    session.write_text(source.replace(initial, initialized), encoding="utf-8")
replace_once(session, '''        let cipher = self.ciphers.get_mut(&service).ok_or("missing_cipher")?;
        let body = match cipher.open(&frame.body) {''', '''        let cipher = self.ciphers.get_mut(&service).ok_or("missing_cipher")?;
        // 仅接受已认证控制连接上的空目录／全部详情请求和停止通知；限定端口、方向、格式及请求类型。
        // 空消息不建立信任；所有非空记录仍必须通过原有 GCM 及重放校验。
        let empty_control = self.certified && service == ports.control && frame.format == 1
            && frame.category == 1 && frame.body.is_empty()
            && matches!((frame.method, frame.kind), (26, 1) | (28, 1) | (23, 3));
        let opened = if empty_control { Ok(Vec::new()) } else { cipher.open(&frame.body) };
        let body = match opened {''')
replace_once(session, '''                23 => {
                    self.session.stop();
                    return Ok(());
                }
''', '''                23 => {
                    require(self.certified, "certificate_required")?;
                    // kind=3 需要 ACK；先尽力回应，再停止，写失败也不能让旧会话继续运行。
                    let ack = if frame.kind == 3 {
                        self.send(service, 7, 0, &[], 2, Some(frame.sequence), 0).map(|_| ())
                    } else { Ok(()) };
                    self.session.listener.diagnostic("shutdown control_peer_stop_received");
                    self.session.stop();
                    return ack;
                }
                26 => {
                    require(self.certified && frame.kind == 1 && body.is_empty(), "invalid_app_list_request")?;
                    // ControlIndex 明确规定 26/27 为应用列表请求／回复；RES 复用本轮请求序号。
                    self.send(service, 1, 27, &crate::qiyuan_app::list()?, 2, Some(frame.sequence), 1)?;
                    self.session.listener.diagnostic("control app_list_written total=1 id=1001");
                }
                28 => {
                    require(self.certified && frame.kind == 1, "invalid_app_detail_request")?;
                    match crate::qiyuan_app::detail(&body) {
                        Ok(detail) => {
                            self.send(service, 1, 29, &detail, 2, Some(frame.sequence), 1)?;
                            self.session.listener.diagnostic("control app_detail_written icon=PNG; no payload logged");
                        }
                        Err(_) => self.session.listener.diagnostic("control app_detail_rejected invalid_request"),
                    }
                }
                30 => {
                    require(self.certified && [0, 3].contains(&frame.kind), "invalid_app_invoke")?;
                    match self.app.invoke(&body) {
                        Ok(Some((state, keyframe))) => {
                            let summary = Fields::decode(&state)?;
                            self.send(service, 1, 31, &state, 3, None, 1)?;
                            self.session.listener.diagnostic(&format!(
                                "control app_state_written id=1001 mode={} state={} show={}; peer display not confirmed",
                                summary.number(3)?, summary.number(4)?, summary.number(2)?,
                            ));
                            if keyframe { self.session.callbacks.keyframe(); }
                        }
                        Ok(None) => self.session.listener.diagnostic("control app_invoke_ignored unsupported_target_or_action"),
                        Err(_) => self.session.listener.diagnostic("control app_invoke_rejected invalid_request"),
                    }
                }
''')
replace_once(session, '''                4 | 5 => {
                    if self.session.options.trace.is_some() {''', '''                4 | 5 => {
                    // 车机前后台通知不等于应用启动；仅同步此前已由 InvokeApp 启动的应用。
                    if let Some(state) = self.app.foreground(frame.method == 4)? {
                        self.send(service, 1, 31, &state, 3, None, 1)?;
                        self.session.listener.diagnostic("control app_foreground_state_written");
                    }
                    if self.session.options.trace.is_some() {''')
replace_once(session, '''        self.microphone(None)?;
        owner.update_microphone()?;
        // 停止媒体后尽力通知对端退出；最多等待 600 ms，不把写入成功或请求 ACK 当作对端退出完成。''', '''        // 应用若已启动，先声明本轮画面销毁；窗口关闭仍须由车机执行。
        if let Some(state) = owner.app.withdraw()? {
            let sent = owner.send(ports.control, 1, 31, &state, 3, None, 1).is_ok();
            self.listener.diagnostic(if sent { "shutdown app_destroyed_written" } else { "shutdown app_destroyed_write_failed" });
        }
        self.microphone(None)?;
        owner.update_microphone()?;
        // 停止媒体后尽力通知对端退出；最多等待 600 ms，不把写入成功或请求 ACK 当作对端退出完成。''')
replace_once(session, '''                _ => {}
            }
        } else if service == ports.cert {''', '''                _ => {
                    // 仅保留已解密但尚未实现的消息元数据，避免应用登记扩展被静默忽略。
                    self.session.listener.diagnostic(&format!(
                        "control unhandled category={} method={} kind={} format={} bytes={}",
                        frame.category, frame.method, frame.kind, frame.format, body.len(),
                    ));
                }
            }
        } else if service == ports.cert {''')

# 使用真实 Owner.handle 和内存写入端验证完整分派，测试身份／会话密钥均为合成数据。
tests = Path(__file__).with_name("carlink_control_tests.rs").read_text(encoding="utf-8")
replace_once(session, "    #[test]\n    fn raw_microphone_split_join_limits_stop_and_voice_edges() {",
             tests + "\n    #[test]\n    fn raw_microphone_split_join_limits_stop_and_voice_edges() {")
