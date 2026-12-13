package com.example.core.audio

/**
 * Maps collision impact speed to harmonic frequencies on a 3-octave C Major Pentatonic scale
 * (C4-A6) for soothing ASMR acoustic feedback without dissonance.
 */
object PentatonicPitchMapper {

    val PENTATONIC_FREQUENCIES_HZ = floatArrayOf(
        261.63f, // C4
        293.66f, // D4
        329.63f, // E4
        392.00f, // G4
        440.00f, // A4
        523.25f, // C5
        587.33f, // D5
        659.25f, // E5
        783.99f, // G5
        880.00f, // A5
        1046.50f, // C6
        1174.66f, // D6
        1318.51f, // E6
        1567.98f, // G6
        1760.00f  // A6
    )

    val NOTE_COUNT: Int = PENTATONIC_FREQUENCIES_HZ.size

    fun mapSpeedToNoteIndex(
        impactSpeed: Float,
        minSpeed: Float = 2f,
        maxSpeed: Float = 75f,
        colliderKind: Byte = LockFreeCollisionAudioQueue.KIND_PARTICLE
    ): Int {
        val span = (maxSpeed - minSpeed).coerceAtLeast(1f)
        val norm = ((impactSpeed - minSpeed) / span).coerceIn(0f, 1f)
        val rawIndex = (norm * (NOTE_COUNT - 1)).toInt()
        val shifted = if (colliderKind == LockFreeCollisionAudioQueue.KIND_WALL) {
            // Wall collisions skew slightly warmer/lower for marimba-like contrast
            (rawIndex - 2).coerceAtLeast(0)
        } else {
            rawIndex
        }
        return shifted.coerceIn(0, NOTE_COUNT - 1)
    }

    fun frequencyForNoteIndex(noteIndex: Int): Float {
        return PENTATONIC_FREQUENCIES_HZ[noteIndex.coerceIn(0, NOTE_COUNT - 1)]
    }

    fun mapSpeedToFrequency(
        impactSpeed: Float,
        minSpeed: Float = 2f,
        maxSpeed: Float = 75f,
        colliderKind: Byte = LockFreeCollisionAudioQueue.KIND_PARTICLE
    ): Float {
        return frequencyForNoteIndex(mapSpeedToNoteIndex(impactSpeed, minSpeed, maxSpeed, colliderKind))
    }
}
