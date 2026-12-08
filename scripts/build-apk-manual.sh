#!/usr/bin/env bash
# 手工出包：aapt2 → javac(R) → kotlinc → d8 → 组装 → apksigner，全程离线。
#
# 为什么不用 Gradle：本机 aarch64，Gradle 缓存为空时要从 google() 拉 AGP 与
# Kotlin 插件（上百 MB），在当前网络下不可靠。这条链路只用已经装好的
# aapt2 / kotlinc / d8 / javac / apksigner，任何一步都不联网。
#
# 顺序上有个关键点：**先跑 aapt2 link 生成 R.java，再用 javac 编成 class，
# 最后才编 Kotlin**。代码里要引用 R.drawable.ic_restart 这类常量，Kotlin 编译器
# 必须能在 classpath 上看到 R。
#
# 前置：
#   * scripts/build-android.sh 已产出 jniLibs/arm64-v8a/libschulte_ffi.so
#   * Termux aapt2 在 /root/termux-root（Bionic/aarch64），包装脚本 /root/bin/aapt2
#   * /root/android-sdk/platforms/android-35/android.jar
#   * /root/keystores/schulte.jks
#
# 用法：bash scripts/build-apk-manual.sh
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

KC="${KOTLIN_HOME:-/root/.local/kotlin}"
ANDROID_JAR="${ANDROID_JAR:-/root/android-sdk/platforms/android-35/android.jar}"
D8_JAR="${D8_JAR:-/root/android-sdk/build-tools/35.0.0/lib/d8.jar}"
APKSIGNER="${APKSIGNER:-/root/android-sdk/build-tools/35.0.0/apksigner}"
AAPT2="${AAPT2:-/root/bin/aapt2}"
KEYSTORE="${SCHULTE_KEYSTORE:-/root/keystores/schulte.jks}"
KS_PASS="${SCHULTE_KS_PASS:-schulte123}"
OUT="${OUT:-dist/schulte.apk}"

WORK="${WORK:-/tmp/schulte-apk}"
MIN_API=26
TARGET_API=35
VERSION_CODE=11
VERSION_NAME=0.1.3

SO="android/app/src/main/jniLibs/arm64-v8a/libschulte_ffi.so"
MANIFEST="android/app/src/main/AndroidManifest.xml"
RES="android/app/src/main/res"
PKG="com.example.schulte"

die() { echo "❌ $*" >&2; exit 1; }

for f in "$KC/kotlin-compiler-embeddable.jar" "$KC/kotlin-stdlib.jar" \
         "$ANDROID_JAR" "$D8_JAR" "$APKSIGNER" "$AAPT2" "$KEYSTORE" "$SO" "$MANIFEST"; do
  [ -e "$f" ] || die "缺少：$f"
done
command -v javac >/dev/null || die "缺少 javac（编译 R 类需要）"

rm -rf "$WORK"
mkdir -p "$WORK/classes" "$WORK/flat" "$WORK/dex" "$WORK/gen" "$WORK/rclasses" \
         "$WORK/stage/lib/arm64-v8a"

# ---------------------------------------------------------------------------
echo "==> 1/7 aapt2 编译资源"
"$AAPT2" compile --dir "$RES" -o "$WORK/flat/" 2>&1 | tail -3
FLAT_COUNT=$(find "$WORK/flat" -name "*.flat" | wc -l)
[ "$FLAT_COUNT" -gt 0 ] || die "aapt2 compile 没有产出 .flat"
echo "    $FLAT_COUNT 个资源"

# ---------------------------------------------------------------------------
echo "==> 2/7 aapt2 链接（清单 + 资源 + 生成 R）"
# 源清单不写 package 属性（AGP 8 会因此报错），但 aapt2 link 要求必须有。
# 折中办法：构建时往临时副本里注入，源清单保持对 Gradle 友好。
python3 - "$MANIFEST" "$WORK/AndroidManifest.xml" "$PKG" <<'PYEOF'
import re, sys
src, dst, pkg = sys.argv[1], sys.argv[2], sys.argv[3]
text = open(src, encoding="utf-8").read()
if re.search(r'<manifest[^>]*\spackage=', text):
    out = text
else:
    out = re.sub(r'<manifest\b', f'<manifest package="{pkg}"', text, count=1)
