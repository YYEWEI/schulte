#!/usr/bin/env bash
# 校验配色规则（对比度 / HSV 往返 / 十六进制解析 / 最近色映射）。
#
# 不需要 Android 设备：Md2Palette 是纯 Kotlin，直接用 kotlinc 编译到 JVM 运行。
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

KC="${KOTLIN_HOME:-/root/.local/kotlin}"
OUT="${OUT:-/tmp/schulte-palette-check}"

if [ ! -f "$KC/kotlin-compiler-embeddable.jar" ]; then
  echo "缺少 kotlinc：$KC/kotlin-compiler-embeddable.jar" >&2
  exit 1
fi

CP="$KC/kotlin-compiler-embeddable.jar:$KC/kotlin-stdlib.jar:$KC/trove4j.jar:$KC/annotations.jar:$KC/kotlinx-coroutines-core-jvm.jar"

rm -rf "$OUT" && mkdir -p "$OUT"
java -Djava.io.tmpdir=/tmp -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -classpath "$KC/kotlin-stdlib.jar" -d "$OUT" \
  tools/palette-check/Main.kt \
  android/app/src/main/java/com/example/schulte/ui/Md2Palette.kt \
  2>&1 | grep -vE "^warning: unable|^info:" || true

java -cp "$OUT:$KC/kotlin-stdlib.jar" MainKt
