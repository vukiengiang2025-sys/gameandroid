package com.example.core.physics

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Zero-allocation 2D collision solver handling:
 * 1) Particle-particle elastic/frictional collisions with Baumgarte position correction
 *    within [SimulationParams.collisionBudgetPerStep].
 * 2) Particle-collider resolution for LINE, CIRCLE, ARC, and BOX geometries.
 *    Colliders marked [isPriorityBoundary = true] and outer world boundaries are
 *    ALWAYS processed 100% and never truncated by collision budget.
 */
class CollisionSolver {

    var lastMaxOverlap: Float = 0f
        private set
    var lastAvgOverlap: Float = 0f
        private set
    var lastBoundaryPenetration: Float = 0f
        private set
    var lastChecksExecuted: Int = 0
        private set

    var emitLowSpeedEvents: Boolean = false

    fun resolveParticleCollisions(
        data: ParticleData,
        grid: SpatialGrid,
        collisionBudgetPerStep: Int,
        outEvents: CollisionEventBuffer,
        stepCounter: Long
    ) {
        lastMaxOverlap = 0f
        lastAvgOverlap = 0f
        lastChecksExecuted = 0

        val limit = data.highWaterCount
        if (limit <= 1 || collisionBudgetPerStep <= 0) return

        val requiredFlags = ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()
        val sleepingBit = ParticleData.FLAG_SLEEPING.toInt()

        val posX = data.posX
        val posY = data.posY
        val velX = data.velX
        val velY = data.velY
        val radius = data.radius
        val flags = data.flags
        val types = data.particleType

        var overlapSum = 0f
        var overlapCount = 0
        var maxOverlap = 0f
        var checks = 0

        // Rotate traversal offset across substeps so budget exhaustion never starves tail particles.
        val startOffset = ((stepCounter * 997L) % limit.toLong()).toInt()

        outer@ for (k in 0 until limit) {
            val i = (k + startOffset) % limit
            val fi = flags[i].toInt()
            if ((fi and requiredFlags) != requiredFlags) continue

            val typeA = types[i].toInt() and 0xFF
            val invMassA = data.getTypeInvMass(typeA)
            val restA = data.getTypeRestitution(typeA)
            val fricA = data.getTypeFriction(typeA)
            val maskA = data.getTypeCollisionMask(typeA)

            grid.forEachNeighborPair(data, i) { j ->
                if (checks >= collisionBudgetPerStep) {
                    return@forEachNeighborPair
                }
                checks++

                val fj = flags[j].toInt()
                if ((fi and sleepingBit) != 0 && (fj and sleepingBit) != 0) {
                    return@forEachNeighborPair
                }

                val typeB = types[j].toInt() and 0xFF
                val maskB = data.getTypeCollisionMask(typeB)
                if ((maskA and maskB) == 0) {
                    return@forEachNeighborPair
                }

                val invMassB = data.getTypeInvMass(typeB)
                val invMassSum = invMassA + invMassB
                if (invMassSum <= 0f) {
                    return@forEachNeighborPair
                }

                val dx = posX[j] - posX[i]
                val dy = posY[j] - posY[i]
                val minDist = radius[i] + radius[j]
                val distSq = dx * dx + dy * dy
                if (distSq >= minDist * minDist) {
                    return@forEachNeighborPair
                }

                val dist = sqrt(distSq)
                val nx: Float
                val ny: Float
                if (dist > EPSILON) {
                    val invDist = 1f / dist
                    nx = dx * invDist
                    ny = dy * invDist
                } else {
                    nx = 1f
                    ny = 0f
                }

                val overlap = minDist - dist
                if (overlap > maxOverlap) maxOverlap = overlap
                overlapSum += overlap
                overlapCount++

                // Baumgarte positional stabilization with small slop
                val corr = ((overlap - PENETRATION_SLOP).coerceAtLeast(0f) / invMassSum) * BAUMGARTE_PERCENT
                if (corr > 0f) {
                    posX[i] -= nx * corr * invMassA
                    posY[i] -= ny * corr * invMassA
                    posX[j] += nx * corr * invMassB
                    posY[j] += ny * corr * invMassB
                }

                val rvx = velX[j] - velX[i]
                val rvy = velY[j] - velY[i]
                val velAlongNormal = rvx * nx + rvy * ny
                if (velAlongNormal < 0f) {
                    val restB = data.getTypeRestitution(typeB)
                    val e = if (-velAlongNormal < RESTING_VELOCITY_THRESHOLD) 0f else min(restA, restB)

                    val jImpulse = -(1f + e) * velAlongNormal / invMassSum
                    val impX = jImpulse * nx
                    val impY = jImpulse * ny

                    velX[i] -= impX * invMassA
                    velY[i] -= impY * invMassA
                    velX[j] += impX * invMassB
                    velY[j] += impY * invMassB

                    // Tangential friction impulse
                    val tx = -ny
                    val ty = nx
                    val vt = rvx * tx + rvy * ty
                    val fricB = data.getTypeFriction(typeB)
                    val mu = 0.5f * (fricA + fricB)
                    val maxFriction = jImpulse * mu
                    val jt = (-vt / invMassSum).coerceIn(-maxFriction, maxFriction)

                    velX[i] -= jt * tx * invMassA
                    velY[i] -= jt * ty * invMassA
                    velX[j] += jt * tx * invMassB
                    velY[j] += jt * ty * invMassB

                    val minSpeed = if (emitLowSpeedEvents) LOW_SPEED_EVENT_THRESHOLD else MIN_EVENT_IMPACT_SPEED
                    if (-velAlongNormal >= minSpeed) {
                        outEvents.record(i, j, -1, -velAlongNormal)
                    }
                }
            }

            if (checks >= collisionBudgetPerStep) {
                break@outer
            }
        }

        lastChecksExecuted = checks
        lastMaxOverlap = maxOverlap
        lastAvgOverlap = if (overlapCount > 0) overlapSum / overlapCount.toFloat() else 0f
    }

