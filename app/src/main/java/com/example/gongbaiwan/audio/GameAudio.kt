package com.example.gongbaiwan.audio

import android.content.Context
import android.media.MediaPlayer
import android.util.Log

/**
 * 音频管理：背景音乐 + 一次性音效 + 可循环的持续音（呼噜、低鸣、咀嚼）。
 *
 * 素材都在 assets/audio 下（程序化合成的 WAV），第一次播放时复制到缓存目录再播，
 * 避免 AAPT 压缩 WAV 导致 openFd 失败。
 *
 * 不同的互动动作配不同的音效：
 * - 摸头：呼噜（purr）+ 偶尔的 chuff 鼻息
 * - 摸背 / 摸屁股：低频低鸣（hum）
 * - 抓肉 / 抛肉 / 肉落地：chime / 风声 / 闷响
 * - 吃肉：咀嚼循环，吃完舔嘴
 * - 地面走动：爪子落地声
 */
class GameAudio(private val context: Context?) {

    private var bgm: MediaPlayer? = null
    private val oneShots = mutableMapOf<String, MediaPlayer>()
    private val loops = mutableMapOf<String, MediaPlayer>()

    /** 上一个抚摸互动音效开始播放的时间，用于连续触摸时节流 */
    private var lastPetCueStartMs = 0L

    fun startBgm() {
        if (bgm != null) return
        val player = create(BGM, loop = true, volume = 0.28f) ?: return
        runCatching { player.start() }
        bgm = player
    }

    // ---------------- 一次性音效 ----------------

    fun playChime() = playOnce(UI_CHIME, 0.5f)

    fun playChuff() = playOnce(TIGER_CHUFF, 0.75f)

    fun playChirp() = playOnce(TIGER_CHIRP, 0.6f)

    fun playGrowl() = playOnce(TIGER_GROWL, 0.6f)

    fun playLick() = playOnce(TIGER_LICK, 0.7f)

    fun playStep() = playOnce(PAW_STEP, 0.35f)

    fun playThrow() = playOnce(MEAT_THROW, 0.7f)

    fun playLand() = playOnce(MEAT_LAND, 0.8f)

    // ---------------- 互动音效（6 种，摸老虎时轮流用） ----------------

    /** 0 呼噜 1 鼻息 2 短喵 3 低吼 4 哈气 5 舔嘴 */
    fun playPetSound(index: Int) {
        val asset = PET_SOUNDS[((index % PET_SOUNDS.size) + PET_SOUNDS.size) % PET_SOUNDS.size]
        playOnce(asset, 0.75f)
    }

    /** 每次摸到随手挑一个，听感不重复 */
    fun playRandomPetSound() = playPetSound(RANDOM.nextInt(PET_SOUNDS.size))

    /**
     * 连续抚摸时的音效入口（带节流）。
     * 手一直放在老虎身上时互动判定会高频触发，这里保证：
     * 1）上一个抚摸音效还在播 → 不再叠加新音效；
     * 2）距上一个抚摸音效开始不足 [PET_CUE_MIN_GAP_MS] → 不再放。
     * 于是听感是「来一遍，安静几秒，再来第二遍」，而不是一堆开头叠在一起。
     */
    fun playPetCue(index: Int, minGapMs: Long = PET_CUE_MIN_GAP_MS) {
        val now = System.currentTimeMillis()
        if (PET_SOUNDS.any { oneShots[it]?.isPlaying == true }) return
        if (now - lastPetCueStartMs < minGapMs) return
        lastPetCueStartMs = now
        playPetSound(index)
    }

    /** 随机版本的节流抚摸音效 */
    fun playRandomPetCue(minGapMs: Long = PET_CUE_MIN_GAP_MS) {
        playPetCue(RANDOM.nextInt(PET_SOUNDS.size), minGapMs)
    }

    // ---------------- 循环音效 ----------------

    fun startPurr() = startLoop(TIGER_PURR, 0.32f)

    fun stopPurr() = stopLoop(TIGER_PURR)

    fun startHum() = startLoop(TIGER_HUM, 0.4f)

    fun stopHum() = stopLoop(TIGER_HUM)

    fun startChew() = startLoop(TIGER_CHEW, 0.7f)

    fun stopChew() = stopLoop(TIGER_CHEW)

    private fun startLoop(asset: String, volume: Float) {
        if (loops.containsKey(asset)) return
        val player = create(asset, loop = true, volume = volume) ?: return
        runCatching { player.start() }
        loops[asset] = player
    }

    private fun stopLoop(asset: String) {
        loops.remove(asset)?.let { player ->
            runCatching {
                if (player.isPlaying) player.stop()
                player.release()
            }
        }
    }

    private fun playOnce(asset: String, volume: Float) {
        val player = oneShots[asset] ?: run {
            val created = create(asset, loop = false, volume = volume) ?: return
            oneShots[asset] = created
            created
        }
        runCatching {
            // 同一个音效还在播放时不要 seekTo(0) 把它打回开头：
            // 连续触摸 / 高频触发时这样会一直重复音效开头，听感很乱。
            // 让这一遍自然播完，等下次触发再重新播放。
            if (!player.isPlaying) player.start()
        }
    }

    private fun create(asset: String, loop: Boolean, volume: Float): MediaPlayer? {
        val ctx = context ?: return null
        return runCatching {
            val file = fileFor(asset) ?: return null
            val player = MediaPlayer()
            player.setDataSource(file.absolutePath)
            player.isLooping = loop
            player.setVolume(volume, volume)
            player.prepare()
            player
        }.onFailure {
            Log.w(TAG, "audio $asset failed", it)
        }.getOrNull()
    }

    private fun fileFor(asset: String): java.io.File? {
        val ctx = context ?: return null
        val out = java.io.File(ctx.cacheDir, asset.replace('/', '_'))
        if (out.exists() && out.length() > 0L) return out
        return runCatching {
            ctx.assets.open(asset).use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            }
            out
        }.getOrNull()
    }

    fun stopAll() {
        bgm?.let { runCatching { it.stop(); it.release() } }
        bgm = null
        loops.keys.toList().forEach { stopLoop(it) }
        oneShots.values.forEach { runCatching { it.release() } }
        oneShots.clear()
    }

    companion object {
        private const val TAG = "GongBaiwanAudio"

        private const val BGM = "audio/bgm_christmas.wav"
        private const val TIGER_CHUFF = "audio/tiger_chuff.wav"
        private const val TIGER_CHIRP = "audio/tiger_chirp.wav"
        private const val TIGER_GROWL = "audio/tiger_growl.wav"
        private const val TIGER_HUM = "audio/tiger_hum.wav"
        private const val TIGER_LICK = "audio/tiger_lick.wav"
        private const val TIGER_PURR = "audio/tiger_purr.wav"
        private const val TIGER_CHEW = "audio/tiger_chew.wav"
        private const val PAW_STEP = "audio/paw_step.wav"
        private const val MEAT_THROW = "audio/meat_throw.wav"
        private const val MEAT_LAND = "audio/meat_land.wav"
        private const val UI_CHIME = "audio/ui_chime.wav"

        private val RANDOM = java.util.Random()

        /** 连续抚摸时两段互动音效之间的最小间隔（毫秒） */
        private const val PET_CUE_MIN_GAP_MS = 2600L

        private val PET_SOUNDS = listOf(
            "audio/pet_purr.wav",
            "audio/pet_chuff.wav",
            "audio/pet_meow.wav",
            "audio/pet_growl.wav",
            "audio/pet_hiss.wav",
            "audio/pet_lick.wav",
        )
    }
}
