#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
(
  source cloud/env.sh
  node -e 'if (Number(process.versions.node.split(".")[0]) < 24) throw Error("需要 Node.js 24 或以上版本")'

  mkdir -p "$setup_root/downloads" "$setup_root/evidence" "$setup_root/android-sdk/cmdline-tools"
  if [ ! -x "$setup_root/jdk-17.0.21+9/bin/javac" ]; then
    curl -fsSL --retry 2 'https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21%2B9/OpenJDK17U-jdk_x64_linux_hotspot_17.0.21_9.tar.gz' -o "$setup_root/downloads/jdk.tar.gz"
    printf '%s  %s\n' '8b9b611d917e3dfd8419d3566b5949226f69b052fed7e109c1368add1dfe8711' "$setup_root/downloads/jdk.tar.gz" | sha256sum -c -
    tar -xzf "$setup_root/downloads/jdk.tar.gz" -C "$setup_root"
  fi
  if [ ! -x "$setup_root/android-sdk/cmdline-tools/19.0/bin/sdkmanager" ]; then
    curl -fsSL --retry 2 https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip -o "$setup_root/downloads/cmdline-tools.zip"
    printf '%s  %s\n' '7ec965280a073311c339e571cd5de778b9975026cfcbe79f2b1cdcb1e15317ee' "$setup_root/downloads/cmdline-tools.zip" | sha256sum -c -
    unzip -q "$setup_root/downloads/cmdline-tools.zip" -d "$setup_root/android-sdk/cmdline-tools"
    mv "$setup_root/android-sdk/cmdline-tools/cmdline-tools" "$setup_root/android-sdk/cmdline-tools/19.0"
  fi
  mkdir -p "$ANDROID_USER_HOME"
  if [[ ! -f "$ANDROID_HOME/platforms/android-36/android.jar" || ! -x "$ANDROID_HOME/build-tools/35.0.0/aapt2" || ! -x "$ANDROID_HOME/platform-tools/adb" ]]; then
    sdkmanager --sdk_root="$ANDROID_HOME" 'platforms;android-36' 'build-tools;35.0.0' 'platform-tools'
    test -f "$ANDROID_HOME/platforms/android-36/android.jar"
    test -x "$ANDROID_HOME/build-tools/35.0.0/aapt2"
    test -x "$ANDROID_HOME/platform-tools/adb"
  fi
  if [[ ! -d "$CUBISM_SDK_DIR" ]]; then
    python3 cloud/restore_cubism.py
  fi
)
bash cloud/gradlew verifyCubismSdk checkArchitecture :core:markdown:readerAssets
