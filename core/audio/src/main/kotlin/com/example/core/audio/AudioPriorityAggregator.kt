package com.example.core.audio

/**
 * Zero-allocation Audio Priority Queue & cooldown deduplicator.
 * Drains queued collision events per audio frame, deduplicates identical notes via per-note cooldown,
 * and selects up to [maxVoices] (default 10) highest-velocity impacts mapped to Pentatonic pitches.
 */
class AudioPriorityAggregator(
    val maxVoices: Int = DEFAULT_MAX_VOICES,
    drainBufferCapacity: Int = LockFreeCollisionAudioQueue.DEFAULT_CAPACITY,
    val noteCooldownWindowSec: Float = 0.045f,
    private val worldWidth: Float = 100f
) {
    init {
        require(maxVoices > 0) { "maxVoices must be positive, got $maxVoices" }
        require(drainBufferCapacity > 0) { "drainBufferCapacity must be positive" }
    }

    private val drainSpeeds = FloatArray(drainBufferCapacity)
    private val drainPosX = FloatArray(drainBufferCapacity)
    private val drainKinds = ByteArray(drainBufferCapacity)

    private val noteCooldownSec = FloatArray(PentatonicPitchMapper.NOTE_COUNT)

    // Selected top-N voices sorted descending by impactSpeed
    val topSpeeds = FloatArray(maxVoices)
    val topFrequenciesHz = FloatArray(maxVoices)
    val topGains = FloatArray(maxVoices)
    val topPans = FloatArray(maxVoices)
    val topNoteIndices = IntArray(maxVoices)
    var selectedCount: Int = 0
        private set

    fun resetCooldowns() {
        noteCooldownSec.fill(0f)
        selectedCount = 0
    }

    fun aggregate(
        queue: LockFreeCollisionAudioQueue,
        dtSec: Float,
        minImpactSpeed: Float = 1.8f
    ): Int {
        if (dtSec > 0f) {
            for (n in noteCooldownSec.indices) {
                val rem = noteCooldownSec[n] - dtSec
                noteCooldownSec[n] = if (rem > 0f) rem else 0f
            }
        }

        selectedCount = 0
        val drained = queue.drainInto(drainSpeeds, drainPosX, drainKinds, drainSpeeds.size)
        if (drained <= 0) return 0

        for (i in 0 until drained) {
            val speed = drainSpeeds[i]
            if (speed < minImpactSpeed) continue

            val kind = drainKinds[i]
            val noteIdx = PentatonicPitchMapper.mapSpeedToNoteIndex(
                impactSpeed = speed,
                colliderKind = kind
            )
            // Skip duplicate note clicks still inside cooldown unless impact is dramatically louder
            if (noteCooldownSec[noteIdx] > 0f) continue

            insertCandidate(
                speed = speed,
                noteIdx = noteIdx,
                posX = drainPosX[i]
            )
        }

        for (v in 0 until selectedCount) {
            val noteIdx = topNoteIndices[v]
            noteCooldownSec[noteIdx] = noteCooldownWindowSec
            topFrequenciesHz[v] = PentatonicPitchMapper.frequencyForNoteIndex(noteIdx)
            val normGain = ((topSpeeds[v] - minImpactSpeed) / 48f).coerceIn(0.08f, 1.0f)
            topGains[v] = normGain
        }

        return selectedCount
    }

    private fun insertCandidate(speed: Float, noteIdx: Int, posX: Float) {
        val pan = ((posX / worldWidth.coerceAtLeast(1f)) * 2f - 1f).coerceIn(-0.85f, 0.85f)

        // Replace existing candidate for the same noteIdx if this event is faster
        for (k in 0 until selectedCount) {
            if (topNoteIndices[k] == noteIdx) {
                if (speed > topSpeeds[k]) {
                    topSpeeds[k] = speed
                    topPans[k] = pan
                    bubbleUp(k)
                }
                return
            }
        }

        if (selectedCount < maxVoices) {
            val idx = selectedCount++
            topSpeeds[idx] = speed
            topNoteIndices[idx] = noteIdx
            topPans[idx] = pan
            bubbleUp(idx)
        } else if (speed > topSpeeds[maxVoices - 1]) {
            val idx = maxVoices - 1
            topSpeeds[idx] = speed
            topNoteIndices[idx] = noteIdx
            topPans[idx] = pan
            bubbleUp(idx)
        }
    }

    private fun bubbleUp(startIndex: Int) {
        var idx = startIndex
        while (idx > 0) {
            val prev = idx - 1
            if (topSpeeds[idx] <= topSpeeds[prev]) break

            val s = topSpeeds[prev]
            val n = topNoteIndices[prev]
            val p = topPans[prev]

            topSpeeds[prev] = topSpeeds[idx]
            topNoteIndices[prev] = topNoteIndices[idx]
            topPans[prev] = topPans[idx]

            topSpeeds[idx] = s
            topNoteIndices[idx] = n
            topPans[idx] = p
            idx = prev
        }
    }

    companion object {
        const val DEFAULT_MAX_VOICES = 10
    }
}
