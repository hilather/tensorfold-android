#!/bin/sh
# Builds the app's native libraries into app/src/main/jniLibs/arm64-v8a:
#   libtensorfold_vulkan.so  the TensorFold engine (Vulkan), built by the engine's own vulkan_m1/build_android_lib.sh
#   libtensorfold_chat.so    the JNI bridge (app/src/main/cpp/chat_jni.c), linked against it
# TENSORFOLD_ENGINE_DIR is a checkout of the engine at the commit in engine-pin.json.
set -eu
: "${TENSORFOLD_ENGINE_DIR:?Set TENSORFOLD_ENGINE_DIR to a TensorFold checkout at the commit in engine-pin.json}"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK directory (27.2 is the tested one)}"
: "${ZIG:?Set ZIG to a Zig 0.17.0 executable}"
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
PIN=$(sed -n 's/.*"commit": *"\([0-9a-f]*\)".*/\1/p' "$ROOT/engine-pin.json")
HEAD=$(git -C "$TENSORFOLD_ENGINE_DIR" rev-parse HEAD)
if [ "$HEAD" != "$PIN" ] && [ "${TF_ALLOW_UNPINNED:-0}" != 1 ]; then
  echo "engine checkout is at $HEAD, engine-pin.json says $PIN (set TF_ALLOW_UNPINNED=1 to build anyway)" >&2
  exit 1
fi
VK_OUT_DIR=${VK_OUT_DIR:-$ROOT/.native}
export VK_OUT_DIR
if [ -z "${NDK_HOST_TAG:-}" ]; then
  case "$(uname -s)" in
    Linux) HOST=linux-x86_64 ;;
    Darwin) HOST=darwin-x86_64 ;;
    *) HOST=linux-x86_64 ;;
  esac
else
  HOST=$NDK_HOST_TAG
fi
export NDK_HOST_TAG="$HOST"
TOOL="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$HOST"
JNI="$ROOT/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$VK_OUT_DIR" "$JNI"

sh "$TENSORFOLD_ENGINE_DIR/vulkan_m1/build_android_lib.sh"

"$TOOL/bin/aarch64-linux-android28-clang" -O2 -fPIC -shared "$ROOT/app/src/main/cpp/chat_jni.c" \
  -L "$VK_OUT_DIR" -ltensorfold_vulkan -ldl -Wl,-z,max-page-size=16384 -Wl,-soname,libtensorfold_chat.so -o "$VK_OUT_DIR/libtensorfold_chat.so"

# Debug info would carry the build machine's paths; the app ships stripped libraries.
"$TOOL/bin/llvm-strip" --strip-debug -o "$JNI/libtensorfold_vulkan.so" "$VK_OUT_DIR/libtensorfold_vulkan.so"
"$TOOL/bin/llvm-strip" --strip-debug -o "$JNI/libtensorfold_chat.so" "$VK_OUT_DIR/libtensorfold_chat.so"
rm -f "$JNI/libtensorfold_engine.so"
echo "native libraries in $JNI"
