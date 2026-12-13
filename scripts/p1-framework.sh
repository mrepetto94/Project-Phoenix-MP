#!/usr/bin/env bash
# Device branch only. Keep upstream build flags and App Store builds untouched.
set -euo pipefail
mode=${1:?build mode}
variant=release
case "$mode" in
  cached) ;;
  full) ;;
  preview) variant=debug ;;
  *) exit 2 ;;
esac

if [[ "${2:-miss}" != hit ]]; then
  mkdir -p "${GRADLE_USER_HOME:-$HOME/.gradle}"
  properties="${GRADLE_USER_HOME:-$HOME/.gradle}/gradle.properties"
  cat >> "$properties" <<'PROPS'

org.gradle.jvmargs=-Xmx5g -XX:+UseSerialGC -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=20 -Dfile.encoding=UTF-8
org.gradle.parallel=false
org.gradle.workers.max=1
kotlin.compiler.execution.strategy=in-process
kotlin.native.disableCompilerDaemon=false
org.gradle.caching=true
PROPS
  if [[ "$mode" == cached ]]; then
    cat >> "$properties" <<'PROPS'
kotlin.native.binary.enableReleaseBinaryCache=true
kotlin.internal.native.enableReleaseBinaryCache=true
PROPS
  fi
  if [[ "$mode" == preview ]]; then
    echo 'kotlin.incremental.native=true' >> "$properties"
  fi
  # Separate invocations let the compiler release its heap before the link on
  # the memory-constrained runner. Record the two costs independently.
  ./gradlew --no-daemon -Pskip.supabase.check=true :shared:compileKotlinIosArm64 :shared:generateComposeResClass :shared:iosArm64ProcessResources
  printf 'Compile and resources: %ss\n' "$SECONDS" >> "$GITHUB_STEP_SUMMARY"
  start=$SECONDS
  if [[ "$variant" == debug ]]; then
    ./gradlew --no-daemon -Pskip.supabase.check=true :shared:linkDebugFrameworkIosArm64
  else
    ./gradlew --no-daemon -Pskip.supabase.check=true :shared:linkReleaseFrameworkIosArm64
  fi
  printf 'Native link (%s): %ss\n' "$mode" "$((SECONDS-start))" >> "$GITHUB_STEP_SUMMARY"
else
  echo "Reused exact $mode framework and Compose resources." >> "$GITHUB_STEP_SUMMARY"
fi
iosApp/install-xcode-framework.sh "$variant"
framework=shared/build/bin/iosArm64/xcodeFramework/shared.framework
test -s "$framework/shared"
test -d shared/build/processedResources/iosArm64/main/composeResources
cmp iosApp/PhoenixApp/PhoenixApp/PrivacyInfo.xcprivacy "$framework/PrivacyInfo.xcprivacy"
