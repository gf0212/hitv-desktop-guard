#!/usr/bin/env bash
# 荣耀盒子 Pro（HiTV-M1）桌面守护 APK 构建脚本
# 不用 Gradle，直接 aapt2 + ecj + d8 出包，再自签 V1 签名。
# 依赖可以直接跑 build/fetch-tools.sh 拉齐，或自己放进 .tools/：
#   aapt2            来自 Android SDK build-tools
#   ecj.jar          来自 Maven org.eclipse.jdt:ecj
#   r8.jar           来自 Maven com.android.tools:r8
#   a22.jar          Robolectric 的 android-all:5.1.1_r9（仅编译期当 classpath）
#   resjar.jar       Android 5.1.1 的 android-all-instrumented，必须带 resources.arsc，
#                    aapt2 link 的 -I 指向它
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=${TOOLS:-$ROOT/.tools}
S=$ROOT/app
W=$ROOT/.work
OUT=${OUT:-$ROOT/dist/hitv-desktop-guard.apk}

rm -rf "$W" && mkdir -p "$W/compiled" "$W/classes" "$W/dex"

cd "$S"
# 编译期 ecj 用的是新版 JDK 的 java.* 类，Android 5.1.1 上不存在的方法会「编得过、真机崩」。
# 已经踩过的坑：ConcurrentHashMap.keySet() 返回 KeySetView -> NoSuchMethodError 崩进程。
BAD='\.keySet\(\)|getOrDefault\(|removeIf\(|String\.join\(|\.stream\(|computeIfAbsent\(|java\.time|java\.util\.Base64|\.forEach\('
if grep -rEn "$BAD" java >/dev/null 2>&1; then
  echo "!! 发现 Java 8+ 专属 API（Android 5.1.1 没有，装了会崩）：" >&2
  grep -rEn "$BAD" java >&2
  exit 1
fi
"$T/aapt2" compile --dir res -o "$W/compiled/res.zip"
"$T/aapt2" link -o "$W/base.apk" -I "$T/resjar.jar" --manifest AndroidManifest.xml \
  --min-sdk-version 22 --target-sdk-version 22 -R "$W/compiled/res.zip" --auto-add-overlay

java -jar "$T/ecj.jar" -d "$W/classes" -cp "$T/a22.jar" -source 1.7 -target 1.7 -nowarn \
  java/com/doubao/rescue/*.java

# d8 优先用 build-tools 自带的 d8.jar，没有就退回独立的 r8.jar
D8JAR=$T/d8.jar; [ -s "$D8JAR" ] || D8JAR=$T/r8.jar
java -cp "$D8JAR" com.android.tools.r8.D8 --min-api 22 --lib "$T/a22.jar" --output "$W/dex" \
  $(find "$W/classes" -name '*.class')

cp "$W/base.apk" "$W/app.apk"
(cd "$W/dex" && zip -X -q "$W/app.apk" classes.dex)

cd "$ROOT" && python3 build/sign.py "$W/app.apk" "$OUT"
ls -l "$OUT"
