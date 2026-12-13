#!/usr/bin/env bash
# Hash the tracked inputs in a clean checkout. Swift-only edits, packaging
# metadata, docs and tests can reuse the complete framework and its resources.
set -euo pipefail
case "${1:-}" in
  cached|full|preview) mode=$1 ;;
  *) echo 'expected cached, full or preview' >&2; exit 2 ;;
esac
arch=$(uname -m)
test -n "$arch"
# Include new source sets by default. Only exclude known non-device sources.
# In particular, iosMain also compiles the Kotlin files in appleDarwinMain.
digest=$(
  {
    printf 'p1-v2/%s/%s/%s\n' "$mode" "$arch" "${P1_TOOLCHAIN:?set P1_TOOLCHAIN}"
    git ls-files -s -z -- \
      '*.gradle' '*.gradle.kts' 'gradle.properties' 'gradlew' gradle buildSrc build-logic \
      shared third_party scripts/p1-framework-key.sh scripts/p1-framework.sh \
      iosApp/PhoenixApp/PhoenixApp/PrivacyInfo.xcprivacy \
      ':(exclude,glob)shared/src/*Test/**' \
      ':(exclude)shared/src/androidMain' \
      ':(exclude)shared/src/tvosMain' \
      ':(exclude)shared/src/iosSimulatorArm64Main' \
      ':(exclude)third_party/kable-core-android-patched/src' \
      ':(exclude)third_party/kable-core-tvos/src'
  } | openssl dgst -sha256 -r | cut -d ' ' -f1
)
[[ "$digest" =~ ^[0-9a-f]{64}$ ]] || { echo 'Invalid framework digest' >&2; exit 1; }
printf '%s\n' "$digest"
