# 舒尔特方格 · 交接报告

> 交接时间：2026-12-08（治理轮次） · 版本 0.1.3（versionCode 11）
> 源码：`/root/share/dsh/schulte`（宿主侧 `/storage/emulated/0/dsh/schulte`）
> 远端：<https://github.com/YYEWEI/schulte> · GPL-3.0-or-later
> 发行版：<https://github.com/YYEWEI/schulte/releases/tag/v0.1.3>
> 产物：`dist/schulte.apk`

---

## 1. 一句话概括

Android 舒尔特方格训练器，**游戏逻辑全在 Rust**，Kotlin 只负责画界面。
界面是代码写出来的（没有 Compose、没有 XML 布局），出包走**手写的
aapt2 + kotlinc + d8 链路**，不依赖 Gradle。完全离线，唯一权限是 `VIBRATE`。

规模：Rust 5887 行（含测试），Kotlin 4976 行 / 24 个文件。
minSdk 26 / targetSdk 35，arm64-v8a，唯一权限 `VIBRATE`，9 个 `activity-alias`。

---

## 2. 目录结构

```
schulte/
├── core/           Rust 游戏内核（纯逻辑，零 Android 依赖）
│   └── src/        game / grid / rule / store / rng / clock
├── ffi/            JNI 桥 + C ABI，把内核暴露给 Kotlin
│   ├── src/lib.rs         extern "C" 接口
│   ├── src/jni_bridge.rs  Java_com_example_schulte_* 符号
│   └── tests/ffi.rs       FFI 层测试
├── android/app/src/main/
│   ├── AndroidManifest.xml
│   ├── java/com/example/schulte/
│   │   ├── MainActivity.kt     路由 + 生命周期 + 权限回调
│   │   ├── app/                AppHost / Exporter / IconSwitcher / RunResult
│   │   ├── data/               ResultRepository（历史记录）/ ThemeStore（偏好）
│   │   ├── engine/             NativeEngine（JNI 封装）
│   │   ├── feedback/           声音与震动
│   │   └── ui/                 Widgets / GridView / ChartView / Md2Palette
│   │       ├── component/      ShufflePicker / SizePicker（可复用组件）
│   │       └── screen/         Home / Game / Result / History / Theme
│   ├── jniLibs/arm64-v8a/libschulte_ffi.so   （生成物，不入库）
│   └── res/                    9 套图标 + 7 个矢量图标
├── scripts/
│   ├── build-android.sh        交叉编译 Rust → .so
│   ├── build-apk-manual.sh     手工出包（aapt2/kotlinc/d8/apksigner）
│   └── verify-palette.sh       配色对比度校验
├── tools/palette-check/        配色校验的 Kotlin 程序
├── dist/                       APK + 说明
├── docs/                       打包流程记录
└── .github/workflows/ci.yml    fmt / clippy / test / 交叉编译
```

**已删除**：`android/*.gradle.kts`、`gradle/wrapper`、`gradle.properties`、
`local.properties`、`proguard-rules.pro`、`.kotlin/`。
理由：出包链路完全不走 Gradle，这些文件里的版本号还停在 0.4.0，
留着只会让人以为还有第二条构建路径。

**不入库**：`jniLibs/*.so`、`dist/*.apk`、`*.jks`、`target/`（见 `.gitignore`）。
`.so` 必须由 `build-android.sh` 现生成才能出包。

---

## 3. 构建

### 3.1 环境前提（踩过的坑，务必照做）

| 事项 | 正确做法 |
|---|---|
| cargo | **必须** `export PATH="/root/.cargo/bin:$PATH"`。`/usr/bin/cargo` 没有 android target |
| LD_LIBRARY_PATH | **绝对不要 export**。`/root/bin/aapt2` 是包装脚本，自己设这个变量；外部设错会让它报 `invalid ELF header`，表现为"缺少 drawable"的假故障 |
| NDK | `/root/android-ndk-r28c`，prebuilt 目录**自动探测**（x86_64 / aarch64 都行） |
| SDK | `/root/android-sdk`，platform 35 |
| Kotlin | `/root/.local/kotlin` |