    fun resolveNonPriorityColliders(
        data: ParticleData,
        colliders: ColliderBuffer,
        prePosX: FloatArray,
        prePosY: FloatArray,
        outEvents: CollisionEventBuffer
    ) {
        if (colliders.count <= 0) return
        resolveColliderPass(
            data = data,
            colliders = colliders,
            prePosX = prePosX,
            prePosY = prePosY,
            outEvents = outEvents,
            priorityOnly = false
        )
    }

    /**
     * Resolves 100% of priority boundary colliders and rectangular world boundaries.
     * Never gated or reduced by Collision Budget.
     */
    fun resolvePriorityBoundariesAndWorldBounds(
        data: ParticleData,
        colliders: ColliderBuffer,
        prePosX: FloatArray,
        prePosY: FloatArray,
        worldWidth: Float,
        worldHeight: Float,
        outEvents: CollisionEventBuffer
    ) {
        // Two projection passes guarantee closed corners (e.g., 1/9th box) never leak under heavy compression.
        if (colliders.count > 0) {
            resolveColliderPass(data, colliders, prePosX, prePosY, outEvents, priorityOnly = true)
        }
        clampWorldBounds(data, worldWidth, worldHeight, outEvents)
        if (colliders.count > 0) {
            resolveColliderPass(data, colliders, prePosX, prePosY, outEvents, priorityOnly = true)
        }
        clampWorldBounds(data, worldWidth, worldHeight, outEvents)

        lastBoundaryPenetration = measureBoundaryPenetration(
            data = data,
            colliders = colliders,
            prePosX = prePosX,
            prePosY = prePosY,
            worldWidth = worldWidth,
            worldHeight = worldHeight
        )
    }

