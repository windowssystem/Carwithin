use oxp_clink::protocol::{Auth, AuthEvent, AuthIdentity, AuthOutput, AuthResult, FieldValue, Fields, Frame, SecureRecord};
use p256::{pkcs8::DecodePrivateKey, SecretKey};
use std::collections::BTreeMap;

#[test]
fn stable_vehicle_store_uses_same_peer_record_after_address_changes() {
    let events = std::sync::Arc::new(super::Events::default());
    let stable = super::FileTrust(std::path::PathBuf::from("/tmp/qiyuan/vehicles/car-a"), events.clone());
    assert_eq!(stable.peer("192.168.1.1").unwrap(), stable.peer("192.168.22.88").unwrap());
    let other = super::FileTrust(std::path::PathBuf::from("/tmp/qiyuan/vehicles/car-b"), events.clone());
    assert_ne!(stable.peer("192.168.1.1").unwrap(), other.peer("192.168.1.1").unwrap());
    let legacy = super::FileTrust(std::path::PathBuf::from("/tmp/qiyuan"), events);
    assert_ne!(legacy.peer("192.168.1.1").unwrap(), legacy.peer("192.168.22.88").unwrap());
}

fn vector(name: &str) -> Vec<u8> {
    let source = include_str!("../../../.local/carlink-vehicle/upstream/kotlin/clink/src/test/resources/vectors/auth.properties");
    let value = source.lines().filter_map(|line| line.split_once('=')).find(|(key, _)| *key == name).unwrap().1;
    (0..value.len()).step_by(2).map(|i| u8::from_str_radix(&value[i..i + 2], 16).unwrap()).collect()
}

fn client(pin: &str) -> Auth {
    let identity = AuthIdentity::new(&vector("identity_private"), &vector("identity_public")).unwrap();
    let mut client = Auth::new(identity, "phone".into(), "relay".into(), "192.168.49.108".into(), None).unwrap();
    client.start_with_material(123, 7, Some(pin), false, false,
        SecretKey::from_pkcs8_der(&vector("agreement_private")).unwrap(), vector("phone_nonce").try_into().unwrap()).unwrap();
    client
}

fn response(version: u64) -> Frame {
    let mut fields = Fields::decode(&vector("m2")).unwrap();
    fields.0.insert(1, FieldValue::Varint(version));
    fields.0.remove(&7);
    Frame { sequence: 7, unix_seconds: 124, source: 0, format: 1, kind: 2, category: 3, method: 2, body: fields.encode().unwrap() }
}

fn assert_failed(output: AuthOutput) {
    assert!(output.session_key.is_none());
    assert!(output.frames.is_empty());
    assert!(output.events.iter().any(|event| matches!(event, AuthEvent::Failed(_))));
    assert!(!output.events.iter().any(|event| matches!(event, AuthEvent::PeerVerified(_))));
}

#[test]
fn a07_0601_and_existing_versions_require_valid_proof_signature_and_key() {
    for version in [1, 0x0501, 0x0601, 0x0701, 0x0901] {
        let output = client("123456").receive(&response(version), 125).unwrap();
        let key = output.session_key.unwrap();
        assert_eq!(vector("session_key"), key);
        let peer = Fields::decode(&vector("m2")).unwrap().bytes(2).unwrap().to_vec();
        assert!(output.events.contains(&AuthEvent::PeerVerified(peer)));
        let confirm = &output.frames[0];
        assert_eq!((3, 0, 8), (confirm.method, confirm.kind, confirm.sequence));
        let fields = Fields::decode(&confirm.body).unwrap();
        assert_eq!(SecureRecord::new(&key).unwrap().open(fields.bytes(1).unwrap()).unwrap(), b"192.168.49.108");
    }
}

#[test]
fn a07_0601_does_not_accept_wrong_pin_or_modified_cryptographic_fields() {
    assert_failed(client("654321").receive(&response(0x0601), 125).unwrap());
    for (id, value) in [
        (3, FieldValue::Bytes(vec![0; 32])),
        (5, FieldValue::Bytes(vec![1])),
        (6, FieldValue::Bytes(vec![0; 31])),
        (4, FieldValue::Bytes(vec![0; 64])),
        (2, FieldValue::Bytes(vec![0; 64])),
    ] {
        let mut frame = response(0x0601);
        let mut fields = Fields::decode(&frame.body).unwrap();
        fields.0.insert(id, value);
        frame.body = fields.encode().unwrap();
        assert_failed(client("123456").receive(&frame, 125).unwrap());
    }
}

#[test]
fn unknown_versions_missing_version_and_mismatched_sequence_still_fail() {
    for version in [0, 2, 0x0602, 0xFFFF] {
        assert_failed(client("123456").receive(&response(version), 125).unwrap());
    }
    let mut frame = response(0x0601);
    let mut fields = Fields::decode(&frame.body).unwrap();
    fields.0.remove(&1);
    frame.body = fields.encode().unwrap();
    assert_failed(client("123456").receive(&frame, 125).unwrap());
    let mut frame = response(0x0601);
    frame.sequence = 8;
    assert_failed(client("123456").receive(&frame, 125).unwrap());
}