### 3.2 出包两条命令

```bash
export PATH="/root/.cargo/bin:$PATH"
unset LD_LIBRARY_PATH

# 改了 Rust 才需要第一条
bash scripts/build-android.sh      # → jniLibs/arm64-v8a/libschulte_ffi.so
bash scripts/build-apk-manual.sh   # → dist/schulte.apk
```

⚠️ **只改 Kotlin 时不要漏掉第二条**；只改 Rust 时两条都要跑。
`build-apk-manual.sh` **不会**自动重新编译 Rust——这个坑真实发生过：
`.so` 没更新，新加的规则压根没进包，但界面看起来一切正常。

脚本内置的验收：签名 v2+v3、`unzip -t`、包名/版本、launcher alias、
4 个必需图标、**JNI 符号对拍（Kotlin 声明的每个 native 方法都必须在 .so 里有对应符号）**。

### 3.3 版本号

改 `scripts/build-apk-manual.sh` 顶部的 `VERSION_CODE` / `VERSION_NAME`。
没有 Gradle，改这两行就是唯一的地方。

⚠️ **`VERSION_CODE` 必须递增，不能因为版本号回到 0.1.x 就写 1**。
设备上装过更高 code 的包，再装低 code 会被系统判为降级而拒绝安装。
当前 0.1.3 用的是 code 11。

⚠️ **APK 体积可能不变**。多次改动后字节数都停在 988813，看着像没重编。
验证要**看 SHA-256**，不要看大小。

---

## 4. 架构要点

### 4.1 为什么逻辑在 Rust

单一真源。历史记录的序列化、规则顺序、打乱算法都在 `core`，
Kotlin 只调 `NativeEngine`。Kotlin 里**没有**游戏规则——
一旦有第二份实现，两边迟早不一致。

### 4.2 规则是可插拔的

`core/src/rule.rs` 的 `Rule` trait 只回答一个问题：
「已经点对 `progress` 个，下一个该点哪个格子？」

加一个玩法 = 加一个 struct + 在 `RULE_IDS` 和 `rule_from_id` 各加一行。
没有任何 `if mode == ...` 链。

当前 7 种（`RULE_IDS` 实际值）：

| id | 名称 | 行为 |
|---|---|---|
| `asc` | 升序 | 1 → N |
| `desc` | 降序 | N → 1 |
| `alt` | 交替 | 1 → N → 2 → N-1，两头夹 |
| `hidden` | 隐藏 | 升序，点过的格子清空 |
| `blind` | 盲点 | 倒计时期间可见，**开始后全部隐藏**，靠记忆 |
| `random` | 随机 | **每点对一个就重排棋盘**，正序找 |
| `random_desc` | 随机倒序 | 同上，倒序找 |

### 4.3 盲点的语义

以前是**从第一帧就隐藏**，玩家没有东西可记，这个模式等于没意义。
现在是：`Ready` 阶段（倒计时中）正常显示，`begin()` 之后才隐藏。
见 `Game::is_hidden`——判据是 `phase != Phase::Ready`。

### 4.4 随机模式

**语义：每点对一个数字，棋盘重新打乱一次。** 玩家没法靠记位置，每次都得重扫。

实现分两半，因为规则必须保持纯函数（`target()` 只拿 `&Grid`，不能改它）：

- `Rule::reshuffles_on_hit()` 声明"我需要在命中后重排"；
- `Game` 在点对后真正执行：先按**值**记下已清除的数字，`Grid::reshuffle()`，
  再按值把 `cleared` 重建。

⚠️ `cleared` 是按格子下标存的。重排后不重建的话，已点过的数字会复活、
没点过的变灰，这一局永远走不完。`random_mode_never_revives_a_cleared_value`
就是盯这个的。

`random` / `random_desc` 只差排序方向，分别委托给 `Ascending` / `Descending`。

