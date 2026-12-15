#!/usr/bin/env bash
# Builds the remote VPN engine (libsingbox.so) from a pinned sing-box source.
# The ELF is intentionally not stored in git: it must be reproducible from source.
set -euo pipefail

SINGBOX_TAG="v1.14.8"
SINGBOX_COMMIT="b5576563db0e9cd475f2140d40c269e99dab0085"
SINGBOX_TOOLCHAIN="go1.26.0"
GO_BIN="${GO_BIN:-go}"

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
src="$repo_root/build/singbox-src"
out_root="$repo_root/app/build/singboxLibs"

if ! command -v "$GO_BIN" >/dev/null 2>&1; then
  echo "Go not found ($GO_BIN). Install Go 1.26+ or pass GO_BIN=/path/to/go." >&2
  exit 1
fi

sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
ndk="${ANDROID_NDK_ROOT:-}"
if [ -z "$ndk" ] && [ -n "$sdk" ] && [ -d "$sdk/ndk/27.0.12077973" ]; then
  ndk="$sdk/ndk/27.0.12077973"
elif [ -z "$ndk" ] && [ -n "$sdk" ] && [ -d "$sdk/ndk" ]; then
  ndk="$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -n 1)"
fi
if [ -z "$ndk" ] || [ ! -d "$ndk" ]; then
  echo "Android NDK not found. Set ANDROID_NDK_ROOT (NDK 27 is required)." >&2
  exit 1
fi
case "$(uname -s)" in
  Linux*) ndk_host="linux-x86_64" ;;
  Darwin*) ndk_host="darwin-x86_64" ;;
  *) echo "Unsupported build host: $(uname -s)" >&2; exit 1 ;;
esac
armv7_cc="$ndk/toolchains/llvm/prebuilt/$ndk_host/bin/armv7a-linux-androideabi26-clang"
if [ ! -x "$armv7_cc" ]; then
  echo "NDK armv7 clang not found: $armv7_cc" >&2
  exit 1
fi

if [ ! -f "$src/go.mod" ]; then
  rm -rf "$src"
  mkdir -p "$(dirname "$src")"
  git clone --depth 1 --branch "$SINGBOX_TAG" https://github.com/SagerNet/sing-box "$src"
fi

actual="$(git -C "$src" rev-parse HEAD)"
if [ "$actual" != "$SINGBOX_COMMIT" ]; then
  git -C "$src" fetch --depth 1 origin "$SINGBOX_COMMIT"
  git -C "$src" checkout --detach "$SINGBOX_COMMIT"
  actual="$(git -C "$src" rev-parse HEAD)"
fi
if [ "$actual" != "$SINGBOX_COMMIT" ]; then
  echo "Wrong sing-box commit: $actual (expected $SINGBOX_COMMIT)" >&2
  exit 1
fi
if [ -n "$(git -C "$src" status --porcelain --untracked-files=no)" ]; then
  echo "sing-box source is dirty: $src" >&2
  exit 1
fi

# The same reduced feature set as the previously shipped binary. The full
# upstream tag set adds Tailscale, gVisor, OpenVPN and other unused services.
tags="with_quic,with_utls,with_wireguard"
base_ldflags="$(tr -d '\r\n' < "$src/release/LDFLAGS")"
ldflags="-X github.com/sagernet/sing-box/constant.Version=${SINGBOX_TAG#v} ${base_ldflags} -s -w -buildid="

export GOTOOLCHAIN="$SINGBOX_TOOLCHAIN"
export GOOS=android

build_abi() {
  local abi="$1" goarch="$2" goarm="$3"
  local out="$out_root/$abi/libsingbox.so"
  mkdir -p "$(dirname "$out")"
  rm -f "$out"
  local cgo=0 cc="" cgo_ldflags=""
  if [ "$abi" = "armeabi-v7a" ]; then
    # Go 1.26 requires external (cgo) linking for android/arm. Only runtime/cgo
    # is used; 16K alignment is passed to the NDK linker explicitly.
    cgo=1
    cc="$armv7_cc"
    cgo_ldflags="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
  fi
  echo "==> sing-box $abi (GOARCH=$goarch, CGO_ENABLED=$cgo, GOTOOLCHAIN=$SINGBOX_TOOLCHAIN)"
  (
    cd "$src"
    if [ "$cgo" = "1" ]; then
      CGO_ENABLED=1 CC="$cc" CGO_LDFLAGS="$cgo_ldflags" \
        GOARCH="$goarch" GOARM="$goarm" \
        "$GO_BIN" build -trimpath -buildvcs=false -tags "$tags" \
          -ldflags "$ldflags" -o "$out" ./cmd/sing-box
    else
      CGO_ENABLED=0 GOARCH="$goarch" GOARM="$goarm" \
        "$GO_BIN" build -trimpath -buildvcs=false -tags "$tags" \
          -ldflags "$ldflags" -o "$out" ./cmd/sing-box
    fi
  )
  [ -s "$out" ] || { echo "Library was not produced for $abi" >&2; exit 1; }
  if command -v readelf >/dev/null 2>&1; then
    while read -r align; do
      if (( align < 16384 )); then
        echo "ELF is not 16K-aligned: $out ($align)" >&2
        exit 1
      fi
    done < <(readelf -l "$out" | awk '/^  LOAD/ { print $NF }')
  fi
  echo "OK $abi -> $out"
}

build_abi arm64-v8a arm64 ""
build_abi armeabi-v7a arm 7
echo "Done: $out_root"
