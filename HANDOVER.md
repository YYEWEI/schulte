# 舒尔特方格 · 交接报告

> 交接时间：2026-12-07 · 版本 0.1.2（versionCode 10）
> 源码位置：`/root/share/dsh/schulte`（宿主侧 `/storage/emulated/0/dsh/schulte`）
> 产物：`dist/schulte.apk`

---

## 1. 一句话概括

Android 舒尔特方格训练器，**游戏逻辑全在 Rust**，Kotlin 只负责画界面。
界面代码写出来的（没有 Compose、没有 XML 布局），出包走**手写的 aapt2 + kotlinc + d8 链路**，
不依赖 Gradle。完全离线，唯一权限是 `VIBRATE`。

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
│   ├── jniLibs/arm64-v8a/libschulte_ffi.so
│   └── res/                    9 套图标 + 7 个矢量图标
├── scripts/
│   ├── build-android.sh        交叉编译 Rust → .so
│   ├── build-apk-manual.sh     手工出包（aapt2/kotlinc/d8/apksigner）
│   └── verify-palette.sh       配色对比度校验
├── tools/palette-check/        配色校验的 Kotlin 程序
├── dist/                       APK + 说明
└── docs/                       打包流程记录
```

**已删除**：`android/*.gradle.kts`、`gradle/wrapper`、`gradle.properties`、
`local.properties`、`proguard-rules.pro`、`.kotlin/`。
理由：出包链路完全不走 Gradle，这些文件里的版本号还停在 0.4.0，
留着只会让人以为还有第二条构建路径。备份在 `/tmp/schulte-removed/`。

---

## 3. 构建

### 3.1 环境前提（踩过的坑，务必照做）

| 事项 | 正确做法 |
|---|---|
| cargo | **必须** `export PATH="/root/.cargo/bin:$PATH"`。`/usr/bin/cargo` 没有 android target |
| LD_LIBRARY_PATH | **绝对不要 export**。`/root/bin/aapt2` 是包装脚本，自己设这个变量；外部设错会让它报 `invalid ELF header`，表现为"缺少 drawable"的假故障 |
| NDK | `/root/android-ndk-r28c` |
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

当前 6 种：

| id | 名称 | 行为 |
|---|---|---|
| `asc` | 升序 | 1 → N |
| `desc` | 降序 | N → 1 |
| `alt` | 交替 | 1 → N → 2 → N-1，两头夹 |
| `hidden` | 隐藏 | 升序，点过的格子清空 |
| `blind` | 盲点 | 倒计时期间可见，**开始后全部隐藏**，靠记忆 |
| `random` | 随机 | **每点对一个就重排棋盘**，正序找 |
| `random_desc` | 随机倒序 | 同上，倒序找 |

### 4.3 盲点的语义（本次修正）

以前是**从第一帧就隐藏**，玩家没有东西可记，这个模式等于没意义。
现在是：`Ready` 阶段（倒计时中）正常显示，`begin()` 之后才隐藏。
见 `Game::is_hidden`——判据是 `phase != Phase::Ready`。

### 4.4 随机模式（本次重做）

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

### 4.6 统计必须按模式+尺寸+强度分组

"简单打乱"和"普通打乱"难度不同，混在一起取平均没有意义。
`Record::shuffle_id` 记录本局强度，`Store::stats_for(rule, size, shuffle, …)`
据此过滤。旧记录没有这个字段，强度为空时**计入每一组**而不是被丢弃——
它们是真实成绩，藏起来会让历史看起来比实际短。

### 4.7 点击涟漪

`GridView` 是自绘的，所以涟漪也在里面画：`playRipple()` 起一个 220ms 的
`ValueAnimator`，`drawRipple()` 画一个从格子中心扩散并淡出的圆。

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

开关在 `ThemeStore.tapAnimationEnabled`（默认开），首页「点击动画」卡片可关。

颜色是**无色**的：不用主色，取格子底色 `cellIdle` 只改明度（亮色主题压暗
7%、暗色主题提亮 10%）。早先用主色实心圆，视觉上像刷了块彩色，用户明确否掉了。

### 4.8 配色

`Md2Palette.fromSeed(seed, dark)` 从一个种子色推出全部 11 个角色
（primary / surface / onSurface / cellIdle / cellCover …）。
9 个预设，含蓝色系——蓝色必须保留，因为 `IconSwitcher` 要枚举并禁用全部 9 个 alias。

所有字号只在 `ui/Type.kt` 定义，界面里不许写裸数字。

### 4.9 桌面图标

Android 不能在运行时换图标资源，标准做法是预声明 9 个 `activity-alias`，
用 `PackageManager.setComponentEnabledSetting` 只启用一个。

**图标和界面配色是独立的**：`ThemeStore.iconPreset` 为 `null` 时跟随主色，
一旦用户显式选过就固定下来，改主色不再动它。
所有改图标的地方都走 `MainActivity.syncIcon()` 这一个入口。

> 历史教训：曾经每次 `applySpec` 都无条件调 `IconSwitcher.apply(seed)`，
> 等于把用户选好的图标覆盖掉，表现为"不能界面一个颜色、图标另一个颜色"。

### 4.10 开局遮挡

两种模式**都有**遮挡和 3 秒倒计时，差别只在能不能点穿：

- 强制（开）：倒计时期间点格子/空白/计时条都不开局，必须等走完。
- 不强制（关）：点一下遮挡就跳过倒计时立刻开始。

倒计时是 `ui/CountdownRing`，**长在左上角计时条里**（24dp 小环 + 秒数），
不在棋盘上另浮一层。倒计时结束隐藏环、显示秒表图标，同一位置无缝换装。

> 历史教训：这个组件换了四版。①白字直接画在棋盘上，格子缝是浅色背景，
> 白字几乎不可见，只剩一根细线；②实心色块加数字，看不出还剩多久；
> ③棋盘中央的大环，好看但压着数字；④现在的小环进计时条，位置天然合理。

---

## 5. 数据与存储

- 历史记录：Rust `store.rs` 序列化成 JSON，`SharedPreferences` 存字符串。
  `MAX_HISTORY = 50`，超出丢弃最旧的。
- 支持 CSV 导入（`Store::import_csv`），按列名匹配、按内容去重，
  返回 `ImportSummary { rows, imported, duplicates, skipped, dropped }`。
- 偏好：`ThemeStore`，键名见文件底部常量。

---

## 6. 测试

```bash
export PATH="/root/.cargo/bin:$PATH"
cargo test --workspace        # 107 core + 32 ffi
bash scripts/verify-palette.sh  # 配色对比度
```

`game.rs` 里有一个覆盖矩阵测试：**每种规则 × 每个尺寸 × 每种打乱**全部走到底，
保证不存在"某个组合卡死"。

---

## 7. 已知限制

- **只有 arm64-v8a**。要支持 32 位得加 target 并改 `build-android.sh`。
- **无 adb**。设备交互走手机通道，无障碍服务断开时只能靠用户截图确认。
  改完界面**必须**让用户看一眼，不要凭代码判断"应该没问题"。
- **图标受平台限制**：只能映射到 9 个预置色，不能按任意色值生成。
- `pm install` 在本机受限（SELinux 拒绝读 fuse），装包请让用户手动装。

---

## 8. 本次改动清单（0.6.0）

1. 随机模式重做为 `RuleIds.RANDOM` / `RANDOM_DESCENDING`：每点对一个就重排棋盘。
2. 盲点改为**倒计时可见、开始后隐藏**。
3. 倒计时 `CountdownRing` 移进左上角计时条，去掉全部中文提示。
4. 网格尺寸收进 `SizePicker` 组件。
5. 随机模式（打乱）收进 `ShufflePicker` 组件。
6. 首页移除历史卡片与导出按钮，只留右上角图标入口。
7. 桌面图标可独立于界面配色单独指定。
8. 统计按 (模式+尺寸+打乱强度) 分组；CSV 增加 `shuffleId` 列。
9. 删除 Gradle 残留文件。

---

## 9. 接手建议

1. **先跑一遍测试和出包**，确认环境是通的，再动代码。
2. **改界面一定要让用户看截图确认**，这个项目的视觉问题全是靠截图发现的。
3. 加新玩法就照 `Random` 的样子写：实现 `target()`，注册 id，加测试。
4. 改 Rust 记得**两条构建命令都要跑**。