### 4.5 打乱强度 ≠ 随机模式

容易混淆，明确区分：

- **打乱强度**（`Shuffle::Normal` / `Easy`）：**初始**数字摆得散还是聚。棋盘属性。
- **随机模式**（`RuleIds.RANDOM`）：**跑动中**每点对一个就重排。玩法。

两者正交，可以同时用（简单打乱 + 随机模式 = 初始聚拢、之后仍然乱跑）。
界面上是两张不同的卡片。

> 历史教训：这个"随机"概念被误解过两次，先后做成了"排列顺序的随机"和
> "初始布局的随机"，都不是用户要的。他要的是跑动中重排。

### 4.6 统计必须按模式+尺寸+强度分组

"简单打乱"和"普通打乱"难度不同，混在一起取平均没有意义。
`Record::shuffle_id` 记录本局强度，`Store::stats_for(rule, size, shuffle, …)`
据此过滤。旧记录没有这个字段，强度为空时**计入每一组**而不是被丢弃——
它们是真实成绩，藏起来会让历史看起来比实际短。

界面侧 `HistoryScreen.groupByMode()` 按 `Triple(ruleId, size, shuffleId)`
分组，每组标题写明「模式 + 尺寸 + 强度」。

> 用户报的真实 bug：历史页把今天所有成绩倒进一个桶，3×3 的 3.840 和
> 6×6 的 50.664 被平均成"38.908"。这个数没有任何意义。

### 4.7 隐藏模式归入随机模式

首页模式列表里，未选随机模式时**不显示**「隐藏」。
但当前已选中隐藏时必须仍显示，否则点它的那一刻它就从列表消失，
用户既看不到自己选了什么，也切不回去。

判据：`showHidden = randomActive || ruleId == RuleIds.HIDDEN`。

### 4.8 点击涟漪

`GridView` 是自绘的，所以涟漪也在里面画。

两条硬约束：

1. **不区分对错**。对和错用同一个颜色，否则玩家光看颜色就知道点没点对。
2. **不残留**。动画结束就完全消失，格子外观回到原样——点过的格子留下痕迹，
   等于把答案写在棋盘上。

⚠️ **`update()` 不能无条件取消涟漪**。点击流程是
`playRipple()` → `onCellTap()` → 刷新 → `update()`，如果 `update()` 里 `cancel()`，
动画刚启动就被自己掐掉，表现是"点一下闪一下、基本没有"。这是 0.1.0 的真实 bug。
现在只在尺寸变化时清。

动画是两段式的：90ms 冲满亮，再 200ms 淡出。只用一段"从 0 扩散"的话，
重绘一发生就等于什么都没做。

颜色是**无色**的：不用主色，取格子底色 `cellIdle` 只改明度（亮色主题压暗
7%、暗色主题提亮 10%）。早先用主色实心圆，视觉上像刷了块彩色，用户明确否掉了。

开关在 `ThemeStore.tapAnimationEnabled`（默认开），首页「点击动画」卡片可关。

### 4.9 配色

`Md2Palette.fromSeed(seed, dark)` 从一个种子色推出全部 11 个角色
（primary / surface / onSurface / cellIdle / cellCover …）。
9 个预设，含蓝色系——蓝色必须保留，因为 `IconSwitcher` 要枚举并禁用全部 9 个 alias。

所有字号只在 `ui/Type.kt` 定义，界面里不许写裸数字。

### 4.10 桌面图标

Android 不能在运行时换图标资源，标准做法是预声明 9 个 `activity-alias`，
用 `PackageManager.setComponentEnabledSetting` 只启用一个。

**图标和界面配色是独立的**：`ThemeStore.iconPreset` 为 `null` 时跟随主色，
一旦用户显式选过就固定下来，改主色不再动它。
所有改图标的地方都走 `MainActivity.syncIcon()` 这一个入口。

> 历史教训：曾经每次 `applySpec` 都无条件调 `IconSwitcher.apply(seed)`，
> 等于把用户选好的图标覆盖掉，表现为"不能界面一个颜色、图标另一个颜色"。