#[test]
fn a07_nonzero_result_never_marks_authentication_successful() {
    for code in [1, 2, 3, 99] {
        let mut frame = response(0x0601);
        frame.body = Fields(BTreeMap::from([(1, FieldValue::Varint(0x0601)), (7, FieldValue::Varint(code))])).encode().unwrap();
        let output = client("123456").receive(&frame, 125).unwrap();
        assert!(output.session_key.is_none());
        assert!(output.frames.is_empty());
        assert!(!output.events.iter().any(|event| matches!(event, AuthEvent::Result(AuthResult::Success, _) | AuthEvent::PeerVerified(_))));
    }
}

#[test]
fn h264_source_does_not_select_hevc_even_when_head_unit_advertises_it() {
    use oxp_clink::{ClinkPorts, model::DisplayInfo, wfd::{RtspMessage, WfdSource}};
    let options = super::video_options();
    let mut source = WfdSource::with_hevc_mode("127.0.0.1".into(), ClinkPorts::default(), options.hevc);
    let response = |request: &RtspMessage, body: String| RtspMessage {
        line: "RTSP/1.0 200 OK".into(),
        headers: BTreeMap::from([("cseq".into(), request.headers["cseq"].clone())]), body,
    };
    let display = DisplayInfo::default();
    let first = source.start();
    let get = source.handle(&response(&first, String::new()), &display).unwrap().remove(0);
    let fixture = include_str!("../../../.local/carlink-vehicle/upstream/kotlin/clink/src/test/resources/head-unit-wfd.txt");
    let selected = source.handle(&response(&get, format!("{fixture}\r\niccoa_support_hevc: supported\r\n")), &display).unwrap().remove(0);
    assert!(!source.hevc_enabled());
    // 此构建不提供 AAC 音频，协商必须与实际只送视频的媒体路径一致。
    assert!(!source.audio);
    assert_eq!(source.capabilities(&display)["wfd_audio_codecs"], "none");
    assert!(!source.decoders.is_empty());
    assert_eq!((source.mode.width, source.mode.height), (1280,640));
    assert!(source.capabilities(&display)["wfd_car_display_mode"].contains("display=1280:640"));
    assert!(source.decoders.iter().all(|decoder| decoder.codec_string.starts_with("avc1.")));
    assert!(!selected.body.contains("iccoa_support_hevc: supported"));
}

#[test]
fn teardown_is_only_requested_for_a_setup_session_and_is_not_duplicated() {
    use oxp_clink::{ClinkPorts, model::DisplayInfo, wfd::{RtspMessage, WfdSource}};
    let mut source = WfdSource::new("127.0.0.1".into(), ClinkPorts::default());
    assert!(source.begin_teardown().is_none());
    let setup = RtspMessage { line: "SETUP rtsp://127.0.0.1/wfd RTSP/1.0".into(), headers: BTreeMap::from([
        ("cseq".into(), "17".into()), ("transport".into(), "RTP/AVP/TCP;unicast;client_port=15550".into())]), body: String::new() };
    let response = source.handle(&setup, &DisplayInfo::default()).unwrap().remove(0);
    assert_eq!(response.line, "RTSP/1.0 200 OK");
    let trigger = source.begin_teardown().unwrap();
    assert!(trigger.line.starts_with("SET_PARAMETER "));
    assert_eq!(trigger.body, "wfd_trigger_method: TEARDOWN\r\n");
    assert!(source.begin_teardown().is_none());
    let teardown = RtspMessage { line: "TEARDOWN rtsp://127.0.0.1/wfd RTSP/1.0".into(), headers: BTreeMap::from([
        ("cseq".into(), "18".into()), ("session".into(), response.headers["session"].clone())]), body: String::new() };
    assert_eq!(source.handle(&teardown, &DisplayInfo::default()).unwrap()[0].line, "RTSP/1.0 200 OK");
    assert!(!source.playing);
    assert!(source.begin_teardown().is_none());
}

#[test]
fn stopping_while_waiting_for_pin_retires_the_previous_session() {
    use std::{ffi::CString, net::{Ipv4Addr, TcpListener}, time::{Duration, Instant}};
    // 仅本机回环：服务端不发送认证数据，验证取消 PIN 等待和生命周期释放，不使用 MFi 或车机身份。
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    let directory = std::env::temp_dir().join(format!("qiyuan-shutdown-{}", std::process::id()));
    let address = CString::new("127.0.0.1").unwrap();
    let directory = CString::new(directory.to_str().unwrap()).unwrap();
    unsafe {
        let session = super::cw_vehicle_open(address.as_ptr(), address.as_ptr(), directory.as_ptr(), listener.local_addr().unwrap().port());
        assert!(!session.is_null());
        let current = &*session;
        let deadline = Instant::now() + Duration::from_secs(2);
        while !current.events.pairing.lock().unwrap().pending && Instant::now() < deadline {
            std::thread::sleep(Duration::from_millis(10));
        }
        assert!(current.events.pairing.lock().unwrap().pending);
        super::cw_vehicle_begin_close(&*session);
        assert!(super::cw_vehicle_wait_closed(&*session, 3000));
        super::cw_vehicle_close(session);
        assert!(!super::cw_vehicle_is_retiring());
    }
}