open(dst, "w", encoding="utf-8").write(out)
PYEOF
[ -f "$WORK/AndroidManifest.xml" ] || die "注入 package 失败"

"$AAPT2" link \
  -o "$WORK/stage/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$WORK/AndroidManifest.xml" \
  --java "$WORK/gen" \
  --min-sdk-version "$MIN_API" \
  --target-sdk-version "$TARGET_API" \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  --auto-add-overlay \
  "$WORK"/flat/*.flat 2>&1 | tail -5
[ -f "$WORK/stage/base.apk" ] || die "aapt2 link 失败"

# ---------------------------------------------------------------------------
echo "==> 3/7 javac 编译 R"
find "$WORK/gen" -name "*.java" > "$WORK/rjava.txt"
[ -s "$WORK/rjava.txt" ] || die "aapt2 没有生成 R.java"
javac -source 17 -target 17 -nowarn -Xlint:-options \
  -classpath "$ANDROID_JAR" -d "$WORK/rclasses" @"$WORK/rjava.txt" \
  || die "javac 编译 R 失败"
R_CLASS="$WORK/rclasses/${PKG//.//}/R.class"
[ -f "$R_CLASS" ] || die "R 类编译失败（找不到 $R_CLASS）"
echo "    R 已生成"

# ---------------------------------------------------------------------------
echo "==> 4/7 kotlinc 编译 Kotlin"
KCP="$KC/kotlin-compiler-embeddable.jar:$KC/kotlin-stdlib.jar:$KC/trove4j.jar:$KC/annotations.jar:$KC/kotlinx-coroutines-core-jvm.jar"
find android/app/src/main/java -name "*.kt" > "$WORK/sources.txt"
[ -s "$WORK/sources.txt" ] || die "没有找到 Kotlin 源文件"
java -Djava.io.tmpdir=/tmp -cp "$KCP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -classpath "$KC/kotlin-stdlib.jar:$ANDROID_JAR:$WORK/rclasses" \
  -d "$WORK/classes" @"$WORK/sources.txt" \
  || die "kotlinc 编译失败"
CLASS_COUNT=$(find "$WORK/classes" -name "*.class" | wc -l)
[ "$CLASS_COUNT" -gt 0 ] || die "kotlinc 没有产出任何 class"
echo "    $CLASS_COUNT 个 class"

# ---------------------------------------------------------------------------
echo "==> 5/7 d8 转 dex（含 kotlin-stdlib 与 R）"
# 设备上没有 Kotlin 运行时，必须把 stdlib 一起打进 dex。
mkdir -p "$WORK/stdlib" && (cd "$WORK/stdlib" && unzip -oq "$KC/kotlin-stdlib.jar")
# META-INF 下的 module-info.class 是 Java 模块描述符，d8 不认，必须排除。
find "$WORK/classes" "$WORK/stdlib" "$WORK/rclasses" -name "*.class" \
  ! -path "*/META-INF/*" > "$WORK/allclasses.txt"
java -Xmx1g -cp "$D8_JAR" com.android.tools.r8.D8 \
  --release --min-api "$MIN_API" --lib "$ANDROID_JAR" \
  --output "$WORK/dex" @"$WORK/allclasses.txt" \
  || die "d8 转 dex 失败"
[ -f "$WORK/dex/classes.dex" ] || die "d8 没有产出 classes.dex"
echo "    classes.dex $(stat -c%s "$WORK/dex/classes.dex") 字节"

# ---------------------------------------------------------------------------
echo "==> 6/7 装入 dex 与原生库"
cp "$WORK/dex/classes.dex" "$WORK/stage/classes.dex"
cp "$SO" "$WORK/stage/lib/arm64-v8a/"

cd "$WORK/stage"
zip -q -X base.apk classes.dex
zip -q -X -r base.apk lib
cd "$REPO_ROOT"

# 签名到临时文件，全部验收通过后才落到 $OUT：验收失败时不能在 dist/ 留下
# 一个已签名但不合格的 APK，否则后续发布流程会取到坏包。
STAGED="$WORK/final.apk"
rm -f "$STAGED" "$STAGED.idsig"

# ---------------------------------------------------------------------------
echo "==> 7/7 签名（v2+v3；minSdk 26 不需要 v1）"
"$APKSIGNER" sign \
  --ks "$KEYSTORE" --ks-pass "pass:${KS_PASS}" --key-pass "pass:${KS_PASS}" \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
  --v4-signing-enabled false \
  --out "$STAGED" "$WORK/stage/base.apk"

# ---------------------------------------------------------------------------
echo "==> 验收"
"$APKSIGNER" verify --verbose "$STAGED" | head -5
unzip -tq "$STAGED" >/dev/null || die "APK 完整性检查失败（unzip -t）"
echo "unzip -t: OK"

BADGING=$("$AAPT2" dump badging "$STAGED" 2>/dev/null || true)
echo "$BADGING" | grep -E "^(package|sdkVersion|targetSdkVersion|application-label|uses-permission)" | head -8
echo "$BADGING" | grep -q "VIBRATE" || die "缺少 VIBRATE 权限"

# 启动入口挂在 activity-alias 上（换图标用），aapt2 badging 只统计 <activity>，
# 所以这里直接读清单树来验收。
TREE=$("$AAPT2" dump xmltree --file AndroidManifest.xml "$STAGED")
echo "$TREE" | grep -q "activity-alias" || die "清单里没有 activity-alias，桌面不会有图标"
echo "$TREE" | grep -q "android.intent.category.LAUNCHER" || die "没有 LAUNCHER 入口"

# 必须恰好有一个 alias 处于 enabled=true：0 个则桌面无图标，多个则出现多个图标。
ENABLED_ALIASES=$(echo "$TREE" | awk '
  /E: activity-alias/ { if (block && en) c++; block=1; en=0; next }
  /enabled\(0x0101000e\)=true/ { en=1 }
  END { if (block && en) c++; print c+0 }')
[ "$ENABLED_ALIASES" -eq 1 ] || die "启用的启动 alias 应为 1 个，实际 $ENABLED_ALIASES 个"
echo "launcher alias: OK（启用 $ENABLED_ALIASES 个）"

# 类与符号抽查：dex 里必须有入口类，.so 里必须有 JNI 入口。
unzip -l "$STAGED" | grep -q "lib/arm64-v8a/libschulte_ffi.so" || die "缺少原生库"
unzip -l "$STAGED" | grep -q "classes.dex" || die "缺少 classes.dex"

# 图标资源必须在包里：Kotlin 引用 R.drawable.* 时如果资源没打进去，
# 运行到 setImageResource 会抛 Resources.NotFoundException。
for icon in ic_restart ic_palette ic_close ic_clock; do
  "$AAPT2" dump resources "$STAGED" 2>/dev/null | grep -q "drawable/$icon" \
    || die "APK 里缺少图标资源 drawable/$icon"
done
echo "图标资源: OK（4 个）"

# JNI 对拍：Kotlin 声明的每个 external 都必须在 .so 里有对应导出，反之亦然。
# 签名不匹配（参数类型/数量）会在运行时才炸，而且常被 catch 吞掉，所以这里
# 至少在符号层面强制对齐。
python3 - "$SO" "$REPO_ROOT/android/app/src/main/java/com/example/schulte/engine/NativeEngine.kt" <<'PYEOF'
import re, subprocess, sys
so, kt_path = sys.argv[1], sys.argv[2]

kotlin = set(re.findall(r'external fun (native\w+)', open(kt_path, encoding='utf-8').read()))
syms = subprocess.run(['nm', '-D', so], capture_output=True, text=True).stdout
rust = set(re.findall(r'Java_com_example_schulte_engine_NativeEngine_(\w+)', syms))

missing = sorted(kotlin - rust)
extra = sorted(rust - kotlin)
if missing:
    print(f"❌ Kotlin 声明了但 .so 没有导出: {missing}", file=sys.stderr)
if extra:
    print(f"❌ .so 导出了但 Kotlin 没声明: {extra}", file=sys.stderr)
if missing or extra:
    sys.exit(1)
print(f"JNI 对拍: OK（{len(kotlin)} 个方法）")
PYEOF

# 验收全部通过，此刻才覆盖正式产物。
mkdir -p "$(dirname "$OUT")"
cp -f "$STAGED" "$OUT"
echo
echo "✅ $OUT ($(stat -c%s "$OUT") 字节)"
