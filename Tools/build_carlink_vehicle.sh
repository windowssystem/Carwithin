#!/bin/bash
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
work="$root/.local/carlink-vehicle"
upstream="$work/upstream"
revision=5bedbd0713d6262c6f58cdbb75e31c2aaca2b598
manifest="$root/Native/CarLinkVehicle/Cargo.toml"

if [[ ! -f "$upstream/rust/oxp-clink/Cargo.toml" ]]; then
    mkdir -p "$upstream"
    git -C "$upstream" init -q
    git -C "$upstream" fetch -q --depth=1 https://github.com/OpenXPlay/OpenXPlay-Stream.git "$revision"
    git -C "$upstream" checkout -q --detach FETCH_HEAD
fi
[[ "$(git -C "$upstream" rev-parse HEAD)" == "$revision" ]]

# The upstream raw TCP connector supplies sockaddr_in.sin_len on macOS.
# iOS uses the same Darwin socket layout.
python3 - "$upstream/rust/oxp-clink/src/bound_socket.rs" <<'PY'
from pathlib import Path
import sys

path = Path(sys.argv[1])
source = path.read_text()
original = '#[cfg(target_os = "macos")]'
patched = '#[cfg(target_vendor = "apple")]'
if original in source:
    assert source.count(original) == 1
    path.write_text(source.replace(original, patched))
else:
    assert patched in source
PY

python3 - "$upstream/rust/oxp-clink/src/protocol/auth.rs" <<'PY'
from pathlib import Path
import sys

path = Path(sys.argv[1])
source = path.read_text()
original = '[1, 0x0501, 0x0701, 0x0901].contains(&f.number(1)?)'
patched = '[1, 0x0501, 0x0601, 0x0701, 0x0901].contains(&f.number(1)?)'
if original in source:
    assert source.count(original) == 1
    path.write_text(source.replace(original, patched))
else:
    assert source.count(patched) == 1
PY

# 此 iPhone 输出没有 AAC 媒体入口，声音走蓝牙；不能在 WFD/PMT 宣告一个永远不发送的音轨。
python3 - "$upstream/rust/oxp-clink/src/wfd.rs" <<'PY'
from pathlib import Path
import sys

path = Path(sys.argv[1])
source = path.read_text()
original = '        self.decoders = supported;'
patched = '        self.audio = false; // QiYuan Link: video-only transport, audio stays on Bluetooth.\n' + original
if patched not in source:
    assert source.count(original) == 1
    path.write_text(source.replace(original, patched))
else:
    assert source.count(patched) == 1
PY

sips -Z 128 "$root/App/Assets.xcassets/AppIcon.appiconset/AppIcon.png" --out "$upstream/rust/oxp-clink/src/qiyuan_icon.png"
test "$(stat -f%z "$upstream/rust/oxp-clink/src/qiyuan_icon.png")" -le 65536
# 生成真实匹配的启动素材与集成测试帧；不得移除媒体工作线程的尺寸一致性检查。
if [[ -n "${FFMPEG:-}" ]]; then
    for clip in placeholder live; do
        color=0x181818
        if [[ "$clip" == live ]]; then color=0x46b41e; fi
        "$FFMPEG" -v error -y -f lavfi -i "color=c=$color:s=1280x640:r=30" -frames:v 30 -an \
          -c:v libx264 -profile:v baseline -level:v 3.1 -pix_fmt yuv420p -x264-params aud=1:keyint=30:bframes=0 \
          "$upstream/kotlin/clink/src/main/resources/qiyuan-$clip-1280x640.h264"
    done
else
    swiftc -swift-version 5 -parse-as-library "$root"/Sources/TDSCarKitCore/{Binary,Localization,AnnexB,VideoCodec}.swift \
    "$root"/App/{NinebotProtocol,NinebotH264Encoder,TailingH264Decoder}.swift "$root/Tools/CarLinkPlaceholder.swift" -o "$work/make-placeholder"
"$work/make-placeholder" "$upstream/kotlin/clink/src/main/resources/qiyuan-placeholder-1280x640.h264" \
    "$upstream/kotlin/clink/src/main/resources/qiyuan-live-1280x640.h264"
fi
python3 "$root/Tools/patch_carlink_shutdown.py" "$upstream"
python3 "$root/Tools/patch_carlink_control.py" "$upstream"
python3 "$root/Tools/patch_carlink_display.py" "$upstream"

export CARGO_TARGET_DIR="$work/target"
cargo build --locked --release --manifest-path "$manifest" --target aarch64-apple-ios
cat > "$work/output.xcconfig.tmp" <<'EOF'
CARLINK_VEHICLE_SWIFT_FLAGS[sdk=iphoneos*] = CARLINK_VEHICLE
CARLINK_VEHICLE_LINK_FLAGS[sdk=iphoneos*] = "$(SRCROOT)/.local/carlink-vehicle/target/aarch64-apple-ios/release/libcarwithin_carlink_vehicle.a" -lresolv -liconv -framework Security -framework SystemConfiguration
EOF
mv "$work/output.xcconfig.tmp" "$work/output.xcconfig"
