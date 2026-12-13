package com.example.core.rendering

import android.opengl.GLES30
import com.example.core.physics.ColliderBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class VisualGuideOverlayBuffer(val capacity: Int = 128) {
    val type = ByteArray(capacity)
    val x1 = FloatArray(capacity)
    val y1 = FloatArray(capacity)
    val x2 = FloatArray(capacity)
    val y2 = FloatArray(capacity)
    val radius = FloatArray(capacity)
    val r = FloatArray(capacity)
    val g = FloatArray(capacity)
    val b = FloatArray(capacity)
    val a = FloatArray(capacity)
    var count: Int = 0
        private set

    fun clear() {
        count = 0
    }

    fun addRing(cx: Float, cy: Float, rad: Float, red: Float, green: Float, blue: Float, alpha: Float) {
        if (count >= capacity) return
        val idx = count++
        type[idx] = TYPE_RING
        x1[idx] = cx
        y1[idx] = cy
        radius[idx] = rad
        r[idx] = red
        g[idx] = green
        b[idx] = blue
        a[idx] = alpha
    }

    fun addLine(x1Val: Float, y1Val: Float, x2Val: Float, y2Val: Float, red: Float, green: Float, blue: Float, alpha: Float) {
        if (count >= capacity) return
        val idx = count++
        type[idx] = TYPE_LINE
        x1[idx] = x1Val
        y1[idx] = y1Val
        x2[idx] = x2Val
        y2[idx] = y2Val
        r[idx] = red
        g[idx] = green
        b[idx] = blue
        a[idx] = alpha
    }

    fun addDashedLine(
        x1Val: Float,
        y1Val: Float,
        x2Val: Float,
        y2Val: Float,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float,
        dashCount: Int = 7
    ) {
        if (count >= capacity) return
        val idx = count++
        type[idx] = TYPE_DASHED_LINE
        x1[idx] = x1Val
        y1[idx] = y1Val
        x2[idx] = x2Val
        y2[idx] = y2Val
        radius[idx] = dashCount.coerceIn(2, 16).toFloat()
        r[idx] = red
        g[idx] = green
        b[idx] = blue
        a[idx] = alpha
    }

    fun addRectOutline(
        minX: Float,
        minY: Float,
        maxX: Float,
        maxY: Float,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float
    ) {
        if (count >= capacity) return
        val idx = count++
        type[idx] = TYPE_RECT_OUTLINE
        x1[idx] = minX
        y1[idx] = minY
        x2[idx] = maxX
        y2[idx] = maxY
        r[idx] = red
        g[idx] = green
        b[idx] = blue
        a[idx] = alpha
    }

    fun addGoalZone(
        minX: Float,
        minY: Float,
        maxX: Float,
        maxY: Float,
        fillFraction: Float,
        isCompleted: Boolean
    ) {
        if (count >= capacity) return
        val idx = count++
        type[idx] = TYPE_GOAL_ZONE
        x1[idx] = minX
        y1[idx] = minY
        x2[idx] = maxX
        y2[idx] = maxY
        radius[idx] = fillFraction.coerceIn(0f, 1f)
        if (isCompleted) {
            r[idx] = 0.25f
            g[idx] = 1.0f
            b[idx] = 0.65f
            a[idx] = 0.98f
        } else {
            r[idx] = 0.18f
            g[idx] = 0.92f
            b[idx] = 0.56f
            a[idx] = 0.90f
        }
    }

    fun addHazardZone(
        minX: Float,
        minY: Float,
        maxX: Float,
        maxY: Float,
        pulseIntensity: Float = 0.85f
    ) {
        if (count >= capacity) return
        val idx = count++
        type[idx] = TYPE_HAZARD_ZONE
        x1[idx] = minX
        y1[idx] = minY
        x2[idx] = maxX
        y2[idx] = maxY
        radius[idx] = pulseIntensity.coerceIn(0.35f, 1f)
        r[idx] = 1.0f
        g[idx] = 0.24f
        b[idx] = 0.34f
        a[idx] = pulseIntensity.coerceIn(0.45f, 1f)
    }

    companion object {
        const val TYPE_RING: Byte = 0
        const val TYPE_LINE: Byte = 1
        const val TYPE_DASHED_LINE: Byte = 2
        const val TYPE_RECT_OUTLINE: Byte = 3
        const val TYPE_GOAL_ZONE: Byte = 4
        const val TYPE_HAZARD_ZONE: Byte = 5
    }
}

