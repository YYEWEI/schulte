package com.example.schulte.app

import android.app.Activity
import com.example.schulte.data.ResultRepository
import com.example.schulte.data.ThemeStore
import com.example.schulte.feedback.FeedbackController
import com.example.schulte.ui.Md2Palette
import com.example.schulte.ui.Ui

/**
 * 各界面共享的依赖。
 *
 * 单独抽出来是为了让每个 screen 文件只依赖"它真正需要的东西"，而不是整个
 * Activity。屏幕代码因此可以在不启动 Activity 的情况下被阅读和审查，
 * 也让 MainActivity 只负责导航与生命周期。
 */
class AppHost(
    val activity: Activity,
    val ui: Ui,
    val palette: Md2Palette,
    val repo: ResultRepository,
    val theme: ThemeStore,
    val feedback: FeedbackController,
) {
    fun dp(v: Float): Float = ui.dp(v)
    fun dpi(v: Float): Int = ui.dpi(v)
}
