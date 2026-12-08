# aarch64 宿主上的 Android 出包全链路 —— 技术方案移交文档

> 适用场景：只有一台 **aarch64 ARM 设备**（如安卓手机上跑的 Linux 容器 / Termux），没有 x86_64 机器，
> 却要完成「Kotlin/Java 源码 → classes.dex → 签名 APK」的全流程。
> 本文是实战总结（droid-mcp 与 schulte 两个项目验证），可直接抄作业。

---

## 一、核心认知：哪些工具「卡架构」，哪些不卡

| 工具 | 形态 | aarch64 宿主能不能跑 | 解法 |
|---|---|---|---|
| **cargo / rustc** | 原生二进制（rustc 官方有 aarch64 host 版） | ✅ 直接跑 | `rustup` 装 aarch64 工具链 |
| **rustc 交叉编译到 Android** | rustc + 链接器 | ⚠️ 链接器卡 | NDK 自带 clang 是 **x86_64 ELF，执行报 `cannot execute`** → 换宿主 clang |
| **NDK sysroot / libc++** | 数据文件（.a/.so/头文件） | ✅ 无需执行 | 只当输入，不当可执行文件用 |
| **kotlinc** | 纯 JVM 程序（jar） | ✅ 直接跑 | JDK 用 aarch64 原生编译版（Debian `openjdk-21-jdk` 或 Termux openjdk-17） |
| **d8 / r8** | `lib/d8.jar`，纯 Java | ✅ `java -cp d8.jar` 跑 | **别调 build-tools 里的 d8 可执行脚本**（它是 x86_64 ELF wrapper），直接 `java -cp $SDK/build-tools/35.0.0/lib/d8.jar com.android.tools.r8.D8 ...` |
| **aapt2** | 原生 C++ 二进制 | ❌ x86_64 only | **绕过**：用 rust-apk 内置 AXML/ARSC 编码器替代（见第三节） |
| **apksigner / zipalign** | Java / 原生 | zipalign❌ / apksigner✅ | 签名交给 rust-apk（RSA v1+v2+v3），对齐用 zip STORED 方式控制 |
| **rust-apk（crate）** | Rust 库 | ✅ | 组包 + AXML 编码 + 签名，全链路替代品 |

**一句话原则：一切「纯 JVM」或「数据文件」都能跑；一切「原生 ELF」必须换成 aarch64 编译版或纯代码替代品。**

---

## 二、环境变量与命令骨架

```bash
# 1. 工具链位置（aarch64 设备上的 Debian 容器实测）
export PATH="$HOME/.cargo/bin:$PATH"          # cargo 1.100.1
JDK21=/usr/lib/jvm/java-21-openjdk-aarch64    # apt install openjdk-21-jdk
KOTLINCP=~/.m2/kotlin/kotlin-compiler-embeddable-2.1.0.jar   # Maven Central 下载
D8_JAR=$SDK/build-tools/35.0.0/lib/d8.jar
NDK_SYSROOT=/root/android-ndk-r28c/toolchains/llvm/prebuilt/linux-x86_64/sysroot

# 2. Rust→so（NDK clang 不能执行，用宿主 clang + NDK sysroot）
clang --target=aarch64-linux-android26 \
     --sysroot=$NDK_SYSROOT \
     -resource-dir=$(dirname $(clang -print-resource-dir)) \
     -fuse-ld=lld \
     -shared -o libengine.so ...
# 注意：linker wrapper 脚本必须生成在 CARGO_TARGET_DIR 里，
# 因为工作区若是 bind 挂载会 noexec，脚本放仓库里跑不了。

# 3. Kotlin→class→dex
java -cp "$KOTLINCP:$(ls ~/.m2/kotlin/*.jar | tr '\n' ':')" \
     org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
     -classpath "$COMPOSE_JARS" \
     -no-stdlib -d out/ src/**/*.kt
java -cp $D8_JAR com.android.tools.r8.D8 \
     --min-api 26 --lib android.jar --output dexout/ out/**/*.class

# 4. 组包+签名（rust-apk，全 Rust）
#    zip 结构：AndroidManifest.xml(AXML) + classes.dex + lib/arm64-v8a/*.so + res
#    v1: META-INF/MANIFEST.MF+SF+RSA；v2/v3: APK Signing Block（rust-apk 自动）
```