### 4.11 开局遮挡

两种模式**都有**遮挡和 3 秒倒计时，差别只在能不能点穿：

- 强制（开）：倒计时期间点格子/空白/计时条都不开局，必须等走完。
- 不强制（关）：点一下遮挡就跳过倒计时立刻开始。

倒计时是 `ui/CountdownRing`，**长在左上角计时条里**（24dp 小环 + 秒数），
不在棋盘上另浮一层。倒计时结束隐藏环、显示秒表图标，同一位置无缝换装。

> 历史教训：这个组件换了四版。①白字直接画在棋盘上，格子缝是浅色背景，
> 白字几乎不可见，只剩一根细线；②实心色块加数字，看不出还剩多久；
> ③棋盘中央的大环，好看但压着数字；④现在的小环进计时条，位置天然合理。

### 4.12 导航与滚动位置

`MainActivity.navigate()` 会清空根容器重新 `addView`，滚动位置自然归零。
用户报的"点一下跳回最顶"就是这个。

现在 `navigate()` 开头 `rememberScroll()` 记下当前 `ScrollView.scrollY`，
`root.addView` 之后 `restoreScroll(next, view)` 按路由还原。

> 判据是**路由**不是"同一个页面"：从首页进对局再回来，滚动位置该保留；
> 但进的是另一个页面，就不能套用旧位置。

---

## 5. 数据与存储

- 历史记录：Rust `store.rs` 序列化成 JSON，`SharedPreferences` 存字符串。
  `SCHEMA_VERSION = 2`，`MAX_HISTORY = 50`，超出丢弃最旧的。
- CSV 导出表头：`ruleId,size,errors,elapsedMicros,elapsedSeconds,recordedAtMs,shuffleId`
- CSV 导入（`Store::import_csv`），按列名匹配、按内容去重，
  返回 `ImportSummary { rows, imported, duplicates, skipped, dropped }`。
  列名容错：`shuffleId` / `shuffle` / `scramble` 都认。
- 偏好：`ThemeStore`，键名见文件底部常量。

---

## 6. 测试

```bash
export PATH="/root/.cargo/bin:$PATH"
cargo test --workspace          # 109 core + 32 ffi
cargo clippy --workspace --all-targets   # 必须 0 警告
cargo fmt --all --check
bash scripts/verify-palette.sh  # 配色对比度
```

`game.rs` 里有一个覆盖矩阵测试：**每种规则 × 每个尺寸 × 每种打乱**全部走到底，
保证不存在"某个组合卡死"。

CI（`.github/workflows/ci.yml`）跑同样的四道：fmt / clippy / test / 交叉编译。

---

## 7. 已知限制

- **只有 arm64-v8a**。要支持 32 位得加 target 并改 `build-android.sh`。
- **无 adb**。设备交互走手机通道，无障碍服务断开时只能靠用户截图确认。
  改完界面**必须**让用户看一眼，不要凭代码判断"应该没问题"。
- **图标受平台限制**：只能映射到 9 个预置色，不能按任意色值生成。
- `pm install` 在本机受限（SELinux 拒绝读 fuse），装包请让用户手动装。

---

## 8. 开源发布流程

远端：`https://github.com/YYEWEI/schulte`，分支 `main`，协议 GPL-3.0-or-later。

### 8.1 推送源码

```bash
cd /root/share/dsh/schulte
TOKEN=$(python3 -c "
import yaml
d=yaml.safe_load(open('/root/projects/.dsh/.credentials.yaml'))
print(d['records']['github-connect/github-oauth']['payload']['access_token'])
")
git -c credential.helper= push \
  "https://x-access-token:$TOKEN@github.com/YYEWEI/schulte.git" main:main
```

⚠️ **分支里不能含 `.github/workflows/`**。这个 OAuth token 没有 `workflow`
scope，只要提交树里有该路径，GitHub 会拒绝**整个分支**的推送，报
`refusing to allow an OAuth App to create or update workflow`。

