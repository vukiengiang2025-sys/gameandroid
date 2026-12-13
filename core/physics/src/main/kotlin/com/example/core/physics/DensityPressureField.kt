package com.example.core.physics

import java.util.Arrays
import kotlin.math.PI

/**
 * Computes per-cell area packing density and applies a bounded pressure gradient force
 * when local particle density exceeds SimulationParams.densityThreshold.
 * All buffers are preallocated once; zero allocations occur during simulation steps.
 */
class DensityPressureField(
    val gridWidth: Int,
    val gridHeight: Int,
    private val pressureStiffness: Float = DEFAULT_PRESSURE_STIFFNESS,
    private val maxPressure: Float = DEFAULT_MAX_PRESSURE,
    private val maxPressureAccel: Float = DEFAULT_MAX_PRESSURE_ACCEL,
    private val compressionDamping: Float = DEFAULT_COMPRESSION_DAMPING
) {
    init {
        require(gridWidth > 0 && gridHeight > 0) {
            "DensityPressureField grid dimensions must be positive"
        }
    }

    private val cellCount: Int = gridWidth * gridHeight
    val cellDensity: FloatArray = FloatArray(cellCount)
    val cellPressure: FloatArray = FloatArray(cellCount)

    var peakDensity: Float = 0f
        private set

    fun applyPressureForces(
        data: ParticleData,
        grid: SpatialGrid,
        densityThreshold: Float,
        dt: Float
    ) {
        Arrays.fill(cellDensity, 0f)
        Arrays.fill(cellPressure, 0f)
        peakDensity = 0f

        val requiredFlags = ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()
        val sleepingBit = ParticleData.FLAG_SLEEPING.toInt()
        val flags = data.flags
        val posX = data.posX
        val posY = data.posY
        val radius = data.radius
        val velX = data.velX
        val velY = data.velY
        val types = data.particleType
        val limit = data.highWaterCount

        val invCellArea = 1f / grid.cellArea.coerceAtLeast(1e-6f)
        val piF = PI.toFloat()

        // 1. Accumulate area packing fraction per spatial cell
        for (i in 0 until limit) {
            if ((flags[i].toInt() and requiredFlags) != requiredFlags) continue
            val cx = grid.cellX(posX[i])
            val cy = grid.cellY(posY[i])
            val cIdx = cy * gridWidth + cx
            val r = radius[i]
            cellDensity[cIdx] += (piF * r * r) * invCellArea
        }

        // 2. Evaluate excess pressure above densityThreshold
        var anyExcess = false
        for (c in 0 until cellCount) {
            val d = cellDensity[c]
            if (d > peakDensity) peakDensity = d
            val excess = d - densityThreshold
            if (excess > 0f) {
                val p = (excess * pressureStiffness).coerceAtMost(maxPressure)
                cellPressure[c] = p
                anyExcess = true
            }
        }

        if (!anyExcess) return

        // 3. Apply central-difference pressure gradient (-grad P) with Neumann zero-flux edges
        val halfInvDx = 0.5f * grid.invCellWidth
        val halfInvDy = 0.5f * grid.invCellHeight

        for (i in 0 until limit) {
            val f = flags[i].toInt()
            if ((f and requiredFlags) != requiredFlags || (f and sleepingBit) != 0) continue

            val cx = grid.cellX(posX[i])
            val cy = grid.cellY(posY[i])
            val centerIdx = cy * gridWidth + cx
            val localExcess = (cellDensity[centerIdx] - densityThreshold).coerceAtLeast(0f)

            val leftIdx = cy * gridWidth + (if (cx > 0) cx - 1 else cx)
            val rightIdx = cy * gridWidth + (if (cx < gridWidth - 1) cx + 1 else cx)
            val downIdx = (if (cy > 0) cy - 1 else cy) * gridWidth + cx
            val upIdx = (if (cy < gridHeight - 1) cy + 1 else cy) * gridWidth + cx

            val dPdx = (cellPressure[rightIdx] - cellPressure[leftIdx]) * halfInvDx
            val dPdy = (cellPressure[upIdx] - cellPressure[downIdx]) * halfInvDy

            val invMass = data.getTypeInvMass(types[i].toInt() and 0xFF)
            if (invMass <= 0f) continue

            val ax = (-dPdx * invMass).coerceIn(-maxPressureAccel, maxPressureAccel)
            val ay = (-dPdy * invMass).coerceIn(-maxPressureAccel, maxPressureAccel)

            var vx = velX[i] + ax * dt
            var vy = velY[i] + ay * dt

            if (localExcess > 0f) {
                val damp = (1f - (compressionDamping * localExcess * dt)).coerceIn(0.85f, 1f)
                vx *= damp
                vy *= damp
            }

            velX[i] = vx
            velY[i] = vy
        }
    }

    companion object {
        const val DEFAULT_PRESSURE_STIFFNESS = 42f
        const val DEFAULT_MAX_PRESSURE = 180f
        const val DEFAULT_MAX_PRESSURE_ACCEL = 160f
        const val DEFAULT_COMPRESSION_DAMPING = 2.5f
    }
}
