# 舒尔特方格 · Schulte Grid

一个完全离线的舒尔特方格训练应用。**游戏逻辑全部在 Rust**，界面是 Android 平台
View + 自绘（没有 Compose），出包链路不依赖 Gradle。

- 包名 `com.example.schulte` · versionName 0.1.3 / versionCode 11
- minSdk 26 / targetSdk 35 · 仅 `arm64-v8a`
- 权限只有 `VIBRATE`，**没有 INTERNET**——它连不上网，也不需要

---

## 协议

**GPL-3.0-or-later**，全文见 [LICENSE](LICENSE)。

选它是有意的：这个项目把玩法、存档、统计全放在 Rust 里，如果谁想拿去做个
闭源的换皮版本，GPL 要求他同样开源。分发修改版（包括把 APK 放到应用商店）
时必须提供对应源码，并保留同样的授权。

Rust 依赖（`serde` / `serde_json` / `jni`）都是 MIT 或 Apache-2.0，与 GPL
兼容，不构成冲突。

## 0.1.3 做了什么（治理版）

行为不变，修隐患与构建可靠性：

| 类别 | 修法 |
|---|---|
| 对局泄漏（high） | 「重来」Game→Game 时旧引擎与计时器未清理 → 幽灵轮询 + native handle 泄漏；改为离开对局就无条件清理 |
| JNI 崩溃（high） | JNI 调用失败时异常 pending 仍返回 → native crash；统一清理异常后由 Kotlin 报错 |
| 数据完整性 | CSV 导入改为归并排序（旧记录不再挤掉新记录）、秒数上界校验、统计求和防溢出 |
| 时钟 | `InstantClock` 原来恒返回 0（死实现），改为惰性固定起点 |
| Android | `NativeEngine` 加 finalize 兜底、GridView detach 清涟漪、SoundPool 加载完成监听 |
| 构建/CI | CI 注入 NDK + `--all-features`；编译器错误不再被吞；验收失败不留坏包；JNI 符号先校验后拷贝 |
| 文档 | 更正过期的随机模式定义、JNI 方法数、作废的 Gradle 路线标注 |

完整交接报告见 [HANDOVER.md](HANDOVER.md) 第 11 节。

## 0.1.2 做了什么

| 问题 | 修法 |
|---|---|
| 点击动画"有，但不好看" | 原来是主色实心圆，像刷了一块彩色。改成**无色**：取格子自己的底色 `cellIdle`，只改明度（亮色主题压暗 7%，暗色主题提亮 10%），看起来是格子被按了一下，不是叠了块颜色 |

## 0.1.1 做了什么

| 问题 | 原因与修法 |
|---|---|
| 点击动画几乎看不见 | 点击流程是 `playRipple()` → `onCellTap()` → 刷新 → `update()`，而 `update()` 里无条件 `cancel()` 涟漪，动画刚起就被自己掐掉。现在 `update()` 只在尺寸变化时清涟漪 |
| 动画只有一个扩散段 | 改成两段式：90ms 冲满亮，再 200ms 淡出。只有"从 0 扩散"的话，重绘一发生就等于什么都没做 |
| 需要开关 | 首页新增「点击动画」开关，存 `ThemeStore.tapAnimationEnabled`（默认开）。关掉后只靠声音和震动 |

## 0.1.0 做了什么（首个公开版）

| 需求 | 实现 |
|---|---|
| 记录没分模式 | 历史页按 (模式 + 尺寸 + 打乱强度) 分组，各组单独算局数/最佳/平均。之前是把今天所有成绩倒进一个桶，3×3 的 4 秒和 6×6 的 50 秒被平均成一个没有意义的数 |
| 点击后跳回最顶 | `MainActivity` 在重建前记住 `ScrollView.scrollY`，重建后按路由还原。点尺寸/模式不再把页面弹回顶部 |
| 隐藏要藏在随机模式里 | 未选随机模式时列表里不出现「隐藏」；选中隐藏本身时仍显示，否则选中那一刻就点不回去了 |
| 局内点击动画 | `GridView` 自绘涟漪，220ms 扩散淡出。**不区分对错**、不残留，否则就成了定位线索 |
| 源码上 GitHub | 仓库 `YYEWEI/schulte`，GPL-3.0，附 CI（fmt / clippy / test / 交叉编译） |
| 0.1 正式版 | versionName 0.1.0。versionCode 取 8 而非 1，否则装过测试版的机器无法覆盖安装 |

## 0.7.0 做了什么

