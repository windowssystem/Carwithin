#!/bin/bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
stage="$(mktemp -d /private/tmp/carwithin-yadea.XXXXXX)"
trap 'rm -rf "$stage"' EXIT
swiftc -swift-version 5 \
  "$root/Sources/TDSCarKitCore/Binary.swift" \
  "$root/Sources/TDSCarKitCore/Localization.swift" \
  "$root/App/TailingSocket.swift" \
  "$root/App/TailingProtocol.swift" \
  "$root/App/TailingDisplayProfile.swift" \
  "$root/App/Zeeho62MediaSize.swift" \
  "$root/App/NinebotUDPSocket.swift" \
  "$root/App/YadeaProtocol.swift" \
  "$root/App/YadeaConnection.swift" \
  "$root/Tools/YadeaProtocolSmoke.swift" \
  -o "$stage/yadea-test"
"$stage/yadea-test"
