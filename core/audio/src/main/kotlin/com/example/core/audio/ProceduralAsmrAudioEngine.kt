package com.example.core.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Low-latency procedural ASMR sound synthesizer using Android AudioTrack (MODE_STREAM) on a
 * dedicated audio thread. Generates soft marimba/glass chimes from a precomputed wavetable across
 * a fixed 10-voice polyphonic pool with zero allocations during audio mixing.
 */
class ProceduralAsmrAudioEngine(
    val queue: LockFreeCollisionAudioQueue,
    private val sampleRateHz: Int = SAMPLE_RATE_HZ,
    private val maxVoices: Int = AudioPriorityAggregator.DEFAULT_MAX_VOICES
) {
    @Volatile
    var isEnabled: Boolean = true

    @Volatile
    var masterVolume: Float = 0.65f

    private val aggregator = AudioPriorityAggregator(maxVoices = maxVoices)

    // Fixed 10-voice polyphonic synthesizer state (primitive SoA)
    private val voiceActive = BooleanArray(maxVoices)
    private val voicePhase = FloatArray(maxVoices)
    private val voicePhaseInc = FloatArray(maxVoices)
    private val voiceAgeSec = FloatArray(maxVoices)
    private val voiceDecayRate = FloatArray(maxVoices)
    private val voiceAmp = FloatArray(maxVoices)
    private val voiceLeftGain = FloatArray(maxVoices)
    private val voiceRightGain = FloatArray(maxVoices)

    // Precomputed marimba/crystal harmonic wavetable (fundamental + gentle 2nd & 3rd partials)
    private val wavetable = FloatArray(WAVETABLE_SIZE).apply {
        val twoPi = (2.0 * PI).toFloat()
        for (i in indices) {
            val phase = (i.toFloat() / WAVETABLE_SIZE) * twoPi
            val sample = (
                0.78f * sin(phase) +
                    0.16f * sin(phase * 2f) +
                    0.06f * sin(phase * 3f)
                )
            this[i] = sample
        }
    }

    private val blockFrames = BLOCK_FRAMES
    private val pcmBuffer = ShortArray(blockFrames * 2) // Stereo 16-bit PCM

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var paused: Boolean = false

    @Volatile
    private var audioTrack: AudioTrack? = null
    private var audioThread: Thread? = null
    private var nextStealIndex: Int = 0

    @Synchronized
    fun start() {
        if (running) {
            resume()
            return
        }

        paused = false
        running = true

        audioThread = thread(
            start = true,
            isDaemon = true,
            name = "ParticleAsmrAudioThread"
        ) {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            val track = createAndStartTrack()
            if (track != null) {
                audioTrack = track
                try {
                    runSynthesisLoop(track)
                } finally {
                    releaseTrackQuietly(track)
                    if (audioTrack === track) {
                        audioTrack = null
                    }
                }
            }
        }
    }

    private fun createAndStartTrack(): AudioTrack? {
        if (!running) return null
        return runCatching {
            val minBufBytes = AudioTrack.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(blockFrames * 4 * 2)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRateHz)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(minBufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (!running) {
                releaseTrackQuietly(track)
                return null
            }
            if (!paused) {
                track.play()
            }
            track
        }.getOrNull()
    }

    private fun releaseTrackQuietly(track: AudioTrack) {
        runCatching {
            track.pause()
            track.flush()
            track.stop()
        }
        runCatching { track.release() }
    }

    @Synchronized
    fun pause() {
        paused = true
        clearVoices()
        queue.clear()
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
        }
    }

    @Synchronized
    fun resume() {
        if (!running) {
            start()
            return
        }
        paused = false
        aggregator.resetCooldowns()
        runCatching { audioTrack?.play() }
    }

    @Synchronized
    fun release() {
        running = false
        paused = true
        val worker = audioThread
        audioThread = null
        worker?.interrupt()
        runCatching { worker?.join(350L) }

        val track = audioTrack
        audioTrack = null
        if (track != null) {
            releaseTrackQuietly(track)
        }
        clearVoices()
        queue.clear()
    }

    private fun runSynthesisLoop(track: AudioTrack) {
        val blockDt = blockFrames.toFloat() / sampleRateHz.toFloat()
        var wasPaused = paused

        while (running) {
            val isNowPaused = paused || !isEnabled
            if (isNowPaused) {
                wasPaused = true
                aggregator.aggregate(queue, blockDt) // Drain quietly to avoid backlog
                clearVoices()
                try {
                    Thread.sleep(16L)
                } catch (_: InterruptedException) {
                    if (!running) break
                }
                continue
            }

            if (wasPaused) {
                wasPaused = false
                runCatching { track.play() }
            }

            val hitCount = aggregator.aggregate(queue, blockDt)
            for (h in 0 until hitCount) {
                triggerVoice(
                    freqHz = aggregator.topFrequenciesHz[h],
                    gain = aggregator.topGains[h],
                    pan = aggregator.topPans[h]
                )
            }

            mixBlock(masterVolume.coerceIn(0f, 1f))
            val written = track.write(pcmBuffer, 0, pcmBuffer.size, AudioTrack.WRITE_BLOCKING)
            if (written < 0) {
                try {
                    Thread.sleep(10L)
                } catch (_: InterruptedException) {
                    if (!running) break
                }
            }
        }
    }

    private fun triggerVoice(freqHz: Float, gain: Float, pan: Float) {
        var slot = -1
        var quietestAmp = Float.MAX_VALUE
        var quietestSlot = 0

        for (v in 0 until maxVoices) {
            if (!voiceActive[v]) {
                slot = v
                break
            }
            val estLevel = voiceAmp[v] * exp(-voiceAgeSec[v] * voiceDecayRate[v])
            if (estLevel < quietestAmp) {
                quietestAmp = estLevel
                quietestSlot = v
            }
        }

        if (slot < 0) {
            slot = if (quietestAmp < 0.05f) quietestSlot else nextStealIndex++ % maxVoices
        }

        val panNorm = ((pan + 1f) * 0.5f).coerceIn(0f, 1f)
        val angle = panNorm * (PI.toFloat() * 0.5f)
        val amp = (gain * 0.22f).coerceIn(0.015f, 0.28f)

        voiceActive[slot] = true
        voicePhase[slot] = 0f
        voicePhaseInc[slot] = (freqHz * WAVETABLE_SIZE) / sampleRateHz.toFloat()
        voiceAgeSec[slot] = 0f
        voiceDecayRate[slot] = 7.5f + (freqHz / 1760f) * 5.0f
        voiceAmp[slot] = amp
        voiceLeftGain[slot] = kotlin.math.cos(angle)
        voiceRightGain[slot] = kotlin.math.sin(angle)
    }

    private fun mixBlock(volume: Float) {
        val invSampleRate = 1f / sampleRateHz.toFloat()
        val tableMask = WAVETABLE_SIZE - 1

        for (s in 0 until blockFrames) {
            var mixL = 0f
            var mixR = 0f

            for (v in 0 until maxVoices) {
                if (!voiceActive[v]) continue

                val age = voiceAgeSec[v]
                // Smooth 4ms cosine-like attack + gentle exponential ASMR decay
                val attack = if (age < ATTACK_SEC) age / ATTACK_SEC else 1f
                val env = attack * exp(-age * voiceDecayRate[v])
                if (age > ATTACK_SEC && env < 0.002f) {
                    voiceActive[v] = false
                    continue
                }

                val p = voicePhase[v]
                val i0 = p.toInt() and tableMask
                val i1 = (i0 + 1) and tableMask
                val frac = p - p.toInt()
                val wave = wavetable[i0] + (wavetable[i1] - wavetable[i0]) * frac

                val sample = wave * env * voiceAmp[v]
                mixL += sample * voiceLeftGain[v]
                mixR += sample * voiceRightGain[v]

                var nextPhase = p + voicePhaseInc[v]
                if (nextPhase >= WAVETABLE_SIZE) nextPhase -= WAVETABLE_SIZE
                voicePhase[v] = nextPhase
                voiceAgeSec[v] = age + invSampleRate
            }

            // Soft saturation limiter prevents clipping when all 10 voices ring together
            val outL = softClip(mixL * volume)
            val outR = softClip(mixR * volume)
            val pcmIdx = s * 2
            pcmBuffer[pcmIdx] = (outL * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            pcmBuffer[pcmIdx + 1] = (outR * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun softClip(x: Float): Float {
        return x / sqrt(1f + x * x)
    }

    private fun clearVoices() {
        for (v in 0 until maxVoices) {
            voiceActive[v] = false
        }
    }

    companion object {
        const val SAMPLE_RATE_HZ = 44_100
        private const val WAVETABLE_SIZE = 2048 // Power of 2
        private const val BLOCK_FRAMES = 512
        private const val ATTACK_SEC = 0.004f
    }
}