| 需求 | 实现 |
|---|---|
| 倒计时不要浮在棋盘上 | `CountdownRing` 从棋盘中央移到左上角计时条内（24dp），倒计时结束隐藏环、显示秒表图标。`GameScreen.clockIcon` 与它互斥切换 |
| 随机模式理解错了 | 上一版做成了"按随机顺序点数字"——那是排序玩法。真正的语义是**每点对一个数字就重排棋盘**：`Rule::reshuffles_on_hit()` + `Grid::reshuffle()`，`Game` 在点对后重排并按**值**重建 `cleared` |
| 随机要能正序倒序 | 拆成 `random` / `random_desc` 两个 id，共享 `reshuffles_on_hit`，排序分别委托给 `Ascending` / `Descending` |
| 今日平均要分模式 | `Record::shuffle_id` + `Store::stats_for(rule, size, shuffle, …)`。统计按 (模式+尺寸+强度) 分组，旧记录强度为空则计入每一组而不是被丢弃 |
| CSV 丢强度 | 导出加 `shuffleId` 列；导入按列名匹配，缺列仍可读 |

### 重排为什么必须按值重建 cleared

`cleared` 是按**格子下标**存的。重排后同一个下标对应的是另一个数字，若不重建，
玩家已经点过的数字会"复活"、没点过的反而变灰，这一局永远走不完。
`random_mode_never_revives_a_cleared_value` 就是盯这个的。

## 0.6.0 做了什么

| 需求 | 实现 |
|---|---|
| 图表上面的数字没标全 | `ChartView` 的内边距与字号原本是写死的 52px / 24px，`1143` 这类四位数标签会画到控件外被裁掉。改成先 `measureText` 量出最宽标签再算内边距，字号随 density 走（11dp）；首尾横轴标签改为贴边对齐，中间那个只在格数 > 2 时画 |
| 做一个导入历史记录组件 | 历史页顶部整行可点的「从 CSV 导入」卡片 → SAF `ACTION_OPEN_DOCUMENT` 选文件 → Rust `Store::import_csv` 解析、按列名匹配、去重、合并、重算最佳。导出/导入共用同一套 schema，解析只有 Rust 一份 |
| 图标要和界面配色分开 | 配色页底部是 9 个图标选项（色块 + 名字）加一个「跟随界面主色」。**选过之后改主色不再动它**，两者完全独立；没选过才跟随。所有改图标的地方走同一个 `MainActivity.syncIcon()` |
| 随机模式 | 新增规则 `random`：按屏幕给出的**随机顺序**点数字，不是 1、2、3。顺序由棋盘内容的哈希洗出，不存状态；顶栏显示下一个要点哪个（这个顺序从进度推不出来，必须显示） |
| 盲点要先能看见 | `blind` 改为**倒计时期间正常显示、`begin()` 之后才隐藏**。原先从第一帧就隐藏，玩家没有东西可记，模式等于没意义。判据是 `Game::is_hidden` 里的 `phase != Phase::Ready` |
| 开局倒计时 | 两种模式**都有**遮挡和 3 秒倒计时，差别只在能不能点穿：强制 = 期间点哪都不开始；不强制 = 点一下跳过。倒计时是 `ui/CountdownRing` 环形进度 + 剩余秒数，**没有文字** |
| 8×8 / 9×9 / 10×10 | `grid.rs` 的 `MAX_SIZE` 7→10（100 仍装得下 `u8`），`GridView.MAX_CELLS` 49→100 |
| 组件化 | 网格尺寸收进 `ui/component/SizePicker`，随机模式（打乱）收进 `ui/component/ShufflePicker`。每行最后一个不加右边距——之前末列多一截空隙，右边看着缺一块 |
| 首页精简 | 移除统计卡下方的历史卡片和导出按钮，只留标题栏右上角 42dp 图标入口 |

### 打乱强度 ≠ 随机模式

容易混，明确区分：**打乱强度**（`Shuffle::Normal`/`Easy`）决定数字**初始摆在哪**，是棋盘属性；
**随机模式**（`RuleIds.RANDOM`）决定**跑动中每点对一格就重排棋盘**，是玩法（这是 0.7.0 修正后的
语义，见上一节；0.6.0 那版"按随机顺序点"的实现已废弃）。两者正交，可同时用，
界面上是两张不同的卡片。

### 简单打乱为什么不是"少洗几次"

固定次数的随机交换并不能约束位移——一次不受限的交换就能把一个数字甩到棋盘另一头，
"少洗几次"在视觉上和完整洗牌没有稳定区别。`easy_shuffle` 因此按值追踪位置，交换时
**双向**检查两个数字是否都还在各自窗口内（只检查一侧会让被换走的那个越界，这个 bug
是被 `easy_shuffle_keeps_values_near_their_home` 测出来的）。

