"""给固定版本增加有界的 WFD 退出交互；保留握手、认证和加密实现。"""
from pathlib import Path
import sys


def replace_once(path, original, replacement):
    source = path.read_text(encoding="utf-8")
    if replacement in source:
        assert source.count(replacement) == 1
        return
    assert source.count(original) == 1, f"Unexpected upstream shutdown layout: {path.name}"
    path.write_text(source.replace(original, replacement), encoding="utf-8")


upstream = Path(sys.argv[1])
replace_once(upstream / "rust/oxp-clink/src/wfd.rs", "    pub fn take_keyframe(&mut self) -> bool {", '''    // 仅已建立的会话才发送 M5 TEARDOWN trigger，且不重复发送尚未回复的退出请求。
    pub fn begin_teardown(&mut self) -> Option<RtspMessage> {
        if !self.setup || self.pending.values().any(|stage| stage == "teardown") {
            return None;
        }
        Some(self.request("SET_PARAMETER", "teardown", "wfd_trigger_method: TEARDOWN\\r\\n".into(), BTreeMap::new()))
    }
    pub fn take_keyframe(&mut self) -> bool {''')

replace_once(upstream / "rust/oxp-clink/src/session.rs", '''        self.microphone(None)?;
        owner.update_microphone()?;
        Ok(())
''', '''        self.microphone(None)?;
        owner.update_microphone()?;
        // 停止媒体后尽力通知对端退出；最多等待 600 ms，不把写入成功或请求 ACK 当作对端退出完成。
        if let (Some(socket), Some(request)) = (owner.sockets.get(&ports.rtsp), wfd.begin_teardown()) {
            self.rtsp_event("TX", &request);
            if write(&self.shared, socket, &request.encode()?).is_ok() {
                self.listener.diagnostic("shutdown rtsp_trigger_sent");
                let deadline = Instant::now() + Duration::from_millis(600);
                let mut peer_finished = false;
                let mut outcome = "shutdown peer_teardown_not_observed_within_600ms";
                while let Some(remaining) = deadline.checked_duration_since(Instant::now()) {
                    match rx.recv_timeout(remaining) {
                        Ok(Event::Bytes(service, bytes)) if service == ports.rtsp => {
                            for message in rtsp.feed(&bytes)? {
                                self.rtsp_event("RX", &message);
                                let responses = wfd.handle(&message, &owner.display)?;
                                for response in &responses {
                                    self.rtsp_event("TX", response);
                                    let _ = write(&self.shared, socket, &response.encode()?);
                                }
                                if message.line.starts_with("TEARDOWN ") && responses.first().is_some_and(|r| r.line == "RTSP/1.0 200 OK") {
                                    peer_finished = true;
                                    outcome = "shutdown peer_teardown_request_answered";
                                    break;
                                }
                            }
                            if peer_finished { break; }
                        }
                        Ok(Event::Closed(service, _)) if service == ports.rtsp => {
                            outcome = "shutdown peer_rtsp_closed_without_teardown";
                            break;
                        }
                        Err(_) => break,
                        _ => {}
                    }
                }
                self.listener.diagnostic(outcome);
            } else {
                self.listener.diagnostic("shutdown rtsp_trigger_write_failed");
            }
        }
        Ok(())
''')