    private fun resolveColliderPass(
        data: ParticleData,
        colliders: ColliderBuffer,
        prePosX: FloatArray,
        prePosY: FloatArray,
        outEvents: CollisionEventBuffer,
        priorityOnly: Boolean
    ) {
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val sleepingBit = ParticleData.FLAG_SLEEPING.toInt()
        val flags = data.flags
        val posX = data.posX
        val posY = data.posY
        val velX = data.velX
        val velY = data.velY
        val radius = data.radius
        val types = data.particleType
        val pCount = data.highWaterCount
        val cCount = colliders.count

        for (c in 0 until cCount) {
            val isPriority = colliders.isPriorityBoundary[c]
            if (isPriority != priorityOnly) continue

            val cType = colliders.type[c]
            val cx1 = colliders.x1[c]
            val cy1 = colliders.y1[c]
            val cx2 = colliders.x2[c]
            val cy2 = colliders.y2[c]
            val cRad = colliders.radius[c]
            val cAngle = colliders.angle[c]

            for (i in 0 until pCount) {
                val f = flags[i].toInt()
                if ((f and activeBit) == 0 || (f and sleepingBit) != 0) continue

                val typeIdx = types[i].toInt() and 0xFF
                val restitution = data.getTypeRestitution(typeIdx)
                val friction = data.getTypeFriction(typeIdx)
                val r = radius[i]

                when (cType) {
                    ColliderBuffer.TYPE_LINE -> resolveLineCollider(
                        i, c, posX, posY, velX, velY, prePosX[i], prePosY[i], r,
                        cx1, cy1, cx2, cy2, cRad, restitution, friction, outEvents
                    )
                    ColliderBuffer.TYPE_CIRCLE -> resolveCircleCollider(
                        i, c, posX, posY, velX, velY, prePosX[i], prePosY[i], r,
                        cx1, cy1, cRad, restitution, friction, outEvents
                    )
                    ColliderBuffer.TYPE_ARC -> resolveArcCollider(
                        i, c, posX, posY, velX, velY, prePosX[i], prePosY[i], r,
                        cx1, cy1, cRad, cAngle, cx2, cy2, restitution, friction, outEvents
                    )
                    ColliderBuffer.TYPE_BOX -> resolveBoxCollider(
                        i, c, posX, posY, velX, velY, r,
                        cx1, cy1, cx2, cy2, restitution, friction, outEvents
                    )
                }
            }
        }
    }

    private fun resolveLineCollider(
        i: Int,
        colliderIdx: Int,
        posX: FloatArray,
        posY: FloatArray,
        velX: FloatArray,
        velY: FloatArray,
        sx: Float,
        sy: Float,
        r: Float,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        lineRadius: Float,
        restitution: Float,
        friction: Float,
        outEvents: CollisionEventBuffer
    ) {
        val abx = x2 - x1
        val aby = y2 - y1
        val abLenSq = abx * abx + aby * aby
        val minDist = r + max(0f, lineRadius)

        if (abLenSq < EPSILON_SQ) {
            resolveCircleCollider(
                i, colliderIdx, posX, posY, velX, velY, sx, sy, r,
                x1, y1, max(0f, lineRadius), restitution, friction, outEvents
            )
            return
        }

        val abLen = sqrt(abLenSq)
        val invLen = 1f / abLen
        val dirX = abx * invLen
        val dirY = aby * invLen
        val lnx = -dirY
        val lny = dirX

        val px = posX[i]
        val py = posY[i]
        val proj = ((px - x1) * dirX + (py - y1) * dirY)

        if (proj >= 0f && proj <= abLen) {
            val startSigned = (sx - x1) * lnx + (sy - y1) * lny
            val side = if (startSigned >= 0f) 1f else -1f
            val curSigned = (px - x1) * lnx + (py - y1) * lny
            val signedOnSide = curSigned * side

            if (signedOnSide < minDist) {
                val nx = lnx * side
                val ny = lny * side
                val pen = minDist - signedOnSide
                posX[i] = px + nx * pen
                posY[i] = py + ny * pen
                applyColliderVelocityResponse(i, colliderIdx, velX, velY, nx, ny, restitution, friction, outEvents)
            }
        } else {
            val cx = if (proj < 0f) x1 else x2
            val cy = if (proj < 0f) y1 else y2
            val dx = px - cx
            val dy = py - cy
            val distSq = dx * dx + dy * dy
            if (distSq < minDist * minDist) {
                val dist = sqrt(distSq)
                val nx: Float
                val ny: Float
                if (dist > EPSILON) {
                    nx = dx / dist
                    ny = dy / dist
                } else {
                    val sdx = sx - cx
                    val sdy = sy - cy
                    val sDist = sqrt(sdx * sdx + sdy * sdy)
                    if (sDist > EPSILON) {
                        nx = sdx / sDist
                        ny = sdy / sDist
                    } else {
                        nx = lnx
                        ny = lny
                    }
                }
                val pen = minDist - dist
                posX[i] = px + nx * pen
                posY[i] = py + ny * pen
                applyColliderVelocityResponse(i, colliderIdx, velX, velY, nx, ny, restitution, friction, outEvents)
            }
        }
    }