**坑清单（每个都真实踩过）：**
1. **工作区 noexec**：`/root/share` 是 bind 挂载，`target/` 放仓库里 build script 直接 `Permission denied`
   → `CARGO_TARGET_DIR=/root/.cache/xxx` 永久外置。删缓存安全，重建约 3 分钟。
2. **rustc 直链 NDK clang 失败**（aarch64 上）→ 上面的 `--target+--sysroot+resource-dir+lld` 四件套。
3. **LLD 偶发段错误** → `CARGO_BUILD_JOBS=1` 重试即过；已固化进出包脚本。
4. **rust-apk 写盘截断**：出现过「报告成功但 EOCD 缺失」→ **出包后必跑 `unzip -t` 断言，失败 exit 1**（已内置）。
5. **jansi 污染**：kotlinc 输出彩色日志要写 `/tmp` → `-Djava.io.tmpdir=<可写目录>`。
6. **LD_LIBRARY_PATH 污染宿主命令**：只对单条命令临时生效，不要 export 到全 shell。
7. **android.jar（platform-30/35）**：仅作编译期 classpath，**不要打进 APK**（SDK 许可红线）。

---

## 三、aapt2 替代：AXML 与 ARSC 的纯代码路线

无 aapt2 时，「XML → 二进制资源」两件事要自己解决：

