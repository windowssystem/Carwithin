"""按 A07 已报告的 2:1 投屏区域设置画布；不提高接收端未宣告的 H.264 Level。"""
from pathlib import Path
import sys

path = Path(sys.argv[1]) / "rust/oxp-clink/src/wfd.rs"
source = path.read_text(encoding="utf-8")
original = '        self.mode = selected.ok_or("projection_timing_mismatch")?;'
replacement = original + '''
        // A07 车机实际显示区域为 2560×1280；CEA 保留协商时序，CarLink 扩展声明实际 2:1 画布。
        // 1280×640@30 仍在已宣告的受限 Baseline Level 3.1 范围内，不伪造更高解码能力。
        self.mode.height = 640;'''
if replacement not in source:
    assert source.count(original) == 1, "Unexpected upstream display negotiation layout"
    path.write_text(source.replace(original, replacement), encoding="utf-8")
else:
    assert source.count(replacement) == 1


def replace_once(path, original, replacement):
    """只修改固定上游的单个位置，重复构建时保留同一结果。"""
    source = path.read_text(encoding="utf-8")
    if replacement in source:
        assert source.count(replacement) == 1
        return
    assert source.count(original) == 1, f"Unexpected upstream startup layout: {path.name}"
    path.write_text(source.replace(original, replacement), encoding="utf-8")


upstream = Path(sys.argv[1])
# 保留原有素材帧数、首关键帧和实际尺寸检查；改用云端生成并逐帧解码验证的匹配素材。
replace_once(upstream / "rust/oxp-clink/src/placeholder.rs",
             '"/../../kotlin/clink/src/main/resources/placeholder-1280x720.h264"',
             '"/../../kotlin/clink/src/main/resources/qiyuan-placeholder-1280x640.h264"')
tests = upstream / "rust/oxp-clink/tests/transport.rs"
replace_once(tests, '''            await_condition("media statistics", || {
                self.probe.reports.lock().unwrap().iter().any(&predicate)
''', '''            await_condition("media statistics", || {
                let errors = self.probe.errors.lock().unwrap();
                assert!(errors.is_empty(), "media worker error: {:?}", *errors);
                drop(errors);
                self.probe.reports.lock().unwrap().iter().any(&predicate)
''')
addition = Path(__file__).with_name("carlink_startup_tests.rs").read_text(encoding="utf-8")
marker = "    #[test]\n    fn output_tracks_emitted_sizes_views_and_statistics_across_reconnect() {"
replace_once(tests, marker, addition + "\n" + marker)
