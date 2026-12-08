package com.example.schulte

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.example.schulte.app.AppHost
import com.example.schulte.app.Exporter
import com.example.schulte.app.IconSwitcher
import com.example.schulte.app.RunResult
import com.example.schulte.data.ResultRepository
import com.example.schulte.data.ThemeStore
import com.example.schulte.engine.NativeEngine
import com.example.schulte.engine.RuleIds
import com.example.schulte.engine.ShuffleIds
import com.example.schulte.feedback.FeedbackController
import com.example.schulte.ui.Md2Palette
import com.example.schulte.ui.ThemeApplier
import com.example.schulte.ui.Ui
import com.example.schulte.ui.screen.GameScreen
import com.example.schulte.ui.screen.HistoryScreen
import com.example.schulte.ui.screen.HomeScreen
import com.example.schulte.ui.screen.ResultScreen
import com.example.schulte.ui.screen.ThemeScreen

/**
 * 单 Activity 应用，界面全部用代码构建。
 *
 * 不用 XML 布局是刻意的：本机的 aapt2 是 Termux 提供的 aarch64 版，资源链路
 * 能跑但很脆；把布局、文案、颜色放进 Kotlin 后，出包只剩
 * 「kotlinc → d8 → aapt2 链接清单与图标」，没有布局资源编译环节。
 * 代价是布局代码略长，换来的是编译期类型安全和一处定义、处处一致。
 *
 * 本类只做三件事：持有依赖、做页面路由、管引擎生命周期。具体界面在
 * `ui/screen/` 下，各自独立。
 */
class MainActivity : Activity() {

    private lateinit var repo: ResultRepository
    private lateinit var themeStore: ThemeStore
    private lateinit var feedback: FeedbackController
    private lateinit var root: FrameLayout

    private lateinit var ui: Ui
    private lateinit var palette: Md2Palette
    private lateinit var host: AppHost

    private var engine: NativeEngine? = null
    private var gameScreen: GameScreen? = null

    private var currentSize = 5
    private var currentRule = RuleIds.ASCENDING
    // 打乱强度跟着设置走：重启后应当还是上次选的那个。
    // 存进去的 id 可能来自更早的版本（或手改的 prefs），所以要过一遍白名单，
    // 不认识就退回普通，绝不让一个坏值传到引擎。
    private var currentShuffle: String = ShuffleIds.NORMAL

    /** 等待用户选好保存位置后写入的 CSV。 */
    private var pendingExport: String? = null

    /** 当前页面，用于返回键与重绘。 */
    private sealed interface Route {
        data object Home : Route
        data object Theme : Route
        data object History : Route
        data class Game(val size: Int, val ruleId: String) : Route
        data class Result(val result: RunResult) : Route
    }

    private var route: Route = Route.Home

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        repo = ResultRepository(this)
        themeStore = ThemeStore(this)
        feedback = FeedbackController(this).apply {
            soundEnabled = themeStore.soundEnabled
            hapticsEnabled = themeStore.hapticsEnabled
            prepare()
        }

        rebuildTheme()

        root = FrameLayout(this)
        root.setBackgroundColor(palette.background)
        setContentView(root)
        ThemeApplier.applySystemBars(this, palette)

        // 震动走 Vibrator 失败时，退回系统轻触反馈（部分 ROM 只放行后者）。
        feedback.fallbackView = window.decorView

        // 启动时同步图标：选过就用自己的，没选过才跟随主色。
        syncIcon()
        currentShuffle = themeStore.shuffle.let {
            if (it in ShuffleIds.ALL) it else ShuffleIds.NORMAL
        }