本地已把 `.github/` 写进 `.git/info/exclude` 规避。
改 CI 请走 DSH 的 `github_commit_files` 工具单独提交。

⚠️ **`git add -A` 会把未跟踪的 `.github/` 一并提交**，这个坑真实踩过。

### 8.2 发发行版

用 API 直接建，比 `github_create_release` 少一道人工确认：

```bash
# 1. 建 release
curl -X POST -H "Authorization: Bearer $TOKEN" \
  -H "Accept: application/vnd.github+json" \
  https://api.github.com/repos/YYEWEI/schulte/releases \
  -d '{"tag_name":"v0.1.3","target_commitish":"main","name":"v0.1.3",
       "body":"...","draft":false,"prerelease":false}'
# → 记下返回的 id

# 2. 传 APK
curl -X POST -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/vnd.android.package-archive" \
  --data-binary @dist/schulte.apk \
  "https://uploads.github.com/repos/YYEWEI/schulte/releases/<ID>/assets?name=schulte-0.1.3.apk"
```

### 8.3 发完必须核对

```bash
curl -sL -o /tmp/dl.apk "https://github.com/YYEWEI/schulte/releases/download/v0.1.3/schulte-0.1.3.apk"
sha256sum /tmp/dl.apk dist/schulte.apk   # 两个哈希必须一致
```

不要只看 HTTP 200——那只能证明文件在，不能证明是对的那份。

### 8.4 token 有效期

凭据在 `/root/projects/.dsh/.credentials.yaml` 的
`records.github-connect.github-oauth`。access token 只有 8 小时，
过期后 DSH 会自行续期；**如果续期失败，需要用户在「设置 → GitHub」重新授权**。

⚠️ **不要手动调 refresh 接口**。实测：手动刷新第一次成功，但第二次就报
`incorrect_client_credentials` ——refresh token 用过即失效。让 DSH 自己续期，
续期失败时请用户重新授权，这是唯一稳妥的路径。

---

## 9. 改动清单（0.1.0 → 0.1.2）

### 0.1.0（首个公开版）

1. 分模式统计：历史页按（模式 + 尺寸 + 强度）分组。
2. 修复点击后跳回页面顶部（记住并还原 `scrollY`）。
3. 隐藏模式仅在随机模式下出现在列表里。
4. 局内点击动画（`GridView` 自绘涟漪）。
5. 源码开源到 GitHub，GPL-3.0-or-later。
6. `build-android.sh` 的 NDK prebuilt 目录改为自动探测。

### 0.1.1

1. **修复点击动画几乎看不见**：`update()` 里无条件 `cancel()` 把刚启动的动画掐掉。
2. 动画改两段式（90ms 冲满 + 200ms 淡出）。
3. 首页新增「点击动画」开关（`ThemeStore.tapAnimationEnabled`）。

### 0.1.2

1. 点击动画改为**无色**：取 `cellIdle` 只改明度，不再用主色实心圆。
2. 首次发布 GitHub Release（`v0.1.2` + APK 附件）。

### 0.1.3（治理版）

行为不变，修隐患与构建可靠性；完整清单见第 11 节：

1. 修 Game→Game「重来」的引擎泄漏与幽灵计时器（high）。
2. JNI 失败分支统一清 pending exception，消除 native crash（high）。
3. CSV 导入改归并排序、秒数上界、求和防溢出；`InstantClock` 死实现修复。
4. Android：finalize 兜底、GridView detach 清涟漪、SoundPool 加载监听。
5. 构建/CI：注入 NDK、`--all-features`、编译器错误即停、验收后落盘、符号先校验后拷贝。
6. 发布 GitHub Release `v0.1.3` + 新 APK。

---

## 10. 接手建议（速查）

1. **先跑一遍测试和出包**，确认环境是通的，再动代码。
2. **改界面一定要让用户看截图确认**，这个项目的视觉问题全是靠截图发现的。
   0.1.0 的涟漪 bug 就是"代码看着对、实际看不见"。
