#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
work_dir="$(mktemp -d /private/tmp/carwithin-dashboard.XXXXXX)"
trap 'rm -rf "$work_dir"' EXIT
swiftc -swift-version 5 \
  Sources/TDSCarKitCore/{Binary,Localization,AnnexB,VideoCodec,DashboardLayout}.swift \
  App/{NinebotProtocol,NinebotH264Encoder,TailingH264Decoder,ProjectionDashboard}.swift \
  Tools/DashboardSmoke.swift -o "$work_dir/dashboard-test"
"$work_dir/dashboard-test"