### 导入的一处诚实性修正

存档只保留最新 `MAX_HISTORY`(50) 局。导入 57 局时如果只报"导入 57"，另外 7 局被
静默丢弃用户永远发现不了。`ImportSummary::dropped` 因此单独计数，界面上会写
「导入 57 · 超出上限舍弃 7」。

## 0.5.0 做了什么

| 需求 | 实现 |
|---|---|
| 颜色切换有问题、不能用蓝色界面 | `DEFAULT_SEED` 从浅蓝 `#03A9F4` 换成苔绿 `#4CAF50`——**只改默认值，不删蓝色**。配色页照常列出全部 9 个预设，浅蓝/靛蓝/蓝灰都能主动选 |
| 其他颜色要换对应图标 | 修掉 `.LauncherIndigo` 错指 `@mipmap/ic_lightblue` 的 bug（靛蓝别名用了浅蓝图）；出厂启用的 alias 从 `.LauncherLightBlue` 换成 `.LauncherGreen`；`ThemePreset.nearest()` 在全部 9 个预设里找最接近色 |
| 计时按钮强制开局 | 首页「开始」下方新增「开局倒计时」开关。开 = 盖住 3 秒（点一下立刻开始），关 = 棋盘立刻亮出并起表；顶栏计时条随时可点，等于强制开局 |
| 看历史记录 | 首页统计卡下方新增整行可点的「历史记录」卡片（图标 + 标题 + 已记录局数 + 箭头），点进 `HistoryScreen`；标题栏右侧 42dp 图标保留，两处入口指向同一页 |
| 结果页右上角要图标 | 标题改用 `FrameLayout` 真正居中，右侧一排 36dp 图标：回放本局 / 关闭回放 / 今日记录。回放棋盘贴在标题行下方，点回放才出现并立即播放，点关闭收起 |

### 关于「点一下立刻开始」为什么之前不生效

`GridView.onTouchEvent` 对 `ACTION_DOWN` 返回 `true`，把事件吃掉了；而"点一下开始"
的回调只挂在包住棋盘的外层 `FrameLayout` 上。结果是：只有点在格子之间的缝隙里
才会开局，点在格子上永远无效——倒计时一旦被关掉，就再也开不了局。

修法不是加个 `OnTouchListener` 兜底，而是把判断放回 `onTap` 本身：未开局时任何
格子上的点按都走 `startNow()`，已开局才交给引擎。顶栏计时条另外挂一个同样的
入口，两条路都能强制开局。

## 0.4.0 做了什么

| 需求 | 实现 |
|---|---|
| 重来改成图标 | 顶栏改为「计时胶囊 + 进度 + 错误 + 重来图标 + 退出图标」，图标是自绘矢量（`ic_restart` / `ic_close`），按主题 tint，一套图标吃所有配色 |
| 默认浅蓝 | `DEFAULT_SEED` 改为 `#03A9F4`，新增「浅蓝」预设并作为默认启动图标（`.LauncherLightBlue`） |
| 自己设计图标放右上角 | 首页标题行右上角放自绘的调色板图标（`ic_palette`）进配色页。**没有放在对局页**：对局中进配色会中断这一局 |
| 计时默认秒 | 计时器从 `M:SS.mmm` 改为纯秒 `23.376`，窄屏不再被挤成两行；配合 `autoSizeTextType` 兜底 |
| 开局显示倒计时 | 遮挡改为**逐格盖住**（照参考图二）：每格一个主色实心块，看不到数字；中间大号倒计时 3→2→1，点任意位置立刻开始 |

另外这轮把 `R` 类接进了出包链路：`aapt2 link --java` 生成 → `javac` 编成 class →
kotlinc 的 classpath 和 d8 的输入都带上。之前代码里没有任何资源引用，现在可以正常
`R.drawable.ic_restart`。出包脚本相应加了「图标资源必须在包里」的断言。

## 0.3.0 做了什么

| 需求 | 实现 |
|---|---|
| 点过不能看出痕迹 | 棋盘整局不变色：已消除格与未消除格外观完全一致，反馈只走声音和震动 |
| 重新开始按钮 | 对局页顶栏「重来」，同一尺寸同一模式重开，并重新走开局遮挡 |
| 开局先遮挡 | 棋盘被不透明层盖住，3 秒倒计时后自动开始；**点遮挡物立刻开始** |
| 记分不记录 | **第二个真 bug**：JNI 用 `String[]` 装 `[String, Boolean]`，存 Boolean 时抛 `ArrayStoreException`，被 `onTap` 的 catch 吞掉。改成 `Object[]` |
| 震动没用 | 正确点击原本只震 8ms / 振幅 90，多数马达感觉不到。改为 20ms / 默认振幅，并加 `performHapticFeedback` 兜底 |
| 导出分享 | 结果页「分享本局」（文本）+「导出全部成绩」（CSV，走 SAF 选保存位置）；首页也有导出入口 |

