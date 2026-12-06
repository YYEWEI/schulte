package com.example.schulte.feedback

import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * 运行期合成提示音。
 *
 * 为什么不用 res/raw 里的 .wav：那需要往 APK 里塞二进制资源，而这里要的只是
 * 三声极短的提示音。用代码合成有几个好处——
 *  * 零资源文件，出包链路不需要处理音频资源；
 *  * 想调音高/时长改一个常量即可，不用重新找素材；
 *  * 体积是几百字节的代码，而不是几十 KB 的采样。
 *
 * 输出是标准 44.1kHz / 16bit / 单声道 WAV，[FeedbackController] 写进缓存目录后
 * 交给 SoundPool 播放（SoundPool 只接受文件/资源，不直接吃 PCM）。
 */
object ToneSynth {

    private const val SAMPLE_RATE = 44100

    /** 一段音符。 */
    private data class Note(
        val freqHz: Double,
        val durationMs: Int,
        val amplitude: Double,
        /** 谐波倍频，给音色加一点厚度。 */
        val harmonic: Double = 2.0,
        val harmonicMix: Double = 0.25,
    )

    /** 正确点击：短促、偏高、干净。 */
    fun correct(): ByteArray = render(
        listOf(Note(1046.5, 38, 0.30, harmonicMix = 0.15)), // C6
    )

    /** 错误点击：低、略长、带一点方波的粗糙感。 */
    fun wrong(): ByteArray = render(
        listOf(Note(196.0, 110, 0.34, harmonic = 3.0, harmonicMix = 0.45)), // G3
    )

    /** 完成：三音上行琶音。 */
    fun finish(): ByteArray = render(
        listOf(
            Note(523.25, 90, 0.26), // C5
            Note(659.25, 90, 0.26), // E5
            Note(783.99, 150, 0.28), // G5
        ),
    )

    /** 界面按钮：极轻的一下，不抢戏。 */
    fun uiClick(): ByteArray = render(
        listOf(Note(1568.0, 22, 0.16, harmonicMix = 0.10)), // G6
    )

    /**
     * 把音符序列渲染成 WAV 字节。
     *
     * 包络用指数衰减而不是线性淡出：线性淡出听起来像被"掐断"，指数衰减更接近
     * 真实的敲击声。起音加 2ms 的线性淡入，避免波形从非零值突然开始产生爆音。
     */
    private fun render(notes: List<Note>): ByteArray {
        val totalSamples = notes.sumOf { it.durationMs * SAMPLE_RATE / 1000 }
        val pcm = ShortArray(totalSamples)

        var offset = 0
        for (note in notes) {
            val count = note.durationMs * SAMPLE_RATE / 1000
            val attackSamples = (SAMPLE_RATE * 2 / 1000).coerceAtLeast(1)
            for (i in 0 until count) {
                val t = i.toDouble() / SAMPLE_RATE
                val phase = 2.0 * PI * note.freqHz * t
                val wave = sin(phase) + note.harmonicMix * sin(phase * note.harmonic)
                // 归一化，避免谐波叠加后超过 1.0 削波。
                val norm = wave / (1.0 + note.harmonicMix)

                val attack = if (i < attackSamples) i.toDouble() / attackSamples else 1.0
                // 衰减到 5% 而不是 0，尾巴不会突然消失。
                val decay = exp(-5.0 * i / count)
                val sample = norm * note.amplitude * attack * decay
                pcm[offset + i] = (sample.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort()
            }
            offset += count
        }

        return toWav(pcm)
    }

    /** 16-bit 单声道 PCM → 带 44 字节头的 WAV。 */
    private fun toWav(pcm: ShortArray): ByteArray {
        val dataBytes = pcm.size * 2
        val out = ByteArrayOutputStream(44 + dataBytes)

        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun writeInt(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeShort(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        writeAscii("RIFF")
        writeInt(36 + dataBytes)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeInt(16) // fmt chunk size
        writeShort(1) // PCM
        writeShort(1) // mono
        writeInt(SAMPLE_RATE)
        writeInt(SAMPLE_RATE * 2) // byte rate
        writeShort(2) // block align
        writeShort(16) // bits per sample
        writeAscii("data")
        writeInt(dataBytes)

        for (s in pcm) writeShort(s.toInt())

        return out.toByteArray()
    }
}
