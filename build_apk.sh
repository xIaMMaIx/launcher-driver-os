#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
RUST_DIR="$ROOT_DIR/rust-core"
ANDROID_DIR="$ROOT_DIR/android-app"
APP_MAIN="$ANDROID_DIR/app/src/main"
JNI_LIBS="$APP_MAIN/jniLibs"
BUILD_OUT="$ROOT_DIR/build"

ANDROID_SDK="${ANDROID_HOME:-/opt/android-sdk}"
NDK_DIR="${ANDROID_NDK_HOME:-$(ls -d "$ANDROID_SDK"/ndk/* 2>/dev/null | sort -V | tail -n 1)}"
TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"
BUILD_TOOLS="$ANDROID_SDK/build-tools/35.0.0"
PLATFORM_JAR="$ANDROID_SDK/platforms/android-35/android.jar"

if [[ ! -d "$TOOLCHAIN" ]]; then
    echo "ERROR: Android NDK LLVM toolchain not found at $TOOLCHAIN"
    exit 1
fi

echo "==> Using Android NDK: $NDK_DIR"
mkdir -p "$JNI_LIBS/armeabi-v7a" "$JNI_LIBS/arm64-v8a" "$JNI_LIBS/x86" "$JNI_LIBS/x86_64"

# Cross-compile Rust core library for all 4 Android ABIs (Android 7.1 API 25+ with 16KB page alignment for Android 15/16!)
build_abi() {
    local rust_target="$1"
    local abi="$2"
    local clang_linker="$3"
    local target_env
    target_env="$(echo "$rust_target" | tr '[:lower:]-' '[:upper:]_')"

    echo "==> Building Rust native core for $abi ($rust_target)..."
    env \
        "CARGO_TARGET_${target_env}_LINKER=$TOOLCHAIN/$clang_linker" \
        "CARGO_TARGET_${target_env}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384" \
        cargo build --manifest-path "$RUST_DIR/Cargo.toml" --release --target "$rust_target"

    cp "$RUST_DIR/target/$rust_target/release/libcarlauncher.so" "$JNI_LIBS/$abi/libcarlauncher.so"
    ls -lh "$JNI_LIBS/$abi/libcarlauncher.so"
}

build_abi "armv7-linux-androideabi" "armeabi-v7a" "armv7a-linux-androideabi25-clang"
build_abi "aarch64-linux-android"   "arm64-v8a"   "aarch64-linux-android25-clang"
build_abi "i686-linux-android"      "x86"         "i686-linux-android25-clang"
build_abi "x86_64-linux-android"    "x86_64"      "x86_64-linux-android25-clang"

echo "==> Packaging APK with official Android SDK Build Tools (zero bloat, minSdk 25 -> targetSdk 34)..."
rm -rf "$BUILD_OUT"
mkdir -p "$BUILD_OUT/res_flat" "$BUILD_OUT/gen" "$BUILD_OUT/classes" "$BUILD_OUT/dex" "$BUILD_OUT/stage"

# 1. Compile Android XML resources
"$BUILD_TOOLS/aapt2" compile --dir "$APP_MAIN/res" -o "$BUILD_OUT/res_flat/resources.zip"

# 2. Link resources & generate R.java + base APK
"$BUILD_TOOLS/aapt2" link \
    -o "$BUILD_OUT/unaligned.apk" \
    -I "$PLATFORM_JAR" \
    -A "$APP_MAIN/assets" \
    --manifest "$APP_MAIN/AndroidManifest.xml" \
    --java "$BUILD_OUT/gen" \
    --min-sdk-version 25 \
    --target-sdk-version 34 \
    --version-code 12 \
    --version-name "1.2" \
    --auto-add-overlay \
    "$BUILD_OUT/res_flat/resources.zip"

# 3. Compile ultra-thin Java bridge (Java 8 bytecode for full Android 7.1+ compatibility)
find "$APP_MAIN/java" "$BUILD_OUT/gen" -name "*.java" > "$BUILD_OUT/sources.txt"
javac \
    --release 8 \
    -classpath "$PLATFORM_JAR" \
    -d "$BUILD_OUT/classes" \
    @"$BUILD_OUT/sources.txt"

# 4. Compile to optimized release DEX bytecode via d8 (min-api 25 = Android 7.1)
"$BUILD_TOOLS/d8" \
    --release \
    --min-api 25 \
    --lib "$PLATFORM_JAR" \
    --output "$BUILD_OUT/dex" \
    $(find "$BUILD_OUT/classes" -name "*.class")

# 5. Add classes.dex and uncompressed 16KB-aligned Rust .so libraries to APK
cp "$BUILD_OUT/dex/classes.dex" "$BUILD_OUT/stage/classes.dex"
mkdir -p "$BUILD_OUT/stage/lib"
cp -r "$JNI_LIBS/armeabi-v7a" "$JNI_LIBS/arm64-v8a" "$JNI_LIBS/x86" "$JNI_LIBS/x86_64" "$BUILD_OUT/stage/lib/"

(
    cd "$BUILD_OUT/stage"
    # Store classes.dex compressed, and .so libs uncompressed (-0) for instant mmap + Android 15/16 16KB alignment
    zip -q -u "$BUILD_OUT/unaligned.apk" classes.dex
    zip -q -0 -r -u "$BUILD_OUT/unaligned.apk" lib
)

# 6. Align APK with 16KB page alignment for .so files (supports Android 7.1 through Android 16!)
"$BUILD_TOOLS/zipalign" -P 16 -f -v 4 "$BUILD_OUT/unaligned.apk" "$BUILD_OUT/aligned.apk" > /dev/null

# 7. Create persistent release/dev keystore if not present and sign APK (v1 + v2 + v3 schemes)
KEYSTORE="$ROOT_DIR/driveos-release.keystore"
if [[ ! -f "$KEYSTORE" ]]; then
    keytool -genkeypair -v \
        -keystore "$KEYSTORE" \
        -alias driveos \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass driveos123 -keypass driveos123 \
        -dname "CN=DriveOS Launcher, OU=Automotive, O=RustCar, L=Bangkok, C=TH" > /dev/null 2>&1
fi

FINAL_APK="$ROOT_DIR/DriveOS-Launcher-v1.2-android7.1+.apk"
"$BUILD_TOOLS/apksigner" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias driveos \
    --ks-pass pass:driveos123 \
    --key-pass pass:driveos123 \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --out "$FINAL_APK" \
    "$BUILD_OUT/aligned.apk"

echo "==> Verifying APK signature and alignment..."
"$BUILD_TOOLS/apksigner" verify --verbose "$FINAL_APK"
"$BUILD_TOOLS/zipalign" -c -P 16 4 "$FINAL_APK" && echo "16KB page alignment: VERIFIED OK"

echo "==> Build complete!"
ls -lh "$FINAL_APK"