### 关于记分：为什么修了两次

第一次修的是 C 层把"空缓冲区探测"当错误返回（`out.is_null()` 提前 return），
那确实是一处真缺陷，但不是唯一一处。第二次才是主因：

```rust
// 错：造出的是 String[]，第 2 个元素塞 Boolean 会抛 ArrayStoreException
let string_cls = env.find_class("java/lang/String")?;
let arr = env.new_object_array(2, &string_cls, ...)?;
```

`ArrayStoreException` 在 Java 侧抛出，而调用链是
`onTap → onFinished → recordRun → nativeRecord`，整段包在 `try { } catch (_: Exception) { }`
里——异常被吞，界面无感，成绩从未落盘。

教训不是"别用 catch"，而是**这种宽泛的 catch 会把 JNI 层的类型错误一起吃掉**。
现在出包脚本会做 JNI 符号对拍（20 个方法），至少能挡住签名层面的漂移。

## 0.2.0 做了什么

| # | 需求 | 实现 |
|---|---|---|
| 1 | 字号不统一 | 新增 `ui/Type.kt`，全应用只有 6 个字号档位；棋盘按最大值的位数取**一个**字号，1~9 与 10~25 不再一大一小 |
| 2 | 点击不要提示 | 点击路径上没有 Toast、没有对话框；重复点已消除格子直接静默忽略 |
| 3 | 点击要音效 | `feedback/FeedbackController` 统一管音效与震动；音效用 `ToneSynth` 运行期合成 WAV，零音频资源文件 |
| 4 | 要图 2 那种记录数据 | 结果页重做：难度/时间/反应时间/错误、最佳对比（含差值箭头）、双轴逐步曲线、今日统计、本局回放 |
| 5 | 游玩记录记不上 | **真 bug**：C 层把"空缓冲区探测大小"当成错误返回，JNI 两段式调用第一段就失败，于是每次保存都被静默丢弃。已修复并加回归测试 |
| 6 | 自定义主题 | 色相/饱和/明度滑块 + 十六进制输入，可单独覆盖次要色/背景/卡片色，实时预览 |
| 7 | 换图标颜色 | 8 套自适应图标 + `activity-alias`，运行时 `setComponentEnabledSetting` 切换 |
| 8 | 工程结构 | 拆成 `app/` `data/` `feedback/` `ui/` `ui/screen/`；删掉 Compose 依赖与死代码；Rust 侧新增逐步计时与统计聚合 |

### 关于第 5 条：那个 bug 的细节

`schulte_store_record` 原本在开头有：

```rust
if out.is_null() || out_written.is_null() { return ERR_NULL; }
```

而 JNI 侧的两段式调用第一段就是 `out = null, out_len = 0`（先问需要多大缓冲区）。
于是第一段返回 `ERR_NULL`，JNI 直接 `return null`，Kotlin 拿到 `null` 后走"降级"分支
——不保存、不报错。用户看到的就是"成绩永远记不上"。

修复是把 `out` 为空视为合法的"探测大小"形式（`write_cstr` 里改判），并补了一条
`store_record_size_probe_with_a_null_buffer_reports_the_size` 回归测试。

**这个 bug 能活下来，是因为原测试只覆盖了"缓冲区太小"的路径，从没模拟 JNI 真实的
两段式调用顺序。**

---

## 架构

```
core/    纯逻辑，零平台依赖，#![deny(unsafe_code)]
  rule.rs     Rule trait —— 唯一扩展点（升序/降序/交替/隐藏/盲点/随机/随机倒序）
  game.rs     状态机 + 逐步计时 + 点按顺序记录
  grid.rs     网格生成（SplitMix64 + Fisher–Yates，可复现）
  clock.rs    可注入时钟（FakeClock 用于测试）
  store.rs    版本化 JSON 持久化（schemaVersion 2）+ 统计聚合

ffi/     C ABI + 可选 JNI
  lib.rs       20 个 C 导出，每个都过 catch_unwind
  jni_bridge.rs 20 个 Java_* 导出，与 Kotlin 声明一一对应

android/ 平台 View + 自绘
  ui/Type.kt          字号唯一来源
  ui/Md2Palette.kt    MD2 配色派生（纯 Kotlin，可在 JVM 上测）
  ui/GridView.kt      棋盘自绘（全盘统一字号）
  ui/ChartView.kt     逐步曲线
  ui/CountdownRing.kt 开局倒计时（环形进度，无文字）
  ui/component/       SizePicker / ShufflePicker（可复用选择器）
  ui/screen/          首页 / 对局 / 结果 / 历史 / 配色
  feedback/           音效合成 + SoundPool + 震动
```

