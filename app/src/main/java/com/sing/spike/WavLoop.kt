package com.sing.spike

import android.media.MediaPlayer
import java.io.File

/**
 * 调试用 wav 循环播放器（app 级单例——跨 Activity 导航持续播放）。
 *
 * 用途: Pixel 自放自收的合成「人声」测试载体（T0 实测方法沿用）——
 * CPU A/B 实测与 M0/M2 全流程自动化验证都用它; 顺手当麦克风自检音源。
 * Caesar 日常使用不需要它（真唱即可）。
 */
object WavLoop {
    private var player: MediaPlayer? = null

    val playing: Boolean get() = player?.isPlaying == true

    /** @return 正在播放的文件名, 无 wav 或失败返回 null */
    fun toggle(dir: File? = null): String? {
        player?.let {
            try { it.stop(); it.release() } catch (_: Exception) {}
            player = null
            android.util.Log.i(PitchEngine.TAG, "EV,wav_off,${System.nanoTime()}")
            return null
        }
        val d = dir ?: return null
        val wavs = d.listFiles { f -> f.isFile && f.name.endsWith(".wav") }?.sortedBy { it.name }
            ?: return null
        if (wavs.isEmpty()) return null
        return try {
            val mp = MediaPlayer()
            mp.setDataSource(wavs[0].absolutePath)
            mp.isLooping = true
            mp.prepare()
            mp.start()
            player = mp
            android.util.Log.i(PitchEngine.TAG, "EV,wav_on,${System.nanoTime()},${wavs[0].name}")
            wavs[0].name.removeSuffix(".wav")
        } catch (e: Exception) {
            android.util.Log.w(PitchEngine.TAG, "EV,wav_error,${System.nanoTime()},$e")
            null
        }
    }

    fun stop() {
        player?.let {
            try { it.stop(); it.release() } catch (_: Exception) {}
        }
        player = null
    }
}