    private fun resolveCircleCollider(
        i: Int,
        colliderIdx: Int,
        posX: FloatArray,
        posY: FloatArray,
        velX: FloatArray,
        velY: FloatArray,
        sx: Float,
        sy: Float,
        r: Float,
        cx: Float,
        cy: Float,
        cRad: Float,
        restitution: Float,
        friction: Float,
        outEvents: CollisionEventBuffer
    ) {
        val minDist = r + max(0f, cRad)
        val px = posX[i]
        val py = posY[i]
        val dx = px - cx
        val dy = py - cy
        val distSq = dx * dx + dy * dy
        if (distSq >= minDist * minDist) return

        val dist = sqrt(distSq)
        val nx: Float
        val ny: Float
        if (dist > EPSILON) {
            nx = dx / dist
            ny = dy / dist
        } else {
            val sdx = sx - cx
            val sdy = sy - cy
            val sDist = sqrt(sdx * sdx + sdy * sdy)
            if (sDist > EPSILON) {
                nx = sdx / sDist
                ny = sdy / sDist
            } else {
                nx = 0f
                ny = 1f
            }
        }

        val pen = minDist - dist
        posX[i] = px + nx * pen
        posY[i] = py + ny * pen
        applyColliderVelocityResponse(i, colliderIdx, velX, velY, nx, ny, restitution, friction, outEvents)
    }

    private fun resolveArcCollider(
        i: Int,
        colliderIdx: Int,
        posX: FloatArray,
        posY: FloatArray,
        velX: FloatArray,
        velY: FloatArray,
        sx: Float,
        sy: Float,
        r: Float,
        cx: Float,
        cy: Float,
        arcRadius: Float,
        startAngle: Float,
        sweepAngle: Float,
        halfThickness: Float,
        restitution: Float,
        friction: Float,
        outEvents: CollisionEventBuffer
    ) {
        val radiusArc = max(0f, arcRadius)
        val minDist = r + max(0f, halfThickness)
        val px = posX[i]
        val py = posY[i]
        val dx = px - cx
        val dy = py - cy
        val theta = atan2(dy, dx)
        val relAngle = wrapAnglePositive(theta - startAngle)
        val sweep = max(0f, sweepAngle)

        if (sweep >= TWO_PI - 1e-4f || relAngle <= sweep) {
            val dist = sqrt(dx * dx + dy * dy)
            val sdx = sx - cx
            val sdy = sy - cy
            val startDist = sqrt(sdx * sdx + sdy * sdy)
            val side = if (startDist <= radiusArc) -1f else 1f
            val signedGap = (dist - radiusArc) * side

            if (signedGap < minDist) {
                val rnx: Float
                val rny: Float
                if (dist > EPSILON) {
                    rnx = (dx / dist) * side
                    rny = (dy / dist) * side
                } else {
                    rnx = cos(startAngle) * side
                    rny = sin(startAngle) * side
                }
                val pen = minDist - signedGap
                posX[i] = px + rnx * pen
                posY[i] = py + rny * pen
                applyColliderVelocityResponse(i, colliderIdx, velX, velY, rnx, rny, restitution, friction, outEvents)
            }
        } else {
            val endAngle = startAngle + sweep
            val e1x = cx + radiusArc * cos(startAngle)
            val e1y = cy + radiusArc * sin(startAngle)
            resolveCircleCollider(
                i, colliderIdx, posX, posY, velX, velY, sx, sy, r,
                e1x, e1y, max(0f, halfThickness), restitution, friction, outEvents
            )

            val e2x = cx + radiusArc * cos(endAngle)
            val e2y = cy + radiusArc * sin(endAngle)
            resolveCircleCollider(
                i, colliderIdx, posX, posY, velX, velY, sx, sy, r,
                e2x, e2y, max(0f, halfThickness), restitution, friction, outEvents
            )
        }
    }