/**
 * Zero-allocation OpenGL ES 3.0 line renderer for ColliderBuffer geometries
 * (LINE, CIRCLE, ARC, BOX) and non-colliding VisualGuideOverlayBuffer overlays.
 */
class ColliderRenderer {

    private val shaderManager = ShaderManager()
    private val vaoIds = IntArray(2)
    private val vboIds = IntArray(2)
    private var writeSlot: Int = 0

    val sharedProgramId: Int
        get() = shaderManager.programId

    @Volatile
    var lastCommittedVboId: Int = 0
        private set

    @Volatile
    var lastCommittedVertexCount: Int = 0
        private set

    private val stagingFloats = FloatArray(MAX_VERTICES * FLOATS_PER_VERTEX)
    private val vertexByteBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(MAX_VERTICES * STRIDE_BYTES)
        .order(ByteOrder.nativeOrder())
    private val vertexFloatBuffer: FloatBuffer = vertexByteBuffer.asFloatBuffer()

    private var uWorldCenterLoc: Int = -1
    private var uNdcScaleLoc: Int = -1

    fun onSurfaceCreated() {
        shaderManager.resetHandleOnContextLost()
        vaoIds[0] = 0
        vaoIds[1] = 0
        vboIds[0] = 0
        vboIds[1] = 0
        writeSlot = 0
        lastCommittedVboId = 0
        lastCommittedVertexCount = 0

        shaderManager.createProgram(VERTEX_SHADER_SRC, FRAGMENT_SHADER_SRC)
        uWorldCenterLoc = shaderManager.getUniformLocation("uWorldCenter")
        uNdcScaleLoc = shaderManager.getUniformLocation("uNdcScale")

        GLES30.glGenVertexArrays(2, vaoIds, 0)
        GLES30.glGenBuffers(2, vboIds, 0)

        for (slot in 0 until 2) {
            GLES30.glBindVertexArray(vaoIds[slot])
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboIds[slot])
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER,
                MAX_VERTICES * STRIDE_BYTES,
                null,
                GLES30.GL_DYNAMIC_DRAW
            )
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, STRIDE_BYTES, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, STRIDE_BYTES, 8)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
            GLES30.glBindVertexArray(0)
        }
    }

    fun render(
        colliders: ColliderBuffer?,
        worldWidth: Float,
        worldHeight: Float,
        ndcScaleX: Float,
        ndcScaleY: Float,
        guideOverlay: VisualGuideOverlayBuffer? = null
    ) {
        val hasColliders = colliders != null && colliders.count > 0
        val hasGuides = guideOverlay != null && guideOverlay.count > 0
        if (!hasColliders && !hasGuides) {
            lastCommittedVertexCount = 0
            return
        }

        var vertexCount = if (colliders != null && colliders.count > 0) buildVertices(colliders) else 0
        if (guideOverlay != null && guideOverlay.count > 0) {
            vertexCount = appendGuideVertices(vertexCount, guideOverlay)
        }
        if (vertexCount <= 0) {
            lastCommittedVertexCount = 0
            return
        }

        val slot = writeSlot
        writeSlot = 1 - writeSlot

        shaderManager.use()
        GLES30.glUniform2f(uWorldCenterLoc, worldWidth * 0.5f, worldHeight * 0.5f)
        GLES30.glUniform2f(uNdcScaleLoc, ndcScaleX, ndcScaleY)

        GLES30.glLineWidth(2.5f)
        GLES30.glBindVertexArray(vaoIds[slot])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboIds[slot])
        vertexFloatBuffer.position(0)
        vertexFloatBuffer.put(stagingFloats, 0, vertexCount * FLOATS_PER_VERTEX)
        vertexByteBuffer.position(0)
        vertexByteBuffer.limit(vertexCount * STRIDE_BYTES)
        GLES30.glBufferSubData(
            GLES30.GL_ARRAY_BUFFER,
            0,
            vertexCount * STRIDE_BYTES,
            vertexByteBuffer
        )
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, vertexCount)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(0)

        lastCommittedVboId = vboIds[slot]
        lastCommittedVertexCount = vertexCount
    }

    fun release() {
        if (vaoIds[0] != 0 || vaoIds[1] != 0) {
            GLES30.glDeleteVertexArrays(2, vaoIds, 0)
            vaoIds[0] = 0
            vaoIds[1] = 0
        }
        if (vboIds[0] != 0 || vboIds[1] != 0) {
            GLES30.glDeleteBuffers(2, vboIds, 0)
            vboIds[0] = 0
            vboIds[1] = 0
        }
        lastCommittedVboId = 0
        lastCommittedVertexCount = 0
        shaderManager.deleteProgram()
    }

    private fun buildVertices(colliders: ColliderBuffer): Int {
        var vCount = 0
        val count = colliders.count

        for (c in 0 until count) {
            val isPriority = colliders.isPriorityBoundary[c]
            val r = if (isPriority) 0.22f else 0.18f
            val g = if (isPriority) 0.76f else 0.83f
            val b = if (isPriority) 0.98f else 0.75f
            val a = if (isPriority) 0.92f else 0.82f

            when (colliders.type[c]) {
                ColliderBuffer.TYPE_LINE -> {
                    vCount = pushLine(
                        vCount,
                        colliders.x1[c], colliders.y1[c],
                        colliders.x2[c], colliders.y2[c],
                        r, g, b, a
                    )
                }
                ColliderBuffer.TYPE_CIRCLE -> {
                    val cx = colliders.x1[c]
                    val cy = colliders.y1[c]
                    val rad = max(0.05f, colliders.radius[c])
                    vCount = pushArc(vCount, cx, cy, rad, 0f, TWO_PI, CIRCLE_SEGMENTS, r, g, b, a)
                }
                ColliderBuffer.TYPE_ARC -> {
                    val cx = colliders.x1[c]
                    val cy = colliders.y1[c]
                    val rad = max(0.05f, colliders.radius[c])
                    val start = colliders.angle[c]
                    val sweep = colliders.x2[c]
                    vCount = pushArc(vCount, cx, cy, rad, start, sweep, CIRCLE_SEGMENTS, r, g, b, a)
                }
                ColliderBuffer.TYPE_BOX -> {
                    val minX = min(colliders.x1[c], colliders.x2[c])
                    val maxX = max(colliders.x1[c], colliders.x2[c])
                    val minY = min(colliders.y1[c], colliders.y2[c])
                    val maxY = max(colliders.y1[c], colliders.y2[c])
                    vCount = pushLine(vCount, minX, minY, maxX, minY, r, g, b, a)
                    vCount = pushLine(vCount, maxX, minY, maxX, maxY, r, g, b, a)
                    vCount = pushLine(vCount, maxX, maxY, minX, maxY, r, g, b, a)
                    vCount = pushLine(vCount, minX, maxY, minX, minY, r, g, b, a)
                }
            }
            if (vCount >= MAX_VERTICES - 2) break
        }
        return vCount
    }

    private fun appendGuideVertices(startVert: Int, guideOverlay: VisualGuideOverlayBuffer): Int {
        var vCount = startVert
        for (i in 0 until guideOverlay.count) {
            if (vCount >= MAX_VERTICES - 2) break
            val red = guideOverlay.r[i]
            val green = guideOverlay.g[i]
            val blue = guideOverlay.b[i]
            val alpha = guideOverlay.a[i]
            when (guideOverlay.type[i]) {
                VisualGuideOverlayBuffer.TYPE_RING -> {
                    vCount = pushArc(
                        startVert = vCount,
                        cx = guideOverlay.x1[i],
                        cy = guideOverlay.y1[i],
                        radius = max(0.2f, guideOverlay.radius[i]),
                        startAngle = 0f,
                        sweepAngle = TWO_PI,
                        segments = 24,
                        r = red, g = green, b = blue, a = alpha
                    )
                }
                VisualGuideOverlayBuffer.TYPE_LINE -> {
                    vCount = pushLine(
                        startVert = vCount,
                        x1 = guideOverlay.x1[i],
                        y1 = guideOverlay.y1[i],
                        x2 = guideOverlay.x2[i],
                        y2 = guideOverlay.y2[i],
                        r = red, g = green, b = blue, a = alpha
                    )
                }
                VisualGuideOverlayBuffer.TYPE_DASHED_LINE -> {
                    val xStart = guideOverlay.x1[i]
                    val yStart = guideOverlay.y1[i]
                    val xEnd = guideOverlay.x2[i]
                    val yEnd = guideOverlay.y2[i]
                    val dashes = guideOverlay.radius[i].toInt().coerceIn(2, 16)
                    for (d in 0 until dashes) {
                        val t0 = d.toFloat() / dashes.toFloat()
                        val t1 = ((d + 0.55f) / dashes.toFloat()).coerceAtMost(1f)
                        vCount = pushLine(
                            startVert = vCount,
                            x1 = xStart + (xEnd - xStart) * t0,
                            y1 = yStart + (yEnd - yStart) * t0,
                            x2 = xStart + (xEnd - xStart) * t1,
                            y2 = yStart + (yEnd - yStart) * t1,
                            r = red, g = green, b = blue, a = alpha
                        )
                    }
                }
                VisualGuideOverlayBuffer.TYPE_RECT_OUTLINE -> {
                    val minX = min(guideOverlay.x1[i], guideOverlay.x2[i])
                    val maxX = max(guideOverlay.x1[i], guideOverlay.x2[i])
                    val minY = min(guideOverlay.y1[i], guideOverlay.y2[i])
                    val maxY = max(guideOverlay.y1[i], guideOverlay.y2[i])
                    vCount = pushLine(vCount, minX, minY, maxX, minY, red, green, blue, alpha)
                    vCount = pushLine(vCount, maxX, minY, maxX, maxY, red, green, blue, alpha)
                    vCount = pushLine(vCount, maxX, maxY, minX, maxY, red, green, blue, alpha)
                    vCount = pushLine(vCount, minX, maxY, minX, minY, red, green, blue, alpha)
                }
                VisualGuideOverlayBuffer.TYPE_GOAL_ZONE -> {
                    val minX = min(guideOverlay.x1[i], guideOverlay.x2[i])
                    val maxX = max(guideOverlay.x1[i], guideOverlay.x2[i])
                    val minY = min(guideOverlay.y1[i], guideOverlay.y2[i])
                    val maxY = max(guideOverlay.y1[i], guideOverlay.y2[i])
                    val fill = guideOverlay.radius[i].coerceIn(0f, 1f)
                    // Cup U-outline + subtle dashed top mouth
                    vCount = pushLine(vCount, minX, minY, maxX, minY, red, green, blue, alpha)
                    vCount = pushLine(vCount, minX, minY, minX, maxY, red, green, blue, alpha)
                    vCount = pushLine(vCount, maxX, minY, maxX, maxY, red, green, blue, alpha)
                    vCount = pushLine(vCount, minX, maxY, maxX, maxY, red, green, blue, alpha * 0.40f)
                    // Inner horizontal fill level line
                    if (fill > 0.01f) {
                        val fillY = minY + (maxY - minY) * fill
                        vCount = pushLine(vCount, minX + 0.6f, fillY, maxX - 0.6f, fillY, red, green, blue, alpha * 0.95f)
                        vCount = pushLine(vCount, minX + 0.6f, minY + 0.6f, maxX - 0.6f, minY + 0.6f, red, green, blue, alpha * 0.65f)
                    }
                }
                VisualGuideOverlayBuffer.TYPE_HAZARD_ZONE -> {
                    val minX = min(guideOverlay.x1[i], guideOverlay.x2[i])
                    val maxX = max(guideOverlay.x1[i], guideOverlay.x2[i])
                    val minY = min(guideOverlay.y1[i], guideOverlay.y2[i])
                    val maxY = max(guideOverlay.y1[i], guideOverlay.y2[i])
                    vCount = pushLine(vCount, minX, minY, maxX, minY, red, green, blue, alpha)
                    vCount = pushLine(vCount, maxX, minY, maxX, maxY, red, green, blue, alpha)
                    vCount = pushLine(vCount, maxX, maxY, minX, maxY, red, green, blue, alpha)
                    vCount = pushLine(vCount, minX, maxY, minX, minY, red, green, blue, alpha)
                    // Diagonal hazard X
                    vCount = pushLine(vCount, minX + 0.5f, minY + 0.5f, maxX - 0.5f, maxY - 0.5f, red, green, blue, alpha * 0.72f)
                    vCount = pushLine(vCount, maxX - 0.5f, minY + 0.5f, minX + 0.5f, maxY - 0.5f, red, green, blue, alpha * 0.72f)
                }
            }
        }
        return vCount
    }

    private fun pushArc(
        startVert: Int,
        cx: Float,
        cy: Float,
        radius: Float,
        startAngle: Float,
        sweepAngle: Float,
        segments: Int,
        r: Float,
        g: Float,
        b: Float,
        a: Float
    ): Int {
        var vCount = startVert
        val step = sweepAngle / segments.toFloat()
        for (s in 0 until segments) {
            val a0 = startAngle + s * step
            val a1 = startAngle + (s + 1) * step
            vCount = pushLine(
                vCount,
                cx + radius * cos(a0),
                cy + radius * sin(a0),
                cx + radius * cos(a1),
                cy + radius * sin(a1),
                r, g, b, a
            )
            if (vCount >= MAX_VERTICES - 2) break
        }
        return vCount
    }

    private fun pushLine(
        startVert: Int,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        r: Float,
        g: Float,
        b: Float,
        a: Float
    ): Int {
        if (startVert + 2 > MAX_VERTICES) return startVert
        var base = startVert * FLOATS_PER_VERTEX
        stagingFloats[base] = x1
        stagingFloats[base + 1] = y1
        stagingFloats[base + 2] = r
        stagingFloats[base + 3] = g
        stagingFloats[base + 4] = b
        stagingFloats[base + 5] = a

        base += FLOATS_PER_VERTEX
        stagingFloats[base] = x2
        stagingFloats[base + 1] = y2
        stagingFloats[base + 2] = r
        stagingFloats[base + 3] = g
        stagingFloats[base + 4] = b
        stagingFloats[base + 5] = a
        return startVert + 2
    }

    companion object {
        private const val FLOATS_PER_VERTEX = 6
        private const val STRIDE_BYTES = FLOATS_PER_VERTEX * 4
        private const val MAX_VERTICES = 8192
        private const val CIRCLE_SEGMENTS = 32
        private const val TWO_PI = (2.0 * Math.PI).toFloat()

        private const val VERTEX_SHADER_SRC = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec4 aColor;

uniform vec2 uWorldCenter;
uniform vec2 uNdcScale;

out vec4 vColor;

void main() {
    vec2 ndc = (aPos - uWorldCenter) * uNdcScale;
    gl_Position = vec4(ndc, 0.0, 1.0);
    vColor = aColor;
}
"""

        private const val FRAGMENT_SHADER_SRC = """#version 300 es
precision mediump float;

in vec4 vColor;
out vec4 fragColor;

void main() {
    fragColor = vColor;
}
"""
    }
}
