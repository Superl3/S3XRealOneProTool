#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
root="$(pwd)"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK required}}"
ndk="$sdk/ndk/29.0.14206865"
commit=0a05221275a51a884d93328c55fc2fbc9e9b6974
src="$root/build/native-src"
mkdir -p "$root/build" "$root/app/src/main/jniLibs" "$root/app/src/main/assets/native-licenses"
if [[ ! -d "$src/.git" ]]; then git clone --no-checkout https://github.com/heiher/hev-socks5-tunnel.git "$src"; fi
git -C "$src" checkout --detach --force "$commit"
git -C "$src" submodule update --init --recursive
test "$(git -C "$src" rev-parse HEAD)" = "$commit"
# The pinned original wrapper waits indefinitely if native initialization fails.
# Use the blocking API inside the isolated VPN process instead.
cp "$root/native/puck-jni.c" "$src/src/hev-jni.c"
"$ndk/ndk-build" -j"$(nproc)" NDK_PROJECT_PATH="$src" APP_BUILD_SCRIPT="$src/Android.mk" \
  NDK_APPLICATION_MK="$root/native/Application.mk" NDK_OUT="$root/build/native-obj" \
  NDK_LIBS_OUT="$root/app/src/main/jniLibs"
licenses="$root/app/src/main/assets/native-licenses"
while IFS= read -r -d '' f; do
  relative="${f#"$src"/}"
  name="${relative//\//_}"
  cp "$f" "$licenses/$name"
done < <(find "$src" -type f \( -iname 'LICENSE*' -o -iname 'COPYING*' -o -iname 'NOTICE*' \) -not -path '*/.git/*' -print0)
printf '%s\n' "$commit" > "$licenses/hev-commit.txt"
for abi in arm64-v8a armeabi-v7a x86_64; do test -s "$root/app/src/main/jniLibs/$abi/libhev-socks5-tunnel.so"; done