    private fun resolveBoxCollider(
        i: Int,
        colliderIdx: Int,
        posX: FloatArray,
        posY: FloatArray,
        velX: FloatArray,
        velY: FloatArray,
        r: Float,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        restitution: Float,
        friction: Float,
        outEvents: CollisionEventBuffer
    ) {
        val minX = min(x1, x2)
        val maxX = max(x1, x2)
        val minY = min(y1, y2)
        val maxY = max(y1, y2)

        val px = posX[i]
        val py = posY[i]
        val qx = px.coerceIn(minX, maxX)
        val qy = py.coerceIn(minY, maxY)

        val dx = px - qx
        val dy = py - qy
        val distSq = dx * dx + dy * dy

        if (distSq > EPSILON_SQ) {
            if (distSq < r * r) {
                val dist = sqrt(distSq)
                val nx = dx / dist
                val ny = dy / dist
                val pen = r - dist
                posX[i] = px + nx * pen
                posY[i] = py + ny * pen
                applyColliderVelocityResponse(i, colliderIdx, velX, velY, nx, ny, restitution, friction, outEvents)
            }
        } else {
            // Center is inside box; push out along minimum penetration face
            val dLeft = px - minX
            val dRight = maxX - px
            val dBottom = py - minY
            val dTop = maxY - py

            var minFace = dLeft
            var nx = -1f
            var ny = 0f

            if (dRight < minFace) {
                minFace = dRight
                nx = 1f
                ny = 0f
            }
            if (dBottom < minFace) {
                minFace = dBottom
                nx = 0f
                ny = -1f
            }
            if (dTop < minFace) {
                minFace = dTop
                nx = 0f
                ny = 1f
            }

            val pen = minFace + r
            posX[i] = px + nx * pen
            posY[i] = py + ny * pen
            applyColliderVelocityResponse(i, colliderIdx, velX, velY, nx, ny, restitution, friction, outEvents)
        }
    }

    private fun clampWorldBounds(
        data: ParticleData,
        worldWidth: Float,
        worldHeight: Float,
        outEvents: CollisionEventBuffer
    ) {
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val sleepingBit = ParticleData.FLAG_SLEEPING.toInt()
        val flags = data.flags
        val posX = data.posX
        val posY = data.posY
        val velX = data.velX
        val velY = data.velY
        val radius = data.radius
        val types = data.particleType
        val limit = data.highWaterCount

        for (i in 0 until limit) {
            val f = flags[i].toInt()
            if ((f and activeBit) == 0 || (f and sleepingBit) != 0) continue

            val r = radius[i]
            val minX = r
            val maxX = worldWidth - r
            val minY = r
            val maxY = worldHeight - r

            val typeIdx = types[i].toInt() and 0xFF
            val restitution = data.getTypeRestitution(typeIdx)
            val friction = data.getTypeFriction(typeIdx)

            if (posX[i] < minX) {
                posX[i] = minX
                applyColliderVelocityResponse(i, -1, velX, velY, 1f, 0f, restitution, friction, outEvents)
            } else if (posX[i] > maxX) {
                posX[i] = maxX
                applyColliderVelocityResponse(i, -1, velX, velY, -1f, 0f, restitution, friction, outEvents)
            }

            if (posY[i] < minY) {
                posY[i] = minY
                applyColliderVelocityResponse(i, -1, velX, velY, 0f, 1f, restitution, friction, outEvents)
            } else if (posY[i] > maxY) {
                posY[i] = maxY
                applyColliderVelocityResponse(i, -1, velX, velY, 0f, -1f, restitution, friction, outEvents)
            }
        }
    }

