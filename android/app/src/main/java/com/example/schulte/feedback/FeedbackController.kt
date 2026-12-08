package com.example.schulte.feedback

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import java.io.File

/**
 * 点击反馈的唯一出口：音效 + 震动。
 *
 * 设计要点：
 *  * **不在点击路径上做 I/O**。WAV 在 [prepare] 里一次性生成并加载进 SoundPool，
 *    之后每次点击只是 `play(soundId)`，不会阻塞 UI 线程。
 *  * **不弹任何提示**。点击只给听觉/触觉反馈和格子动画，没有 Toast、没有对话框。
 *  * 音效与震动各自独立开关，都关掉时本类所有方法立即返回。
 *  * 任何一步失败（无振动器、SoundPool 加载失败、缓存目录不可写）都静默降级——
 *    反馈是锦上添花，绝不能因为它让游戏崩掉。
 */
class FeedbackController(context: Context) {

    private val appContext = context.applicationContext

    var soundEnabled: Boolean = true
    var hapticsEnabled: Boolean = true

    /**
     * 震动失败时的兜底视图。
     *
     * 有些 ROM 会拦掉 Vibrator 调用（省电模式、触感总开关关闭），但
     * `performHapticFeedback` 走的是另一条通路，通常还能触发系统的轻触反馈。
     * 两条都不行就真的没有震动可用，此时静默放弃。
     */
    var fallbackView: View? = null

    private var soundPool: SoundPool? = null
    private var correctId = 0
    private var wrongId = 0
    private var finishId = 0
    private var clickId = 0

    /**
     * SoundPool.load 是异步的：没加载完就 play 会静默失败，表现为"开局前几下只有
     * 震动没有声音"。记录已加载完成的 id，play 时跳过尚未就绪的。
     */
    private val loadedIds: MutableSet<Int> = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<Int, Boolean>(),
    )

    private val vibrator: Vibrator? by lazy { resolveVibrator() }

    /**
     * 生成并加载全部音效。可重复调用（幂等），但正常只在 Activity 创建时调一次。
     *
     * 放在这里而不是构造函数里，是为了让调用方能在后台线程调用——首次生成 4 个
     * WAV 大约几毫秒到几十毫秒，放在主线程虽可接受但没必要。
     */
    fun prepare() {
        if (soundPool != null) return
        try {
            val pool = SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
            soundPool = pool
            pool.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0) loadedIds.add(sampleId)
            }

            val dir = File(appContext.cacheDir, "tones").apply { mkdirs() }
            correctId = load(pool, dir, "correct.wav") { ToneSynth.correct() }
            wrongId = load(pool, dir, "wrong.wav") { ToneSynth.wrong() }
            finishId = load(pool, dir, "finish.wav") { ToneSynth.finish() }
            clickId = load(pool, dir, "click.wav") { ToneSynth.uiClick() }
        } catch (_: Exception) {
            soundPool = null
        }
    }

    private fun load(
        pool: SoundPool,
        dir: File,
        name: String,
        generate: () -> ByteArray,
    ): Int = try {
        val f = File(dir, name)
        // 只在缺失时生成：每次启动都重写没必要，而且缓存目录本来就会被系统清理。
        if (!f.exists() || f.length() == 0L) {
            f.writeBytes(generate())
        }
        pool.load(f.absolutePath, 1)
    } catch (_: Exception) {
        0
    }

    // --- 播放 ---------------------------------------------------------------

    /** 点对了。 */
    fun correct() {
        play(correctId)
        // 20ms 而不是 8ms：8ms 在多数线性马达上根本感觉不到，
        // 短到会被系统当作"无意义脉冲"直接吞掉。
        vibrate(20)
    }

    /** 点错了。 */
    fun wrong() {
        play(wrongId)
        vibrate(55)
    }

    /** 一局完成。 */
    fun finish() {
        play(finishId)
        vibratePattern(longArrayOf(0, 30, 80, 45))
    }

    /** 普通界面按钮。 */
    fun uiClick() {
        play(clickId)
    }

    private fun play(soundId: Int) {
        if (!soundEnabled || soundId == 0 || !loadedIds.contains(soundId)) return
        try {
            soundPool?.play(soundId, 1f, 1f, 1, 0, 1f)
        } catch (_: Exception) {
            // 忽略：播放失败不该影响游戏。
        }
    }

    /**
     * 触发一次震动。
     *
     * 用 DEFAULT_AMPLITUDE 而不是自定义振幅：不支持振幅控制的马达会忽略
     * 自定义值，部分 ROM 甚至因此直接不震；默认振幅在所有设备上都有定义。
     */
    private fun vibrate(durationMs: Long) {
        if (!hapticsEnabled) return
        if (!tryVibrate(durationMs)) hapticFallback()
    }

    private fun vibratePattern(pattern: LongArray) {
        if (!hapticsEnabled) return
        val v = vibrator
        if (v != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createWaveform(pattern, -1))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(pattern, -1)
                }
                return
            } catch (_: Exception) {
                // 落到下面的兜底。
            }
        }
        hapticFallback()
    }

    /** 返回是否成功派发了震动。 */
    private fun tryVibrate(durationMs: Long): Boolean {
        val v = vibrator ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(durationMs)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun hapticFallback() {
        try {
            fallbackView?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        } catch (_: Exception) {
            // 两条通路都不可用，放弃。
        }
    }

    private fun resolveVibrator(): Vibrator? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Vibrator::class.java)
        }?.takeIf { it.hasVibrator() }
    } catch (_: Exception) {
        null
    }

    /** 释放 SoundPool。Activity 销毁时必须调用，否则音频句柄泄漏。 */
    fun release() {
        try {
            soundPool?.release()
        } catch (_: Exception) {
        }
        soundPool = null
        loadedIds.clear()
        correctId = 0
        wrongId = 0
        finishId = 0
        clickId = 0
    }
}
