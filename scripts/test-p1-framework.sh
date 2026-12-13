#!/usr/bin/env bash
# Offline regression tests for the device build. No Xcode or Gradle required.
set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/scripts" "$tmp/iosApp/PhoenixApp/PhoenixApp" "$tmp/shared/src/commonTest"
cp scripts/p1-framework{,-key}.sh "$tmp/scripts/"
cp iosApp/install-xcode-framework.sh "$tmp/iosApp/"
cd "$tmp"
git init -q
export P1_TOOLCHAIN=test GITHUB_STEP_SUMMARY="$tmp/summary" GRADLE_USER_HOME="$tmp/gradle"
manifest=iosApp/PhoenixApp/PhoenixApp/PrivacyInfo.xcprivacy
echo manifest > "$manifest"
git add .
key() { scripts/p1-framework-key.sh cached; }
original=$(key)
[[ "$original" =~ ^[0-9a-f]{64}$ ]]
for mode in full preview; do
  alternate=$(scripts/p1-framework-key.sh "$mode")
  test "$original" != "$alternate"
done
alternate=$(P1_TOOLCHAIN=other key)
test "$original" != "$alternate"
if P1_TOOLCHAIN='' key >/dev/null 2>&1; then exit 1; fi
if scripts/p1-framework-key.sh other >/dev/null 2>&1; then exit 1; fi

# Simulate an unavailable Git index and a broken digest provider. Both must
# fail before a fragment or partial hash can be published as a cache key.
mkdir -p broken
printf '#!/bin/sh\nexit 1\n' > broken/git
chmod +x broken/git
if PATH="$PWD/broken:$PATH" key > result 2>/dev/null; then exit 1; fi
test ! -s result
rm broken/git
printf '#!/bin/sh\ncat >/dev/null\necho bad-hash\n' > broken/openssl
chmod +x broken/openssl
if PATH="$PWD/broken:$PATH" key > result 2>/dev/null; then exit 1; fi
test ! -s result
rm result

touch iosApp/Screen.swift shared/src/commonTest/Test.kt
for dir in shared/src/{androidMain,tvosMain,iosSimulatorArm64Main} \
    third_party/kable-core-{android-patched,tvos}/src; do
  mkdir -p "$dir"
  touch "$dir/Platform.kt"
done
git add .
test "$original" = "$(key)"
for file in shared/src/{commonMain,phoneMain,iosMain,iosArm64Main,appleDarwinMain}/App.kt \
    shared/src/commonMain/composeResources/{values/strings.xml,drawable/image.png,files/help.md} \
    shared/src/commonMain/sqldelight/Database.sq shared/build.gradle.kts \
    gradle/libs.versions.toml gradle.properties "$manifest" scripts/p1-framework.sh; do
  before=$(key)
  mkdir -p "$(dirname "$file")"
  echo '# changed' >> "$file"
  git add "$file"
  after=$(key)
  test "$before" != "$after"
done
cat > gradlew <<'STUB'
#!/usr/bin/env bash
set -eu
echo "$*" >> gradle.calls
case "$*" in
  *linkReleaseFramework*) variant=release ;;
  *linkDebugFramework*) variant=debug ;;
  *) mkdir -p shared/build/processedResources/iosArm64/main/composeResources; exit 0 ;;
esac
dir="shared/build/bin/iosArm64/${variant}Framework/shared.framework"
mkdir -p "$dir/Modules"
for f in shared Modules/module.modulemap Info.plist; do echo "$variant" > "$dir/$f"; done
cp iosApp/PhoenixApp/PhoenixApp/PrivacyInfo.xcprivacy "$dir/"
STUB
chmod +x gradlew
for mode in cached preview full; do
  export GRADLE_USER_HOME="$tmp/gradle-$mode"
  : > gradle.calls
  scripts/p1-framework.sh "$mode" miss
  test "$(wc -l <gradle.calls)" -eq 2
  scripts/p1-framework.sh "$mode" hit
  test "$(wc -l <gradle.calls)" -eq 2
  props="$GRADLE_USER_HOME/gradle.properties"
  if [[ "$mode" == cached ]]; then
    test "$(grep -c 'enableReleaseBinaryCache=true' "$props")" -eq 2
  else
    ! grep -q enableReleaseBinaryCache "$props" || exit 1
  fi
  if [[ "$mode" == preview ]]; then
    grep -q linkDebugFramework gradle.calls
  else
    grep -q linkReleaseFramework gradle.calls
  fi
done
echo mismatch > "$manifest"
if scripts/p1-framework.sh full hit >/dev/null 2>&1; then exit 1; fi
echo "P1 cache invalidation, mode selection, hit, miss and manifest checks passed."