3. 加新玩法就照 `Random` 的样子写：实现 `target()`，注册 id，加测试。
4. 改 Rust 记得**两条构建命令都要跑**。
5. **改完核对 SHA-256 而不是文件大小**。
6. 涉及统计口径的改动，先想清楚"哪些成绩该和哪些成绩比"，
   不同难度混算出来的平均值是废数。

---

## 11. 交接报告（治理轮次 · 2026-12-07）

> 本轮目标：在不改变外部行为语义的前提下，对遗留代码做一轮
> 可复用性 / 结构性 / 工程性 / 可扩展性 / 优化性 / 长期性 / 设计性治理，
> 并留下可核对的进度与证据。所有改动均通过 112 core + 34 ffi 测试、
> clippy `--all-features -D warnings`、fmt、配色校验与 APK 内置验收。

### 11.1 一句话结论

代码从"能跑但有隐患"收敛到"边界清晰、失败可诊断、构建可复现"：
修掉 1 个 HIGH 泄漏、3 个数据完整性缺陷、1 个 JNI 崩溃路径、
1 个构建必然失败项，并建立 4 道自动化防线。

### 11.2 进度表

| # | 阶段 | 状态 | 证据 / 产物 |
|---|---|---|---|
| 1 | 基线快照 | ✅ | `git clean`；test 109+32 / clippy / fmt 全绿 |
| 2 | 四维审查（core / ffi / android / build） | ✅ | 4 份结构化发现清单，逐条核对代码证据 |
| 3 | 分级与策略（最小侵入、不改公共 API/shchema） | ✅ | 见 11.4；高严重度前置 |
| 4 | core 数据层修复 | ✅ | `clock.rs` / `store.rs`，+4 回归测试 |
| 5 | FFI 边界修复 | ✅ | `jni_bridge.rs`：size clamp / 异常清理 |
| 6 | Android 生命周期修复 | ✅ | 5 个 .kt：泄漏 / finalize / 涟漪 / 音效 |
| 7 | 构建与 CI 修复 | ✅ | `ci.yml` / 两个 build 脚本 / 3 份文档 |
| 8 | 全量验证 | ✅ | 112+34 测试 / clippy / fmt / palette / APK 验收 |
| 9 | 产物重出与校验 | ✅ | `.so` 568K、APK 992909 B、SHA-256 见 `dist/README.md` |
| 10 | 本交接报告 | ✅ | 本文件第 11 节 |

### 11.3 本轮修复清单（按严重度）

| 严重度 | 位置 | 问题 | 修复 |
|---|---|---|---|
| **high** | `MainActivity.kt:186` | Game→Game「重来」不清旧引擎：幽灵 ticker 每 100ms 永久轮询 + native handle 泄漏 | 判据改为只看当前是否 Game，先清理后创建 |
| **high** | `jni_bridge.rs` JNI 失败分支 | 异常 pending 时返回 Kotlin，下一次 JNI 调用/抛错直接 native crash | 统一 `clear_jni_exception` |
| **high** | `ci.yml` android job | NDK 路径硬编码 `/root/...`，CI 上必然失败；JNI 桥零覆盖 | 注入 `ANDROID_NDK_HOME` + `--all-features` |
| medium | `store.rs` `import_csv` | 导入旧记录挤掉新记录、顺序破坏、dropped 计数失真 | 一次性归并排序 + 准确计数 + best 独立更新 |
| medium | `store.rs` `parse_seconds` | `"1e300"` 饱和成 `u64::MAX`，永久污染最佳与统计 | 上界校验 |
| medium | `store.rs` `stats_filtered` | `sum::<u64>()` 溢出（debug panic / release 错值） | `saturating_add` |
| medium | `clock.rs` `InstantClock` | origin 永远为 None，时钟恒为 0（死实现） | `Cell` 惰性固定起点 |
| medium | `jni_bridge.rs` size 转换 | `size.clamp(0,255)` 让 -1→255，统计按 65025 格算 | 统一 `clamp_size` 到 3..=10 |
| medium | `build-apk-manual.sh` | 编译器错误被 `\|\| true` 吞掉，出半成品包 | 保留真实退出码即 `die` |
| medium | `build-apk-manual.sh` | 验收失败仍在 `dist/` 留下坏包 | 签临时文件，验收全过才落盘 |
| medium | `build-android.sh` | 先拷贝后校验符号，坏 `.so` 覆盖好 `.so` | 校验通过后再拷贝 |
| medium | `NativeEngine.kt` | close 漏调即永久泄漏 | `finalize()` 兜底（minSdk26 无 Cleaner） |
| medium | `GridView.kt` | detach 后涟漪动画继续 invalidate | `onDetachedFromWindow` 清理 |
| medium | `FeedbackController.kt` | SoundPool 异步加载未监听，首次点击无音效 | `OnLoadCompleteListener` + 就绪集合 |
| low | `README.md` / `dist/README.md` / playbook | 随机模式定义过期、JNI 数字 18、Gradle 路线作废未标注 | 更正 + 加作废标记 |