        navigate(Route.Home)
    }

    // --- 主题 -----------------------------------------------------------------

    private fun rebuildTheme() {
        palette = themeStore.spec.palette()
        ui = Ui(this, palette)
        host = AppHost(this, ui, palette, repo, themeStore, feedback)
        if (::root.isInitialized) {
            root.setBackgroundColor(palette.background)
            ThemeApplier.applySystemBars(this, palette)
        }
    }

    /** 保存主题并原地重绘当前页。 */
    private fun applySpec(spec: com.example.schulte.ui.ThemeSpec) {
        themeStore.spec = spec
        rebuildTheme()
        // 图标只在用户没有单独指定过时才跟随主色。
        // 之前这里无条件调 IconSwitcher.apply(seed)，等于每次改主色都把用户
        // 选好的图标覆盖掉——这就是"不能界面一个颜色、图标另一个颜色"的根因。
        syncIcon()
        // 重绘当前路由（主题页会重建自身，其它页也一并跟随）。
        navigate(route)
    }

    /**
     * 把桌面图标同步到"该用的那个"。
     *
     * 用户显式选过就尊重那个选择；没选过才跟随主色。所有会改动图标的地方都走
     * 这一个入口，避免两处逻辑各调一次、顺序不同导致结果不一致。
     */
    private fun syncIcon() {
        val chosen = themeStore.iconPreset
        if (chosen != null) {
            IconSwitcher.applyPreset(this, chosen)
        } else {
            IconSwitcher.apply(this, themeStore.spec.seed)
        }
    }

    /** 用户单独指定了图标（传 null = 回到跟随主色）。 */
    private fun applyIconPreset(preset: com.example.schulte.ui.ThemePreset?) {
        themeStore.iconPreset = preset
        syncIcon()
        navigate(route)
    }

    // --- 路由 -----------------------------------------------------------------

    /**
     * 上一次渲染的滚动位置，按路由类型记。
     *
     * 点尺寸/模式都会重建首页（`navigate(Route.Home)`），整棵视图换掉之后
     * ScrollView 自然回到顶部——用户点一下"6×6"，页面就跳回最上面，得重新
     * 往下滚才能看到自己刚才点的东西。这里在重建前记下位置，重建后还原。
     */
    private var savedScrollY: Int = 0
    private var savedScrollRoute: String? = null

    private fun routeKey(r: Route): String = r::class.java.simpleName

    private fun rememberScroll() {
        val scroller = (root.getChildAt(0) as? android.view.ViewGroup)
            ?.getChildAt(0) as? android.widget.ScrollView
        if (scroller != null) {
            savedScrollY = scroller.scrollY
            savedScrollRoute = route?.let { routeKey(it) }
        }
    }

    private fun restoreScroll(newRoute: Route, view: View) {
        val scroller = (view as? android.widget.ScrollView)
            ?: ((view as? android.view.ViewGroup)?.getChildAt(0)
                as? android.widget.ScrollView)
            ?: return
        if (savedScrollRoute != routeKey(newRoute) || savedScrollY <= 0) return
        scroller.post { scroller.scrollTo(0, savedScrollY) }
    }

    private fun navigate(next: Route) {
        rememberScroll()
        // 离开对局页时停表、释放引擎。判据只看当前是不是 Game——"重来"和
        // "再来一局"都是 Game→Game，旧 ticker 与旧 native handle 必须一并
        // 清理，否则幽灵计时器会每 100ms 永久轮询，旧句柄永不释放。
        // 新引擎在下面的 Route.Game 分支里创建，顺序是先清理后创建。
        if (route is Route.Game) {
            gameScreen?.stop()
            gameScreen = null
            engine?.close()
            engine = null
        }
        route = next

        val view = when (next) {
            is Route.Home -> HomeScreen.build(
                host = host,
                size = currentSize,
                ruleId = currentRule,
                shuffle = currentShuffle,
                onSize = { currentSize = it; navigate(Route.Home) },
                onRule = { currentRule = it; navigate(Route.Home) },
                onShuffle = {
                    currentShuffle = if (it in ShuffleIds.ALL) it else ShuffleIds.NORMAL
                    themeStore.shuffle = currentShuffle
                    navigate(Route.Home)
                },
                onStart = { navigate(Route.Game(currentSize, currentRule)) },
                onTheme = { navigate(Route.Theme) },
                onHistory = { navigate(Route.History) },
            )

            is Route.History -> HistoryScreen.build(
                host = host,
                onBack = { navigate(Route.Home) },
                onImport = { requestImport() },
            )

            is Route.Theme -> ThemeScreen.build(
                host = host,
                spec = themeStore.spec,
                selectedIcon = themeStore.iconPreset,
                onSpec = { applySpec(it) },
                onIconPreset = { applyIconPreset(it) },
                onBack = { navigate(Route.Home) },
            )

            is Route.Game -> {
                val eng = NativeEngine.create(next.size, next.ruleId, shuffle = currentShuffle)
                engine = eng
                GameScreen(
                    host = host,
                    engine = eng,
                    size = next.size,
                    ruleId = next.ruleId,
                    countdownEnabled = themeStore.countdownEnabled,
                    tapAnimationEnabled = themeStore.tapAnimationEnabled,
                    onFinished = { snap ->
                        finishRun(eng, snap, next.size, next.ruleId, currentShuffle)
                    },
                    // 重来 = 同一尺寸同一模式重开一局，会重新走一遍开局遮挡。
                    onRestart = { navigate(Route.Game(next.size, next.ruleId)) },
                    onQuit = { navigate(Route.Home) },
                ).also { gameScreen = it }.build()
            }

            is Route.Result -> ResultScreen.build(
                host = host,
                result = next.result,
                onAgain = { navigate(Route.Game(next.result.size, next.result.ruleId)) },
                onHome = { navigate(Route.Home) },
                onShare = {
                    Exporter.share(
                        this,
                        "我的舒尔特成绩",
                        ResultScreen.shareText(next.result),
                    )
                },
                onExport = { requestExport() },
                onHistory = { navigate(Route.History) },
            )
        }

        root.removeAllViews()
        root.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        restoreScroll(next, view)
    }

    // --- 结算 -----------------------------------------------------------------

    private fun finishRun(
        eng: NativeEngine,
        snap: NativeEngine.Snapshot,
        size: Int,
        ruleId: String,
        shuffleId: String,
    ) {
        // 先把"本局之前的最佳"取出来，再落盘——落盘之后查到的就是含本局的值，
        // 没法用来做对比。
        val previousBest = repo.bestMicros(ruleId, size)

        val steps = eng.steps()
        val tapOrder = eng.tapOrder()
        val board = eng.board()

        val outcome = repo.recordRun(eng)
        val today = repo.todayStats(ruleId, size, shuffleId)

        val result = RunResult(
            size = size,
            ruleId = ruleId,
            elapsedMicros = snap.elapsedMicros,
            errors = snap.errors,
            steps = steps,
            tapOrder = tapOrder,
            boardValues = board.values,
            hiddenFlags = board.hidden,
            isNewBest = outcome.isNewBest,
            previousBest = previousBest,
            today = today,
        )

        navigate(Route.Result(result))
    }

    // --- 导出 -----------------------------------------------------------------

    /**
     * 让用户选保存位置并写入 CSV。
     *
     * 先把内容算好存到 [pendingExport]，因为 `ACTION_CREATE_DOCUMENT` 会先离开
     * 应用；回来时对局数据可能已经不在内存里了。
     */
    private fun requestExport() {
        val csv = repo.exportCsv()
        if (csv.isBlank() || repo.historyCount() == 0) {
            Toast.makeText(this, "还没有成绩可以导出", Toast.LENGTH_SHORT).show()
            return
        }
        pendingExport = csv
        Exporter.createDocument(
            this,
            Exporter.defaultFileName("schulte", "csv"),
            "text/csv",
        )
    }

    /**
     * 拉起系统文件选择器导入 CSV。
     *
     * 导入的是"成绩记录"，所以入口放在历史页——那里才是用户想补数据的场景。
     * 走 SAF，不需要任何存储权限。
     */
    private fun requestImport() {
        Exporter.openDocument(this)
    }

    /** 把选中的文件读出来交给引擎合并，然后如实汇报结果。 */
    private fun handleImport(uri: android.net.Uri) {
        val text = Exporter.readTextFromUri(this, uri)
        if (text == null) {
            Toast.makeText(this, "读不了这个文件", Toast.LENGTH_SHORT).show()
            return
        }
        if (text.isBlank()) {
            Toast.makeText(this, "文件是空的", Toast.LENGTH_SHORT).show()
            return
        }
        val outcome = try {
            repo.importCsv(text)
        } catch (e: Exception) {
            Toast.makeText(this, "导入失败", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, outcome.describe(), Toast.LENGTH_LONG).show()
        // 重绘历史页，让刚导入的记录立刻出现。
        if (route is Route.History) navigate(Route.History)
    }

    @Deprecated("API 33+ 建议用 ActivityResultContracts；这里为 minSdk 26 保留。")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            Exporter.REQUEST_CREATE_DOCUMENT -> {
                val payload = pendingExport
                pendingExport = null
                if (resultCode != RESULT_OK || payload == null) return

                val uri = data?.data ?: return
                val ok = Exporter.writeToUri(this, uri, payload)
                Toast.makeText(
                    this,
                    if (ok) "成绩已导出" else "导出失败",
                    Toast.LENGTH_SHORT,
                ).show()
            }

            Exporter.REQUEST_OPEN_DOCUMENT -> {
                if (resultCode != RESULT_OK) return
                val uri = data?.data ?: return
                handleImport(uri)
            }
        }
    }

    // --- 生命周期 -------------------------------------------------------------

    // API 26..32 只有 onBackPressed；API 33+ 才有 OnBackPressedDispatcher。
    // 为兼容 minSdk 26 继续覆写，显式标注弃用而不是假装它不存在。
    @Deprecated("API 33+ 应改用 OnBackPressedDispatcher；这里为 minSdk 26 保留。")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when (route) {
            is Route.Home -> super.onBackPressed()
            else -> navigate(Route.Home)
        }
    }

    override fun onDestroy() {
        gameScreen?.stop()
        gameScreen = null
        engine?.close()
        engine = null
        feedback.release()
        super.onDestroy()
    }
}
