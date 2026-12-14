#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
device=${1:?Required watch simulator UUID}
xcrun simctl list devices | grep -F "($device)" | grep -qi 'Ultra\|Watch\|Crown' || { echo "Unknown simulator"; exit 3; }
xcrun simctl bootstatus "$device" -b > boot.log
xcodebuild test -project Crown.xcodeproj -scheme Crown -configuration Debug \
   -destination "platform=watchOS Simulator,id=$device" \
   -collect-test-diagnostics never -parallel-testing-enabled NO -derivedDataPath "$PWD/derived" \
   CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO \
   >xcode.log 2>&1 || { grep -E 'error:|failed|Test Case|P1 CROWN|Error|unavailable' xcode.log | tail -12 || true; tail -12 xcode.log; exit 1; }
grep -E 'P1 CROWN|Test Case|Executed |TEST SUCCEEDED' xcode.log || true