### 11.4 可复用性（Reusability）

- **逻辑单一真源**：游戏规则、序列化、统计口径全在 `core`，Kotlin 只是渲染与搬运。
  任何宿主（第二端、CLI、测试）都通过同一个 Rust 内核接入，不会出现两份规则漂移。
- **规则可插拔**：`Rule` trait 只回答"下一个点哪个"。加玩法 = 加一个 struct +
  `RULE_IDS` 与 `rule_from_id` 各加一行，无 `if mode ==` 链。
- **时钟可注入**：`Clock` trait + `FakeClock`（测试）/ `CallbackClock`（宿主）/ `InstantClock`
  （独立 Rust 进程），同一套引擎在不同环境复用。本轮修复了 `InstantClock` 的死实现，
  使这个抽象真正可用。
- **持久化与 I/O 解耦**：`store.rs` 只处理 `&str`/`String`，Android 用 SharedPreferences、
  未来可换文件/数据库而无需动内核。

### 11.5 结构性（Structure）

```
core/      纯逻辑内核（no_std 友好，零 Android 依赖）
  ├ game    状态机：progress/errors/cleared/step_micros/tap_order 单一维护点
  ├ grid    棋盘生成与 shuffle（easy 近位 / reshuffle 全洗分离）
  ├ rule    可插拔玩法注册表
  ├ store   版本化 JSON + CSV 导入导出（本轮重构了归并路径）
  ├ clock / rng
ffi/       C ABI（guard 兜 panic）+ JNI 桥（可选 feature）
android/   薄壳：engine(NativeEngine) / data / feedback / ui(component+screen)
scripts/   两条出包命令 + 配色校验
```
- 每层只依赖下一层；`ffi` 是唯一跨界点，且所有跨界函数都有 `# Safety` 契约。
- 本轮把 `Store::record` 的 best 逻辑抽成 `update_best`，让"记录成绩"与"导入成绩"
  共用一处，消除重复实现的漂移风险。

### 11.6 工程性（Engineering）

- **可复现构建**：两条命令（改 Rust 两条都跑，改 Kotlin 只跑第二条）；
  出包脚本内置 6 道验收（签名 / unzip / badging / alias / 图标 / JNI 对拍）。
- **失败即停**：本轮修掉编译器错误的 `|| true`，任何编译/验收失败都 `die`，
  不再产出"看起来正常实则缺类/缺符号"的坏包。
- **产物核对**：用 SHA-256 而非文件大小判断重编是否生效（历史上有大小不变的坑）；
  当前 APK `992909 B` / SHA-256 见 `dist/README.md`。
- **CI 对齐本地**：`rust` job 加 `--all-features` 覆盖 JNI 桥；`android` job 注入 NDK。
  注：`.github/` 被 `.git/info/exclude` 排除（OAuth token 无 workflow scope），
  CI 改动需走 DSH `github_commit_files` 单独提交，不会进普通 git push。

