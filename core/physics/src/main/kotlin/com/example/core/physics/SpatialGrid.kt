package com.example.core.physics

import java.util.Arrays

/**
 * Uniform Spatial Hash Grid operating directly on ParticleData's preallocated
 * cellHead and nextParticle arrays. Zero heap allocations during build and neighbor queries.
 */
class SpatialGrid(
    val gridWidth: Int,
    val gridHeight: Int,
    worldWidth: Float,
    worldHeight: Float
) {
    init {
        require(gridWidth > 0 && gridHeight > 0) {
            "Grid dimensions must be positive, got ${gridWidth}x$gridHeight"
        }
        require(worldWidth > 0f && worldHeight > 0f) {
            "World dimensions must be positive, got ${worldWidth}x$worldHeight"
        }
    }

    var worldWidth: Float = worldWidth
        private set
    var worldHeight: Float = worldHeight
        private set
    var cellWidth: Float = worldWidth / gridWidth.toFloat()
        private set
    var cellHeight: Float = worldHeight / gridHeight.toFloat()
        private set
    var invCellWidth: Float = gridWidth.toFloat() / worldWidth
        private set
    var invCellHeight: Float = gridHeight.toFloat() / worldHeight
        private set

    val cellCount: Int = gridWidth * gridHeight
    val cellArea: Float
        get() = cellWidth * cellHeight

    fun configureWorld(newWorldWidth: Float, newWorldHeight: Float) {
        require(newWorldWidth > 0f && newWorldHeight > 0f) {
            "World dimensions must be positive, got ${newWorldWidth}x$newWorldHeight"
        }
        worldWidth = newWorldWidth
        worldHeight = newWorldHeight
        cellWidth = newWorldWidth / gridWidth.toFloat()
        cellHeight = newWorldHeight / gridHeight.toFloat()
        invCellWidth = gridWidth.toFloat() / newWorldWidth
        invCellHeight = gridHeight.toFloat() / newWorldHeight
    }

    fun cellX(x: Float): Int {
        val cx = (x * invCellWidth).toInt()
        return when {
            cx < 0 -> 0
            cx >= gridWidth -> gridWidth - 1
            else -> cx
        }
    }

    fun cellY(y: Float): Int {
        val cy = (y * invCellHeight).toInt()
        return when {
            cy < 0 -> 0
            cy >= gridHeight -> gridHeight - 1
            else -> cy
        }
    }

    fun cellIndex(cx: Int, cy: Int): Int = cy * gridWidth + cx

    /**
     * Clears cellHead and inserts all active physical particles into the spatial linked lists.
     */
    fun build(data: ParticleData) {
        require(data.cellHead.size >= cellCount) {
            "ParticleData.cellHead (${data.cellHead.size}) < grid cellCount ($cellCount)"
        }
        Arrays.fill(data.cellHead, 0, cellCount, -1)

        val requiredFlags = ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()
        val flags = data.flags
        val posX = data.posX
        val posY = data.posY
        val cellHead = data.cellHead
        val nextParticle = data.nextParticle
        val limit = data.highWaterCount

        for (i in 0 until limit) {
            if ((flags[i].toInt() and requiredFlags) == requiredFlags) {
                val cx = cellX(posX[i])
                val cy = cellY(posY[i])
                val cIdx = cy * gridWidth + cx
                nextParticle[i] = cellHead[cIdx]
                cellHead[cIdx] = i
            } else {
                nextParticle[i] = -1
            }
        }
    }

    /**
     * Iterates 3x3 neighboring cells around particle [i] with strict pair deduplication (i < j).
     * Inline eliminates lambda object allocations and boxing.
     */
    inline fun forEachNeighborPair(
        data: ParticleData,
        i: Int,
        onNeighbor: (j: Int) -> Unit
    ) {
        val cx = cellX(data.posX[i])
        val cy = cellY(data.posY[i])

        val minCx = if (cx > 0) cx - 1 else 0
        val maxCx = if (cx < gridWidth - 1) cx + 1 else gridWidth - 1
        val minCy = if (cy > 0) cy - 1 else 0
        val maxCy = if (cy < gridHeight - 1) cy + 1 else gridHeight - 1

        val cellHead = data.cellHead
        val nextParticle = data.nextParticle

        for (ny in minCy..maxCy) {
            val rowOffset = ny * gridWidth
            for (nx in minCx..maxCx) {
                var j = cellHead[rowOffset + nx]
                while (j != -1) {
                    if (i < j) {
                        onNeighbor(j)
                    }
                    j = nextParticle[j]
                }
            }
        }
    }
}
