#!/usr/bin/env bash
#
# Cross-compile the Rust engine for Android and stage the .so files where
# the manual aapt2 packaging chain expects them.
#
# Why this script exists instead of `cargo ndk`: cargo-ndk assumes a host that
# can execute the NDK's x86-64 `clang`. On an aarch64 host that binary cannot
# run, so we drive rust-lld directly against the NDK sysroot. Same result, and
# the invocation stays visible and reproducible.
#
# Usage:
#   scripts/build-android.sh                    # arm64-v8a, release
#   scripts/build-android.sh arm64-v8a x86_64   # explicit ABI list
#   PROFILE=debug scripts/build-android.sh      # unstripped, for debugging
#
# Environment overrides:
#   ANDROID_NDK_HOME   path to the NDK (default: /root/android-ndk-r28c)
#   MIN_SDK            API level for the sysroot (default: 26)
#   PROFILE            debug|release (default: release)

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NDK="${ANDROID_NDK_HOME:-/root/android-ndk-r28c}"
MIN_SDK="${MIN_SDK:-26}"
PROFILE="${PROFILE:-release}"

ABIS=("$@")
if [ ${#ABIS[@]} -eq 0 ]; then
  ABIS=("arm64-v8a")
fi

# --- validate the toolchain up front -----------------------------------------

if [ ! -d "$NDK" ]; then
  echo "error: NDK not found at $NDK" >&2
  echo "       set ANDROID_NDK_HOME to your NDK path" >&2
  exit 1
fi

# The prebuilt directory is named after the *host*, not the target: it is
# `linux-x86_64` on a normal PC and `linux-aarch64` on an ARM machine. Hardcoding
# one of them makes the script silently unusable on the other, so pick whichever
# actually exists.
PREBUILT=""
for candidate in "$NDK"/toolchains/llvm/prebuilt/*; do
  if [ -d "$candidate/sysroot" ]; then
    PREBUILT="$candidate"
    break
  fi
done
if [ -z "$PREBUILT" ]; then
  echo "error: no NDK prebuilt toolchain with a sysroot under $NDK" >&2
  echo "       looked in: $NDK/toolchains/llvm/prebuilt/*" >&2
  exit 1
fi
SYSROOT="$PREBUILT/sysroot"

# libunwind ships in the clang runtime directory, not the sysroot, and the
# clang version directory name changes between NDK releases. Find it once.
CLANG_LIB_ROOT="$PREBUILT/lib/clang"

# --- profile mapping ---------------------------------------------------------

# `--profile` takes the cargo profile name (`dev`/`release`) but the output
# directory is named `debug`/`release`. Keeping them as two variables avoids the
# classic "dev/libschulte_ffi.so not found" mistake.
case "$PROFILE" in
  release) CARGO_PROFILE="release"; OUT_DIR="release" ;;
  debug)   CARGO_PROFILE="dev";     OUT_DIR="debug" ;;
  *)
    echo "error: PROFILE must be 'debug' or 'release', got '$PROFILE'" >&2
    exit 1
    ;;
esac

# --- ABI tables --------------------------------------------------------------
# Rust target triple -> NDK sysroot triple. They differ for 32-bit ARM: Rust
# uses `armv7-linux-androideabi` while the sysroot directory is
# `arm-linux-androideabi`.

abi_to_rust_target() {
  case "$1" in
    arm64-v8a)   echo "aarch64-linux-android" ;;
    armeabi-v7a) echo "armv7-linux-androideabi" ;;
    x86_64)      echo "x86_64-linux-android" ;;
    x86)         echo "i686-linux-android" ;;
    *) return 1 ;;
  esac
}

abi_to_sysroot_triple() {
  case "$1" in
    arm64-v8a)   echo "aarch64-linux-android" ;;
    armeabi-v7a) echo "arm-linux-androideabi" ;;
    x86_64)      echo "x86_64-linux-android" ;;
    x86)         echo "i686-linux-android" ;;
    *) return 1 ;;
  esac
}

abi_to_clang_arch() {
  case "$1" in
    arm64-v8a)   echo "aarch64" ;;
    armeabi-v7a) echo "arm" ;;
    x86_64)      echo "x86_64" ;;
    x86)         echo "i686" ;;
    *) return 1 ;;
  esac
}

# Cargo reads `CARGO_TARGET_<TRIPLE_UPPER>_LINKER` / `_RUSTFLAGS`, where the
# triple is uppercased with '-' replaced by '_'.
env_suffix() {
  echo "$1" | tr 'a-z-' 'A-Z_'
}

TARGET_DIR="$(cargo metadata --manifest-path "$ROOT/Cargo.toml" \
  --format-version 1 --no-deps 2>/dev/null \
  | sed -n 's/.*"target_directory":"\([^"]*\)".*/\1/p')"
if [ -z "$TARGET_DIR" ]; then
  echo "error: could not determine cargo target directory" >&2
  exit 1
fi

mkdir -p "$ROOT/android/app/src/main/jniLibs"

# --- build -------------------------------------------------------------------

for ABI in "${ABIS[@]}"; do
  TARGET="$(abi_to_rust_target "$ABI")" || {
    echo "error: unknown ABI '$ABI' (expected arm64-v8a, armeabi-v7a, x86_64, x86)" >&2
    exit 1
  }
  TRIPLE="$(abi_to_sysroot_triple "$ABI")"
  CLANG_ARCH="$(abi_to_clang_arch "$ABI")"

  LIBDIR="$SYSROOT/usr/lib/$TRIPLE/$MIN_SDK"
  if [ ! -d "$LIBDIR" ]; then
    echo "error: sysroot libs for $ABI at API $MIN_SDK not found ($LIBDIR)" >&2
    echo "       available: $(ls "$SYSROOT/usr/lib/$TRIPLE" 2>/dev/null | tr '\n' ' ')" >&2
    exit 1
  fi

  # libc/libdl/libm/liblog come from the sysroot; libunwind comes from the
  # clang runtime directory. Both must be on the link search path.
  UNWIND_PATH="$(find "$CLANG_LIB_ROOT" -maxdepth 4 -type d -name "$CLANG_ARCH" 2>/dev/null | head -1)"
  if [ -z "$UNWIND_PATH" ]; then
    echo "error: clang runtime dir for $CLANG_ARCH not found under $CLANG_LIB_ROOT" >&2
    exit 1
  fi

  SUFFIX="$(env_suffix "$TARGET")"
  # shellcheck disable=SC2086  # word splitting is intended for the flag list
  export "CARGO_TARGET_${SUFFIX}_LINKER=rust-lld"
  export "CARGO_TARGET_${SUFFIX}_RUSTFLAGS=-L native=$LIBDIR -L native=$UNWIND_PATH"

  echo "==> $ABI ($TARGET, $CARGO_PROFILE, API $MIN_SDK)"

  # `jni` compiles the Kotlin bridge; without it only the plain C ABI is
  # exported, which is what a non-Android consumer would link against.
  cargo build \
    --manifest-path "$ROOT/Cargo.toml" \
    --package schulte-ffi \
    --target "$TARGET" \
    --profile "$CARGO_PROFILE" \
    --features jni

  SRC="$TARGET_DIR/$TARGET/$OUT_DIR/libschulte_ffi.so"
  if [ ! -f "$SRC" ]; then
    echo "error: expected library not found: $SRC" >&2
    exit 1
  fi

  # Fail loudly before touching jniLibs if the bridge did not make it into the
  # artifact: copying first would overwrite a known-good .so with a bad one, and
  # build-apk-manual.sh only checks that the file exists, so a symbol-less .so
  # would ship and throw UnsatisfiedLinkError at the first call.
  if ! nm -D --defined-only "$SRC" 2>/dev/null | grep -q "Java_com_example_schulte_engine_NativeEngine_nativeNew"; then
    echo "error: JNI symbols missing from $SRC (was --features jni applied?)" >&2
    exit 1
  fi

  mkdir -p "$ROOT/android/app/src/main/jniLibs/$ABI"
  cp "$SRC" "$ROOT/android/app/src/main/jniLibs/$ABI/libschulte_ffi.so"

  echo "    -> jniLibs/$ABI/libschulte_ffi.so ($(du -h "$SRC" | cut -f1))"
done

echo "==> done"
