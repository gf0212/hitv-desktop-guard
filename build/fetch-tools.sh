#!/usr/bin/env bash
# 一键拉齐构建依赖到 .tools/
# 需要：curl、unzip、java（JDK 8+）
# 首次运行大约下载 250 MB：build-tools 里有 aapt2 和 d8，android-all 是编译用的 framework 桩。
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=${TOOLS:-$ROOT/.tools}
mkdir -p "$T"

M=https://repo1.maven.org/maven2
# build-tools 大版本号，例如 34 对应 build-tools_r34-linux.zip
BT_MAJOR=${BT_MAJOR:-34}
BT_ZIP_URL="https://dl.google.com/android/repository/build-tools_r${BT_MAJOR}-linux.zip"

# 1) aapt2 + d8（来自 Android build-tools）
if [ ! -x "$T/aapt2" ] || [ ! -s "$T/d8.jar" ]; then
  echo "==> 下载 build-tools r${BT_MAJOR}（约 55 MB）"
  curl -fL --retry 3 -o "$T/build-tools.zip" "$BT_ZIP_URL"
  unzip -o -q "$T/build-tools.zip" -d "$T/bt"
  BTDIR=$(find "$T/bt" -maxdepth 1 -type d -name 'android-*' | head -1)
  cp "$BTDIR/aapt2" "$T/aapt2"
  chmod +x "$T/aapt2"
  if [ -f "$BTDIR/lib/d8.jar" ]; then
    cp "$BTDIR/lib/d8.jar" "$T/d8.jar"
  elif [ -f "$BTDIR/d8" ]; then
    cp "$BTDIR/d8" "$T/d8.jar"
  fi
  rm -rf "$T/bt" "$T/build-tools.zip"
fi

# 2) ecj：Eclipse 编译器，替代 javac 编 Android 代码
if [ ! -s "$T/ecj.jar" ]; then
  echo "==> 下载 ecj 3.33.0"
  curl -fL --retry 3 -o "$T/ecj.jar" \
    "$M/org/eclipse/jdt/ecj/3.33.0/ecj-3.33.0.jar"
fi

# 3) android-all：编译期 classpath（含 android.jar 里的类）
if [ ! -s "$T/a22.jar" ]; then
  echo "==> 下载 android-all 5.1.1_r9（约 100 MB）"
  curl -fL --retry 3 -o "$T/a22.jar" \
    "$M/org/robolectric/android-all/5.1.1_r9-robolectric-1/android-all-5.1.1_r9-robolectric-1.jar"
fi

# 4) android-all-instrumented：带 resources.arsc，aapt2 link 的 -I 必须用它
if [ ! -s "$T/resjar.jar" ]; then
  echo "==> 下载 android-all-instrumented 5.1.1_r9（约 150 MB）"
  curl -fL --retry 3 -o "$T/resjar.jar" \
    "$M/org/robolectric/android-all-instrumented/5.1.1_r9-robolectric-r2-i7/android-all-instrumented-5.1.1_r9-robolectric-r2-i7.jar"
fi

echo
echo "工具齐了："
ls -lh "$T" | awk 'NR>1{print "  "$9"  "$5}'
echo
echo "下一步：bash build/build.sh"