设计约束（改动时请守住）：

- **规则只写在 Rust**。Kotlin 不复制"下一个该点哪个"的逻辑，否则两边必然漂移。
  回放用的是引擎记录的 `tap_order`，不是按规则重算的。
- **"最佳"由 Rust 判定**，UI 不自己算。
- **配色数学不碰 android.graphics**，所以 `scripts/verify-palette.sh` 能在 JVM 上跑。
- **panic 不会穿过 FFI**。release profile 保留 `panic = "unwind"`，用 `abort` 会让
  `catch_unwind` 变成空操作，约 40 KB 体积换边界安全。

---

## 构建

```bash
# 1. Rust → .so（交叉编译）
bash scripts/build-android.sh

# 2. 打 APK（kotlinc → d8 → aapt2 → apksigner，全程离线）
bash scripts/build-apk-manual.sh
# 产物 dist/schulte.apk
```

出包只保留这一条链路。Gradle 路线（AGP 8.7.3）在本机需要从 google() 拉上百 MB，
缓存为空时不可靠，已删除，避免同一件事维护两份脚本。

### 本机工具链的特殊之处

这台机器是 **aarch64 + Android/Bionic 容器**，而 Android SDK 自带的可执行文件是
x86_64，跑不起来。绕法：

| 工具 | 问题 | 解法 |
|---|---|---|
| `aapt2` | SDK 版是 x86_64 ELF | 用 Termux 的 aarch64 版（`/root/termux-root`），`/root/bin/aapt2` 注入 `LD_LIBRARY_PATH` |
| `zipalign` | 无可用 aarch64 版 | 清单设 `extractNativeLibs="true"`，安装时解压，不需要 APK 内对齐 |
| `d8` / `apksigner` | 纯 Java | `java -cp d8.jar` / SDK 的 apksigner 脚本，正常跑 |
| NDK clang | x86_64，不能执行 | 交叉编译用 `rust-lld` + NDK sysroot（见 `scripts/build-android.sh`） |

`--manifest` 要求 `<manifest package=...>`，但 AGP 8 不允许源清单带该属性。
`build-apk-manual.sh` 在构建时往临时副本注入，源清单保持对 Gradle 友好。

---

## 验证状态

| 项目 | 结果 |
|---|---|
| Rust 单元测试 | **109 通过** |
| FFI 集成测试 | **32 通过**（含两段式探测回归测试） |
| `cargo clippy --workspace --all-targets` | 0 警告 |
| `cargo fmt --all --check` | 干净 |
| 配色规则校验 | `scripts/verify-palette.sh` 全通过（对比度/HSV 往返/十六进制解析/最近色） |
| JNI 符号对拍 | Kotlin 20 个 external ↔ .so 20 个符号，**已固化进出包脚本**（不匹配即失败） |
| APK 签名 | v2 + v3 通过 |
| APK 完整性 | `unzip -t` 通过 |
| dex 类抽查 | 入口类、图表、音效、导出、五个界面、倒计时环、两个选择器组件均在 |
| 启动入口 | 恰好 1 个 `activity-alias` 处于 enabled |

**没有做的验证：真机运行。** 容器里没有 adb，也没有安装权限。上面的静态验收能覆盖
"装不上/启动不了"以外的大部分问题，但首次安装仍需你在手机上确认。

---

## 已知限制

1. **图标只能选 9 个预设**。Android 不允许运行时替换图标资源，标准做法是预置
   多个 alias 切换，所以图标只能在这 9 个里挑（不受界面主色限制，两者独立）。
   「跟随界面主色」时会映射到色相最接近的那个。
2. **没有 zipalign**，所以 `extractNativeLibs="true"`。上架 Google Play 需要对齐，
   换一台有 zipalign 的机器重新出包即可。
3. **只出 arm64-v8a**。要支持旧设备或模拟器需加 ABI 并交叉编译对应 target。
4. **回放最长压到 6 秒**。一局 40 秒按原速回放没人愿意等，超出部分按比例加速。
5. `schemaVersion` 从 1 升到 2。旧记录能读，但没有时间戳的旧记录不会计入"今日统计"
   ——这是有意的：不知道是哪天，就不该算进今天。