| 资源 | 格式 | 替代方案 |
|---|---|---|
| AndroidManifest.xml | AXML 二进制 | rust-apk 内置 AXML 编码器：喂 XML 树，产出带字符串池的合法 AXML（droid-mcp T5/T9 已验证，`pm install` 可解析） |
| res/*.xml → resources.arsc | ARSC 表 | rust-apk 内置 ARSC 写入；**简单 UI 走 Compose 时几乎没有 res**（主题在代码里声明），这条路成本骤降 |
| 原生 XML 布局的 View UI | —— | 尽量 Compose（零 res）或手写 View 代码，绕开 res 编码 |

**教训：资源越少，aapt2 缺席的代价越小。Compose 应用天然少 res，是这个架构最大的受益者。**

---

## 四、Compose 应用的额外步骤（schulte 场景）

Gradle 缺席时，Compose 依赖要手工拉：

```
依赖来源三选一：
a) Maven Central / Google Maven 直接下 AAR，解包取 classes.jar
   （compose-runtime / compose-ui / compose-foundation / compose-material3 /
     activity-compose / lifecycle / kotlin-stdlib 协同版本必须对齐）
b) 任何有 Gradle 的机器上 ./gradlew assembleDebug 一次，从缓存抠出依赖闭包
c) 首选方案：在一台能跑 Gradle 的机器出包（ schulte 的 README 建议保持有效）
```

手工链的顺序：`kotlinc(-classpath compose jars) → d8(--lib android.jar) →
所有 AAR 的 classes.jar 一并 d8 合并 → rust-apk 组包 → 签名`。
坑：Compose 编译器插件必须与 Kotlin 版本严格同版（2.1.0）；d8 多 dex 时主 dex
列表要让 `MainActivity` 在首位。

---

## 五、团队协作层的方法论（为什么我们能三天趟完）

1. **DAG 化任务**：每张卡一个 `dsh_team_task`，简报自带「事实+文件行号+验收命令」，
   成员不靠猜；依赖用 `deps` 声明，调度器自动解锁。
2. **验收命令先行**：先写「怎么算完成」（如 `cargo test 全绿 + unzip -t 过 + manifest 回读一致`），
   再写怎么做。T15b 的 `unzip -t` 就是验收驱动出来的。
3. **双源对拍**：自实现算法/格式（MD2、AXML）必须「规范原文 + 独立参考实现」双向校验，
   禁止引用二手向量——T15 抓出两处简报向量错误就是这条纪律的成果。
4. **决策收口到文档**：每次架构摇摆（0-Kotlin→薄壳→MD2 主题）都落 docs，冲突标注
   「哪条作废、哪条唯一生效」，成员与后人不会执行过期方案。
5. **pike 出真知**：Termux JDK、rust-apk、aarch64 容器 = 本机就是预演场；
   「容器内可跑 ≈ 真机可跑」，把真机风险压到只剩 SELinux W^X 一项。

---

## 六、交付物索引（本团队已验证的出包链）

- droid-mcp：`tools/build-android.sh`（NativeActivity 版）与 `tools/build-kotlin.sh`
  （WebView 壳版），各 5 步含完整性断言，产物 `dist/droid-mcp.apk`（9.5~10 MB）。
- schulte：`scripts/build-android.sh`（Rust so）+ `scripts/build-apk-manual.sh`（手工 aapt2 组包，
  唯一生效链路；T18 的 Gradle 路线已作废，见第七节作废标记）。
- 全部方法沉淀于 `droid-mcp/docs/`（06 评审 / 08 进度 / 09 接口契约 / 10 注意力设计）
  与 `docs/_research/r7-kotlinc-native.md`（Bionic JVM 实测数据）。

---

## 七、T18 更新（2026-12-03）：Termux aapt2 实测可行 —— 推荐 Gradle 路线

> ⚠️ **本节为历史实验记录，其结论已被后续决策取代，不再生效。**
> Gradle 路线（含 0.4.0 的 gradle.kts / wrapper / gradle.properties）已从仓库删除；
> schulte 当前**唯一生效**的出包链路是手工 `aapt2 → javac → kotlinc → d8 → apksigner`，
> 见 `scripts/build-apk-manual.sh` 与 `HANDOVER.md` 第 3 节。下方 653,309 B 是当时的
> 历史产物大小，当前产物以 `dist/README.md` 为准。保留本节仅作技术决策留痕。

第二节「aapt2 x86_64 only → 必须绕开」在 **schulte 出包时被刷新**：Termux 仓库提供
**aarch64/Bionic 的 aapt2**（`aapt2_16.0.0.4-4_aarch64.deb`，实测 `aapt2 version` =
`Android Asset Packaging Tool (aapt) 2.20-android-16.0.0_r4`），装齐 `libfmt/libprotobuf/
abseil-cpp/libc++/libexpat/libpng/libzopfli/zlib` 后可直接跑 `compile/link/dump badging`。

因此 schulte 走了 **Gradle 8.9 + AGP 8.7.3** 路线（而不是手工 kotlinc/d8/rust-apk）：

1. 装 aarch64 aapt2（Termux），写包装脚本 `/root/bin/aapt2`：
   `export LD_LIBRARY_PATH=$TERMUX_PREFIX/lib; exec $TERMUX_PREFIX/bin/aapt2 "$@"`。
   **AGP 要求 override 路径必须以 `aapt2` 结尾**（源码里 `String.endsWith("aapt2")`），
   文件名不能叫 `aapt2-termux`，否则报 “Custom AAPT2 location does not point to an AAPT2 executable”。
2. `android.aapt2FromMavenOverride=/root/bin/aapt2`（gradle.properties）。
3. SDK 准备：`platforms/android-35`（android.jar + core-for-system-modules.jar）、
   `build-tools/35.0.0`。AGP 默认要 **build-tools 34.0.0**：复制 35.0.0 成 34.0.0，改
   `source.properties` 的 `Pkg.Revision=34.0.0` 和 `package.xml` 的
   `path="build-tools;34.0.0"` / `<major>34</major>`，否则报「license 未接受/包位置不一致」。
4. `gradle :app:assembleRelease -x cargoBuild -x lintVitalRelease -x lintVitalReportRelease
   -x lintVitalAnalyzeRelease`。lintVital 依赖 platform-tools 许可，容器里没有，跳过即可。
5. AGP 自带 R8（纯 Java）做 minify/shrink；zipflinger 负责 .so 16 KiB 对齐（已实测 data offset
   `% 16384 == 0`）；`apksigner` 是 build-tools 里的 Java 版，可跑：
   `apksigner sign --ks ... --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false`。
   minSdk 26 不需要 v1（apksigner 在 minSdk≥24 时默认不签 v1）。
6. 产物：`dist/schulte.apk`（653,309 B，签名 v2+v3，badging 回读 package/minSdk/launcher 一致）。

**结论**：手工 rust-apk 仍是「零 SDK/零 Gradle」时的可靠兜底；但只要拿到 Termux aarch64 aapt2，
**Gradle + AGP + aapt2 override 是更省事的主路线**（依赖解析、Manifest 合并、资源链接、R8 都不必手搓）。
两条路线都已在本机验证，按场景选。