    private fun measureBoundaryPenetration(
        data: ParticleData,
        colliders: ColliderBuffer,
        prePosX: FloatArray,
        prePosY: FloatArray,
        worldWidth: Float,
        worldHeight: Float
    ): Float {
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val flags = data.flags
        val posX = data.posX
        val posY = data.posY
        val radius = data.radius
        val limit = data.highWaterCount
        var maxPen = 0f

        for (i in 0 until limit) {
            if ((flags[i].toInt() and activeBit) == 0) continue
            val r = radius[i]
            val px = posX[i]
            val py = posY[i]

            if (px < r) maxPen = max(maxPen, r - px)
            if (px > worldWidth - r) maxPen = max(maxPen, px - (worldWidth - r))
            if (py < r) maxPen = max(maxPen, r - py)
            if (py > worldHeight - r) maxPen = max(maxPen, py - (worldHeight - r))

            for (c in 0 until colliders.count) {
                if (!colliders.isPriorityBoundary[c]) continue
                when (colliders.type[c]) {
                    ColliderBuffer.TYPE_LINE -> {
                        val x1 = colliders.x1[c]
                        val y1 = colliders.y1[c]
                        val x2 = colliders.x2[c]
                        val y2 = colliders.y2[c]
                        val abx = x2 - x1
                        val aby = y2 - y1
                        val lenSq = abx * abx + aby * aby
                        if (lenSq > EPSILON_SQ) {
                            val len = sqrt(lenSq)
                            val dirX = abx / len
                            val dirY = aby / len
                            val proj = (px - x1) * dirX + (py - y1) * dirY
                            if (proj >= 0f && proj <= len) {
                                val lnx = -dirY
                                val lny = dirX
                                val startSigned = (prePosX[i] - x1) * lnx + (prePosY[i] - y1) * lny
                                val side = if (startSigned >= 0f) 1f else -1f
                                val curSigned = ((px - x1) * lnx + (py - y1) * lny) * side
                                val minDist = r + max(0f, colliders.radius[c])
                                if (curSigned < minDist) {
                                    maxPen = max(maxPen, minDist - curSigned)
                                }
                            }
                        }
                    }
                    ColliderBuffer.TYPE_BOX -> {
                        val minX = min(colliders.x1[c], colliders.x2[c])
                        val maxX = max(colliders.x1[c], colliders.x2[c])
                        val minY = min(colliders.y1[c], colliders.y2[c])
                        val maxY = max(colliders.y1[c], colliders.y2[c])
                        val qx = px.coerceIn(minX, maxX)
                        val qy = py.coerceIn(minY, maxY)
                        val dx = px - qx
                        val dy = py - qy
                        val distSq = dx * dx + dy * dy
                        if (distSq > EPSILON_SQ) {
                            val dist = sqrt(distSq)
                            if (dist < r) maxPen = max(maxPen, r - dist)
                        } else {
                            val minFace = min(min(px - minX, maxX - px), min(py - minY, maxY - py))
                            maxPen = max(maxPen, minFace + r)
                        }
                    }
                    ColliderBuffer.TYPE_ARC -> {
                        val cx = colliders.x1[c]
                        val cy = colliders.y1[c]
                        val arcR = max(0f, colliders.radius[c])
                        val halfThick = max(0f, colliders.y2[c])
                        val dx = px - cx
                        val dy = py - cy
                        val relAngle = wrapAnglePositive(atan2(dy, dx) - colliders.angle[c])
                        val sweep = max(0f, colliders.x2[c])
                        if (sweep >= TWO_PI - 1e-4f || relAngle <= sweep) {
                            val dist = sqrt(dx * dx + dy * dy)
                            val sdx = prePosX[i] - cx
                            val sdy = prePosY[i] - cy
                            val side = if (sqrt(sdx * sdx + sdy * sdy) <= arcR) -1f else 1f
                            val signedGap = (dist - arcR) * side
                            val minDist = r + halfThick
                            if (signedGap < minDist) {
                                maxPen = max(maxPen, minDist - signedGap)
                            }
                        }
                    }
                }
            }
        }
        return maxPen
    }

    private fun applyColliderVelocityResponse(
        i: Int,
        colliderIdx: Int,
        velX: FloatArray,
        velY: FloatArray,
        nx: Float,
        ny: Float,
        restitution: Float,
        friction: Float,
        outEvents: CollisionEventBuffer
    ) {
        val vx = velX[i]
        val vy = velY[i]
        val vn = vx * nx + vy * ny
        if (vn >= 0f) return

        val impact = -vn
        val e = if (impact < RESTING_VELOCITY_THRESHOLD) 0f else restitution
        val newVn = -vn * e

        val tx = -ny
        val ty = nx
        val vt = (vx * tx + vy * ty) * (1f - friction).coerceIn(0f, 1f)

        velX[i] = newVn * nx + vt * tx
        velY[i] = newVn * ny + vt * ty

        val minSpeed = if (emitLowSpeedEvents) LOW_SPEED_EVENT_THRESHOLD else MIN_EVENT_IMPACT_SPEED
        if (impact >= minSpeed) {
            outEvents.record(i, -1, colliderIdx, impact)
        }
    }

    private fun wrapAnglePositive(angle: Float): Float {
        var a = angle % TWO_PI
        if (a < 0f) a += TWO_PI
        return a
    }

    companion object {
        private const val EPSILON = 1e-6f
        private const val EPSILON_SQ = 1e-12f
        private const val TWO_PI = (2.0 * PI).toFloat()
        private const val PENETRATION_SLOP = 0.002f
        private const val BAUMGARTE_PERCENT = 0.45f
        private const val RESTING_VELOCITY_THRESHOLD = 0.45f
        private const val MIN_EVENT_IMPACT_SPEED = 5.0f
        private const val LOW_SPEED_EVENT_THRESHOLD = 0.12f
    }
}
