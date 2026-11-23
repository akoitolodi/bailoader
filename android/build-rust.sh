#!/usr/bin/env bash
set -euo pipefail

# Cross-compile MDM's Rust engine (`mdm-android-bridge`) into Android JNI libraries (.so)
# and place them into android/app/src/main/jniLibs/<abi>/libmdm_android.so.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$ROOT_DIR/android"
JNILIBS_DIR="$ANDROID_DIR/app/src/main/jniLibs"

NDK_HOME="${ANDROID_NDK_HOME:-}"
if [[ -z "$NDK_HOME" ]]; then
  if [[ -d "/opt/android-sdk/ndk" ]]; then
    NDK_HOME="$(ls -1d /opt/android-sdk/ndk/* 2>/dev/null | sort -V | tail -n 1)"
  elif [[ -n "${ANDROID_HOME:-}" && -d "$ANDROID_HOME/ndk" ]]; then
    NDK_HOME="$(ls -1d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -n 1)"
  fi
fi

if [[ -z "$NDK_HOME" || ! -d "$NDK_HOME" ]]; then
  echo "ERROR: Android NDK not found. Set ANDROID_NDK_HOME or install via sdkmanager." >&2
  exit 1
fi

HOST_TAG="linux-x86_64"
TOOLCHAIN="$NDK_HOME/toolchains/llvm/prebuilt/$HOST_TAG"
SYSROOT="$TOOLCHAIN/sysroot"
BIN="$TOOLCHAIN/bin"
API_LEVEL=26
PROFILE="${MDM_RUST_PROFILE:-release}"
CARGO_PROFILE_FLAG="--release"
TARGET_SUBDIR="release"
if [[ "$PROFILE" == "dev" || "$PROFILE" == "debug" ]]; then
  CARGO_PROFILE_FLAG=""
  TARGET_SUBDIR="debug"
fi

# Locate libclang for bindgen (rquickjs on Android)
if [[ -z "${LIBCLANG_PATH:-}" ]]; then
  for d in $(ls -1d /usr/lib/llvm-*/lib 2>/dev/null | sort -rV); do
    if ls "$d"/libclang.so* >/dev/null 2>&1; then
      export LIBCLANG_PATH="$d"
      break
    fi
  done
  if [[ -z "${LIBCLANG_PATH:-}" && -d "$TOOLCHAIN/lib" ]]; then
    export LIBCLANG_PATH="$TOOLCHAIN/lib"
  fi
fi

build_abi() {
  local rust_target="$1"
  local abi="$2"
  local clang_prefix="$3"
  local target_upper
  target_upper="$(echo "$rust_target" | tr '[:lower:]-' '[:upper:]_')"
  local target_under
  target_under="$(echo "$rust_target" | tr '-' '_')"

  echo "==> Building mdm-android-bridge ($PROFILE) for $abi ($rust_target)..."
  env \
    "CC_${target_under}=${BIN}/${clang_prefix}${API_LEVEL}-clang" \
    "CXX_${target_under}=${BIN}/${clang_prefix}${API_LEVEL}-clang++" \
    "AR_${target_under}=${BIN}/llvm-ar" \
    "RANLIB_${target_under}=${BIN}/llvm-ranlib" \
    "CARGO_TARGET_${target_upper}_LINKER=${BIN}/${clang_prefix}${API_LEVEL}-clang" \
    "CMAKE_TOOLCHAIN_FILE_${target_under}=${NDK_HOME}/build/cmake/android.toolchain.cmake" \
    "BINDGEN_EXTRA_CLANG_ARGS_${target_under}=--sysroot=${SYSROOT} -I${SYSROOT}/usr/include -I${SYSROOT}/usr/include/${clang_prefix}" \
    "ANDROID_ABI=${abi}" \
    "ANDROID_PLATFORM=android-${API_LEVEL}" \
    cargo build --manifest-path "$ROOT_DIR/Cargo.toml" \
      -p mdm-android-bridge \
      --target "$rust_target" \
      $CARGO_PROFILE_FLAG

  mkdir -p "$JNILIBS_DIR/$abi"
  cp "$ROOT_DIR/target/$rust_target/$TARGET_SUBDIR/libmdm_android.so" \
     "$JNILIBS_DIR/$abi/libmdm_android.so"
  if [[ "$PROFILE" == "release" && -x "$BIN/llvm-strip" ]]; then
    "$BIN/llvm-strip" --strip-unneeded "$JNILIBS_DIR/$abi/libmdm_android.so"
  fi
  ls -lh "$JNILIBS_DIR/$abi/libmdm_android.so"
}

ABIS="${MDM_ANDROID_ABIS:-arm64-v8a x86_64}"
for abi in $ABIS; do
  case "$abi" in
    arm64-v8a)
      build_abi "aarch64-linux-android" "arm64-v8a" "aarch64-linux-android"
      ;;
    x86_64)
      build_abi "x86_64-linux-android" "x86_64" "x86_64-linux-android"
      ;;
    *)
      echo "Unsupported ABI: $abi" >&2
      exit 1
      ;;
  esac
done

echo "Done! Native libraries written to $JNILIBS_DIR"