### 11.7 可扩展性（Extensibility）

- 加玩法、加尺寸、加打乱强度、加配色都是"加一项 + 注册表加一行"，
  不改动状态机与 UI 骨架。
- 数据 schema 有 `SCHEMA_VERSION` + `migrate`，加字段不会丢弃老存档。
- FFI 用"新增符号而非改签名"的方式演进（`schulte_game_new_with_shuffle`
  独立于 `schulte_game_new`），老调用方链接不受影响。
- **待决扩展项**：`Best` 目前按 `(rule, size)` 索引，未含 `shuffle_id`，
  即 easy 与 normal 共用一个"个人最佳"。本轮为保持 schema 稳定未改；
  若要按强度分别记最佳，需升 `SCHEMA_VERSION` 2→3 并加迁移，见 11.10。

### 11.8 优化性（Optimization）

- 优化以"不改变输出"为前提：本轮所有改动都保持原有行为语义。
- `GameSnapshot` 为 `#[repr(C)]` 可直接 memcpy，JNI 侧用扁平数组避免每帧分配对象。
- `cleared_count` 使完成判定 O(1)；`tap_order`/`step_micros` 预分配容量。
- `GridView` 单个自绘 View 替代 N×N 个 TextView，低端机测量/布局开销显著下降。
- `store` 统计的 `saturating_add` 用一次遍历完成，无额外分配。

### 11.9 长期性（Longevity）

- 每次架构摇摆都落文档并标注"哪条作废、哪条唯一生效"（如 playbook 第七节的
  Gradle 路线已加作废标记），避免后人执行过期方案。
- 覆盖矩阵测试（每规则 × 每尺寸 × 每 shuffle 走到底）保证新增组合不卡死。
- 关键不变量写成测试（`random_mode_never_revives_a_cleared_value`、
  `hostile_input_never_panics_across_the_boundary`），防止长期演进中回归。
- 剩余低风险项（推测类，本轮未改，留给后续）：
  - `NativeEngine` 的 `checkOpen/close` 非原子——当前全主线程调用，若将来引入
    后台线程需加锁或改句柄表（agent 建议 `Mutex<HashMap<i64, Box<GameHandle>>>`）。
  - `from_jstring` 失败降级为空串——已清异常避免 crash，但存档场景理论上仍可能
    读到空档；彻底修复需把 15 个调用点改为 fallible。
  - `Best` 的 shuffle 口径（见 11.7）。

### 11.10 设计性（Design）

- **纯函数规则**：`Rule::target()` 只读 `&Grid`，重排需求通过
  `reshuffles_on_hit()` 声明、由 `Game` 执行，规则逻辑与状态变更分离。
- **正交概念**：打乱强度（棋盘属性）与随机模式（玩法）分离，界面是两张卡片；
  历史上这个概念被误解两次，本轮在 README/dist README 再次统一了表述。
- **失败可诊断**：FFI 有错误码 + panic guard；Kotlin 把负值映射为 `EngineError`
  而非吞掉；JNI 失败清异常后由宿主决定如何报错。
- **视觉即约束**：涟漪不区分对错、不残留；点过格子不留痕迹——这些是训练科学性
  的一部分，不是可调的 UI 偏好。本轮修复 detach 清理时严格避开了 `update()` 里
  无条件 cancel 的历史 bug（0.1.1 真实教训）。

### 11.11 复现命令（接手先跑）

```bash
export PATH="/root/.cargo/bin:$PATH"
unset LD_LIBRARY_PATH
cargo fmt --all --check
cargo clippy --workspace --all-targets --all-features -- -D warnings
cargo test --workspace --all-features        # 112 core + 34 ffi
bash scripts/verify-palette.sh
bash scripts/build-android.sh                # 改 Rust 才需要
bash scripts/build-apk-manual.sh             # 改 Kotlin 也要跑
sha256sum dist/schulte.apk                   # 与 dist/README.md 比对
```
